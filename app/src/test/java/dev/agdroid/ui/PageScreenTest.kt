package dev.agdroid.ui

import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.CatalogSession
import dev.agdroid.ssh.CatalogStream
import dev.agdroid.core.SessionRow
import dev.agdroid.ssh.FakeMac
import dev.agdroid.ssh.HostCheck
import dev.agdroid.ssh.HostConnection
import dev.agdroid.ssh.PageLink
import dev.agdroid.ssh.ecKeyPair
import dev.agdroid.ssh.ecOpenSsh
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Экран страницы против FakeMac (WebView в Robolectric ничего не рисует: проверяем обвязку). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ru")
class PageScreenTest {
    @get:Rule val rule = createComposeRule()
    private val mac = FakeMac()
    private val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
    private var backs = 0

    @After fun tearDown() { mac.close() }

    private fun show() {
        val link = PageLink({ HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }, "S", retryBaseMs = 50)
        rule.setContent { MaterialTheme(colorScheme = darkColorScheme()) { PageScreen("Отчёт", "mac", link, onBack = { backs++ }) } }
    }

    private fun page(source: String, nav: Boolean = true) =
        """{"ok":true,"result":{"companionPage":{"identity":"report.html","javascript":false,"navigation":$nav,"page":"P","source":$source,"token":"T"}}}"""

