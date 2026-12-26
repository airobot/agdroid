package dev.agdroid.core

import dev.agdroid.R
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Карточка вопроса agterm (`PresentationAsk`, docs/protocol/02 §2.7). Для вопроса Claude — один шаг AskUserQuestion. */
@Serializable
data class PresentationAsk(
    val id: String,
    val title: String,
    val message: String? = null,
    val buttons: List<AskButton> = emptyList(),
    val defaultID: String? = null,
    val destructiveID: String? = null,
    val cancelID: String? = null,
    val pane: JsonElement? = null,
    val owner: Int = 0,
    val input: AskInput? = null,
    val choices: AskChoices? = null,
    val offer: Int? = null,
    val remaining: Double? = null,
) {
    val formInput: AskForm.Input? get() = input?.let { AskForm.Input(it.mode == "multiline", it.value, it.placeholder) }
    val formChoices: AskForm.Choices? get() = choices?.let { c ->
        AskForm.Choices(c.choices.map { AskForm.Choice(it.id, it.label, it.subtitle) }, c.multiple, c.checked, c.other)
    }

    fun draft(): FormDraft = FormDraft.of(formInput, formChoices)

    /**
     * Сборка `PresentationAskAnswer` для `question answer` (docs/protocol/02 §3.3, §2.7; iOS `QuestionSheet.press`).
     * В отличие от `ask.resolve`, кнопка обязательна: при отмене ставится `cancelID` без `text` и `selected`.
     * Возвращает null, если ответ не подходит по правилам формы или срок вопроса [expires] уже истёк.
     */
    fun answer(button: String, draft: FormDraft, expires: Double? = null, nowMs: Long = 0L): JsonObject? {
        if (isQuestionExpired(expires, nowMs)) return null
        val ans = AskForm.validate(buttons.map { it.id }, cancelID, formInput, formChoices, button, draft) ?: return null
        val resolvedButton = ans.button ?: cancelID ?: return null
        return buildJsonObject {
            put("id", id)
            put("owner", owner)
            offer?.let { put("offer", it) }
            put("button", resolvedButton)
            if (ans.button == null) return@buildJsonObject
            ans.selected?.let { sel -> putJsonArray("selected") { sel.forEach { add(JsonPrimitive(it)) } } }
            ans.text?.let { put("text", it) }
        }
    }

    companion object {
        fun of(json: JsonObject): PresentationAsk? = runCatching { catalogJson.decodeFromJsonElement<PresentationAsk>(json) }.getOrNull()
    }
}

/** Истёк ли абсолютный срок вопроса [expires] (unix-секунды) к моменту [nowMs]. */
fun isQuestionExpired(expires: Double?, nowMs: Long): Boolean =
    expires != null && expires.isFinite() && nowMs.toDouble() >= expires * 1000.0

@Serializable data class AskButton(val id: String, val label: String, val hotkey: String? = null)
@Serializable data class AskChoice(val id: String, val label: String, val subtitle: String? = null)
@Serializable data class AskChoices(val choices: List<AskChoice> = emptyList(), val multiple: Boolean = false, val checked: List<String> = emptyList(), val other: String? = null)
@Serializable data class AskInput(val mode: String = "line", val value: String = "", val placeholder: String? = null)

/** Итог `agtermctl question answer` (последняя строка stdout, docs/protocol/02 §3.3 п.4). */
sealed interface AnswerOutcome {
    data object Accepted : AnswerOutcome
    /** Вопрос уже не ждёт: ответили в терминале, вернули Claude или истёк срок. */
    data object Ended : AnswerOutcome
    data object Misfit : AnswerOutcome
    data class Unknown(val reason: UiText) : AnswerOutcome

    companion object {
        fun parse(status: Int?, stdout: String): AnswerOutcome {
            val last = stdout.lines().lastOrNull { it.isNotBlank() }
            val obj = last?.let { runCatching { catalogJson.parseToJsonElement(it) as JsonObject }.getOrNull() }
                ?: return Unknown(UiText.of(if (status == null) R.string.mac_no_answer else R.string.mac_bad_answer))
            if ((obj["ok"] as? JsonPrimitive)?.content == "true") return Accepted
            val error = (obj["error"] as? JsonPrimitive)?.content.orEmpty()
            return when {
                error.contains("question ended") -> Ended
                error.contains("does not fit") -> Misfit
                else -> Unknown(if (error.isBlank()) UiText.of(R.string.mac_error) else UiText.raw(error))
            }
        }
    }
}

/** Принял ли мак `question presence` (старый agterm без этой команды тоже считается «принял», §3.4). */
fun presenceAccepted(stdout: String): Boolean {
    val last = stdout.lines().lastOrNull { it.isNotBlank() } ?: return false
    if (last.contains("\"ok\":true")) return true
    return last.contains("question.presence is not served by this agterm") ||
        (last.contains("invalid request") && last.contains("question.presence"))
}
