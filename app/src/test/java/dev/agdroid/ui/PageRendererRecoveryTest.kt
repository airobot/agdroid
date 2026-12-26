package dev.agdroid.ui

import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.LogReport
import dev.agdroid.core.PageSource
import dev.agdroid.core.Presentation
import dev.agdroid.core.PresentationPage
import dev.agdroid.core.TextLog
import dev.agdroid.core.TextState
import dev.agdroid.ssh.PageServeClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Восстановление PageWeb и TextPageView после гибели процесса рендеринга WebView (`onRenderProcessGone`). */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en")
class PageRendererRecoveryTest {
    @get:Rule val rule = createComposeRule()

    private fun renderGone(crashed: Boolean = true): RenderProcessGoneDetail = object : RenderProcessGoneDetail() {
        override fun didCrash() = crashed
        override fun rendererPriorityAtExit() = WebView.RENDERER_PRIORITY_IMPORTANT
    }

    private fun findWebViews(v: View): List<WebView> = when (v) {
        is WebView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { findWebViews(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun replyJs(web: WebView, exprPrefix: String, value: String) {
        rule.waitUntil(5_000) {
            val js = shadowOf(web).lastEvaluatedJavascript
            js != null && js.startsWith(exprPrefix) && shadowOf(web).lastEvaluatedJavascriptCallback != null
        }
        rule.runOnIdle {
            shadowOf(web).lastEvaluatedJavascriptCallback.onReceiveValue(value)
        }
    }

    @Test fun pageWebRecoversFromRendererCrash() {
        val control = PageControl()
        val loads = mutableListOf<WebLoad>()
        var root: View? = null
        val page = PresentationPage("P1", "T", "example.com", PageSource.Url("https://example.com/"), persistent = false)
        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(page, { error("no fetch") }, control = control, onLoad = { load, _ -> loads += load })
            }
        }
        rule.waitForIdle()
        val deadWeb = findWebViews(root!!.rootView).single()
        assertSame(deadWeb, control.web)
        assertNotNull(deadWeb.parent)
        assertEquals("https://example.com/", shadowOf(deadWeb).lastLoadedUrl)

        var handled = false
        var secondHandled = false
        rule.runOnIdle {
            val client = shadowOf(deadWeb).webViewClient
            handled = client.onRenderProcessGone(deadWeb, renderGone(crashed = true))
            // повторный и запоздавший вызовы от мёртвого WebView не ломают состояние
            secondHandled = client.onRenderProcessGone(deadWeb, renderGone(crashed = true))
            client.onPageFinished(deadWeb, "https://example.com/")
        }
        assertTrue(handled)
        assertTrue(secondHandled)
        assertNull(deadWeb.parent)
        assertTrue(shadowOf(deadWeb).wasDestroyCalled())
        assertNull(control.web)
        assertEquals("failed", loads.last().load)
        assertNotNull(loads.last().error)

        rule.waitForIdle()
        rule.onNodeWithTag("page-error").assertExists()
        assertEquals(emptyList<WebView>(), findWebViews(root.rootView))

        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("page-error").assertDoesNotExist()
        val newWeb = findWebViews(root.rootView).single()
        assertNotSame(deadWeb, newWeb)
        assertSame(newWeb, control.web)
        assertEquals("https://example.com/", shadowOf(newWeb).lastLoadedUrl)

        // повторное падение: control.reload() (кнопка обновления в панели) тоже пересоздаёт WebView
        rule.runOnIdle { assertTrue(shadowOf(newWeb).webViewClient.onRenderProcessGone(newWeb, renderGone(crashed = false))) }
        rule.waitForIdle()
        assertNull(control.web)
        rule.runOnIdle { control.reload() }
        rule.waitForIdle()
        val thirdWeb = findWebViews(root.rootView).single()
        assertNotSame(newWeb, thirdWeb)
        assertSame(thirdWeb, control.web)
        assertEquals("https://example.com/", shadowOf(thirdWeb).lastLoadedUrl)
    }

    @Test fun textPageRecoversFromRendererCrashAndUnblocksJsWaiter() {
        val controller = TextController(log = false, follow = false, path = "/tmp/out.txt")
        val loads = mutableListOf<WebLoad>()
        val fetched = CompletableDeferred<Unit>()
        var root: View? = null
        val page = PresentationPage("T1", "T", "out.txt", PageSource.Text("/tmp/out.txt", null))
        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                TextPageView(page, {
                    fetched.complete(Unit)
                    PageServeClient.Response("text/plain", "alpha\nbeta\n".toByteArray())
                }, null, controller, onLoad = { load, _ -> loads += load })
            }
        }
        runBlocking { withTimeout(5000) { fetched.await() } }
        rule.waitForIdle()

        val deadWeb = findWebViews(root!!.rootView).single()
        assertSame(deadWeb, controller.web)
        assertNotNull(deadWeb.parent)