    private fun waitTag(tag: String) = rule.waitUntil(5000) { rule.onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun urlPageShowsWebWithNavigationAndIdentity() {
        mac.pageAttachReply = page("""{"url":{"_0":"https://example.com/"}}""")
        show()
        waitTag("page-web")
        rule.onNodeWithTag("page-nav").assertExists()
        rule.onNodeWithText("mac · report.html").assertExists()
        rule.onNodeWithText("Отчёт").assertExists()
    }

    @Test fun noNavigationBarWhenPageHasNone() {
        mac.pageAttachReply = page("""{"url":{"_0":"https://example.com/"}}""", nav = false)
        show()
        waitTag("page-web")
        rule.onNodeWithTag("page-nav").assertDoesNotExist()
    }

    @Test fun refusalShowsReasonAndBack() {
        mac.pageAttachReply = """{"ok":false,"error":"a page on this Mac's loopback cannot be shown on another Mac"}"""
        show()
        waitTag("page-message")
        rule.onNodeWithText("Эта страница на localhost мака: открывается только там").assertExists()
        rule.onNodeWithText("Назад").performClick()
        assertEquals(1, backs)
    }

    @Test fun closedOnMacSaysSo() {
        mac.pageAttachReply = """{"ok":false,"error":"no such session: S"}"""
        show()
        waitTag("page-message")
        rule.onNodeWithText("«Отчёт» закрыта на mac").assertExists()
    }

    @Test fun unsupportedKindSaysOpenOnMac() {
        mac.pageAttachReply = page("""{"forwarded":{"port":5173}}""")
        show()
        waitTag("page-message")
        rule.onNodeWithText("Такую страницу телефон пока показать не может (forwarded). Откройте её на маке.").assertExists()
    }

    @Test fun silentMacShowsReconnectingBanner() {
        mac.pageAttachReply = ""
        show()
        waitTag("page-banner")
        rule.onNodeWithText("Переподключаюсь: мак не ответил", substring = true).assertExists()
    }

    @Test fun pageRowInListOpens() {
        val pageRow = CatalogSession("PG", "Отчёт", page = Json.parseToJsonElement("""{"kind":"file","identity":"report.html"}""").jsonObject)
        val opened = mutableListOf<String>()
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SessionsScreen("mac", CatalogStream.State(CatalogStream.Status.Live, listOf(SessionRow.Header("W"), SessionRow.Item(pageRow, "W", "W", 0)), fresh = true),
                    onOpen = { opened += it.session.id }, onRetry = {}, onForget = {})
            }
        }
        rule.onNodeWithTag("session:PG").assertIsEnabled().performClick()
        assertEquals(listOf("PG"), opened)
        assertTrue(pageRow.isPage && !pageRow.openable)
    }

    @Test fun themeIsInjectedFirstAndViewportAdded() {
        val out = injectTheme("<html><head><title>x</title></head><body/></html>", ":where(html){}")
        assertTrue(out.startsWith("<html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><style id=\"agterm-theme\">:where(html){}</style><script>$FILE_GUARD</script><title>"))
        val withViewport = injectTheme("<meta name=viewport content=x><p>hi", "c")
        assertEquals("<style id=\"agterm-theme\">c</style><script>$FILE_GUARD</script><meta name=viewport content=x><p>hi", withViewport)
        // page.accept: страница не получает файлы ни кликом по input, ни броском, ни вставкой
        listOf("type==='file'", "'drop'", "'paste'").forEach { assertTrue(it, it in FILE_GUARD) }
    }

    // страница двигается и сама — загрузкой, якорем, сменой своего размера, когда панели уходят; панели слушают только палец,
    // иначе картинка открывалась без панелей, а длинная страница дёргала их туда-сюда
    @Test fun onlyAScrollByTheFingerHidesTheBarsAndOnlyOnceItIsLifted() {
        val bars = mutableListOf<Boolean>()
        var root: android.view.View? = null
        val page = dev.agdroid.core.PresentationPage("P", "T", "report.html", dev.agdroid.core.PageSource.Url("https://example.com/"))
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) { PageWeb(page, { error("no fetch") }, onBars = { bars += it }) }
        }
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        rule.waitForIdle()
        val w: android.webkit.WebView = find(root!!.rootView)!!
        rule.runOnIdle { w.scrollTo(0, 400) }
        assertEquals(emptyList<Boolean>(), bars)
        rule.runOnIdle {
            val t = android.os.SystemClock.uptimeMillis()
            w.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 10f, 300f, 0))
            w.scrollTo(0, 800)
        }
        // под пальцем страница размер не меняет: WebView сбросил бы прокрутку, и панели прыгали бы туда-сюда
        assertEquals(emptyList<Boolean>(), bars)
        rule.runOnIdle {
            val t = android.os.SystemClock.uptimeMillis()
            w.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_UP, 10f, 100f, 0))
        }
        assertEquals(listOf(true), bars)
    }

    // системное «назад» над страницей с историей листает её, а не уходит к списку (iOS #1399); пустая история
    // и страница панели «назад» не берут: у панели оно ушло бы невидимой странице под списком
    @Test fun backGoesBackInAPageWithHistory() {
        var left = 0
        var root: android.view.View? = null
        var dispatcher: androidx.activity.OnBackPressedDispatcher? = null
        val page = dev.agdroid.core.PresentationPage("P", "T", "report.html", dev.agdroid.core.PageSource.Url("https://example.com/"))
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            androidx.activity.compose.BackHandler { left++ }
            MaterialTheme(colorScheme = darkColorScheme()) { PageWeb(page, { error("no fetch") }, takesBack = true) }
        }
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        rule.waitForIdle()
        val w = find(root!!.rootView)!!
        val shadow = org.robolectric.Shadows.shadowOf(w)
        rule.runOnIdle { dispatcher!!.onBackPressed() }
        assertEquals("без истории «назад» уходит со страницы", 1, left)
        rule.runOnIdle { shadow.setCanGoBack(true); shadow.webViewClient.doUpdateVisitedHistory(w, "https://example.com/#card", false) }
        rule.runOnIdle { dispatcher!!.onBackPressed() }
        assertEquals("с историей — листает её", 1 to 1, left to shadow.goBackInvocations)
    }

    @Test fun aPanelPageLeavesBackToTheList() {
        var left = 0
        var root: android.view.View? = null
        var dispatcher: androidx.activity.OnBackPressedDispatcher? = null
        val page = dev.agdroid.core.PresentationPage("P", "T", "report.html", dev.agdroid.core.PageSource.Url("https://example.com/"))
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            androidx.activity.compose.BackHandler { left++ }
            MaterialTheme(colorScheme = darkColorScheme()) { PageWeb(page, { error("no fetch") }, takesBack = false) }
        }
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        rule.waitForIdle()
        val w = find(root!!.rootView)!!
        val shadow = org.robolectric.Shadows.shadowOf(w)
        rule.runOnIdle { shadow.setCanGoBack(true); shadow.webViewClient.doUpdateVisitedHistory(w, "https://example.com/#card", false) }
        rule.runOnIdle { dispatcher!!.onBackPressed() }
        assertEquals(1 to 0, left to shadow.goBackInvocations)
    }

    @Test fun standalonePageScreenClosesLocallyOnWindowClose() {
        mac.pageAttachReply = page("""{"url":{"_0":"https://example.com/"}}""")
        var root: android.view.View? = null
        val link = PageLink({ HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }, "S", retryBaseMs = 50)
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) { PageScreen("Отчёт", "mac", link, onBack = { backs++ }) }
        }
        waitTag("page-web")
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val w = find(root!!.rootView)!!
        val shadow = org.robolectric.Shadows.shadowOf(w)
        rule.runOnIdle { shadow.webChromeClient.onCloseWindow(w) }
        rule.waitForIdle()
        assertEquals(1, backs)
    }

    @Test fun webViewEnablesPinchZoomSuppressesDialogsAndSilencesDeclinedExternalPromptsUntilTouch() {
        var root: android.view.View? = null
        val page = dev.agdroid.core.PresentationPage("P", "T", "app", dev.agdroid.core.PageSource.Url("http://127.0.0.1:8080/"), javascript = true)
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) { PageWeb(page, { error("no fetch") }) }
        }
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        rule.waitForIdle()
        val w = find(root!!.rootView)!!
        assertTrue(w.settings.builtInZoomControls)
        assertTrue(!w.settings.displayZoomControls)
        assertTrue(w.settings.supportMultipleWindows())

        fun req(url: String, gesture: Boolean) = object : android.webkit.WebResourceRequest {
            override fun getUrl() = android.net.Uri.parse(url)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = gesture
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }

        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val promptTitle = ctx.getString(dev.agdroid.R.string.page_open_browser)
        val cancelLabel = ctx.getString(android.R.string.cancel)
        val shadow = org.robolectric.Shadows.shadowOf(w)
        // script-initiated cross-port navigation is cancelled without prompting
        assertTrue(shadow.webViewClient.shouldOverrideUrlLoading(w, req("http://127.0.0.1:9090/", gesture = false)))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        // user-gesture cross-port navigation prompts
        assertTrue(shadow.webViewClient.shouldOverrideUrlLoading(w, req("http://127.0.0.1:9090/a", gesture = true)))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertExists()

        // cancelling silences repeat prompts until a fresh touch on the WebView
        rule.onNodeWithText(cancelLabel).performClick()
        rule.waitForIdle()
        assertTrue(shadow.webViewClient.shouldOverrideUrlLoading(w, req("http://127.0.0.1:9090/b", gesture = true)))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        // fresh touch clears silence
        rule.runOnIdle {
            val t = android.os.SystemClock.uptimeMillis()
            w.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0))
            w.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_UP, 10f, 10f, 0))
        }
        assertTrue(shadow.webViewClient.shouldOverrideUrlLoading(w, req("http://127.0.0.1:9090/c", gesture = true)))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertExists()

        // script-initiated onCreateWindow is refused without creating a popup
        assertTrue(!shadow.webChromeClient.onCreateWindow(w, false, false, null))
    }

    @Test fun replacementPageRebuildsWebViewAndInteractiveHideDismissesPendingPrompt() {
        var root: android.view.View? = null
        val pageState = androidx.compose.runtime.mutableStateOf(
            dev.agdroid.core.PresentationPage("SAME", "T1", "file", dev.agdroid.core.PageSource.File("/a.html", "/"), javascript = true),
        )
        val interactiveState = androidx.compose.runtime.mutableStateOf(true)
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(pageState.value, { error("no fetch") }, interactive = interactiveState.value)
            }
        }
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val promptTitle = ctx.getString(dev.agdroid.R.string.page_open_browser)
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        fun req(url: String) = object : android.webkit.WebResourceRequest {
            override fun getUrl() = android.net.Uri.parse(url)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = true
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }

        rule.waitForIdle()
        val firstWeb = find(root!!.rootView)!!
        assertTrue(firstWeb.settings.javaScriptEnabled)

        // Token-only rejoin with identical security config keeps the same WebView
        rule.runOnIdle { pageState.value = pageState.value.copy(token = "T2") }
        rule.waitForIdle()
        assertTrue(find(root!!.rootView) === firstWeb)

        // Open an external prompt, then hide/cover the page (interactive = false): prompt clears and stays gone on re-show
        val firstShadow = org.robolectric.Shadows.shadowOf(firstWeb)
        assertTrue(firstShadow.webViewClient.shouldOverrideUrlLoading(firstWeb, req("https://ext.example/1")))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertExists()

        rule.runOnIdle { interactiveState.value = false }
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertDoesNotExist()
        // Prompt requested while hidden is dropped
        assertTrue(firstShadow.webViewClient.shouldOverrideUrlLoading(firstWeb, req("https://ext.example/hidden")))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        rule.runOnIdle { interactiveState.value = true }
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        // Same ID replaced by JS-off URL must rebuild the WebView and disable JavaScript
        rule.runOnIdle {
            pageState.value = dev.agdroid.core.PresentationPage("SAME", "T3", "url", dev.agdroid.core.PageSource.Url("https://example.com/"), javascript = false)
        }
        rule.waitForIdle()
        val secondWeb = find(root!!.rootView)!!
        assertTrue(secondWeb !== firstWeb)
        assertTrue(!secondWeb.settings.javaScriptEnabled)
    }

    @Test fun panelDockHidingDismissesPendingExternalPromptAndReshowAllowsNewPrompt() {
        mac.pageAttachReply = page("""{"url":{"_0":"https://example.com/"}}""")
        val tab = dev.agdroid.core.Panels.Tab("W1", "Main", dev.agdroid.core.CatalogPanel("P", "Panel", 200))
        val hiddenState = androidx.compose.runtime.mutableStateOf(false)
        var root: android.view.View? = null
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                PanelDock(
                    tabs = listOf(tab),
                    shown = tab,
                    named = false,
                    folded = false,
                    live = true,
                    hidden = hiddenState.value,
                    onToggle = {},
                    onChoose = {},
                    onCommand = null,
                    link = {
                        PageLink({ HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }, it.window, retryBaseMs = 50, claim = dev.agdroid.core.PageAttach.panelArgs(it.window), expectPage = it.panel.page)
                    },
                )
            }
        }
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val promptTitle = ctx.getString(dev.agdroid.R.string.page_open_browser)
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        fun req(url: String) = object : android.webkit.WebResourceRequest {
            override fun getUrl() = android.net.Uri.parse(url)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = true
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }

        waitTag("page-web")
        val w = find(root!!.rootView)!!
        val shadow = org.robolectric.Shadows.shadowOf(w)
        assertTrue(shadow.webViewClient.shouldOverrideUrlLoading(w, req("https://outside.example/panel")))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertExists()

        // Search hides the dock at zero height -> pending prompt dismissed immediately
        rule.runOnIdle { hiddenState.value = true }
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        // Closing search re-shows the dock -> stale prompt stays gone, fresh tap prompts again
        rule.runOnIdle { hiddenState.value = false }
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        assertTrue(shadow.webViewClient.shouldOverrideUrlLoading(w, req("https://outside.example/panel2")))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertExists()
    }

    @Test fun deniedMainFrameInterceptionReportsFailureWithoutLoadedAndKeepsWebsiteHttpErrorsDistinct() {
        var root: android.view.View? = null
        val loads = mutableListOf<Pair<WebLoad, String?>>()
        val page = dev.agdroid.core.PresentationPage("P", "T", "app", dev.agdroid.core.PageSource.Url("http://127.0.0.1:8080/"), javascript = true)
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.height(140.dp)) {
                    PageWeb(page, { error("no fetch") }, onLoad = { l, u -> loads += l to u })
                }
            }
        }
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        fun req(url: String, method: String = "POST") = object : android.webkit.WebResourceRequest {
            override fun getUrl() = android.net.Uri.parse(url)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = false
            override fun getMethod() = method
            override fun getRequestHeaders() = emptyMap<String, String>()
        }

        rule.waitForIdle()
        val w = find(root!!.rootView)!!
        val client = org.robolectric.Shadows.shadowOf(w).webViewClient
        val deniedUrl = "http://127.0.0.1:9090/" + "long-segment/".repeat(40)

        val resp = client.shouldInterceptRequest(w, req(deniedUrl))!!
        assertEquals(403, resp.statusCode)
        rule.runOnIdle {
            client.onPageStarted(w, deniedUrl, null)
            client.onReceivedHttpError(w, req(deniedUrl), resp)
            client.onPageFinished(w, deniedUrl)
        }
        rule.waitForIdle()
        rule.onNodeWithTag("page-error").assertExists()
        // Reload stays visible even at compact panel height with a very long denied destination
        rule.onNodeWithTag("page-reload").assertIsDisplayed()
        assertTrue(loads.none { it.first.load == "loaded" && it.second == deniedUrl })
        assertTrue(loads.any { it.first.load == "failed" && it.second == deniedUrl && !it.first.error.isNullOrBlank() })

        // Normal same-origin website 404 (even if it spoofs X-Agdroid-Blocked) is not treated as a policy denial
        val normalUrl = "http://127.0.0.1:8080/missing"
        val normalResp = android.webkit.WebResourceResponse(
            "text/html",
            "utf-8",
            404,
            "Not Found",
            mapOf("X-Agdroid-Blocked" to "1"),
            java.io.ByteArrayInputStream(ByteArray(0)),
        )
        rule.runOnIdle {
            client.onPageStarted(w, normalUrl, null)
            client.onReceivedHttpError(w, req(normalUrl, "GET"), normalResp)
            client.onPageFinished(w, normalUrl)
        }
        rule.waitForIdle()
        rule.onNodeWithTag("page-error").assertDoesNotExist()
        assertTrue(loads.any { it.first.load == "loaded" && it.second == normalUrl })
        assertTrue(loads.none { it.first.load == "loaded" && it.second == deniedUrl })
    }
}
