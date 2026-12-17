package dev.agdroid.ui

import org.robolectric.annotation.Config
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.CatalogQuestion
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.SessionRow
import dev.agdroid.core.catalogJson
import dev.agdroid.ssh.CatalogStream
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ru") // тексты проверяем по-русски; английский — в LocalizationTest
class QuestionCardTest {
    @get:Rule val rule = createComposeRule()

    private val step = catalogJson.parseToJsonElement(
        """{"buttons":[{"id":"agent","label":"In Claude"},{"id":"next","label":"Next"}],"cancelID":"agent","choices":{"checked":[],"choices":[{"id":"0","label":"Postgres","subtitle":"Relational"},{"id":"1","label":"SQLite"}],"multiple":false,"other":"Other"},"defaultID":"next","id":"A1B2","message":"Claude Code · 1 of 2","owner":0,"title":"Which database?"}"""
    ) as JsonObject
    private val question = CatalogQuestion(step, "PANE", expires = (System.currentTimeMillis() / 1000 + 125).toDouble())
    private val sent = mutableListOf<String>()
    private var opened = 0

    private fun show(busy: Boolean = false, note: String? = null) {
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                QuestionCard("agdroid-test", question, busy, note, onAnswer = { _, a -> sent += a.toString() }, onOpenSession = { opened++ }, onDismiss = {})
            }
        }
    }

    @Test fun showsStepAndCountdown() {
        show()
        rule.onNodeWithText("Which database?").assertExists()
        rule.onNodeWithText("Relational").assertExists()
        rule.onNodeWithText("agdroid-test · Claude Code · 1 из 2 · осталось 2:0", substring = true).assertExists()
        rule.onNodeWithText("Ответить в Claude").assertIsEnabled()
        rule.onNodeWithText("Далее").assertIsNotEnabled()
        rule.onNodeWithText("Выберите вариант").assertExists()
    }

    @Test fun pickAndSend() {
        show()
        rule.onNodeWithTag("choice:1").performClick()
        rule.onNodeWithText("Далее").performClick()
        assertEquals(listOf("""{"id":"A1B2","owner":0,"button":"next","selected":["1"]}"""), sent)
    }

    @Test fun otherWithText() {
        show()
        rule.onNodeWithTag("choice:other").performClick()
        rule.onNodeWithText("Впишите свой вариант").assertExists()
        rule.onNodeWithTag("other-field").performTextInput("MySQL")
        rule.onNodeWithText("Далее").performClick()
        assertEquals(listOf("""{"id":"A1B2","owner":0,"button":"next","selected":[],"text":"MySQL"}"""), sent)
    }

    @Test fun handBackToClaudeAndOpenSession() {
        show()
        rule.onNodeWithText("Ответить в Claude").performClick()
        rule.onNodeWithText("Открыть сессию").performClick()
        assertEquals(listOf("""{"id":"A1B2","owner":0,"button":"agent"}"""), sent)
        assertEquals(1, opened)
    }

    @Test fun busyAndNote() {
        show(busy = true)
        rule.onNodeWithText("Отправляю…").assertExists()
        rule.onNodeWithText("Ответить в Claude").assertIsNotEnabled()
    }

    @Test fun countdownFormat() {
        assertEquals("1:05", countdown(100.0, 35_000))
        assertEquals("0:00", countdown(1.0, 50_000))
        assertEquals("1:00:01", countdown(3601.0, 0))
        assertEquals(null, countdown(null, 0))
    }

    @Test fun sessionWithQuestionOpensCardNotTerminal() {
        val s = CatalogSession("Q", "agdroid-test", question = question, panes = listOf(CatalogPane("PANE", "agterm-1")))
        val opened = mutableListOf<String>(); val asked = mutableListOf<String>()
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SessionsScreen("mac", CatalogStream.State(CatalogStream.Status.Live, listOf(SessionRow.Item(s, "W", "W", 0)), true),
                    onOpen = { opened += it.session.id }, onRetry = {}, onForget = {}, onQuestion = { asked += it.session.id })
            }
        }
        rule.onNodeWithText("вопрос").assertExists()
        rule.onNodeWithTag("session:Q").performClick()
        assertEquals(listOf("Q"), asked)
        assertEquals(emptyList<String>(), opened)
    }
}
