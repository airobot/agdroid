package dev.agdroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsEnabled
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
}
