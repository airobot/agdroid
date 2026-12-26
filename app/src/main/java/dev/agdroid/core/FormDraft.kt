package dev.agdroid.core

/**
 * Форма вопроса `agtermctl ask` и черновик ответа — как в iOS (agtermCore `AskDraft`, `PendingAsk.validatedAnswer`,
 * docs/protocol/02 §2.7): поле ввода или список выбора со строкой «Другое»; ответ проверяется по правилам хоста.
 */
object AskForm {
    const val MAX_TEXT_BYTES = 65_536

    data class Input(val multiline: Boolean, val value: String, val placeholder: String?)
    data class Choice(val id: String, val label: String, val subtitle: String?)
    data class Choices(val items: List<Choice>, val multiple: Boolean, val checked: List<String>, val other: String?)

    /** Ответ для `ask.resolve`: [button] null — escape (кнопка cancelID). */
    data class Answer(val button: String?, val text: String? = null, val selected: List<String>? = null)

    /** C0 и DEL запрещены; в многострочном поле можно `\n` и `\t`. */
    fun hasForbiddenControls(text: String, multiline: Boolean) = text.any { c ->
        (c.code < 0x20 || c.code == 0x7f) && (!multiline || (c != '\n' && c != '\t'))
    }

    fun isBlank(text: String) = text.all { it.isWhitespace() }

    /** Обрезать по границе графемы (как Swift `Character` в `AskInputForm.clamped`), чтобы влезло в [MAX_TEXT_BYTES] байт UTF-8. */
    fun clamped(text: String): String {
        if (text.toByteArray().size <= MAX_TEXT_BYTES) return text
        val breaks = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
        breaks.setText(text)
        var bytes = 0
        var start = breaks.first()
        var end = breaks.next()
        while (end != java.text.BreakIterator.DONE) {
            val step = utf8Length(text, start, end)
            if (bytes + step > MAX_TEXT_BYTES) break
            bytes += step
            start = end
            end = breaks.next()
        }
        return text.substring(0, start)
    }

    private fun utf8Length(text: String, start: Int, end: Int): Int {
        var bytes = 0
        var i = start
        while (i < end) {
            val cp = text.codePointAt(i)
            bytes += when {
                cp <= 0x7F -> 1
                cp <= 0x7FF -> 2
                cp <= 0xFFFF -> if (cp in 0xD800..0xDFFF) 1 else 3
                else -> 4
            }
            i += Character.charCount(cp)
        }
        return bytes
    }

    /**
     * Проверить ответ кнопкой [button] по правилам хоста (`PendingAsk.validatedAnswer`, 02 §2.7).
     * Кнопка отмены возвращает `Answer(null)` (escape без полезной нагрузки); null — хост ответ не примет.
     */
    fun validate(
        buttons: List<String>,
        cancelId: String?,
        input: Input?,
        choices: Choices?,
        button: String,
        draft: FormDraft,
    ): Answer? {
        if (button !in buttons) return null
        if (button == cancelId) return Answer(null)
        input?.let { f ->
            val t = draft.text
            if (t.toByteArray().size > MAX_TEXT_BYTES || hasForbiddenControls(t, f.multiline)) return null
            return Answer(button, text = t)
        }
        choices?.let { list ->
            val t = draft.otherText
            if (t != null && (list.other == null || isBlank(t) || t.toByteArray().size > MAX_TEXT_BYTES || hasForbiddenControls(t, false))) return null
            val sel = draft.selected
            val picks = sel.size + (if (t == null) 0 else 1)
            if (!list.multiple && picks != 1) return null
            return Answer(button, text = t, selected = sel)
        }
        return Answer(button)
    }
}

/**
 * Черновик ответа. Текст строки «Другое»: непустой выбирает строку, пустой снимает (у радио возвращается прежний выбор).
 * Неизменяемый: каждое действие возвращает новый черновик (удобно для Compose-состояния).
 */
data class FormDraft(
    val text: String,
    val checked: Set<String>,
    val otherSelected: Boolean,
    private val ids: List<String>,
    private val multiple: Boolean,
    private val hasOther: Boolean,
    private val previousPick: String? = null,
) {
    companion object {
        fun of(input: AskForm.Input?, choices: AskForm.Choices?): FormDraft = when {
            input != null -> FormDraft(AskForm.clamped(input.value), emptySet(), false, emptyList(), false, false)
            choices != null -> {
                val ids = choices.items.map { it.id }
                val checked = if (choices.multiple) choices.checked.toSet() else listOfNotNull(choices.checked.firstOrNull() ?: ids.firstOrNull()).toSet()
                FormDraft("", checked, false, ids, choices.multiple, choices.other != null)
            }
            else -> FormDraft("", emptySet(), false, emptyList(), false, false)
        }
    }

    /** Выбранные id в порядке хоста. */
    val selected: List<String> get() = ids.filter { it in checked }
    val otherEnabled: Boolean get() = hasOther && !AskForm.isBlank(text)
    val otherText: String? get() = if (otherSelected && otherEnabled) text else null

    fun withText(value: String): FormDraft {
        val d = copy(text = AskForm.clamped(value))
        if (!hasOther) return d
        return if (AskForm.isBlank(d.text)) d.unselectOther() else d.selectOther()
    }

    /** Нажатие на пункт [index]; индекс после всех пунктов — строка «Другое». */
    fun toggle(index: Int): FormDraft {
        if (hasOther && index == ids.size) {
            if (!otherEnabled) return this
            return if (multiple && otherSelected) copy(otherSelected = false) else selectOther()
        }
        val id = ids.getOrNull(index) ?: return this
        if (!multiple) return copy(checked = setOf(id), otherSelected = false, previousPick = null)
        return copy(checked = if (id in checked) checked - id else checked + id)
    }

    private fun selectOther(): FormDraft {
        if (otherSelected) return this
        if (multiple) return copy(otherSelected = true)
        return copy(otherSelected = true, previousPick = checked.firstOrNull(), checked = emptySet())
    }

    private fun unselectOther(): FormDraft {
        if (!otherSelected) return this
        if (multiple) return copy(otherSelected = false)
        return copy(otherSelected = false, checked = listOfNotNull(previousPick ?: ids.firstOrNull()).toSet(), previousPick = null)
    }
}

/** Ответ кнопкой [button] по черновику; null — хост такой ответ не примет (кнопка неактивна). */
fun Presentation.Ask.answer(button: String, draft: FormDraft): AskForm.Answer? =
    AskForm.validate(buttons.map { it.id }, cancelId, input, choices, button, draft)
