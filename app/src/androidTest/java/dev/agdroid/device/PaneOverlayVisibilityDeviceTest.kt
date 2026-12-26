package dev.agdroid.device

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dev.agdroid.R
import dev.agdroid.core.PageSource
import dev.agdroid.core.Presentation
import dev.agdroid.core.PresentationPage
import dev.agdroid.ssh.PanePages
import dev.agdroid.ui.PaneOverlay
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Dual stacked overlays in a real Compose + WebView hierarchy on device/emulator:
 * - Only the top visible overlay exposes semantics (hidden/covered expose 0 nodes).
 * - Real WebView user-activated history.pushState + dynamic document.title updates PageBar without reload.
 * - Real WebView cross-origin navigation A -> B -> Back updates verified identity and clears stale titles.
 * - hideAll() hides both overlays, reports both hides, clears covered, and show-page menu restores individually.
 */
@RunWith(AndroidJUnit4::class)
class PaneOverlayVisibilityDeviceTest {
    @get:Rule val rule = createComposeRule()

    private val paneId = "11111111-1111-1111-1111-111111111111"
    private val sessionPageId = "6AC1F12D-6865-4A48-9E7D-51A055FFBBC1"
    private val panePageId = "7BD2E23E-7976-5B59-AF8E-62B166AACCD2"
    private val sent = CopyOnWriteArrayList<String>()
    private val pages = PanePages(connect = { error("no ssh in device test") }, send = { sent += it })
    private val servers = mutableListOf<ServerSocket>()

    @After fun tearDown() {
        pages.close()
        servers.forEach { runCatching { it.close() } }
    }

