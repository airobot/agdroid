package dev.agdroid.device

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.agdroid.core.PageBridge
import dev.agdroid.core.PageOrigin
import dev.agdroid.ui.injectTheme
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.util.concurrent.CopyOnWriteArrayList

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
}
