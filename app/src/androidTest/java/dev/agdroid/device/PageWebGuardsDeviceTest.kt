package dev.agdroid.device

import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewFeature
import dev.agdroid.R
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.ssh.PageServeClient
import dev.agdroid.ui.PageWeb
import dev.agdroid.ui.WebLoad
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Real-WebView verification of `PageWeb` guards on a device/emulator (`am instrument -e package dev.agdroid.device`).
 */
@RunWith(AndroidJUnit4::class)
class PageWebGuardsDeviceTest {
    @get:Rule val rule = createComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun findWebView(v: View): WebView? = v as? WebView
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { findWebView(g.getChildAt(it)) } }

    private fun currentWebView(root: () -> View?): WebView? {
        val out = AtomicReference<WebView?>(null)
        rule.runOnUiThread { out.set(root()?.rootView?.let(::findWebView)) }
        return out.get()
    }

    /** Dispatches real-timestamp touchscreen ACTION_DOWN/ACTION_UP directly to WebView on consecutive frames. */
    private fun tapWeb(web: WebView, fx: Float = 0.5f, fy: Float = 0.5f) {
        val done = CountDownLatch(1)
        rule.runOnUiThread {
            val x = web.width * fx
            val y = web.height * fy
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            web.dispatchTouchEvent(down)
            down.recycle()
            web.postOnAnimation {
                val upTime = maxOf(SystemClock.uptimeMillis(), downTime + 1)
                val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0).apply {
                    source = InputDevice.SOURCE_TOUCHSCREEN
                }
                web.dispatchTouchEvent(up)
                up.recycle()
                done.countDown()
            }
        }
        assertTrue("tapWeb timed out", done.await(5, TimeUnit.SECONDS))
    }

    /** Wraps the production WebViewClient to record real `shouldOverrideUrlLoading` decisions without changing behavior. */
    private fun observeNavigations(web: WebView): CopyOnWriteArrayList<Pair<String, Boolean>> {
        val seen = CopyOnWriteArrayList<Pair<String, Boolean>>()
        rule.runOnUiThread {
            val prod = web.webViewClient
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val blocked = prod.shouldOverrideUrlLoading(view, request)
                    seen += request.url.toString() to blocked
                    return blocked
                }
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    prod.shouldInterceptRequest(view, request)
                override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) =
                    prod.onPageStarted(view, url, favicon)
                override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) =
                    prod.doUpdateVisitedHistory(view, url, isReload)
                override fun onPageFinished(view: WebView, url: String?) = prod.onPageFinished(view, url)
                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) =
                    prod.onReceivedError(view, request, error)
                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) =
                    prod.onReceivedHttpError(view, request, errorResponse)
            }
        }
        return seen
    }

    /** Ensures Chromium's FocusController is active so `element.focus()` dispatches real focus/focusin events. */
    private fun focusWeb(web: WebView) {
        rule.runOnUiThread { web.requestFocus() }
        if (eval(web, "String(document.hasFocus())") != "true") {
            tapWeb(web, 0.9f, 0.9f)
        }
        until { eval(web, "String(document.hasFocus())") == "true" }
    }

    private fun eval(web: WebView, js: String): String {
        val out = AtomicReference<String>("")
        val latch = CountDownLatch(1)
        rule.runOnUiThread {
            web.evaluateJavascript(js) { raw ->
                val decoded = raw?.let {
                    runCatching { (Json.parseToJsonElement(it) as? JsonPrimitive)?.content }.getOrNull() ?: it
                }.orEmpty()
                out.set(decoded)
                latch.countDown()
            }
        }
        assertTrue("evaluateJavascript timed out", latch.await(5, TimeUnit.SECONDS))
        return out.get()
    }

    private fun until(timeoutMs: Long = 10_000, check: () -> Boolean) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < end) {
            rule.waitForIdle()
            if (check()) return
            Thread.sleep(50)
        }
        rule.waitForIdle()
        assertTrue("condition not met within ${timeoutMs}ms", check())
    }

    private class LocalHttp(private val response: (String, String) -> Pair<String, String>) : AutoCloseable {
        val hits = AtomicInteger(0)
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        @Volatile private var open = true

        init {
            thread(name = "local-http-$port", isDaemon = true) {
                while (open) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    thread(name = "local-http-conn", isDaemon = true) {
                        client.use { s ->
                            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                            val line = reader.readLine() ?: return@use
                            while (true) {
                                val h = reader.readLine()
                                if (h.isNullOrEmpty()) break
                            }
                            hits.incrementAndGet()
                            val parts = line.split(' ')
                            val method = parts.getOrNull(0) ?: "GET"
                            val path = parts.getOrNull(1)?.substringBefore('?') ?: "/"
                            val (mime, body) = response(method, path)
                            val bytes = body.toByteArray(Charsets.UTF_8)
                            val head = "HTTP/1.1 200 OK\r\nContent-Type: $mime; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                            s.getOutputStream().apply { write(head.toByteArray(Charsets.US_ASCII)); write(bytes); flush() }
                        }
                    }
                }
            }
        }

        override fun close() {
            open = false
            runCatching { socket.close() }
        }
    }

    @Test fun ordinaryPageAllowsTypingAndProductionTransitionToRefusesTextBlocksMainAndIframe() {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
        val mainHtml = """<!doctype html><html><body>
            <input id="t" type="text">
            <iframe id="f" src="/p/frame.html"></iframe>
            </body></html>"""
        val frameHtml = """<!doctype html><html><body><input id="fi" type="text"></body></html>"""
        val fetch: (String) -> PageServeClient.Response = { path ->
            if (path.endsWith("frame.html")) PageServeClient.Response("text/html", frameHtml.toByteArray())
            else PageServeClient.Response("text/html", mainHtml.toByteArray())
        }

        // No test-side key(): verifies PageWeb's own internal security config keying rebuilds the WebView
        val state = mutableStateOf(
            Pair(PresentationPage("same-id", "T1", "index.html", PageSource.File("/p/index.html", "/p"), javascript = true), false),
        )
        var root: View? = null
        val loaded = AtomicInteger(0)
        rule.setContent {
            root = LocalView.current
            val (p, refuses) = state.value
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(p, fetch, refusesText = refuses, onLoad = { l, _ -> if (l.load == "loaded") loaded.incrementAndGet() })
            }
        }

        until { loaded.get() >= 1 && currentWebView { root } != null }
        val ordinaryWeb = currentWebView { root }!!
        until { eval(ordinaryWeb, "Boolean(document.getElementById('f')?.contentDocument?.getElementById('fi'))") == "true" }
        focusWeb(ordinaryWeb)
        eval(ordinaryWeb, "document.getElementById('t').focus()")
        val ordinaryMain = eval(
            ordinaryWeb,
            """(() => {
              const i = document.getElementById('t');
              const mainFocused = document.activeElement === i;
              const mainEv = new InputEvent('beforeinput', {cancelable: true, data: 'a', inputType: 'insertText'});
              i.dispatchEvent(mainEv);
              return mainFocused + '|' + mainEv.defaultPrevented;
            })()""",
        )
        eval(ordinaryWeb, "document.getElementById('f').contentDocument.getElementById('fi').focus()")
        val ordinaryFrame = eval(
            ordinaryWeb,
            """(() => {
              const fd = document.getElementById('f').contentDocument;
              const fi = fd.getElementById('fi');
              const frameFocused = fd.activeElement === fi;
              const frameEv = new InputEvent('beforeinput', {cancelable: true, data: 'b', inputType: 'insertText'});
              fi.dispatchEvent(frameEv);
              return frameFocused + '|' + frameEv.defaultPrevented;
            })()""",
        )
        assertEquals("true|false|true|false", "$ordinaryMain|$ordinaryFrame")

        // Same ID with refusesText flipped to true must rebuild WebView and install TEXT_GUARD across frames
        loaded.set(0)
        rule.runOnIdle { state.value = state.value.copy(second = true) }
        until { loaded.get() >= 1 && currentWebView { root }.let { it != null && it !== ordinaryWeb } }
        val panelWeb = currentWebView { root }!!
        until { eval(panelWeb, "Boolean(document.getElementById('f')?.contentDocument?.getElementById('fi'))") == "true" }
        focusWeb(panelWeb)
        eval(panelWeb, "document.getElementById('t').focus()")
        val panelMain = eval(
            panelWeb,
            """(() => {
              const i = document.getElementById('t');
              const mainFocused = document.activeElement === i;
              const mainEv = new InputEvent('beforeinput', {cancelable: true, data: 'a', inputType: 'insertText'});
              i.dispatchEvent(mainEv);
              return mainFocused + '|' + mainEv.defaultPrevented;
            })()""",
        )
        eval(panelWeb, "document.getElementById('f').contentDocument.getElementById('fi').focus()")
        val panelFrame = eval(
            panelWeb,
            """(() => {
              const fd = document.getElementById('f').contentDocument;
              const fi = fd.getElementById('fi');
              const frameFocused = fd.activeElement === fi;
              const frameEv = new InputEvent('beforeinput', {cancelable: true, data: 'b', inputType: 'insertText'});
              fi.dispatchEvent(frameEv);
              return frameFocused + '|' + frameEv.defaultPrevented;
            })()""",
        )
        assertEquals("false|true|false|true", "$panelMain|$panelFrame")
    }

    @Test fun noJsFileBlocksAuthorScriptsAndSameIdReplacementUrlDisablesJs() {
        val html = """<!doctype html><html><body>
            <p id="mark">untouched</p>
            <script>document.getElementById('mark').textContent = 'script-ran';</script>
            <img src="missing.png" onerror="document.getElementById('mark').textContent = 'handler-ran'">
            <input id="f" type="file">
            </body></html>"""
        val state = mutableStateOf(
            PresentationPage("same-id", "T1", "index.html", PageSource.File("/p/index.html", "/p"), javascript = false),
        )
        var root: View? = null
        val loaded = AtomicInteger(0)
        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(
                    state.value,
                    { PageServeClient.Response("text/html", html.toByteArray()) },
                    bridge = { """{"ok":true,"result":{}}""" },
                    onLoad = { l, _ -> if (l.load == "loaded") loaded.incrementAndGet() },
                )
            }
        }
        until { loaded.get() >= 1 && currentWebView { root } != null }
        val fileWeb = currentWebView { root }!!
        until { eval(fileWeb, "document.getElementById('mark')?.textContent") == "untouched" }
        val res = eval(
            fileWeb,
            """(() => {
              const mark = document.getElementById('mark').textContent;
              const f = document.getElementById('f');
              const clickEv = new MouseEvent('click', {bubbles: true, cancelable: true});
              f.dispatchEvent(clickEv);
              const dropEv = new Event('drop', {bubbles: true, cancelable: true});
              Object.defineProperty(dropEv, 'dataTransfer', {value: {types: ['Files']}});
              f.dispatchEvent(dropEv);
              return [mark, clickEv.defaultPrevented, dropEv.defaultPrevented].join('|');
            })()""",
        )
        assertEquals("untouched|true|true", res)
        var chooserHandled = true
        rule.runOnUiThread { chooserHandled = fileWeb.webChromeClient!!.onShowFileChooser(fileWeb, null, null) }
        assertFalse(chooserHandled)

        // Same ID replaced by --js off URL page must rebuild WebView and never inherit javaScriptEnabled=true
        LocalHttp { _, _ -> "text/html" to "<!doctype html><html><body>plain</body></html>" }.use { server ->
            loaded.set(0)
            rule.runOnIdle {
                state.value = PresentationPage("same-id", "T2", "plain", PageSource.Url("http://127.0.0.1:${server.port}/"), javascript = false)
            }
            until { loaded.get() >= 1 && currentWebView { root }.let { it != null && it !== fileWeb } }
            val urlWeb = currentWebView { root }!!
            var jsEnabled = true
            rule.runOnUiThread { jsEnabled = urlWeb.settings.javaScriptEnabled }
            assertFalse("--js off URL page must keep javaScriptEnabled = false", jsEnabled)
        }
    }

    @Test fun urlPageDocumentStartFileGuardBlocksClickDropAndPasteInMainAndIframe() {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
        LocalHttp { _, path ->
            if (path.endsWith("frame.html")) {
                "text/html" to """<!doctype html><html><body><input id="ff" type="file"></body></html>"""
            } else {
                "text/html" to """<!doctype html><html><body><input id="mf" type="file"><iframe id="sub" src="/frame.html"></iframe></body></html>"""
            }
        }.use { server ->
            val page = PresentationPage("url-file-guard", "T", "app", PageSource.Url("http://127.0.0.1:${server.port}/index.html"), javascript = true)
            var root: View? = null
            val loaded = AtomicInteger(0)
            rule.setContent {
                root = LocalView.current
                MaterialTheme(colorScheme = darkColorScheme()) {
                    PageWeb(page, { error("no fetch") }, onLoad = { l, _ -> if (l.load == "loaded") loaded.incrementAndGet() })
                }
            }
            until { loaded.get() >= 1 && currentWebView { root } != null }
            val web = currentWebView { root }!!
            until { eval(web, "Boolean(document.getElementById('sub')?.contentDocument?.getElementById('ff'))") == "true" }
            val res = eval(
                web,
                """(() => {
                  const testTarget = (el) => {
                    const clickEv = new MouseEvent('click', {bubbles: true, cancelable: true});
                    el.dispatchEvent(clickEv);
                    const dropEv = new Event('drop', {bubbles: true, cancelable: true});
                    Object.defineProperty(dropEv, 'dataTransfer', {value: {types: ['Files']}});
                    el.dispatchEvent(dropEv);
                    const pasteEv = new Event('paste', {bubbles: true, cancelable: true});
                    Object.defineProperty(pasteEv, 'clipboardData', {value: {items: [{kind: 'file'}]}});
                    el.dispatchEvent(pasteEv);
                    return [clickEv.defaultPrevented, dropEv.defaultPrevented, pasteEv.defaultPrevented].join(',');
                  };
                  const main = testTarget(document.getElementById('mf'));
                  const sub = testTarget(document.getElementById('sub').contentDocument.getElementById('ff'));
                  return main + '|' + sub;
                })()""",
            )
            assertEquals("true,true,true|true,true,true", res)
        }
    }

    @Test fun nonBrowseUrlBlocksChangedPortSchemeAndCrossOriginPostAndInjectsMainFrameThemeOnly() {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
        LocalHttp { _, _ -> "text/html" to "<!doctype html><html><body><p id='b'>ORIGIN_B</p></body></html>" }.use { serverB ->
            LocalHttp { _, path ->
                if (path.endsWith("frame.html")) {
                    "text/html" to "<!doctype html><html><body><p>sub</p></body></html>"
                } else {
                    "text/html" to """<!doctype html><html><body>
                        <p id="a">ORIGIN_A</p>
                        <form id="postForm" method="POST" action="http://127.0.0.1:${serverB.port}/submit"><input name="k" value="v"></form>
                        <iframe id="sub" src="/frame.html"></iframe>
                        </body></html>"""
                }
            }.use { serverA ->
                val page = PresentationPage(
                    "url-pin",
                    "T",
                    "app",
                    PageSource.Url("http://127.0.0.1:${serverA.port}/index.html"),
                    javascript = true,
                    browse = false,
                    backgroundColor = "#f4f1ea",
                )
                var root: View? = null
                val loaded = AtomicInteger(0)
                val reports = CopyOnWriteArrayList<Pair<WebLoad, String?>>()
                rule.setContent {
                    root = LocalView.current
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PageWeb(page, { error("no fetch") }, onLoad = { l, u ->
                            reports += l to u
                            if (l.load == "loaded") loaded.incrementAndGet()
                        })
                    }
                }
                until { loaded.get() >= 1 && currentWebView { root } != null }
                val web = currentWebView { root }!!
                until { eval(web, "Boolean(document.getElementById('sub')?.contentDocument?.body)") == "true" }
                val decisions = observeNavigations(web)

                // Theme CSS vars injected in main frame only
                val themeCheck = eval(
                    web,
                    """(() => {
                      const mainBg = getComputedStyle(document.documentElement).getPropertyValue('--agterm-background').trim();
                      const frameStyle = document.getElementById('sub').contentDocument.getElementById('agterm-theme');
                      return mainBg + '|' + (frameStyle === null);
                    })()""",
                )
                assertEquals("#f4f1ea|true", themeCheck)

                // 1) Separate port-change navigation attempt: observe actual WebViewClient block decision
                val portUrl = "http://127.0.0.1:${serverB.port}/port"
                eval(web, "window.location.href = '$portUrl';")
                until { decisions.any { it.first == portUrl && it.second } }
                assertEquals(0, serverB.hits.get())
                assertEquals("ORIGIN_A", eval(web, "document.getElementById('a').textContent"))
                rule.onNodeWithText(ctx.getString(R.string.page_open_browser)).assertDoesNotExist()

                // 2) Separate scheme-change navigation attempt: observe actual WebViewClient block decision
                val schemeUrl = "https://127.0.0.1:${serverA.port}/scheme"
                eval(web, "window.location.href = '$schemeUrl';")
                until { decisions.any { it.first == schemeUrl && it.second } }
                assertEquals("ORIGIN_A", eval(web, "document.getElementById('a').textContent"))
                rule.onNodeWithText(ctx.getString(R.string.page_open_browser)).assertDoesNotExist()

                // 3) Cross-origin POST form submission confined with recoverable failure (no loaded report for denied URL, Reload recovers)
                val postUrl = "http://127.0.0.1:${serverB.port}/submit"
                eval(web, "document.getElementById('postForm').submit();")
                rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("page-error")).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(0, serverB.hits.get())
                assertTrue("denied POST URL must never report loaded", reports.none { it.first.load == "loaded" && it.second == postUrl })
                assertTrue("denied POST must report failed for denied destination", reports.any { it.first.load == "failed" && it.second == postUrl })

                // Reload recovers back to ORIGIN_A and still never reports loaded for denied POST destination
                val beforeReload = loaded.get()
                rule.onNodeWithTag("page-reload").performClick()
                until { loaded.get() > beforeReload && eval(web, "document.getElementById('a')?.textContent") == "ORIGIN_A" }
                assertTrue("denied POST URL must remain unloaded after recovery", reports.none { it.first.load == "loaded" && it.second == postUrl })
            }
        }
    }

    @Test fun chromelessDeniesCrossOriginIframeWhileOrdinaryUrlAllowsIt() {
        LocalHttp { _, _ -> "text/html" to "<!doctype html><html><body><p id='embed'>EMBED_OK</p></body></html>" }.use { serverB ->
            LocalHttp { _, _ ->
                "text/html" to """<!doctype html><html><body>
                    <p id="host">HOST</p>
                    <iframe id="ext" src="http://127.0.0.1:${serverB.port}/embed" onload="window.__frameDone = true"></iframe>
                    </body></html>"""
            }.use { serverA ->
                val state = mutableStateOf(
                    PresentationPage("url-chromeless", "T", "app", PageSource.Url("http://127.0.0.1:${serverA.port}/"), javascript = true, browse = false, chromeless = true),
                )
                var root: View? = null
                val loaded = AtomicInteger(0)
                rule.setContent {
                    root = LocalView.current
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PageWeb(state.value, { error("no fetch") }, onLoad = { l, _ -> if (l.load == "loaded") loaded.incrementAndGet() })
                    }
                }
                until { loaded.get() >= 1 && currentWebView { root } != null }
                val chromelessWeb = currentWebView { root }!!
                until { eval(chromelessWeb, "document.getElementById('host')?.textContent") == "HOST" }
                until { eval(chromelessWeb, "String(window.__frameDone)") == "true" }
                assertEquals("chromeless URL must deny cross-origin iframe", 0, serverB.hits.get())

                // Ordinary non-chromeless URL page allows the cross-origin iframe embed
                loaded.set(0)
                rule.runOnIdle {
                    state.value = PresentationPage("url-ordinary", "T", "app", PageSource.Url("http://127.0.0.1:${serverA.port}/"), javascript = true, browse = false, chromeless = false)
                }
                until { loaded.get() >= 1 && currentWebView { root }.let { it != null && it !== chromelessWeb } }
                until { serverB.hits.get() >= 1 }
            }
        }
    }

    @Test fun externalLinkNewWindowTouchSilenceResetAndInteractiveHide() {
        LocalHttp { _, _ -> "text/html" to "<!doctype html><html><body>B</body></html>" }.use { serverB ->
            LocalHttp { _, path ->
                if (path == "/blank") {
                    "text/html" to """<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1"></head><body style="margin:0">
                        <a id="blank" href="http://127.0.0.1:${serverB.port}/popup" target="_blank" onclick="window.__clicks=(window.__clicks||0)+1" style="position:fixed;inset:0;display:block">Blank</a>
                        <script>requestAnimationFrame(() => requestAnimationFrame(() => { window.__painted = true; }));</script>
                        </body></html>"""
                } else {
                    "text/html" to """<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1"></head><body style="margin:0">
                        <a id="ext" href="http://127.0.0.1:${serverB.port}/target" onclick="window.__clicks=(window.__clicks||0)+1" style="position:fixed;inset:0;display:block">Go</a>
                        <script>requestAnimationFrame(() => requestAnimationFrame(() => { window.__painted = true; }));</script>
                        </body></html>"""
                }
            }.use { serverA ->
                val pageState = mutableStateOf(
                    PresentationPage("url-ext-1", "T", "app", PageSource.Url("http://127.0.0.1:${serverA.port}/"), javascript = true, browse = false),
                )
                val interactiveState = mutableStateOf(true)
                var root: View? = null
                var lifecycleState = ""
                val loaded = AtomicInteger(0)
                rule.setContent {
                    root = LocalView.current
                    lifecycleState = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentState.name
                    MaterialTheme(colorScheme = darkColorScheme()) {
                        PageWeb(
                            pageState.value,
                            { error("no fetch") },
                            interactive = interactiveState.value,
                            onLoad = { l, _ -> if (l.load == "loaded") loaded.incrementAndGet() },
                        )
                    }
                }
                until { loaded.get() >= 1 && currentWebView { root } != null }
                val web = currentWebView { root }!!
                until { eval(web, "String(window.__painted)") == "true" }
                val promptTitle = ctx.getString(R.string.page_open_browser)
                val cancelLabel = ctx.getString(android.R.string.cancel)

                fun waitForPrompt(w: WebView, step: String) {
                    try {
                        rule.waitUntil(5_000) { rule.onAllNodes(hasText(promptTitle)).fetchSemanticsNodes().isNotEmpty() }
                    } catch (e: Throwable) {
                        val clicks = eval(w, "String(window.__clicks || 0)")
                        val hit = eval(w, "document.elementFromPoint(innerWidth/2, innerHeight/2)?.id || 'none'")
                        val focus = eval(w, "String(document.hasFocus())")
                        val url = AtomicReference<String>("")
                        val bounds = AtomicReference<String>("")
                        rule.runOnUiThread {
                            val loc = IntArray(2)
                            w.getLocationOnScreen(loc)
                            url.set(w.url.orEmpty())
                            bounds.set("${loc[0]},${loc[1]} ${w.width}x${w.height}")
                        }
                        throw AssertionError("$step timed out: clicks=$clicks hit=$hit hasFocus=$focus url=${url.get()} bounds=${bounds.get()} lifecycle=$lifecycleState serverBHits=${serverB.hits.get()}", e)
                    }
                }

                // Script window.open and script location navigation must not prompt: observe actual WebViewClient decision
                val decisions = observeNavigations(web)
                val scriptUrl = "http://127.0.0.1:${serverB.port}/script"
                assertEquals("true", eval(web, "String(window.open('http://127.0.0.1:${serverB.port}/script-popup') === null)"))
                eval(web, "window.location.href = '$scriptUrl';")
                until { decisions.any { it.first == scriptUrl && it.second } }
                rule.onNodeWithText(promptTitle).assertDoesNotExist()
                assertEquals("true", eval(web, "Boolean(document.getElementById('ext'))"))

                // Physical tap #1 triggers real user-gesture navigation -> prompts
                tapWeb(web, 0.5f, 0.35f)
                waitForPrompt(web, "tap1")

                // Cancel silences repeat prompts
                rule.onNodeWithText(cancelLabel).performClick()
                rule.waitUntil(5_000) { rule.onAllNodes(hasText(promptTitle)).fetchSemanticsNodes().isEmpty() }

                // Gesture-flagged navigation without a fresh touch on WebView is suppressed while silenced
                val repeatReq = object : WebResourceRequest {
                    override fun getUrl() = Uri.parse("http://127.0.0.1:${serverB.port}/repeat")
                    override fun isForMainFrame() = true
                    override fun isRedirect() = false
                    override fun hasGesture() = true
                    override fun getMethod() = "GET"
                    override fun getRequestHeaders() = emptyMap<String, String>()
                }
                rule.runOnUiThread { web.webViewClient.shouldOverrideUrlLoading(web, repeatReq) }
                rule.waitForIdle()
                rule.onNodeWithText(promptTitle).assertDoesNotExist()

                // Fresh physical tap clears silence and prompts again
                tapWeb(web, 0.5f, 0.7f)
                waitForPrompt(web, "tap2-after-cancel")

                // Hiding/covering the page (interactive = false) dismisses the pending prompt; re-showing does not resurrect it
                rule.runOnIdle { interactiveState.value = false }
                rule.waitUntil(5_000) { rule.onAllNodes(hasText(promptTitle)).fetchSemanticsNodes().isEmpty() }
                rule.runOnIdle { interactiveState.value = true }
                rule.waitForIdle()
                rule.onNodeWithText(promptTitle).assertDoesNotExist()

                // User-activated target="_blank" new window prompts via onCreateWindow (and new page ID gets fresh prompt gate)
                loaded.set(0)
                rule.runOnIdle {
                    pageState.value = PresentationPage("url-ext-2", "T", "app", PageSource.Url("http://127.0.0.1:${serverA.port}/blank"), javascript = true, browse = false)
                }
                until { loaded.get() >= 1 && currentWebView { root }.let { it != null && it !== web } }
                val blankWeb = currentWebView { root }!!
                until { eval(blankWeb, "String(window.__painted)") == "true" }
                tapWeb(blankWeb, 0.5f, 0.5f)
                waitForPrompt(blankWeb, "target-blank")
                rule.onNodeWithText(cancelLabel).performClick()
                assertEquals(0, serverB.hits.get())
            }
        }
    }

    @Test fun jsDialogsAreSuppressedSilently() {
        val html = """<!doctype html><html><body><p id="out">pending</p><script>
            alert('hello');
            const c = confirm('proceed?');
            const p = prompt('value?', 'default');
            document.getElementById('out').textContent = String(c) + '|' + (p === null ? 'null' : p);
            </script></body></html>"""
        val page = PresentationPage("js-dialogs", "T", "index.html", PageSource.File("/p/index.html", "/p"), javascript = true)
        var root: View? = null
        val loaded = AtomicInteger(0)
        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(page, { PageServeClient.Response("text/html", html.toByteArray()) }, onLoad = { l, _ -> if (l.load == "loaded") loaded.incrementAndGet() })
            }
        }
        until { loaded.get() >= 1 && currentWebView { root } != null }
        val web = currentWebView { root }!!
        until { eval(web, "document.getElementById('out')?.textContent") == "false|null" }
    }

    @Test fun backgroundColorIsRespectedWhileBodyBackgroundPropagates() {
        val html = """<!doctype html><html><head><style>body { background: rgb(18, 52, 86); }</style></head><body><p id="ready">hi</p></body></html>"""
        val page = PresentationPage(
            "bg-canvas",
            "T",
            "index.html",
            PageSource.File("/p/index.html", "/p"),
            javascript = true,
            backgroundColor = "#f4f1ea",
        )
        var root: View? = null
        val loaded = AtomicInteger(0)
        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(page, { PageServeClient.Response("text/html", html.toByteArray()) }, onLoad = { l, _ -> if (l.load == "loaded") loaded.incrementAndGet() })
            }
        }
        until { loaded.get() >= 1 && currentWebView { root } != null }
        val web = currentWebView { root }!!
        until { eval(web, "document.getElementById('ready')?.textContent") == "hi" }
        val computed = eval(
            web,
            """(() => {
              try {
                const hs = getComputedStyle(document.documentElement);
                const bs = getComputedStyle(document.body);
                return [
                  hs.getPropertyValue('--agterm-background').trim(),
                  hs.getPropertyValue('--agterm-foreground').trim(),
                  hs.getPropertyValue('color-scheme').trim(),
                  hs.backgroundColor,
                  bs.backgroundColor
                ].join('|');
              } catch (e) {
                return 'ERR:' + e.message;
              }
            })()""",
        )
        assertEquals("#f4f1ea|#1c1c1e|light|rgba(0, 0, 0, 0)|rgb(18, 52, 86)", computed)
    }
}
