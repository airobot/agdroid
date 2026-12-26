package dev.agdroid.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Карточка удержанного вопроса и ответ на неё (docs/protocol/02 §2.7, §3.3), правила общие с `FormDraft`. */
class AskTest {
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

    @Test fun radioPreselectsFirstAndSwitchesPick() {
        val a = PresentationAsk.of(claudeStep)!!
        var d = a.draft()
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"next","selected":["0"]}""", a.answer("next", d).toString())
        d = d.toggle(1)
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"next","selected":["1"]}""", a.answer("next", d).toString())
    }

    @Test fun radioOtherAutoSelectsAndRestoresPreviousPick() {
        val a = PresentationAsk.of(claudeStep)!!
        var d = a.draft().toggle(1)
        assertEquals(d, d.toggle(2)) // пустая строка «Другое» не выбирается кликом по отметке
        d = d.withText("MySQL")
        assertTrue(d.otherSelected)
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"next","selected":[],"text":"MySQL"}""", a.answer("next", d).toString())
        d = d.withText("   ") // очистка возвращает прежний выбор радио
        assertFalse(d.otherSelected)
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"next","selected":["1"]}""", a.answer("next", d).toString())
    }

    @Test fun multiAllowsEmptySelectionKeepsHostOrderAndAddsOther() {
        val a = PresentationAsk.of(multi)!!
        var d = a.draft()
        // пустой выбор в multiple разрешён и уходит явным "selected":[]
        assertEquals("""{"id":"q1","owner":0,"button":"send","selected":[]}""", a.answer("send", d).toString())
        d = d.toggle(2).toggle(0).withText("it's \"mine\"")
        assertEquals("""{"id":"q1","owner":0,"button":"send","selected":["0","2"],"text":"it's \"mine\""}""", a.answer("send", d).toString())
        d = d.toggle(3) // снятие отметки «Другое» убирает text, не стирая поле
        assertEquals("""{"id":"q1","owner":0,"button":"send","selected":["0","2"]}""", a.answer("send", d).toString())
        d = d.toggle(2)
        assertEquals("""["0"]""", a.answer("send", d)!!["selected"].toString())
    }

    @Test fun cancelCarriesCancelIdWithoutTextOrSelected() {
        // для question answer кнопка обязательна: уходит cancelID, без text/selected, даже если черновик невалиден
        val a = PresentationAsk.of(claudeStep)!!
        val bad = a.draft().withText("bad\u0007")
        assertNull(a.answer("next", bad))
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"agent"}""", a.answer("agent", bad).toString())

        val m = PresentationAsk.of(multi)!!
        val picked = m.draft().toggle(0).withText("extra")
        assertEquals("""{"id":"q1","owner":0,"button":"agent"}""", m.answer("agent", picked).toString())
    }

    @Test fun inputAndOtherEnforceControlsAndMultibyteByteLimit() {
        val line = PresentationAsk("C3", "Name?", buttons = listOf(AskButton("cancel", "Cancel"), AskButton("ok", "OK")), cancelID = "cancel", input = AskInput("line", "", "name"))
        assertNull(line.answer("ok", line.draft().withText("a\nb")))
        assertNull(line.answer("ok", line.draft().withText("a\tb")))
        assertNull(line.answer("ok", line.draft().withText("a\u007fb")))
        assertEquals("""{"id":"C3","owner":0,"button":"ok","text":"agdroid"}""", line.answer("ok", line.draft().withText("agdroid")).toString())

        val multiLine = line.copy(input = AskInput("multiline", "", null))
        assertEquals("a\nb\tc", (multiLine.answer("ok", multiLine.draft().withText("a\nb\tc"))!!["text"] as JsonPrimitive).content)
        assertNull(multiLine.answer("ok", multiLine.draft().withText("a\rb")))
        assertNull(multiLine.answer("ok", multiLine.draft().withText("a\u0007b")))
        assertNull(multiLine.answer("ok", multiLine.draft().withText("a\u007fb")))

        val choices = PresentationAsk.of(claudeStep)!!
        assertNull(choices.answer("next", choices.draft().withText("x\ny")))
        assertNull(choices.answer("next", choices.draft().withText("x\u007fy")))

        // граница 65 536 байт UTF-8 на многобайтных символах и суррогатной паре
        val cyr = multiLine.draft().withText("я".repeat(40_000))
        assertEquals(32_768, cyr.text.length)
        assertEquals(AskForm.MAX_TEXT_BYTES, cyr.text.toByteArray().size)

        val emojiOverflow = choices.draft().withText("a".repeat(65_534) + "😀")
        assertEquals("a".repeat(65_534), emojiOverflow.text)
        assertEquals(65_534, emojiOverflow.text.toByteArray().size)

        val emojiExact = choices.draft().withText("a".repeat(65_532) + "😀")
        assertEquals(65_536, emojiExact.text.toByteArray().size)
        assertTrue(emojiExact.text.endsWith("😀"))

        // комбинированный символ (графема) обрезается целиком, не оставляя голую «e»
        val combiningOverflow = choices.draft().withText("a".repeat(65_535) + "e\u0301")
        assertEquals("a".repeat(65_535), combiningOverflow.text)
        assertEquals(65_535, combiningOverflow.text.toByteArray().size)

        val combiningExact = choices.draft().withText("a".repeat(65_533) + "e\u0301")
        assertEquals(65_536, combiningExact.text.toByteArray().size)
        assertTrue(combiningExact.text.endsWith("e\u0301"))
    }

    @Test fun expiresRefusesSubmitAndCancelLocally() {
        val a = PresentationAsk.of(claudeStep)!!
        val d = a.draft()
        assertFalse(isQuestionExpired(100.0, 99_999L))
        assertTrue(isQuestionExpired(100.0, 100_000L))
        assertFalse(isQuestionExpired(null, Long.MAX_VALUE))
        assertEquals("""{"id":"A1B2","owner":2,"offer":5,"button":"next","selected":["0"]}""", a.answer("next", d, expires = 100.0, nowMs = 99_999L).toString())
        assertNull(a.answer("next", d, expires = 100.0, nowMs = 100_000L))
        assertNull(a.answer("agent", d, expires = 100.0, nowMs = 100_000L))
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
