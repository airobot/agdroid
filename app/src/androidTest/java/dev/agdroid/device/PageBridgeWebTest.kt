package dev.agdroid.device

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.agdroid.core.PageBridge
import dev.agdroid.core.PageOrigin
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.ssh.PageServeClient
import dev.agdroid.ui.PageControl
import dev.agdroid.ui.PageWeb
import dev.agdroid.ui.injectTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Мост HTML-страницы в настоящем WebView, собранный как в `PageWeb`: страница без `--js` скриптов не запускает, хотя
 * мосту JavaScript включён, а её кнопка `data-agterm` доходит до мака и показывает ответ; со `--js` — `agterm.request`.
 */
@RunWith(AndroidJUnit4::class)
class PageBridgeWebTest {
    private val main = InstrumentationRegistry.getInstrumentation()
    private val received = CopyOnWriteArrayList<String>()

    private fun page(html: String, javascript: Boolean, probe: String): String {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
        val id = "bridge-test-" + javascript
        val nonce = "n0nce" + System.nanoTime()
        val noScript = !javascript
        var view: WebView? = null
        var loaded = false
        try {
            main.runOnMainSync {
                view = WebView(main.targetContext).apply {
                    settings.javaScriptEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse {
                            val body = if (r.isForMainFrame) injectTheme(html, "", nonce, PageBridge.script(javascript), noScript) else ""
                            val headers = if (noScript) mapOf("Content-Security-Policy" to PageBridge.noScriptPolicy(nonce)) else emptyMap()
                            return WebResourceResponse("text/html", "utf-8", if (r.isForMainFrame) 200 else 404, "OK", headers, ByteArrayInputStream(body.toByteArray()))
                        }
                        override fun onPageFinished(v: WebView, url: String?) { loaded = true }
                    }
                    WebViewCompat.addWebMessageListener(this, PageBridge.LISTENER, setOf("https://" + PageOrigin.host(id))) { v, m, _, _, reply ->
                        val o = Json.parseToJsonElement(m.data!!).jsonObject
                        received += o["body"].toString()
                        android.os.Handler(android.os.Looper.getMainLooper()).post { reply.postMessage(PageBridge.answer((o["id"] as JsonPrimitive).intOrNull!!, buildJsonObject { put("text", "answered") }, null)) }
                    }
                    loadUrl(PageOrigin.url(id, "/p/index.html"))
                }
            }
            until { loaded }
            main.runOnMainSync { view!!.evaluateJavascript("document.querySelector('button')?.click()", null) }
            var seen = ""
            until {
                main.runOnMainSync { view!!.evaluateJavascript(probe) { seen = Json.parseToJsonElement(it).let { e -> (e as JsonPrimitive).content } } }
                seen.endsWith("answered")
            }
            return seen
        } finally {
            main.runOnMainSync { view?.destroy() }
        }
    }

    private fun until(check: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!check() && System.nanoTime() < end) Thread.sleep(50)
    }

    @Test fun aPageWithoutScriptsRunsNoneOfItsOwnYetItsButtonsReachTheMac() {
        val seen = page("""<html><head><title>t</title></head><body><p id="mark">untouched</p>
            <script>document.getElementById('mark').textContent = 'page script ran'</script>
            <img src="missing.png" onerror="document.getElementById('mark').textContent = 'handler ran'">
            <iframe srcdoc="<script>parent.document.getElementById('mark').textContent = 'frame ran'</script>"></iframe>
            <button type="button" data-agterm="session.notify" data-agterm-args='{"text":"hi"}' data-agterm-into="#out">go</button>
            <p id="out"></p></body></html>""", javascript = false,
            "document.getElementById('mark').textContent + '|' + document.getElementById('out').textContent")
        assertEquals("untouched|answered", seen)
        assertEquals(listOf("""{"cmd":"session.notify","args":{"text":"hi"}}"""), received.toList())
    }

    @Test fun aPageWithScriptsAsksThroughAgtermRequest() {
        val seen = page("""<html><head></head><body><p id="mark">untouched</p><script>
            agterm.request('session.notify', {target: 'S', args: {text: 'js'}}).then((r) => document.getElementById('mark').textContent = r.text)
            </script></body></html>""", javascript = true, "document.getElementById('mark').textContent")
        assertEquals("answered", seen)
        assertEquals(listOf("""{"cmd":"session.notify","target":"S","args":{"text":"js"}}"""), received.map { Json.parseToJsonElement(it).toString() })
    }

    @Test fun anOwnPageReloadDefaultsToCurrentAndExplicitFalseReloadsOriginal() {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER))
        val page = PresentationPage("bridge-own-reload", "T", "reload", PageSource.File("/p/a.html", null))
        val control = PageControl()
        val fetched = CopyOnWriteArrayList<String>()
        val loaded = CopyOnWriteArrayList<String>()
        val forwarded = CopyOnWriteArrayList<String>()
        val aCount = AtomicInteger(0)
        val bCount = AtomicInteger(0)
        val fetch: (String) -> PageServeClient.Response = { path ->
            when (path) {
                "/p/a.html" -> {
                    val n = aCount.incrementAndGet()
                    fetched += path
                    PageServeClient.Response(
                        "text/html",
                        """<html><head></head><body><p id="mark">A#$n</p><a id="go" href="/p/b.html">go</a></body></html>""".toByteArray(),
                    )
                }
                "/p/b.html" -> {
                    val n = bCount.incrementAndGet()
                    fetched += path
                    PageServeClient.Response(
                        "text/html",
                        """<html><head></head><body><p id="mark">B#$n</p>
                            <button id="r-default" type="button" data-agterm="session.overlay.reload">default</button>
                            <button id="r-true" type="button" data-agterm="session.overlay.reload" data-agterm-args='{"current":true}'>current</button>
                            <button id="r-bad" type="button" data-agterm="session.overlay.reload" data-agterm-args='{"current":"false"}' data-agterm-into="#err">bad</button>
                            <button id="r-false" type="button" data-agterm="session.overlay.reload" data-agterm-args='{"current":false}'>original</button>
                            <p id="err"></p>
                            </body></html>""".toByteArray(),
                    )
                }
                else -> throw IllegalArgumentException("unexpected path: $path")
            }
        }
        fun waitStep(count: Int, what: String) {
            until { control.web != null && fetched.size >= count && loaded.size >= count }
            assertTrue("timed out waiting for $what (fetched=$fetched, loaded=$loaded)", fetched.size >= count && loaded.size >= count)
        }
        fun click(id: String) = main.runOnMainSync { control.web!!.evaluateJavascript("document.getElementById('$id').click()", null) }
        fun text(id: String): String {
            val box = arrayOfNulls<String>(1)
            val done = CountDownLatch(1)
            main.runOnMainSync {
                control.web!!.evaluateJavascript("document.getElementById('$id')?.textContent ?? ''") { raw ->
                    box[0] = raw?.let { (Json.parseToJsonElement(it) as? JsonPrimitive)?.contentOrNull } ?: raw
                    done.countDown()
                }
            }
            assertTrue("timed out reading #$id", done.await(10, TimeUnit.SECONDS))
            return box[0].orEmpty()
        }

        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        PageWeb(
                            page = page,
                            fetch = fetch,
                            control = control,
                            onLoad = { state, addr ->
                                if (state.load == "loaded" && (addr == "/p/a.html" || addr == "/p/b.html")) loaded += addr
                            },
                            bridge = { body -> forwarded += body; """{"ok":false,"error":"unexpected bridge call"}""" },
                            ownSession = "S1",
                        )
                    }
                }
            }

            waitStep(1, "initial page A")
            assertEquals("/p/a.html", fetched[0])
            assertEquals("A#1", text("mark"))

            click("go")
            waitStep(2, "navigation to page B")
            assertEquals("/p/b.html", fetched[1])
            assertEquals("B#1", text("mark"))

            click("r-default")
            waitStep(3, "omitted-current reload")
            assertEquals("/p/b.html", fetched[2])
            assertEquals("B#2", text("mark"))

            click("r-true")
            waitStep(4, "current:true reload")
            assertEquals("/p/b.html", fetched[3])
            assertEquals("B#3", text("mark"))

            click("r-bad")
            var err = ""
            until { err = text("err"); err.isNotEmpty() }
            assertTrue("expected invalid request refusal, got: $err", err.startsWith("invalid request"))
            assertEquals("B#3", text("mark"))
            assertEquals(4, fetched.size)
            assertEquals(4, loaded.size)
            assertEquals(emptyList<String>(), forwarded.toList())

            click("r-false")
            waitStep(5, "current:false reload")
            assertEquals("/p/a.html", fetched[4])
            assertEquals("A#2", text("mark"))

            assertEquals(listOf("/p/a.html", "/p/b.html", "/p/b.html", "/p/b.html", "/p/a.html"), fetched.toList())
            assertEquals(emptyList<String>(), forwarded.toList())
        }
    }
}
