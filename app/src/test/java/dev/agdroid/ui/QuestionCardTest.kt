package dev.agdroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.CatalogQuestion
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.SessionRow
import dev.agdroid.core.catalogJson
import dev.agdroid.ssh.CatalogStream
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ru") // тексты проверяем по-русски; английский — в LocalizationTest
class QuestionCardTest {
    @get:Rule val rule = createComposeRule()

    private val step = catalogJson.parseToJsonElement(
        """{"buttons":[{"id":"agent","label":"In Claude"},{"id":"next","label":"Next"}],"cancelID":"agent","choices":{"checked":[],"choices":[{"id":"0","label":"Postgres","subtitle":"Relational"},{"id":"1","label":"SQLite"}],"multiple":false,"other":"Other"},"defaultID":"next","id":"A1B2","message":"Claude Code · 1 of 2","offer":5,"owner":2,"title":"Which database?"}"""
    ) as JsonObject
    private val multiStep = catalogJson.parseToJsonElement(
        """{"buttons":[{"id":"agent","label":"In Claude"},{"id":"send","label":"Send"}],"cancelID":"agent","choices":{"checked":[],"choices":[{"id":"0","label":"README"},{"id":"1","label":"CHANGELOG"}],"multiple":true,"other":"Other"},"defaultID":"send","id":"M1","owner":0,"title":"Which docs?"}"""
    ) as JsonObject
    private val inputStep = catalogJson.parseToJsonElement(
        """{"buttons":[{"id":"cancel","label":"Cancel"},{"id":"ok","label":"OK"}],"cancelID":"cancel","defaultID":"ok","id":"I1","owner":0,"input":{"mode":"line","value":"","placeholder":"name"},"title":"Name?"}"""
    ) as JsonObject

    private var clockMs = 1_000_000L
    private val question = CatalogQuestion(step, "PANE", expires = 1_125.0)
    private val sent = mutableListOf<JsonObject>()
    private var opened = 0

