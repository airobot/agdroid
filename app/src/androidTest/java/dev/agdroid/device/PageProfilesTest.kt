package dev.agdroid.device

import android.webkit.CookieManager
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.agdroid.ui.PageProfiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Вход на странице не попадает на другую: `--persistent` делят одно хранилище, у обычной страницы своё, и оно
 * очищается, когда её закрыли. Хранилища WebView есть только на устройстве: тест идёт через `am instrument`.
 */
@RunWith(AndroidJUnit4::class)
class PageProfilesTest {
    private val url = "https://agdroid.test/"
    private val main = InstrumentationRegistry.getInstrumentation()

    private fun cookies(jar: CookieManager) = jar.getCookie(url).orEmpty()

    @Test fun aSignInStaysWithItsPagesAndLeavesWithAClosedOne() {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
        val views = mutableListOf<WebView>()
        val seen = mutableMapOf<String, String>()
        var saved: CookieManager? = null
        lateinit var closed: CookieManager
        try {
            main.runOnMainSync {
                fun page(id: String, persistent: Boolean) =
                    WebViewCompat.getProfile(WebView(main.targetContext).also { views += it; PageProfiles.attach(it, id, persistent) }).cookieManager
                saved = page("test-saved-1", true)
                val savedToo = page("test-saved-2", true)
                closed = page("test-page-1", false)
                val other = page("test-page-2", false)
                saved!!.setCookie(url, "signed=in")
                closed.setCookie(url, "own=first")
                seen["another persistent page"] = cookies(savedToo)
                seen["an ordinary page"] = cookies(closed)
                seen["another ordinary page"] = cookies(other)
            }
            assertEquals("signed=in", seen["another persistent page"])
            assertEquals("own=first", seen["an ordinary page"])
            assertEquals("", seen["another ordinary page"])

            main.runOnMainSync { PageProfiles.drop("test-page-1") }
            // очистка асинхронная: ждём не дольше 5 с
            var left = ""
            val until = System.nanoTime() + 5_000_000_000
            do {
                main.runOnMainSync { left = cookies(closed) }
                if (!left.contains("own")) break
                Thread.sleep(50)
            } while (System.nanoTime() < until)
            main.runOnMainSync { seen["persistent after the close"] = cookies(saved!!) }
            assertFalse(left.contains("own"))
            assertEquals("signed=in", seen["persistent after the close"])
        } finally {
            // общее хранилище настоящее: тестовая кука в нём не остаётся
            main.runOnMainSync { saved?.setCookie(url, "signed=; Max-Age=0"); views.forEach { it.destroy() } }
        }
    }
}
