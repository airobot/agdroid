package dev.agdroid.e2e

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import dev.agdroid.R
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import dev.agdroid.hosts.HostStore
import dev.agdroid.ui.MainActivity
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E2E терминала против настоящего мака: открыть тестовую сессию, напечатать маркер, увидеть вывод.
 * Сессию и маркер даёт scripts/e2e.sh (`-e session agdroid-test -e marker …`), он же проверяет экран на маке.
 */
@RunWith(AndroidJUnit4::class)
class TerminalE2ETest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun typeInSessionAndSeeOutput() {
        val args = InstrumentationRegistry.getArguments()
        val session = args.getString("session")
        val marker = args.getString("marker")
        assumeTrue("нужны -e session и -e marker", session != null && marker != null)
        val host = HostStore(rule.activity).all().firstOrNull()
        assumeTrue("телефон не сопряжён с маком", host != null)
        rule.onNodeWithText(host!!.name).performClick()
        // сессий много и строки высокие: находим нужную поиском, а не прокруткой
        rule.onNodeWithTag("search-toggle").performClick()
        rule.onNodeWithTag("search").performTextInput(session!!)
        // строка сессии, а не само поле поиска с тем же текстом
        val row = hasText(session) and hasClickAction() and !hasSetTextAction()
        rule.waitUntil(20_000) { rule.onAllNodes(row).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodes(row).onFirst().performClick()
        val opening = rule.activity.getString(R.string.phase_opening)
        rule.waitUntil(15_000) { rule.onAllNodes(hasText(opening)).fetchSemanticsNodes().isEmpty() }
        // печатаем как с клавиатуры: события клавиш в окно
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        Thread.sleep(1000)
        // нажатие на терминал даёт ему фокус и открывает клавиатуру
        device.click(device.displayWidth / 2, device.displayHeight / 3)
        Thread.sleep(2500)
        // ведущий пробел: если клавиатура ещё не подключилась и съест первый символ, команда не пострадает
        device.executeShellCommand("input text %secho%s$marker")
        device.executeShellCommand("input keyevent 66")
        Thread.sleep(2000)
        // выход: мак возвращает себе размер
        device.pressBack()
        Thread.sleep(500)
        device.pressBack()
        rule.waitUntil(10_000) { rule.onAllNodes(hasText(host.name)).fetchSemanticsNodes().isNotEmpty() }
    }
}
