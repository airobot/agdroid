package dev.agdroid.core

import dev.agdroid.R
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Карточка вопроса и ответ на неё (docs/protocol/02 §2.7, §3.3), примеры — из спеки. */
class AskTest {
    // [проверено] в спеке: вопрос в стиле Claude-карточки
    private val claudeStep = catalogJson.parseToJsonElement(
        """{"align":"right","buttons":[{"id":"agent","label":"In Claude"},{"id":"next","label":"Next"}],"cancelID":"agent","choices":{"checked":[],"choices":[{"id":"0","label":"Postgres","subtitle":"Relational"},{"id":"1","label":"SQLite"}],"multiple":false,"other":"Other"},"defaultID":"next","id":"A1B2","message":"Claude Code · 1 of 2","offer":5,"owner":2,"pane":"11111111-1111-1111-1111-111111111111","remaining":120,"style":"terminal","title":"Which database?"}"""
    ) as JsonObject
    private val multi = catalogJson.parseToJsonElement(
        """{"id":"q1","owner":0,"title":"Which docs?","buttons":[{"id":"agent","label":"In Claude"},{"id":"send","label":"Send"}],"cancelID":"agent","choices":{"choices":[{"id":"0","label":"README"},{"id":"1","label":"site"},{"id":"2","label":"CHANGELOG"}],"multiple":true,"checked":[],"other":"Other"}}"""
    ) as JsonObject

    @Test fun parsesClaudeStep() {
        val a = PresentationAsk.of(claudeStep)!!
        assertEquals("Which database?", a.title)
        assertEquals(listOf("agent", "next"), a.buttons.map { it.id })
        assertEquals("agent", a.cancelID)
        assertEquals("Relational", a.choices!!.choices[0].subtitle)
        assertEquals("Other", a.choices!!.other)
        assertNull(PresentationAsk.of(JsonObject(emptyMap())))
    }

    @Test fun radioAnswerMatchesSpec() {
        val d = AskDraft(PresentationAsk.of(claudeStep)!!)
        assertEquals(UiText.of(R.string.ask_pick_one), d.problem("next"))
        assertNull(d.answer("next"))
        d.toggle("1"); d.toggle("0") // радио: остаётся последний
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"next","selected":["0"]}""", d.answer("next").toString())
    }

    @Test fun otherReplacesRadioChoiceAndNeedsText() {
        val d = AskDraft(PresentationAsk.of(claudeStep)!!)
        d.toggle("0"); d.toggleOther()
        assertEquals(UiText.of(R.string.ask_type_own), d.problem("next"))
        d.text = "MySQL"
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"next","selected":[],"text":"MySQL"}""", d.answer("next").toString())
    }

    @Test fun multiKeepsHostOrderAndAddsOther() {
        val d = AskDraft(PresentationAsk.of(multi)!!)
        assertEquals(UiText.of(R.string.ask_pick_some), d.problem("send"))
        d.toggle("2"); d.toggle("0"); d.toggleOther(); d.text = "it's \"mine\""
        assertEquals("""{"id":"q1","owner":0,"button":"send","selected":["0","2"],"text":"it's \"mine\""}""", d.answer("send").toString())
        d.toggle("2") // повторное нажатие снимает
        assertEquals("""["0"]""", d.answer("send")!!["selected"].toString())
    }

    @Test fun inClaudeAlwaysAllowedAndCarriesButton() {
        // для question answer кнопка обязательна: «В Claude» уходит id кнопки отмены, без выбора
        val d = AskDraft(PresentationAsk.of(claudeStep)!!)
        assertNull(d.problem("agent"))
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"agent"}""", d.answer("agent").toString())
    }

    @Test fun inputForm() {
        val ask = PresentationAsk("C3", "Name?", buttons = listOf(AskButton("cancel", "Cancel"), AskButton("ok", "OK")), cancelID = "cancel", input = AskInput("line", "", "name"))
        val d = AskDraft(ask)
        d.text = "a\nb"
        assertNotNull(d.problem("ok"))
        d.text = "agdroid"
        assertEquals("""{"id":"C3","owner":0,"button":"ok","text":"agdroid"}""", d.answer("ok").toString())
    }

    @Test fun answerOutcomes() {
        assertEquals(AnswerOutcome.Accepted, AnswerOutcome.parse(0, "{\"ok\":true}\n"))
        assertEquals(AnswerOutcome.Ended, AnswerOutcome.parse(1, "{\"ok\":false,\"error\":\"question ended\"}"))
        assertEquals(AnswerOutcome.Misfit, AnswerOutcome.parse(1, "{\"ok\":false,\"error\":\"answer does not fit the question\"}"))
        assertTrue(AnswerOutcome.parse(null, "") is AnswerOutcome.Unknown)
        assertTrue(AnswerOutcome.parse(1, "garbage") is AnswerOutcome.Unknown)
    }

    @Test fun presenceAcceptedByOkOrOldHost() {
        assertTrue(presenceAccepted("{\"ok\":true}"))
        assertTrue(presenceAccepted("{\"ok\":false,\"error\":\"question.presence is not served by this agterm\"}"))
        assertTrue(presenceAccepted("{\"ok\":false,\"error\":\"invalid request: unknown command question.presence\"}"))
        assertFalse(presenceAccepted("{\"ok\":false,\"error\":\"no such pane\"}"))
        assertFalse(presenceAccepted(""))
    }
}