    private fun serve(routes: Map<String, String>): Int {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        servers += server
        thread(name = "device-http", isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        socket.use { s ->
                            val reader = s.getInputStream().bufferedReader()
                            val line = reader.readLine().orEmpty()
                            while (true) {
                                val header = reader.readLine()
                                if (header.isNullOrEmpty()) break
                            }
                            val path = line.split(' ').getOrNull(1)?.substringBefore('?') ?: "/"
                            val body = routes[path] ?: "<html><body>missing</body></html>"
                            val bytes = body.toByteArray(Charsets.UTF_8)
                            val out = s.getOutputStream()
                            out.write(
                                ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                                    .toByteArray(Charsets.US_ASCII)
                            )
                            out.write(bytes)
                            out.flush()
                            runCatching { s.shutdownOutput() }
                        }
                    }
                }
            }
        }
        return server.localPort
    }

    private fun webViews(v: View): List<WebView> = (v as? WebView)?.let { listOf(it) }
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { webViews(g.getChildAt(it)) } } ?: emptyList()

    private fun webDiagnostics(web: WebView?): String {
        if (web == null) return "web=null"
        var nativeInfo = ""
        var jsInfo = ""
        val latch = CountDownLatch(1)
        rule.runOnUiThread {
            val loc = IntArray(2).also { web.getLocationOnScreen(it) }
            nativeInfo = "url=${web.url} title=${web.title} canGoBack=${web.canGoBack()} js=${web.settings.javaScriptEnabled} rect=${loc[0]},${loc[1]} ${web.width}x${web.height}"
            web.evaluateJavascript(
                "JSON.stringify({title:document.title,path:location.pathname,step:window.__step||0,active:!!(navigator.userActivation&&navigator.userActivation.hasBeenActive)})"
            ) { v ->
                jsInfo = v.orEmpty()
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
        return "$nativeInfo jsState=$jsInfo"
    }

    private fun waitPaneState(what: String, web: WebView? = null, check: (Presentation.PageState) -> Boolean) {
        try {
            rule.waitUntil(10_000) {
                pages.shown.value.firstOrNull { it.page.page == panePageId }?.state?.let(check) == true
            }
        } catch (e: Throwable) {
            val st = pages.shown.value.firstOrNull { it.page.page == panePageId }?.state
            throw AssertionError("timed out waiting for $what; actual state=$st; ${webDiagnostics(web)}", e)
        }
    }

    /**
     * Waits 2 rAF compositor frames, then injects a real system touchscreen tap via UiDevice
     * (real SystemClock.uptimeMillis, SOURCE_TOUCHSCREEN, TOOL_TYPE_FINGER) so Chromium grants user activation.
     */
    private fun tapWebView(web: WebView, xFraction: Float, yFraction: Float) {
        rule.runOnUiThread {
            web.evaluateJavascript("window.__rafReady = false; requestAnimationFrame(() => requestAnimationFrame(() => { window.__rafReady = true; }));", null)
        }
        rule.waitUntil(5_000) {
            var ready = false
            val latch = CountDownLatch(1)
            rule.runOnUiThread {
                web.evaluateJavascript("Boolean(window.__rafReady)") { v ->
                    ready = v == "true" && web.width > 0 && web.height > 0
                    latch.countDown()
                }
            }
            latch.await(1, TimeUnit.SECONDS)
            ready
        }
        var sx = 0
        var sy = 0
        rule.runOnUiThread {
            val loc = IntArray(2)
            web.getLocationOnScreen(loc)
            sx = loc[0] + (web.width * xFraction).toInt()
            sy = loc[1] + (web.height * yFraction).toInt()
        }
        assertTrue(
            "UiDevice.click($sx, $sy) failed",
            UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).click(sx, sy),
        )
    }

    @Test fun stackedOverlaysRealNavigationHideAllAndSemantics() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val portSession = serve(
            mapOf(
                "/" to "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Session Page</title></head><body>session</body></html>"
            )
        )
        val originSession = "http://127.0.0.1:$portSession"
        val portB = serve(
            mapOf(
                "/empty" to "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"></head><body>no title on B</body></html>"
            )
        )
        val originB = "http://127.0.0.1:$portB"
        val portA = serve(
            mapOf(
                "/" to """<!doctype html><html><head>
                    <meta name="viewport" content="width=device-width,initial-scale=1">
                    <title>Bank Login</title></head>
                    <body>
                    <script>
                    window.__step = 0;
                    document.addEventListener('click', function() {
                        window.__step++;
                        if (window.__step === 1) {
                            history.pushState({}, '', '/step2');
                            document.title = 'Step 2';
                        } else if (window.__step === 2) {
                            location.href = '$originB/empty';
                        }
                    });
                    </script>
                    </body></html>""".trimIndent(),
                "/step2" to "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>Step 2</title></head><body>step 2</body></html>",
            )
        )
        val originA = "http://127.0.0.1:$portA"

        pages.gen = 1
        var covered = false
        var root: View? = null
        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                val shown by pages.shown.collectAsState()
                covered = shown.any { !it.state.hidden }
                Box(Modifier.fillMaxSize()) { PaneOverlay(pages) }
            }
        }

        // Session overlay underneath, browsing pane overlay on top.
        pages.request(
            Presentation.Frame.PageRequest(
                gen = 1,
                rev = 1,
                pageId = sessionPageId,
                offer = 1,
                pane = null,
                page = PresentationPage(sessionPageId, "", originSession, PageSource.Url("$originSession/"), navigation = true),
            ),
            leading = true,
            pane = paneId,
        )
        pages.request(
            Presentation.Frame.PageRequest(
                gen = 1,
                rev = 2,
                pageId = panePageId,
                offer = 2,
                pane = paneId,
                page = PresentationPage(
                    panePageId, "", originA, PageSource.Url("$originA/"),
                    javascript = true, navigation = true, browse = true,
                ),
            ),
            leading = true,
            pane = paneId,
        )

        // 1. Wait for Page A to load: verified identity is originA and spoofed <title> is secondary.
        waitPaneState("Page A loaded") { it.load == "loaded" && it.title == "Bank Login" }
        rule.waitForIdle()

        assertTrue(covered)
        // Only the top visible overlay participates in semantics; covered session overlay exposes 0 nodes.
        rule.onAllNodes(hasTestTag("pane-page")).assertCountEquals(1)
        rule.onAllNodes(hasTestTag("page-bar")).assertCountEquals(1)
        rule.onAllNodes(hasTestTag("page-close")).assertCountEquals(1)
        rule.onAllNodes(hasTestTag("page-hide")).assertCountEquals(1)
        rule.onAllNodes(hasTestTag("page-identity")).assertCountEquals(1)
        rule.onAllNodes(hasText(originSession)).assertCountEquals(0)
        rule.onNodeWithTag("page-identity").assertTextEquals(originA)
        rule.onNodeWithTag("page-title").assertTextEquals("Bank Login")

        val paneWeb = webViews(root!!.rootView).first { w ->
            var matched = false
            rule.runOnUiThread { matched = w.url?.startsWith(originA) == true }
            matched
        }

        // 2. Real touchscreen tap #1 triggers history.pushState + dynamic document.title (with user activation so Chromium enables Back).
        tapWebView(paneWeb, 0.5f, 0.5f)
        waitPaneState("pushState + Step 2 title", paneWeb) { it.title == "Step 2" && it.canGoBack && it.address == "$originA/step2" }
        rule.waitForIdle()
        rule.onNodeWithTag("page-identity").assertTextEquals(originA)
        rule.onNodeWithTag("page-title").assertTextEquals("Step 2")
        rule.onNodeWithContentDescription(ctx.getString(R.string.page_back)).assertIsEnabled()

        // 3. Real touchscreen tap #2 navigates cross-origin A -> B (titleless): identity switches to originB and stale title clears.
        tapWebView(paneWeb, 0.5f, 0.5f)
        waitPaneState("navigation to originB", paneWeb) { it.address?.startsWith(originB) == true && it.load == "loaded" }
        rule.waitForIdle()
        rule.onNodeWithTag("page-identity").assertTextEquals(originB)
        rule.onAllNodes(hasTestTag("page-title")).assertCountEquals(0)

        // 4. Go Back from B -> A via PageBar Back button: identity returns to originA and title returns.
        rule.onNodeWithContentDescription(ctx.getString(R.string.page_back)).assertIsEnabled().performClick()
        waitPaneState("Back to originA", paneWeb) { it.address?.startsWith(originA) == true && it.title == "Step 2" }
        rule.waitForIdle()
        rule.onNodeWithTag("page-identity").assertTextEquals(originA)
        rule.onNodeWithTag("page-title").assertTextEquals("Step 2")

        // 5. Tapping Terminal (hideAll) hides both overlays, clears covered, and leaves 0 overlay semantics nodes.
        rule.onNodeWithTag("page-hide").performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("page-show")).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()

        assertFalse(covered)
        assertTrue(pages.shown.value.all { it.state.hidden })
        assertTrue(sent.any { it.contains(sessionPageId) && it.contains("\"hidden\":true") })
        assertTrue(sent.any { it.contains(panePageId) && it.contains("\"hidden\":true") })
        rule.onAllNodes(hasTestTag("pane-page")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("page-bar")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("page-close")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("page-hide")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("page-identity")).assertCountEquals(0)

        // 6. Restoring the session page from the show-page menu shows its real origin and keeps pane page hidden.
        rule.onNodeWithTag("page-show").performClick()
        rule.onNodeWithTag("page-show:session").performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("page-show")).fetchSemanticsNodes().isEmpty() }
        rule.waitForIdle()

        assertTrue(covered)
        rule.onAllNodes(hasTestTag("pane-page")).assertCountEquals(1)
        rule.onNodeWithTag("page-identity").assertTextEquals(originSession)
        rule.onAllNodes(hasText(originA)).assertCountEquals(0)
    }

    @Test fun confinedPageBlocksSameHostDifferentPortAndSuppressesJsDialogs() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val portB = serve(mapOf("/evil" to "<!doctype html><html><head><title>Evil B</title></head><body>port B</body></html>"))
        val originB = "http://127.0.0.1:$portB"
        val portA = serve(
            mapOf(
                "/" to """<!doctype html><html><head>
                    <meta name="viewport" content="width=device-width,initial-scale=1">
                    <title>Confined A</title></head>
                    <body>
                    <a id="go" href="$originB/evil">Go B</a>
                    <script>
                    window.__step = 0;
                    alert('blocked');
                    window.__jsDialogResults = [confirm('no'), prompt('none')];
                    document.addEventListener('click', function(e) {
                        if (e.target && e.target.id === 'go') return;
                        window.__step++;
                        document.getElementById('go').click();
                    });
                    </script>
                    </body></html>""".trimIndent(),
            )
        )
        val originA = "http://127.0.0.1:$portA"

        pages.gen = 1
        var root: View? = null
        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.fillMaxSize()) { PaneOverlay(pages) }
            }
        }

        pages.request(
            Presentation.Frame.PageRequest(
                gen = 1,
                rev = 1,
                pageId = panePageId,
                offer = 1,
                pane = paneId,
                page = PresentationPage(
                    panePageId, "", originA, PageSource.Url("$originA/"),
                    javascript = true, navigation = true, browse = false,
                ),
            ),
            leading = true,
            pane = paneId,
        )

        waitPaneState("Confined A loaded") { it.load == "loaded" && it.title == "Confined A" }
        rule.waitForIdle()
        val paneWeb = webViews(root!!.rootView).first { w ->
            var matched = false
            rule.runOnUiThread { matched = w.url?.startsWith(originA) == true }
            matched
        }

        // JS alert/confirm/prompt settled without modal dialogs (confirm -> false, prompt -> null).
        var dialogRes = ""
        val latch = CountDownLatch(1)
        rule.runOnUiThread {
            paneWeb.evaluateJavascript("JSON.stringify(window.__jsDialogResults)") { v ->
                dialogRes = v.orEmpty()
                latch.countDown()
            }
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        assertTrue("expected [false,null] after suppressed JS dialogs, got $dialogRes", dialogRes.contains("false") && dialogRes.contains("null"))

        // Tapping triggers link navigation to same host on a DIFFERENT port (originB): must be blocked & show external-browser prompt.
        tapWebView(paneWeb, 0.5f, 0.5f)
        try {
            rule.waitUntil(5_000) {
                rule.onAllNodes(hasText(ctx.getString(R.string.page_open_browser))).fetchSemanticsNodes().isNotEmpty()
            }
        } catch (e: Throwable) {
            val st = pages.shown.value.firstOrNull { it.page.page == panePageId }?.state
            throw AssertionError("timed out waiting for external-browser prompt; state=$st; ${webDiagnostics(paneWeb)}", e)
        }
        rule.onNodeWithTag("page-identity").assertTextEquals(originA)
    }
}
