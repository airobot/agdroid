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
    companion object {
        fun of(json: JsonObject): PresentationAsk? = runCatching { catalogJson.decodeFromJsonElement<PresentationAsk>(json) }.getOrNull()
    }
}

@Serializable data class AskButton(val id: String, val label: String, val hotkey: String? = null)
@Serializable data class AskChoice(val id: String, val label: String, val subtitle: String? = null)
@Serializable data class AskChoices(val choices: List<AskChoice> = emptyList(), val multiple: Boolean = false, val checked: List<String> = emptyList(), val other: String? = null)
@Serializable data class AskInput(val mode: String = "line", val value: String = "", val placeholder: String? = null)

/**
 * Черновик ответа на карточку и сборка `PresentationAskAnswer` для `question answer` (docs/protocol/02 §3.3, §2.7).
 * Для удержанного вопроса кнопка обязательна всегда: «В Claude» (cancelID) уходит как обычная кнопка.
 */
class AskDraft(val ask: PresentationAsk) {
    val selected = linkedSetOf<String>().apply { addAll(ask.choices?.checked.orEmpty()) }
    var otherOn = false
    var text = ask.input?.value ?: ""

    fun toggle(id: String) {
        val c = ask.choices ?: return
        if (c.multiple) { if (!selected.remove(id)) selected += id }
        else { selected.clear(); selected += id; otherOn = false }
    }

    fun toggleOther() {
        val c = ask.choices ?: return
        if (c.other == null) return
        if (c.multiple) otherOn = !otherOn else { selected.clear(); otherOn = true }
    }

    /** Почему кнопку нельзя нажать; null — можно. Кнопка отмены доступна всегда. */
    fun problem(button: String): UiText? {
        if (button == ask.cancelID) return null
        val c = ask.choices
        if (c != null) {
            val picked = selected.size + (if (otherOn) 1 else 0)
            if (otherOn && text.isBlank()) return UiText.of(R.string.ask_type_own)
            if (picked == 0) return UiText.of(if (c.multiple) R.string.ask_pick_some else R.string.ask_pick_one)
            if (!c.multiple && picked != 1) return UiText.of(R.string.ask_only_one)
        }
        val i = ask.input
        if (i != null && i.mode == "line" && text.any { it.isISOControl() }) return UiText.of(R.string.ask_no_newlines)
        if (i != null && text.toByteArray().size > 65536) return UiText.of(R.string.ask_too_long)
        return null
    }

    /** JSON ответа; null, если ответ не годится ([problem]). */
    fun answer(button: String): JsonObject? {
        if (problem(button) != null) return null
        return buildJsonObject {
            put("id", ask.id)
            put("owner", ask.owner)
            ask.offer?.let { put("offer", it) }
            put("button", button)
            if (button == ask.cancelID) return@buildJsonObject
            ask.choices?.let { c ->
                // id в порядке хоста, не в порядке нажатий
                putJsonArray("selected") { c.choices.filter { it.id in selected }.forEach { add(JsonPrimitive(it.id)) } }
                if (otherOn && text.isNotBlank()) put("text", text)
            }
            if (ask.input != null) put("text", text)
        }
    }
}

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
