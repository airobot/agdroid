package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Черновик ответа и проверка по правилам хоста — как iOS `AskDraft` и `validatedAnswer` (02 §2.7). */
class FormDraftTest {
    private val radio = AskForm.Choices(listOf(AskForm.Choice("0", "Postgres", null), AskForm.Choice("1", "SQLite", null)), false, emptyList(), "Other")
    private val multi = radio.copy(multiple = true, checked = listOf("1"))
    private fun ask(input: AskForm.Input? = null, choices: AskForm.Choices? = null) = Presentation.Ask("A", 2, 5, "Q?", null,
        listOf(Presentation.Button("next", "Next"), Presentation.Button("agent", "In Claude")), "next", "agent", null, null, null, input, choices)

    @Test fun radioStartsOnFirstAndOtherTakesOverThenGivesBack() {
        var d = FormDraft.of(null, radio)
        assertEquals(listOf("0"), d.selected)
        d = d.toggle(1)
        assertEquals(listOf("1"), d.selected)
        d = d.withText("MySQL") // непустой текст выбирает «Другое», радио снимается
        assertTrue(d.otherSelected); assertEquals(emptyList<String>(), d.selected)
        assertEquals(AskForm.Answer("next", text = "MySQL", selected = emptyList()), ask(choices = radio).answer("next", d))
        d = d.withText("   ") // пустой — возвращает прежний выбор
        assertFalse(d.otherSelected); assertEquals(listOf("1"), d.selected)
        assertEquals(AskForm.Answer("next", text = null, selected = listOf("1")), ask(choices = radio).answer("next", d))
    }

    @Test fun otherMarkNeedsText() {
        val d = FormDraft.of(null, radio)
        assertEquals(d, d.toggle(2)) // строка «Другое» без текста не выбирается
    }

    @Test fun multipleKeepsHostOrderAndAddsOther() {
        var d = FormDraft.of(null, multi).toggle(0)
        assertEquals(listOf("0", "1"), d.selected) // порядок хоста, а не нажатий
        d = d.withText("Mongo")
        assertEquals(AskForm.Answer("next", text = "Mongo", selected = listOf("0", "1")), ask(choices = multi).answer("next", d))
        d = d.toggle(2) // в multiple отметка «Другое» снимается и без стирания текста
        assertNull(ask(choices = multi).answer("next", d)!!.text)
        d = d.toggle(0).toggle(1)
        assertEquals(AskForm.Answer("next", text = null, selected = emptyList()), ask(choices = multi).answer("next", d)) // пустой выбор в multiple допустим
    }

    @Test fun inputRules() {
        val line = ask(input = AskForm.Input(false, "", null))
        assertEquals(AskForm.Answer("next", text = ""), line.answer("next", FormDraft.of(line.input, null)))
        assertNull(line.answer("next", FormDraft.of(line.input, null).withText("a\nb"))) // в строке перевод строки нельзя
        val multiline = ask(input = AskForm.Input(true, "x", null))
        assertEquals("a\nb\tc", multiline.answer("next", FormDraft.of(multiline.input, null).withText("a\nb\tc"))!!.text)
        assertNull(multiline.answer("next", FormDraft.of(multiline.input, null).withText("a\u0007")))
        assertEquals("x", FormDraft.of(multiline.input, null).text) // начальное значение
    }

    @Test fun cancelIsEscapeAndUnknownButtonRefused() {
        val a = ask(input = AskForm.Input(false, "", null))
        assertEquals(AskForm.Answer(null), a.answer("agent", FormDraft.of(a.input, null).withText("a\nb"))) // отмена — всегда
        assertNull(a.answer("nope", FormDraft.of(a.input, null)))
    }

    @Test fun textIsClampedToByteLimit() {
        val d = FormDraft.of(AskForm.Input(true, "", null), null).withText("я".repeat(40_000)) // 80 000 байт
        assertTrue(d.text.toByteArray().size <= AskForm.MAX_TEXT_BYTES)
        assertEquals(32_768, d.text.length)

        val combining = FormDraft.of(AskForm.Input(true, "", null), null).withText("a".repeat(65_535) + "e\u0301")
        assertEquals("a".repeat(65_535), combining.text)
        assertEquals(65_535, combining.text.toByteArray().size)
    }
}
