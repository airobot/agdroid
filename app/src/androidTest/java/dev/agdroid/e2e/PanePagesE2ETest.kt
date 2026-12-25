package dev.agdroid.e2e

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dev.agdroid.R
import dev.agdroid.hosts.HostStore
import dev.agdroid.ui.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * E2E страниц панели и вопроса против настоящего мака: телефон ведёт тестовую сессию, scripts/e2e.sh видит это по
 * `lead: follower` у мака и шлёт текстовую страницу с маркером, затем вопрос с кнопками (`-e session -e marker`).
 */
@RunWith(AndroidJUnit4::class)
class PanePagesE2ETest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun webViews(v: View): List<WebView> = (v as? WebView)?.let { listOf(it) }
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { webViews(g.getChildAt(it)) } } ?: emptyList()

    private fun pageText(marker: String): String {
        var last = ""
        val until = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < until) {
            val got = LinkedBlockingQueue<String>()
            rule.activity.runOnUiThread {
                val all = webViews(rule.activity.window.decorView)
                if (all.isEmpty()) got += "(нет WebView)"
                all.forEach { w -> w.evaluateJavascript("document.body ? document.body.innerText : ''") { got += it ?: "" } }
            }
            last = got.poll(5, TimeUnit.SECONDS) ?: "(нет ответа)"
            if (last.contains(marker)) return last
            Thread.sleep(500)
        }
        return last
    }

    private fun waitTag(tag: String, ms: Long) = rule.waitUntil(ms) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    private fun waitGone(tag: String, ms: Long) = rule.waitUntil(ms) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }

    @Test fun pageOverTerminalAndAskFromMac() {
        val args = InstrumentationRegistry.getArguments()
        val session = args.getString("session")
        val marker = args.getString("marker")
        assumeTrue("нужны -e session и -e marker", session != null && marker != null)
        val host = HostStore(rule.activity).all().firstOrNull()
        assumeTrue("телефон не сопряжён с маком", host != null)
        rule.onNodeWithText(host!!.name).performClick()
        rule.onNodeWithTag("search-toggle").performClick()
        rule.onNodeWithTag("search").performTextInput(session!!)
        val row = hasText(session) and hasClickAction() and !hasSetTextAction()
        rule.waitUntil(20_000) { rule.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        // список может перестраиваться: жмём, пока не откроется терминал
        rule.waitUntil(20_000) {
            if (rule.onAllNodes(hasTestTag("keybar")).fetchSemanticsNodes().isEmpty())
                runCatching { rule.onAllNodes(row).onFirst().performClick() }
            rule.onAllNodes(hasTestTag("keybar")).fetchSemanticsNodes().isNotEmpty()
        }
        val opening = rule.activity.getString(R.string.phase_opening)
        rule.waitUntil(15_000) { rule.onAllNodes(hasText(opening)).fetchSemanticsNodes().isEmpty() }

        // 1. страница от мака поверх терминала: текст с маркером, затем закрыть «×»
        waitTag("pane-page", 60_000)
        val text = pageText(marker!!)
        assertTrue("на странице нет маркера: $text", text.contains(marker))
        rule.onNodeWithTag("page-close").performClick()
        waitGone("pane-page", 5_000)

        // 2. вопрос с кнопками: ответ «keep» скрипт проверит на маке
        waitTag("ask", 60_000)
        rule.onNodeWithTag("ask:keep").performClick()
        // следующий вопрос мак шлёт сразу после ответа и может сменить карточку без паузы: ждём ухода именно этого
        waitGone("ask:keep", 10_000)

        // 3. вопрос со списком и «Другое», как у Claude: выбрать второй пункт, ответ проверит скрипт
        waitTag("ask-choice:b", 60_000)
        rule.onNodeWithTag("ask-choice:b").performClick()
        rule.onNodeWithTag("ask:next").performClick()
        waitGone("ask", 10_000)

        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        Thread.sleep(1000)
        device.pressBack(); Thread.sleep(500); device.pressBack()
        rule.waitUntil(10_000) { rule.onAllNodes(hasText(host.name)).fetchSemanticsNodes().isNotEmpty() }
    }
}