        val waiterResult = CompletableDeferred<TextController.Eval>()
        var waiterStarted = false
        var handled = false
        rule.runOnIdle {
            shadowOf(deadWeb).webViewClient.onPageFinished(deadWeb, "https://text.agterm-page.invalid/")
            val job = CoroutineScope(Dispatchers.Main.immediate).async(start = CoroutineStart.UNDISPATCHED) {
                controller.eval("agStep(true)")
            }
            waiterStarted = job.isActive
            job.invokeOnCompletion { waiterResult.complete(job.getCompleted()) }
            handled = shadowOf(deadWeb).webViewClient.onRenderProcessGone(deadWeb, renderGone(crashed = false))
        }
        assertTrue("JS waiter should suspend waiting for WebView callback", waiterStarted)
        assertTrue(handled)
        assertEquals(TextController.Eval.Detached, runBlocking { withTimeout(1000) { waiterResult.await() } })
        assertNull(controller.web)
        assertNull(deadWeb.parent)
        assertTrue(shadowOf(deadWeb).wasDestroyCalled())
        assertEquals("failed", loads.last().load)
        assertNotNull(loads.last().error)

        rule.waitForIdle()
        rule.onNodeWithTag("page-error").assertExists()

        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("page-error").assertDoesNotExist()
        val newWeb = findWebViews(root.rootView).single()
        assertNotSame(deadWeb, newWeb)
        assertSame(newWeb, controller.web)
        assertNotNull(shadowOf(newWeb).lastLoadDataWithBaseURL)
        rule.runOnIdle { shadowOf(newWeb).webViewClient.onPageFinished(newWeb, "https://text.agterm-page.invalid/") }
        replyJs(newWeb, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }
        assertTrue(shadowOf(newWeb).lastEvaluatedJavascript!!.contains("alpha\\nbeta\\n"))
    }

    @Test fun simultaneousPageWebAndTextPageRecovery() {
        val pageControl = PageControl()
        val textController = TextController(log = false, follow = false, path = "/tmp/log.txt")
        val fetched = CompletableDeferred<Unit>()
        val webPage = PresentationPage("P2", "T", "example.com", PageSource.Url("https://example.com/"))
        val textPage = PresentationPage("T2", "T", "log.txt", PageSource.Text("/tmp/log.txt", null))
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth().testTag("web-slot")) {
                        PageWeb(webPage, { error("no fetch") }, control = pageControl)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().testTag("text-slot")) {
                        TextPageView(textPage, {
                            fetched.complete(Unit)
                            PageServeClient.Response("text/plain", "line-one\n".toByteArray())
                        }, null, textController)
                    }
                }
            }
        }
        runBlocking { withTimeout(5000) { fetched.await() } }
        rule.waitForIdle()

        val deadPageWeb = pageControl.web!!
        val deadTextWeb = textController.web!!
        assertNotSame(deadPageWeb, deadTextWeb)

        val waiter = CompletableDeferred<TextController.Eval>()
        var pageHandled = false
        var textHandled = false
        rule.runOnIdle {
            shadowOf(deadTextWeb).webViewClient.onPageFinished(deadTextWeb, "https://text.agterm-page.invalid/")
            val job = CoroutineScope(Dispatchers.Main.immediate).async(start = CoroutineStart.UNDISPATCHED) {
                textController.eval("agStep(true)")
            }
            job.invokeOnCompletion { waiter.complete(job.getCompleted()) }
            val detail = renderGone(crashed = true)
            pageHandled = shadowOf(deadPageWeb).webViewClient.onRenderProcessGone(deadPageWeb, detail)
            textHandled = shadowOf(deadTextWeb).webViewClient.onRenderProcessGone(deadTextWeb, detail)
        }
        assertTrue(pageHandled && textHandled)
        assertEquals(TextController.Eval.Detached, runBlocking { withTimeout(1000) { waiter.await() } })
        assertNull(pageControl.web)
        assertNull(textController.web)
        assertTrue(shadowOf(deadPageWeb).wasDestroyCalled())
        assertTrue(shadowOf(deadTextWeb).wasDestroyCalled())

        rule.waitForIdle()
        rule.onAllNodesWithTag("page-error").assertCountEquals(2)

        rule.onNode(hasTestTag("page-retry") and hasAnyAncestor(hasTestTag("web-slot"))).performClick()
        rule.onNode(hasTestTag("page-retry") and hasAnyAncestor(hasTestTag("text-slot"))).performClick()
        rule.waitForIdle()

        rule.onAllNodesWithTag("page-error").assertCountEquals(0)
        val newPageWeb = pageControl.web
        val newTextWeb = textController.web
        assertNotNull(newPageWeb)
        assertNotNull(newTextWeb)
        assertNotSame(deadPageWeb, newPageWeb)
        assertNotSame(deadTextWeb, newTextWeb)
        assertNotSame(newPageWeb, newTextWeb)
        assertEquals("https://example.com/", shadowOf(newPageWeb!!).lastLoadedUrl)
        assertNotNull(shadowOf(newTextWeb!!).lastLoadDataWithBaseURL)
    }

    @Test fun inPlaceReplacementGetsOwnWebViewPolicyAndRecovery() {
        val control = PageControl()
        var current by mutableStateOf(
            PresentationPage("A", "T1", "a.example", PageSource.Url("https://a.example/"), javascript = false, persistent = false)
        )
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(current, { error("no fetch") }, control = control)
            }
        }
        rule.waitForIdle()
        val webA = control.web!!
        assertFalse(webA.settings.javaScriptEnabled)
        assertEquals("https://a.example/", shadowOf(webA).lastLoadedUrl)

        // переподключение с новым токеном не пересоздаёт WebView
        current = current.copy(token = "T2")
        rule.waitForIdle()
        assertSame(webA, control.web)

        // замена страницы на B с другой политикой и профилем создаёт отдельный WebView и состояние восстановления
        current = PresentationPage("B", "T3", "b.example", PageSource.Url("https://b.example/"), javascript = true, persistent = true)
        rule.waitForIdle()
        val webB = control.web!!
        assertNotSame(webA, webB)
        assertTrue(shadowOf(webA).wasDestroyCalled())
        assertTrue(webB.settings.javaScriptEnabled)
        assertEquals("https://b.example/", shadowOf(webB).lastLoadedUrl)

        // запоздалый callback от A не трогает B
        rule.runOnIdle { assertTrue(shadowOf(webA).webViewClient.onRenderProcessGone(webA, renderGone())) }
        rule.waitForIdle()
        assertSame(webB, control.web)
        rule.onNodeWithTag("page-error").assertDoesNotExist()

        // гибель B и Retry пересоздают B с его же политикой
        rule.runOnIdle { assertTrue(shadowOf(webB).webViewClient.onRenderProcessGone(webB, renderGone())) }
        rule.waitForIdle()
        assertNull(control.web)
        rule.onNodeWithTag("page-error").assertExists()
        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        val webB2 = control.web!!
        assertNotSame(webB, webB2)
        assertTrue(webB2.settings.javaScriptEnabled)
        assertEquals("https://b.example/", shadowOf(webB2).lastLoadedUrl)
    }

    @Test fun inPlaceTextPageReplacementGetsFreshWebViewAndReadyController() {
        var page by mutableStateOf(PresentationPage("TA", "T1", "a.txt", PageSource.Text("/tmp/a.txt", null)))
        var controller by mutableStateOf(TextController(log = false, follow = false, path = "/tmp/a.txt"))
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TextPageView(page, { path -> PageServeClient.Response("text/plain", "content:$path\n".toByteArray()) }, null, controller)
            }
        }
        rule.waitForIdle()
        val webA = controller.web!!

        val controllerB = TextController(log = false, follow = false, path = "/tmp/b.txt")
        page = PresentationPage("TB", "T2", "b.txt", PageSource.Text("/tmp/b.txt", null))
        controller = controllerB
        rule.waitForIdle()

        val webB = controllerB.web!!
        assertNotSame(webA, webB)
        assertTrue(shadowOf(webA).wasDestroyCalled())
        rule.runOnIdle { shadowOf(webB).webViewClient.onPageFinished(webB, "https://text.agterm-page.invalid/") }
        replyJs(webB, "agUpdate(", "[0,0]")
        assertTrue(shadowOf(webB).lastEvaluatedJavascript!!.contains("content:/tmp/b.txt"))

        rule.runOnIdle { assertTrue(shadowOf(webB).webViewClient.onRenderProcessGone(webB, renderGone())) }
        rule.waitForIdle()
        assertNull(controllerB.web)
        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        val webB2 = controllerB.web!!
        assertNotSame(webB, webB2)
        rule.runOnIdle { shadowOf(webB2).webViewClient.onPageFinished(webB2, "https://text.agterm-page.invalid/") }
        replyJs(webB2, "agUpdate(", "[0,0]")
        assertTrue(shadowOf(webB2).lastEvaluatedJavascript!!.contains("content:/tmp/b.txt"))
    }

    @Test fun interruptedAndDetachedTextCommandsFailWithoutCorruptingState() {
        val patch = "diff --git a/src/one.kt b/src/one.kt\n--- a/src/one.kt\n+++ b/src/one.kt\n@@ -1 +1 @@\n-alpha\n+alpha2\n" +
            "diff --git a/docs/two.md b/docs/two.md\n--- a/docs/two.md\n+++ b/docs/two.md\n@@ -1 +1 @@\n-beta\n+beta2\n"
        val controller = TextController(log = false, follow = false, path = "/tmp/fix.patch")
        val fetched = CompletableDeferred<Unit>()
        val page = PresentationPage("D1", "T", "fix.patch", PageSource.Text("/tmp/fix.patch", null))
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TextPageView(page, {
                    fetched.complete(Unit)
                    PageServeClient.Response("text/plain", patch.toByteArray())
                }, null, controller)
            }
        }
        runBlocking { withTimeout(5_000) { fetched.await() } }
        rule.waitForIdle()
        val web1 = controller.web!!
        rule.runOnIdle { shadowOf(web1).webViewClient.onPageFinished(web1, "https://text.agterm-page.invalid/") }
        replyJs(web1, "agDiff(", "null")
        replyJs(web1, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { controller.state.value.files?.path == "src/one.kt" }

        // выполняем поиск, чтобы зафиксировать известные совпадения (1 из 2)
        val searchDone = CompletableDeferred<Triple<Boolean, String?, String?>>()
        rule.runOnIdle {
            val job = CoroutineScope(Dispatchers.Main.immediate).async(start = CoroutineStart.UNDISPATCHED) {
                controller.run(Presentation.PageCommand("D1", 1, "search", query = "alpha"), true)
            }
            job.invokeOnCompletion { searchDone.complete(job.getCompleted()) }
        }
        replyJs(web1, "agSearch(", "[1,2]")
        assertEquals(Triple(true, null, null), runBlocking { withTimeout(1_000) { searchDone.await() } })
        assertEquals(2, controller.state.value.matches)
        assertEquals(1, controller.state.value.current)

        // запускаем `search next` и роняем рендерер в полёте: команда должна вернуть ok=false и сохранить состояние
        val stepDuringCrash = CompletableDeferred<Triple<Boolean, String?, String?>>()
        rule.runOnIdle {
            val job = CoroutineScope(Dispatchers.Main.immediate).async(start = CoroutineStart.UNDISPATCHED) {
                controller.run(Presentation.PageCommand("D1", 2, "search", step = "next"), true)
            }
            job.invokeOnCompletion { stepDuringCrash.complete(job.getCompleted()) }
            assertTrue(shadowOf(web1).webViewClient.onRenderProcessGone(web1, renderGone()))
        }
        val crashRes = runBlocking { withTimeout(1_000) { stepDuringCrash.await() } }
        assertFalse(crashRes.first)
        assertNotNull(crashRes.third)
        assertEquals(2, controller.state.value.matches)
        assertEquals(1, controller.state.value.current)

        // пока показан экран ошибки, команды `files`, `search next` и `wrap` тоже падают, не портя состояние
        rule.waitForIdle()
        rule.onNodeWithTag("page-error").assertExists()
        val detachedFile = runBlocking { controller.run(Presentation.PageCommand("D1", 3, "files", file = "docs/two.md"), true) }
        val detachedStep = runBlocking { controller.run(Presentation.PageCommand("D1", 4, "search", step = "next"), true) }
        val detachedWrap = runBlocking { controller.run(Presentation.PageCommand("D1", 5, "wrap", toggle = "on"), true) }
        assertFalse(detachedFile.first)
        assertFalse(detachedStep.first)
        assertFalse(detachedWrap.first)
        assertEquals(TextState.Files(2, 1, "src/one.kt"), controller.state.value.files)
        assertFalse(controller.state.value.wrap)

        // после Retry и загрузки нового WebView команды снова работают
        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        val web2 = controller.web!!
        assertNotSame(web1, web2)
        rule.runOnIdle { shadowOf(web2).webViewClient.onPageFinished(web2, "https://text.agterm-page.invalid/") }
        replyJs(web2, "agDiff(", "null")
        replyJs(web2, "agUpdate(", "[1,2]")

        val afterRetryFile = CompletableDeferred<Triple<Boolean, String?, String?>>()
        rule.runOnIdle {
            val job = CoroutineScope(Dispatchers.Main.immediate).async(start = CoroutineStart.UNDISPATCHED) {
                controller.run(Presentation.PageCommand("D1", 6, "files", file = "docs/two.md"), true)
            }
            job.invokeOnCompletion { afterRetryFile.complete(job.getCompleted()) }
        }
        replyJs(web2, "agFile(1)", "null")
        assertEquals(Triple(true, "2 of 2: docs/two.md", null), runBlocking { withTimeout(1_000) { afterRetryFile.await() } })
        assertEquals(TextState.Files(2, 2, "docs/two.md"), controller.state.value.files)
    }

    @Test fun rendererLossWhileBarsHiddenRestoresBarsAndClearsOutsideDialog() {
        var barsHidden by mutableStateOf(false)
        val control = PageControl()
        val page = PresentationPage("PB", "T", "example.com", PageSource.Url("https://example.com/"))
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(page, { error("no fetch") }, control = control, onBars = { barsHidden = it }, barsHidden = barsHidden)
            }
        }
        rule.waitForIdle()
        val deadWeb = control.web!!

        // прокрутка пальцем прячет панели (первый scrollTo фиксирует начальную высоту WebView)
        rule.runOnIdle {
            deadWeb.scrollTo(0, 400)
            val t = SystemClock.uptimeMillis()
            deadWeb.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 10f, 300f, 0))
            deadWeb.scrollTo(0, 800)
            deadWeb.dispatchTouchEvent(MotionEvent.obtain(t + 50, t + 50, MotionEvent.ACTION_UP, 10f, 100f, 0))
        }
        rule.waitForIdle()
        assertTrue(barsHidden)

        // открываем диалог внешней ссылки
        val outsideReq = object : WebResourceRequest {
            override fun getUrl() = Uri.parse("https://other.example/page")
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = true
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
        rule.runOnIdle { assertTrue(shadowOf(deadWeb).webViewClient.shouldOverrideUrlLoading(deadWeb, outsideReq)) }
        rule.waitForIdle()
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasText("https://other.example/page")).fetchSemanticsNodes().isNotEmpty())

        // гибель рендерера возвращает панели и закрывает диалог внешней ссылки
        rule.runOnIdle { assertTrue(shadowOf(deadWeb).webViewClient.onRenderProcessGone(deadWeb, renderGone())) }
        rule.waitForIdle()
        assertFalse(barsHidden)
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasText("https://other.example/page")).fetchSemanticsNodes().isEmpty())

        // после Retry на короткой странице панели остаются видны
        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        assertFalse(barsHidden)
        assertNotNull(control.web)
        assertNotSame(deadWeb, control.web)
    }

    @Test fun pausingFollowingLogDuringRetryReplaysCachedDomAndReportsLoaded() {
        val controller = TextController(log = true, follow = true, path = "/tmp/app.log")
        val loads = mutableListOf<WebLoad>()
        val page = PresentationPage("L1", "T", "app.log", PageSource.Text("/tmp/app.log", null), textLog = TextLog(tail = 100, follow = true))
        var reads = 0
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TextPageView(page, { error("log uses tail") }, { _ ->
                    reads++
                    PageServeClient.LogRead(kotlinx.serialization.json.JsonObject(emptyMap()), 0L, "line-1\nline-2\n".toByteArray())
                }, controller, onLoad = { load, _ -> loads += load })
            }
        }
        rule.waitUntil(5_000) { reads >= 1 && controller.web != null }
        val web1 = controller.web!!
        rule.runOnIdle { shadowOf(web1).webViewClient.onPageFinished(web1, "https://text.agterm-page.invalid/") }
        replyJs(web1, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }

        // гибель рендерера -> Retry -> удерживаем шаблон до onPageFinished и ставим лог на паузу
        rule.runOnIdle { assertTrue(shadowOf(web1).webViewClient.onRenderProcessGone(web1, renderGone())) }
        rule.waitForIdle()
        assertEquals("failed", loads.last().load)

        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        val web2 = controller.web!!
        assertNotSame(web1, web2)

        // пауза до завершения загрузки шаблона не должна срывать повтор кэшированного хвоста
        rule.onNodeWithTag("text-follow").performClick()
        rule.waitUntil(5_000) { controller.state.value.following == false }

        rule.runOnIdle { shadowOf(web2).webViewClient.onPageFinished(web2, "https://text.agterm-page.invalid/") }
        replyJs(web2, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }
        assertTrue(shadowOf(web2).lastEvaluatedJavascript!!.contains("line-1\\nline-2\\n"))
    }

    @Test fun explicitReloadOfPausedLogFetchesFreshContentAndStaysPaused() {
        val controller = TextController(log = true, follow = true, path = "/tmp/app.log")
        val loads = mutableListOf<WebLoad>()
        val page = PresentationPage("L2", "T", "app.log", PageSource.Text("/tmp/app.log", null), textLog = TextLog(tail = 100, follow = true))
        var origin = "origin-A\n"
        var reads = 0
        var reloadKey by mutableIntStateOf(0)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                key(reloadKey) {
                    TextPageView(page, { error("log uses tail") }, { _ ->
                        reads++
                        PageServeClient.LogRead(kotlinx.serialization.json.JsonObject(emptyMap()), 0L, origin.toByteArray())
                    }, controller, onLoad = { load, _ -> loads += load })
                }
            }
        }
        rule.waitUntil(5_000) { reads >= 1 && controller.web != null }
        val web1 = controller.web!!
        rule.runOnIdle { shadowOf(web1).webViewClient.onPageFinished(web1, "https://text.agterm-page.invalid/") }
        replyJs(web1, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }
        assertTrue(shadowOf(web1).lastEvaluatedJavascript!!.contains("origin-A\\n"))

        // ставим лог на паузу
        rule.onNodeWithTag("text-follow").performClick()
        rule.waitUntil(5_000) { controller.state.value.following == false }
        replyJs(web1, "agFollow(false)", "null")
        val readsBeforeReload = reads

        // меняем источник на B и запускаем явный Reload (как кнопка в PageBar / команда мака)
        origin = "origin-B\n"
        reloadKey++
        rule.waitForIdle()
        val web2 = controller.web!!
        assertNotSame(web1, web2)
        rule.runOnIdle { shadowOf(web2).webViewClient.onPageFinished(web2, "https://text.agterm-page.invalid/") }
        replyJs(web2, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { shadowOf(web2).lastEvaluatedJavascript?.contains("origin-B\\n") == true }
        assertEquals(readsBeforeReload + 1, reads)
        assertEquals(false, controller.state.value.following)
        // пауза сохраняется: цикл опроса не возобновляется
        rule.mainClock.advanceTimeBy(2_500)
        rule.waitForIdle()
        assertEquals(readsBeforeReload + 1, reads)
    }

    private fun findCancellingJob(root: Job): Job? {
        for (child in root.children) {
            if (child.isCancelled && !child.isCompleted) return child
            findCancellingJob(child)?.let { return it }
        }
        return null
    }

    /** Подписывается на завершение отменённого LaunchedEffect, отпускает его IO и ждёт полного завершения корутины на Main. */
    private fun awaitSupersededJob(recomposerJob: Job, release: java.util.concurrent.CountDownLatch) {
        val job = findCancellingJob(recomposerJob)
        assertNotNull("expected an active cancelling LaunchedEffect job", job)
        val completed = CompletableDeferred<Unit>()
        job!!.invokeOnCompletion { completed.complete(Unit) }
        release.countDown()
        rule.waitUntil(5_000) { completed.isCompleted }
        rule.waitForIdle()
    }

    @Test fun lateIoFailureFromSupersededFetchDoesNotOverwriteRecoveredLoad() {
        val control = PageControl()
        val webLoads = mutableListOf<WebLoad>()
        val webFetchStarted = java.util.concurrent.CountDownLatch(1)
        val releaseWebFetch = java.util.concurrent.CountDownLatch(1)
        var recomposerJob: Job? = null
        var webCalls = 0
        val docPage = PresentationPage("DOC1", "T", "doc.html", PageSource.Document("/tmp/doc.html"))
        rule.setContent {
            recomposerJob = rememberCoroutineScope().coroutineContext[Job]!!.parent!!
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(docPage, {
                    val n = ++webCalls
                    if (n == 1) {
                        webFetchStarted.countDown()
                        releaseWebFetch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        throw java.io.IOException("stale web fetch failed")
                    }
                    PageServeClient.Response("text/html", "<html><body>recovered</body></html>".toByteArray())
                }, control = control, onLoad = { l, _ -> webLoads += l })
            }
        }
        assertTrue(webFetchStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val deadWeb = control.web!!
        rule.runOnIdle { assertTrue(shadowOf(deadWeb).webViewClient.onRenderProcessGone(deadWeb, renderGone())) }
        rule.waitForIdle()
        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        val recoveredWeb = control.web!!
        assertNotSame(deadWeb, recoveredWeb)
        rule.waitUntil(5_000) { shadowOf(recoveredWeb).lastLoadDataWithBaseURL != null }
        rule.runOnIdle { shadowOf(recoveredWeb).webViewClient.onPageFinished(recoveredWeb, "https://example.invalid/") }
        rule.waitUntil(5_000) { webLoads.lastOrNull()?.load == "loaded" }

        awaitSupersededJob(recomposerJob!!, releaseWebFetch)
        rule.onNodeWithTag("page-error").assertDoesNotExist()
        assertSame(recoveredWeb, control.web)
        assertEquals("loaded", webLoads.last().load)
    }

    @Test fun lateIoFailureInTextPageDoesNotOverwriteRecoveredLoad() {
        val controller = TextController(log = false, follow = false, path = "/tmp/late.txt")
        val loads = mutableListOf<WebLoad>()
        val fetchStarted = java.util.concurrent.CountDownLatch(1)
        val releaseFetch = java.util.concurrent.CountDownLatch(1)
        var recomposerJob: Job? = null
        var calls = 0
        val page = PresentationPage("TL1", "T", "late.txt", PageSource.Text("/tmp/late.txt", null))
        rule.setContent {
            recomposerJob = rememberCoroutineScope().coroutineContext[Job]!!.parent!!
            MaterialTheme(colorScheme = darkColorScheme()) {
                TextPageView(page, {
                    val n = ++calls
                    if (n == 1) {
                        fetchStarted.countDown()
                        releaseFetch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                        throw java.io.IOException("stale text fetch failed")
                    }
                    PageServeClient.Response("text/plain", "fresh-after-retry\n".toByteArray())
                }, null, controller, onLoad = { l, _ -> loads += l })
            }
        }
        assertTrue(fetchStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val deadWeb = controller.web!!
        rule.runOnIdle { assertTrue(shadowOf(deadWeb).webViewClient.onRenderProcessGone(deadWeb, renderGone())) }
        rule.waitForIdle()
        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        val recoveredWeb = controller.web!!
        assertNotSame(deadWeb, recoveredWeb)
        rule.runOnIdle { shadowOf(recoveredWeb).webViewClient.onPageFinished(recoveredWeb, "https://text.agterm-page.invalid/") }
        replyJs(recoveredWeb, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }

        awaitSupersededJob(recomposerJob!!, releaseFetch)
        rule.onNodeWithTag("page-error").assertDoesNotExist()
        assertSame(recoveredWeb, controller.web)
        assertEquals("loaded", loads.last().load)
    }

    @Test fun explicitReloadInterruptedByRendererLossFetchesFreshPausedLog() {
        val controller = TextController(log = true, follow = true, path = "/tmp/app.log")
        val loads = mutableListOf<WebLoad>()
        val page = PresentationPage("LR1", "T", "app.log", PageSource.Text("/tmp/app.log", null), textLog = TextLog(tail = 100, follow = true))
        var origin = "origin-A\n"
        val reads = java.util.concurrent.atomic.AtomicInteger(0)
        var reloadKey by mutableIntStateOf(0)
        val heldReadStarted = java.util.concurrent.CountDownLatch(1)
        val releaseHeldRead = java.util.concurrent.CountDownLatch(1)
        var recomposerJob: Job? = null
        val holdNext = java.util.concurrent.atomic.AtomicBoolean(false)
        rule.setContent {
            recomposerJob = rememberCoroutineScope().coroutineContext[Job]!!.parent!!
            MaterialTheme(colorScheme = darkColorScheme()) {
                key(reloadKey) {
                    TextPageView(page, { error("log uses tail") }, { _ ->
                        reads.incrementAndGet()
                        if (holdNext.compareAndSet(true, false)) {
                            heldReadStarted.countDown()
                            releaseHeldRead.await(5, java.util.concurrent.TimeUnit.SECONDS)
                            throw java.io.IOException("superseded reload read")
                        }
                        PageServeClient.LogRead(kotlinx.serialization.json.JsonObject(emptyMap()), 0L, origin.toByteArray())
                    }, controller, onLoad = { load, _ -> loads += load })
                }
            }
        }
        rule.waitUntil(5_000) { reads.get() >= 1 && controller.web != null }
        val web1 = controller.web!!
        rule.runOnIdle { shadowOf(web1).webViewClient.onPageFinished(web1, "https://text.agterm-page.invalid/") }
        replyJs(web1, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }

        // включаем перенос строк и ставим лог на паузу
        rule.onNodeWithTag("text-wrap").performClick()
        replyJs(web1, "agWrap(true)", "null")
        rule.onNodeWithTag("text-follow").performClick()
        replyJs(web1, "agFollow(false)", "null")
        rule.waitUntil(5_000) { controller.state.value.wrap && controller.state.value.following == false }

        // меняем источник на B, запускаем явный Reload и удерживаем его чтение до гибели рендерера
        origin = "origin-B\n"
        holdNext.set(true)
        rule.runOnIdle { reloadKey++ }
        rule.waitForIdle()
        assertTrue(
            "expected held reload read; reads=${reads.get()}, sameWeb=${controller.web === web1}, holdNext=${holdNext.get()}",
            heldReadStarted.await(5, java.util.concurrent.TimeUnit.SECONDS),
        )
        val reloadWeb = controller.web!!
        assertNotSame(web1, reloadWeb)

        // рендерер падает, пока чтение B ещё не вернулось
        rule.runOnIdle { assertTrue(shadowOf(reloadWeb).webViewClient.onRenderProcessGone(reloadWeb, renderGone())) }
        rule.waitForIdle()
        assertEquals("failed", loads.last().load)

        // Retry обязан заново прочитать B (а не повторить устаревший кэш A) и сохранить паузу и wrap
        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        val recoveredWeb = controller.web!!
        assertNotSame(reloadWeb, recoveredWeb)
        rule.runOnIdle { shadowOf(recoveredWeb).webViewClient.onPageFinished(recoveredWeb, "https://text.agterm-page.invalid/") }
        replyJs(recoveredWeb, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }
        assertTrue(shadowOf(recoveredWeb).lastEvaluatedJavascript!!.contains("origin-B\\n"))
        assertEquals(false, controller.state.value.following)
        assertTrue(controller.state.value.wrap)

        // отпускаем зависшее чтение с ошибкой и ждём полного завершения отменённого LaunchedEffect
        val readsAfterRecovery = reads.get()
        awaitSupersededJob(recomposerJob!!, releaseHeldRead)
        rule.mainClock.advanceTimeBy(2_500)
        rule.waitForIdle()
        assertEquals("loaded", loads.last().load)
        assertEquals(false, controller.state.value.log?.waiting)
        assertEquals(readsAfterRecovery, reads.get())
    }

    @Test fun pausedLogRendererLossDuringAgUpdateReplaysFreshContentAndReport() {
        val controller = TextController(log = true, follow = true, path = "/tmp/app.log")
        val loads = mutableListOf<WebLoad>()
        val page = PresentationPage("LR2", "T", "app.log", PageSource.Text("/tmp/app.log", null), textLog = TextLog(tail = 100, follow = true))
        var origin = "a1\n"
        var reloadKey by mutableIntStateOf(0)
        val reads = java.util.concurrent.atomic.AtomicInteger(0)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                key(reloadKey) {
                    TextPageView(page, { error("log uses tail") }, { _ ->
                        reads.incrementAndGet()
                        PageServeClient.LogRead(kotlinx.serialization.json.JsonObject(emptyMap()), 0L, origin.toByteArray())
                    }, controller, onLoad = { load, _ -> loads += load })
                }
            }
        }
        rule.waitUntil(5_000) { reads.get() >= 1 && controller.web != null }
        val web1 = controller.web!!
        rule.runOnIdle { shadowOf(web1).webViewClient.onPageFinished(web1, "https://text.agterm-page.invalid/") }
        replyJs(web1, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }
        assertEquals(LogReport(1, false), controller.state.value.log)

        // ставим лог на паузу
        rule.onNodeWithTag("text-follow").performClick()
        replyJs(web1, "agFollow(false)", "null")
        rule.waitUntil(5_000) { controller.state.value.following == false }

        // явный Reload с 4 строками B: даём байтам B прийти и стартовать agUpdate, но роняем рендерер до ответа JS
        origin = "b1\nb2\nb3\nb4\n"
        rule.runOnIdle { reloadKey++ }
        rule.waitForIdle()
        val reloadWeb = controller.web!!
        assertNotSame(web1, reloadWeb)
        rule.runOnIdle { shadowOf(reloadWeb).webViewClient.onPageFinished(reloadWeb, "https://text.agterm-page.invalid/") }
        rule.waitUntil(5_000) { shadowOf(reloadWeb).lastEvaluatedJavascript?.contains("b1\\nb2\\nb3\\nb4\\n") == true }
        assertEquals(LogReport(1, false), controller.state.value.log)

        rule.runOnIdle { assertTrue(shadowOf(reloadWeb).webViewClient.onRenderProcessGone(reloadWeb, renderGone())) }
        rule.waitForIdle()
        assertEquals("failed", loads.last().load)
        assertEquals(LogReport(1, false), controller.state.value.log)

        // Retry повторяет кэшированный B вместе с его LogReport (4 строки, а не 1 от A) и сохраняет паузу
        val readsBeforeRetry = reads.get()
        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        val recoveredWeb = controller.web!!
        assertNotSame(reloadWeb, recoveredWeb)
        rule.runOnIdle { shadowOf(recoveredWeb).webViewClient.onPageFinished(recoveredWeb, "https://text.agterm-page.invalid/") }
        replyJs(recoveredWeb, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }
        assertTrue(shadowOf(recoveredWeb).lastEvaluatedJavascript!!.contains("b1\\nb2\\nb3\\nb4\\n"))
        assertEquals(LogReport(4, false), controller.state.value.log)
        assertEquals(false, controller.state.value.following)
        assertEquals(readsBeforeRetry, reads.get())
    }

    @Test fun explicitReloadInterruptedByRendererLossFetchesFreshStaticText() {
        val controller = TextController(log = false, follow = false, path = "/tmp/doc.txt")
        val loads = mutableListOf<WebLoad>()
        val page = PresentationPage("SR1", "T", "doc.txt", PageSource.Text("/tmp/doc.txt", null))
        var origin = "static-A\n"
        var reloadKey by mutableIntStateOf(0)
        val heldFetchStarted = java.util.concurrent.CountDownLatch(1)
        val releaseHeldFetch = java.util.concurrent.CountDownLatch(1)
        var recomposerJob: Job? = null
        val holdNext = java.util.concurrent.atomic.AtomicBoolean(false)
        rule.setContent {
            recomposerJob = rememberCoroutineScope().coroutineContext[Job]!!.parent!!
            MaterialTheme(colorScheme = darkColorScheme()) {
                key(reloadKey) {
                    TextPageView(page, {
                        if (holdNext.compareAndSet(true, false)) {
                            heldFetchStarted.countDown()
                            releaseHeldFetch.await(5, java.util.concurrent.TimeUnit.SECONDS)
                            throw java.io.IOException("superseded static reload")
                        }
                        PageServeClient.Response("text/plain", origin.toByteArray())
                    }, null, controller, onLoad = { load, _ -> loads += load })
                }
            }
        }
        rule.waitUntil(5_000) { controller.web != null }
        val web1 = controller.web!!
        rule.runOnIdle { shadowOf(web1).webViewClient.onPageFinished(web1, "https://text.agterm-page.invalid/") }
        replyJs(web1, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }

        rule.onNodeWithTag("text-wrap").performClick()
        replyJs(web1, "agWrap(true)", "null")
        rule.waitUntil(5_000) { controller.state.value.wrap }

        // явный Reload с новым содержимым B удерживается до гибели рендерера
        origin = "static-B\n"
        holdNext.set(true)
        rule.runOnIdle { reloadKey++ }
        rule.waitForIdle()
        assertTrue(heldFetchStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val reloadWeb = controller.web!!
        assertNotSame(web1, reloadWeb)

        rule.runOnIdle { assertTrue(shadowOf(reloadWeb).webViewClient.onRenderProcessGone(reloadWeb, renderGone())) }
        rule.waitForIdle()
        assertEquals("failed", loads.last().load)

        // Retry загружает свежее B, не подставляя кэш A
        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        val recoveredWeb = controller.web!!
        assertNotSame(reloadWeb, recoveredWeb)
        rule.runOnIdle { shadowOf(recoveredWeb).webViewClient.onPageFinished(recoveredWeb, "https://text.agterm-page.invalid/") }
        replyJs(recoveredWeb, "agUpdate(", "[0,0]")
        rule.waitUntil(5_000) { loads.lastOrNull()?.load == "loaded" }
        assertTrue(shadowOf(recoveredWeb).lastEvaluatedJavascript!!.contains("static-B\\n"))
        assertTrue(controller.state.value.wrap)

        awaitSupersededJob(recomposerJob!!, releaseHeldFetch)
        rule.onNodeWithTag("page-error").assertDoesNotExist()
        assertEquals("loaded", loads.last().load)
    }

    @Test fun textToolsSearchResetsAcrossReplacementAndDisablesEditsDuringRendererLoss() {
        var page by mutableStateOf(PresentationPage("SA", "T1", "a.txt", PageSource.Text("/tmp/a.txt", null)))
        var controller by mutableStateOf(TextController(log = false, follow = false, path = "/tmp/a.txt"))
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TextPageView(page, { PageServeClient.Response("text/plain", "alpha beta alpha\n".toByteArray()) }, null, controller)
            }
        }
        rule.waitForIdle()
        val webA = controller.web!!
        rule.runOnIdle { shadowOf(webA).webViewClient.onPageFinished(webA, "https://text.agterm-page.invalid/") }
        replyJs(webA, "agUpdate(", "[0,0]")

        // ищем "alpha" на странице A
        rule.onNodeWithTag("text-search").performClick()
        rule.onNodeWithTag("text-query").performTextInput("alpha")
        replyJs(webA, "agSearch(", "[1,2]")
        rule.waitUntil(5_000) { controller.state.value.query == "alpha" }
        rule.onNodeWithTag("text-query").assertTextContains("alpha")

        // начинаем ввод неподтверждённой правки и роняем рендерер в полёте: поле откатывается к подтверждённому "alpha" и блокируется
        rule.onNodeWithTag("text-query").performTextInput("z")
        rule.runOnIdle { assertTrue(shadowOf(webA).webViewClient.onRenderProcessGone(webA, renderGone())) }
        rule.waitForIdle()
        rule.onNodeWithTag("text-query").assertIsNotEnabled().assertTextContains("alpha")
        assertFalse(rule.onNodeWithTag("text-query").fetchSemanticsNode().config.toString().contains("alphaz"))

        // после Retry поле снова активно и соответствует восстановленному запросу
        rule.onNodeWithTag("page-retry").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("text-query").assertIsEnabled().assertTextContains("alpha")

        // замена A -> B сбрасывает поле поиска (запрос от A не переносится на B)
        page = PresentationPage("SB", "T2", "b.txt", PageSource.Text("/tmp/b.txt", null))
        controller = TextController(log = false, follow = false, path = "/tmp/b.txt")
        rule.waitForIdle()
        rule.onNodeWithTag("text-search").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("text-query").assertTextContains("")
        assertFalse(rule.onNodeWithTag("text-query").fetchSemanticsNode().config.toString().contains("alpha"))
    }
}
