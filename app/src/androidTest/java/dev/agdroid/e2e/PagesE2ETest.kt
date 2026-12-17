package dev.agdroid.e2e

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import dev.agdroid.hosts.HostStore
import dev.agdroid.ui.MainActivity
import org.junit.Assert.assertTrue
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E2E страниц против настоящего мака: scripts/e2e.sh создаёт page-строки (HTML-файл со стилем из той же папки
 * и markdown) с маркером в тексте и передаёт их имена; тест открывает каждую и ждёт маркер в WebView.
 */
@RunWith(AndroidJUnit4::class)
class PagesE2ETest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    /** Все WebView окна: при смене экрана старая страница ещё может висеть в иерархии. */
    private fun webViews(v: View): List<WebView> = (v as? WebView)?.let { listOf(it) }
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { webViews(g.getChildAt(it)) } } ?: emptyList()

    /** `document.body.innerText` (скрытое `display:none` в него не попадает), ждём до 20 с появления [marker]. */
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun pageText(marker: String, a11y: Boolean): String {
        var last = ""
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            val got = LinkedBlockingQueue<String>()
            var asked = 0
            rule.activity.runOnUiThread {
                val all = webViews(rule.activity.window.decorView)
                asked = all.size
                if (all.isEmpty()) got += "(нет WebView)"
                all.forEach { w -> w.evaluateJavascript("document.body ? document.body.innerText : ''") { got += "${w.url}: ${it ?: ""}" } }
            }
            Thread.sleep(300)
            last = (0 until maxOf(asked, 1)).mapNotNull { got.poll(5, TimeUnit.SECONDS) }.joinToString(" | ").ifEmpty { "(нет ответа)" }
            if (last.contains(marker)) return last
            // markdown пускает только свои скрипты (CSP), его текст читаем через дерево доступности
            if (a11y) device.findObject(By.textContains(marker))?.let { return "a11y: " + it.text }
            Thread.sleep(500)
        }
        return last
    }

    @Test fun pagesShowMacFiles() {
        val args = InstrumentationRegistry.getArguments()
        val pages = args.getString("pages")?.split("|")
        val marker = args.getString("marker")
        assumeTrue("нужны -e pages и -e marker", pages != null && marker != null)
        val host = HostStore(rule.activity).all().firstOrNull()
        assumeTrue("телефон не сопряжён с маком", host != null)
        rule.onNodeWithText(host!!.name).performClick()
        for (page in pages!!) {
            rule.onNodeWithTag("search-toggle").performClick()
            rule.onNodeWithTag("search").performTextClearance()
            rule.onNodeWithTag("search").performTextInput(page)
            val row = hasText(page) and hasClickAction() and !hasSetTextAction()
            rule.waitUntil(20_000) { rule.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
            // список перестраивается после поиска: жмём, пока не откроется экран страницы
            val opened = hasTestTag("page-web") or hasTestTag("page-message")
            rule.waitUntil(20_000) {
                rule.waitForIdle()
                if (rule.onAllNodes(opened).fetchSemanticsNodes().isEmpty()) runCatching { rule.onAllNodes(row).onFirst().performClick(); Thread.sleep(1000) }
                rule.onAllNodes(opened).fetchSemanticsNodes().isNotEmpty()
            }
            // видимый текст страницы из самого WebView (скрипт e2e открывает HTML с --js): файл пришёл по каналу и отрисован
            // у HTML ждём сразу строку из стиля: s.css приходит отдельным запросом и может отстать от текста
            val text = pageText(if (page.endsWith(".html")) "styled-${marker!!}" else marker!!, a11y = page.endsWith(".md"))
            assertTrue("на странице $page нет маркера: $text", text.contains(marker))
            // стиль из соседнего файла: строка «styled-…» скрыта в HTML и видна (innerText) только по правилу из s.css
            if (page.endsWith(".html")) assertTrue("нет стиля из папки: $text", text.contains("styled-$marker"))
            device.pressBack()
            rule.waitUntil(10_000) { rule.onAllNodes(hasText(host.name)).fetchSemanticsNodes().isNotEmpty() }
        }
    }
}
