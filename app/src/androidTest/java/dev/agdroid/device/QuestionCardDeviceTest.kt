package dev.agdroid.device

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.AskForm
import dev.agdroid.core.CatalogQuestion
import dev.agdroid.core.catalogJson
import dev.agdroid.ui.QuestionCard
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicLong

/**
 * Карточка удержанного вопроса на настоящем устройстве/эмуляторе без мака: автовыбор и восстановление «Другое»,
 * пустой множественный выбор, конверт отмены, обрезка по 65 536 байт UTF-8 и истечение срока пока карточка открыта.
 */
@RunWith(AndroidJUnit4::class)
class QuestionCardDeviceTest {
    @get:Rule val rule = createComposeRule()

    private val radioAsk = catalogJson.parseToJsonElement(
        """{"buttons":[{"id":"agent","label":"In Claude"},{"id":"next","label":"Next"}],"cancelID":"agent","choices":{"checked":[],"choices":[{"id":"0","label":"Postgres","subtitle":"Relational"},{"id":"1","label":"SQLite"}],"multiple":false,"other":"Other"},"defaultID":"next","id":"Q1","offer":7,"owner":2,"title":"Which database?"}"""
    ) as JsonObject
    private val multiAsk = catalogJson.parseToJsonElement(
        """{"buttons":[{"id":"agent","label":"In Claude"},{"id":"send","label":"Send"}],"cancelID":"agent","choices":{"checked":[],"choices":[{"id":"0","label":"README"},{"id":"1","label":"CHANGELOG"}],"multiple":true,"other":"Other"},"defaultID":"send","id":"M1","offer":3,"owner":1,"title":"Which docs?"}"""
    ) as JsonObject
    private val inputAsk = catalogJson.parseToJsonElement(
        """{"buttons":[{"id":"cancel","label":"Cancel"},{"id":"ok","label":"OK"}],"cancelID":"cancel","defaultID":"ok","id":"I1","owner":0,"input":{"mode":"multiline","value":"","placeholder":"notes"},"title":"Notes?"}"""
    ) as JsonObject

    @Test fun otherAutoSelectAndRestorePreviousPick() {
        val sent = mutableListOf<JsonObject>()
        val q = CatalogQuestion(radioAsk, "PANE", expires = 2_000.0)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                QuestionCard("dev", q, busy = false, note = null, onAnswer = { _, a -> sent += a }, onOpenSession = {}, onDismiss = {}, clock = { 1_000_000L })
            }
        }
        rule.onNodeWithTag("ask-choice:1").performClick()
        rule.onNodeWithTag("ask-other").performTextInput("MySQL")
        rule.onNodeWithTag("ask:next").performClick()
        assertEquals("""{"id":"Q1","owner":2,"offer":7,"button":"next","selected":[],"text":"MySQL"}""", sent.last().toString())

        rule.onNodeWithTag("ask-other").performTextClearance()
        rule.onNodeWithTag("ask:next").performClick()
        assertEquals("""{"id":"Q1","owner":2,"offer":7,"button":"next","selected":["1"]}""", sent.last().toString())
    }

    @Test fun emptyMultiSelectSubmitsEmptySelectedArray() {
        val sent = mutableListOf<JsonObject>()
        val q = CatalogQuestion(multiAsk, "PANE", expires = 2_000.0)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                QuestionCard("dev", q, busy = false, note = null, onAnswer = { _, a -> sent += a }, onOpenSession = {}, onDismiss = {}, clock = { 1_000_000L })
            }
        }
        rule.onNodeWithTag("ask:send").assertIsEnabled()
        rule.onNodeWithTag("ask:send").performClick()
        assertEquals(listOf("""{"id":"M1","owner":1,"offer":3,"button":"send","selected":[]}"""), sent.map { it.toString() })
    }

    @Test fun cancelPayloadOmitsTextAndSelectedAndKeepsEnvelope() {
        val sent = mutableListOf<JsonObject>()
        val q = CatalogQuestion(radioAsk, "PANE", expires = 2_000.0)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                QuestionCard("dev", q, busy = false, note = null, onAnswer = { _, a -> sent += a }, onOpenSession = {}, onDismiss = {}, clock = { 1_000_000L })
            }
        }
        rule.onNodeWithTag("ask-other").performTextInput("MySQL")
        rule.onNodeWithTag("ask:agent").performClick()
        assertEquals(listOf("""{"id":"Q1","owner":2,"offer":7,"button":"agent"}"""), sent.map { it.toString() })
    }

    @Test fun multibyteBoundaryClampsTo65536Bytes() {
        val sent = mutableListOf<JsonObject>()
        val q = CatalogQuestion(inputAsk, "PANE", expires = 2_000.0)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                QuestionCard("dev", q, busy = false, note = null, onAnswer = { _, a -> sent += a }, onOpenSession = {}, onDismiss = {}, clock = { 1_000_000L })
            }
        }
        rule.onNodeWithTag("ask-input").performTextReplacement("a".repeat(65_534) + "😀")
        rule.onNodeWithTag("ask:ok").performClick()
        val text = (sent.single()["text"] as JsonPrimitive).content
        assertEquals("a".repeat(65_534), text)
        assertTrue(text.toByteArray().size <= AskForm.MAX_TEXT_BYTES)
    }

    @Test fun expiryWhileOpenDisablesButtonsAndRefusesSubmission() {
        val sent = mutableListOf<JsonObject>()
        val clock = AtomicLong(1_000_000L)
        val q = CatalogQuestion(radioAsk, "PANE", expires = 1_000.4)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                QuestionCard("dev", q, busy = false, note = null, onAnswer = { _, a -> sent += a }, onOpenSession = {}, onDismiss = {}, clock = { clock.get() })
            }
        }
        rule.onNodeWithTag("ask:next").assertIsEnabled()
        // срок истёк до прихода тика — нажатие не отправляет ответ и сразу выключает кнопки
        clock.set(1_000_400L)
        rule.onNodeWithTag("ask:next").performClick()
        assertTrue(sent.isEmpty())
        rule.onNodeWithTag("ask:next").assertIsNotEnabled()
        rule.onNodeWithTag("ask:agent").assertIsNotEnabled()
    }
}
