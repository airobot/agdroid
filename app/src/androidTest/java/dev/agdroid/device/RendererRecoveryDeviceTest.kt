package dev.agdroid.device

import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.ssh.PageServeClient
import dev.agdroid.ui.PageControl
import dev.agdroid.ui.PageWeb
import dev.agdroid.ui.TextController
import dev.agdroid.ui.TextPageView
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Восстановление настоящих WebView (`PageWeb` и `TextPageView` одновременно в одной активности) после
 * настоящей гибели процесса рендеринга (`chrome://crash`): приложение остаётся живо, старые WebView удаляются,
 * профиль сохраняется через Retry, новые WebView рисуют DOM, а закрытие страницы очищает профиль.
 */
@RunWith(AndroidJUnit4::class)
class RendererRecoveryDeviceTest {
    @get:Rule val rule = createComposeRule()

    private fun evalString(web: WebView, expr: String): String? {
        val out = AtomicReference<String?>(null)
        val latch = CountDownLatch(1)
        rule.runOnUiThread {
            web.evaluateJavascript(expr) { raw ->
                out.set(raw?.let { runCatching { (Json.parseToJsonElement(it) as? JsonPrimitive)?.content }.getOrNull() })
                latch.countDown()
            }
        }
        latch.await(5, TimeUnit.SECONDS)
        return out.get()
    }

    @Test fun bothRealWebViewsRecoverFromRealRendererCrashAndCleanUpOnClose() {
        val pageControl = PageControl()
        val textController = TextController(log = false, follow = false, path = "/p/notes.txt")
        val webPage = PresentationPage("device-recovery-web", "T", "index.html", PageSource.File("/p/index.html", null), javascript = true, persistent = false)
        val textPage = PresentationPage("device-recovery-text", "T", "notes.txt", PageSource.Text("/p/notes.txt", null))
        val html = "<!doctype html><html><head><title>Recovery</title></head><body><p id='mark'>page-dom-ok</p></body></html>"
        var open by mutableStateOf(true)

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                if (open) Column(Modifier.fillMaxSize().systemBarsPadding()) {
                    Box(Modifier.weight(1f).fillMaxWidth().testTag("web-slot")) {
                        PageWeb(webPage, { PageServeClient.Response("text/html", html.toByteArray()) }, showNavigation = false, control = pageControl)
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().testTag("text-slot")) {
                        TextPageView(textPage, { PageServeClient.Response("text/plain", "hello-from-text-page\nline-two\n".toByteArray()) },
                            null, textController)
                    }
                }
            }
        }

        rule.waitUntil(10_000) { pageControl.web != null && textController.web != null }
        val deadPageWeb = pageControl.web!!
        val deadTextWeb = textController.web!!
        assertNotSame(deadPageWeb, deadTextWeb)

        rule.waitUntil(10_000) { evalString(deadPageWeb, "document.getElementById('mark')?.textContent") == "page-dom-ok" }
        rule.waitUntil(10_000) { evalString(deadTextWeb, "document.getElementById('L1')?.textContent") == "hello-from-text-page" }

        val multiProfile = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        val oldProfileName = AtomicReference<String?>(null)
        if (multiProfile) {
            rule.runOnUiThread {
                val profile = WebViewCompat.getProfile(deadPageWeb)
                oldProfileName.set(profile.name)
                profile.cookieManager.setCookie("https://agdroid.test/", "keep=1")
            }
        }

        // настоящая гибель процесса рендеринга WebView: оба профиля могут жить в разных процессах,
        // поэтому если второй WebView ещё жив после падения первого, валим и его
        rule.runOnUiThread { deadPageWeb.loadUrl("chrome://crash") }
        rule.waitUntil(10_000) { pageControl.web == null }
        if (textController.web === deadTextWeb) {
            rule.runOnUiThread { deadTextWeb.loadUrl("chrome://crash") }
        }
        rule.waitUntil(10_000) { textController.web == null }

        assertNull(deadPageWeb.parent)
        assertNull(deadTextWeb.parent)

        rule.waitUntil(5_000) { rule.onAllNodesWithTag("page-error").fetchSemanticsNodes().size == 2 }

        rule.onNode(hasTestTag("page-retry") and hasAnyAncestor(hasTestTag("web-slot"))).performClick()
        rule.onNode(hasTestTag("page-retry") and hasAnyAncestor(hasTestTag("text-slot"))).performClick()
        rule.waitForIdle()

        rule.waitUntil(10_000) { rule.onAllNodesWithTag("page-error").fetchSemanticsNodes().isEmpty() }
        rule.waitUntil(10_000) { pageControl.web != null }
        rule.waitUntil(10_000) { textController.web != null }
        val newPageWeb = pageControl.web!!
        val newTextWeb = textController.web!!
        assertNotSame(deadPageWeb, newPageWeb)
        assertNotSame(deadTextWeb, newTextWeb)
        assertNotSame(newPageWeb, newTextWeb)

        if (multiProfile) {
            val newProfileName = AtomicReference<String?>(null)
            val cookieAfter = AtomicReference<String?>(null)
            rule.runOnUiThread {
                val profile = WebViewCompat.getProfile(newPageWeb)
                newProfileName.set(profile.name)
                cookieAfter.set(profile.cookieManager.getCookie("https://agdroid.test/"))
            }
            assertNotNull(oldProfileName.get())
            assertEquals(oldProfileName.get(), newProfileName.get())
            assertTrue("profile cookie should survive renderer recovery", cookieAfter.get().orEmpty().contains("keep=1"))
        }

        rule.waitUntil(10_000) { evalString(newPageWeb, "document.getElementById('mark')?.textContent") == "page-dom-ok" }
        rule.waitUntil(10_000) { evalString(newTextWeb, "document.getElementById('L1')?.textContent") == "hello-from-text-page" }

        // закрытие страниц очищает профиль обычной страницы
        rule.runOnUiThread { open = false }
        rule.waitForIdle()
        assertNull(pageControl.web)
        assertNull(textController.web)
        if (multiProfile) {
            rule.waitUntil(5_000) {
                val left = AtomicReference("")
                rule.runOnUiThread {
                    left.set(ProfileStore.getInstance().getProfile(oldProfileName.get()!!)?.cookieManager?.getCookie("https://agdroid.test/").orEmpty())
                }
                !left.get().contains("keep=1")
            }
        }
    }
}