    private fun show(q: CatalogQuestion = question, busy: Boolean = false, note: String? = null) {
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                QuestionCard(
                    "agdroid-test", q, busy, note,
                    onAnswer = { _, a -> sent += a },
                    onOpenSession = { opened++ },
                    onDismiss = {},
                    clock = { clockMs },
                )
            }
        }
    }

    @Test fun showsStepAndPreselectsFirstRadio() {
        show()
        rule.onNodeWithText("Which database?").assertExists()
        rule.onNodeWithText("Relational").assertExists()
        rule.onNodeWithTag("ask:agent").assertIsEnabled()
        rule.onNodeWithTag("ask:next").assertIsEnabled() // радио выбирает первый пункт сразу
        rule.onNodeWithTag("ask:next").performClick()
        assertEquals(listOf("""{"id":"A1B2","owner":2,"offer":5,"button":"next","selected":["0"]}"""), sent.map { it.toString() })
    }

    @Test fun inlineOtherAutoSelectsAndRestoresPreviousPick() {
        show()
        rule.onNodeWithTag("ask-choice:1").performClick()
        rule.onNodeWithTag("ask-other").performTextInput("MySQL")
        rule.onNodeWithTag("ask:next").performClick()
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"next","selected":[],"text":"MySQL"}""", sent.single().toString())

        sent.clear()
        rule.onNodeWithTag("ask-other").performTextClearance()
        rule.onNodeWithTag("ask:next").performClick()
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"next","selected":["1"]}""", sent.single().toString())
    }

    @Test fun emptyMultiSelectSubmitsEmptySelectedArray() {
        show(CatalogQuestion(multiStep, "PANE", expires = 1_125.0))
        rule.onNodeWithTag("ask:send").assertIsEnabled()
        rule.onNodeWithTag("ask:send").performClick()
        assertEquals(listOf("""{"id":"M1","owner":0,"button":"send","selected":[]}"""), sent.map { it.toString() })
    }

    @Test fun cancelOmitsTextAndSelectedAndOpenSessionWorks() {
        show()
        rule.onNodeWithTag("ask-other").performTextInput("MySQL")
        rule.onNodeWithTag("ask:agent").performClick()
        rule.onNodeWithText("Открыть сессию").performClick()
        assertEquals(listOf("""{"id":"A1B2","owner":2,"offer":5,"button":"agent"}"""), sent.map { it.toString() })
        assertEquals(1, opened)
    }

    @Test fun forbiddenControlsDisableSubmitAndMultibyteClamps() {
        show(CatalogQuestion(inputStep, "PANE", expires = 1_125.0))
        rule.onNodeWithTag("ask-input").performTextReplacement("bad\u0007text")
        rule.onNodeWithTag("ask:ok").assertIsNotEnabled()
        rule.onNodeWithTag("ask:cancel").assertIsEnabled()

        val huge = "a".repeat(65_534) + "😀"
        rule.onNodeWithTag("ask-input").performTextReplacement(huge)
        rule.onNodeWithTag("ask:ok").assertIsEnabled()
        rule.onNodeWithTag("ask:ok").performClick()
        val text = (sent.single()["text"] as JsonPrimitive).content
        assertEquals("a".repeat(65_534), text)
    }

    @Test fun expiryWhileOpenRefusesLateClickAndDisablesButtons() {
        show(CatalogQuestion(step, "PANE", expires = 1_002.0))
        rule.onNodeWithTag("ask:next").assertIsEnabled()
        // срок вышел до очередного тика таймера — нажатие всё равно отклоняется локально
        clockMs = 1_002_000L
        rule.onNodeWithTag("ask:next").performClick()
        assertEquals(emptyList<JsonObject>(), sent)
        rule.onNodeWithTag("ask:next").assertIsNotEnabled()
        rule.onNodeWithTag("ask:agent").assertIsNotEnabled()
        rule.onNodeWithTag("question-note").assertExists()
    }

    @Test fun timerTickExpiresOpenQuestion() {
        show(CatalogQuestion(step, "PANE", expires = 1_001.0))
        rule.onNodeWithTag("ask:next").assertIsEnabled()
        clockMs = 1_001_000L
        rule.mainClock.advanceTimeBy(1_100)
        rule.waitForIdle()
        rule.onNodeWithTag("ask:next").assertIsNotEnabled()
        rule.onNodeWithTag("ask:agent").assertIsNotEnabled()
    }

    @Test fun inPlaceStepReplacementWithSameExpiresStillExpiresOnTick() {
        val step2 = catalogJson.parseToJsonElement(
            """{"buttons":[{"id":"agent","label":"In Claude"},{"id":"send","label":"Send"}],"cancelID":"agent","choices":{"checked":[],"choices":[{"id":"0","label":"Yes"},{"id":"1","label":"No"}],"multiple":false},"defaultID":"send","id":"C3D4","message":"Claude Code · 2 of 2","owner":2,"title":"Run migrations?"}"""
        ) as JsonObject
        var current by mutableStateOf(CatalogQuestion(step, "PANE", expires = 1_001.0))
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                QuestionCard(
                    "agdroid-test", current, busy = false, note = null,
                    onAnswer = { _, a -> sent += a }, onOpenSession = {}, onDismiss = {},
                    clock = { clockMs },
                )
            }
        }
        rule.onNodeWithTag("ask:next").assertIsEnabled()
        // новый шаг с тем же сроком заменяет прежний вопрос на месте
        current = CatalogQuestion(step2, "PANE", expires = 1_001.0)
        rule.waitForIdle()
        rule.onNodeWithTag("ask:send").assertIsEnabled()

        clockMs = 1_001_000L
        rule.mainClock.advanceTimeBy(1_100)
        rule.waitForIdle()
        rule.onNodeWithTag("ask:send").assertIsNotEnabled()
        rule.onNodeWithTag("ask:agent").assertIsNotEnabled()
    }

    @Test fun busyDisablesAllButtons() {
        show(busy = true)
        rule.onNodeWithTag("question-note").assertExists()
        rule.onNodeWithTag("ask:agent").assertIsNotEnabled()
        rule.onNodeWithTag("ask:next").assertIsNotEnabled()
    }

    @Test fun rendersContextExcerptAndSixWrappingButtonsIncludingDestructive() {
        val six = catalogJson.parseToJsonElement(
            """{"buttons":[{"id":"b1","label":"One"},{"id":"b2","label":"Two"},{"id":"b3","label":"Three"},{"id":"b4","label":"Four"},{"id":"del","label":"Delete"},{"id":"ok","label":"OK"}],"defaultID":"ok","destructiveID":"del","id":"S6","owner":0,"title":"Pick action"}"""
        ) as JsonObject
        show(CatalogQuestion(six, "PANE", expires = 1_125.0, context = "Claude checked `src/main.kt` before asking."))
        rule.onNodeWithTag("question-excerpt").assertExists()
        for (id in listOf("b1", "b2", "b3", "b4", "del", "ok")) rule.onNodeWithTag("ask:$id").assertExists()
        rule.onNodeWithTag("ask:del").performClick()
        assertEquals(listOf("""{"id":"S6","owner":0,"button":"del"}"""), sent.map { it.toString() })
    }

    @Test fun countdownFormat() {
        assertEquals("1:05", countdown(100.0, 35_000))
        assertEquals("0:01", countdown(100.0, 99_500))
        assertEquals("0:00", countdown(1.0, 50_000))
        assertEquals("1:00:01", countdown(3601.0, 0))
        assertEquals(null, countdown(null, 0))
    }

    @Test fun sessionWithQuestionOpensCardNotTerminal() {
        val s = CatalogSession("Q", "agdroid-test", question = question, panes = listOf(CatalogPane("PANE", "agterm-1")))
        val openedSessions = mutableListOf<String>(); val asked = mutableListOf<String>()
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SessionsScreen("mac", CatalogStream.State(CatalogStream.Status.Live, listOf(SessionRow.Item(s, "W", "W", 0)), true),
                    onOpen = { openedSessions += it.session.id }, onRetry = {}, onForget = {}, onQuestion = { asked += it.session.id })
            }
        }
        rule.onNodeWithText("вопрос").assertExists()
        rule.onNodeWithTag("session:Q").performClick()
        assertEquals(listOf("Q"), asked)
        assertEquals(emptyList<String>(), openedSessions)
    }
}
