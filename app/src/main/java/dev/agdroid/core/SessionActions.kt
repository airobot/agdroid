package dev.agdroid.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Действия с сессиями из списка, как в iOS (agterm ios/App/Sessions/SessionAction.swift, #1272): аргументы `agtermctl`
 * и разбор ответа. На маке сессия создаётся без смены выбора (`--no-select`) в окне каталога.
 */
sealed interface SessionAction {
    data class Duplicate(val id: String, val cwd: String) : SessionAction
    data class CompanionOf(val parent: String) : SessionAction
    data class New(val workspace: String) : SessionAction
    /** В папке с этим именем; мак создаёт её, если такой нет. */
    data class NewWorkspace(val name: String) : SessionAction

    fun arguments(window: String?): List<String> = when (this) {
        is Duplicate -> listOf("session", "new", "--after", id) + optionArgument("--cwd", cwd)
        is CompanionOf -> listOf("session", "new", "--parent", parent)
        is New -> listOf("session", "new", "--workspace", workspace)
        is NewWorkspace -> listOf("session", "new", "--create-workspace") + optionArgument("--workspace-name", name)
    } + (window?.takeIf { it.isNotEmpty() }?.let { listOf("--window", it, "--no-select") } ?: emptyList())

    companion object {
        /** Закрыть `id` ровно с этими компаньонами: если группа уже другая, мак откажет. */
        fun closeArguments(id: String, catalog: String, companions: List<String>) =
            listOf("session", "close", "--target", id, "--window", catalog) + optionArgument("--expect-companions", companions.joinToString(","))

        /** Флаг сессии из меню строки (iOS SessionAction.flagArguments): пункт меню переключает то, что показано. */
        fun flagArguments(session: CatalogSession, window: String?) =
            listOf("session", "flag", if (session.flagged == true) "off" else "on", "--target", session.id) +
                (window?.takeIf { it.isNotEmpty() }?.let { listOf("--window", it) } ?: emptyList())

        /** `reload` или `close` панели окна, пока она та же страница: замену на маке телефон не тронет (iOS `panelArguments`). */
        fun panelArguments(verb: String, window: String, page: String) =
            listOf("sidebar", "panel", verb, "--window", window, "--page", page)

        fun renameArguments(id: String, window: String?) =
            listOf("session", "rename", "--target", id) + (window?.takeIf { it.isNotEmpty() }?.let { listOf("--window", it) } ?: emptyList())

        /**
         * Оригинал картинки страницей-картинкой на панели, которую ведёт телефон (docs/protocol/04: `overlay open --image`);
         * мак сам проверяет, что файл — картинка, и отдаёт её телефону. [side] — `primary`/`split` в разделённой сессии.
         */
        fun imageArguments(id: String, window: String?, side: String?, path: String) =
            listOf("session", "overlay", "open", "--target", id) + (window?.takeIf { it.isNotEmpty() }?.let { listOf("--window", it) } ?: emptyList()) +
                (side?.let { listOf("--pane", it) } ?: emptyList()) + optionArgument("--image", path)

        /** `--pane-id` только для разделённой сессии: одиночная работает и со старым маком. */
        fun runArguments(id: String, window: String, pane: String?) =
            listOf("keymap", "run", "--target", id, "--window", window) + (pane?.let { listOf("--pane-id", it) } ?: emptyList())

        /**
         * Флаг со значением одним словом (`--flag=value`): ArgumentParser читает следующее слово с `-` как опцию.
         * Пустое значение — отдельным словом, `--flag=` он считает пропущенным (iOS `RemoteSession.optionArgument`).
         */
        fun optionArgument(flag: String, value: String) = if (value.isEmpty()) listOf(flag, value) else listOf("$flag=$value")

        /** Команда для ssh: аргументы и `--json`, затем операнды после `--`, чтобы имя с `-` не стало опцией. */
        fun command(arguments: List<String>, operands: List<String> = emptyList()): String =
            (arguments + "--json" + (if (operands.isEmpty()) emptyList() else listOf("--") + operands)).joinToString(" ") { Remote.shQuote(it) }

        /** Компаньоны `id` в каталоге окна: закрываются вместе с ним. */
        fun companions(snapshot: CatalogSnapshot, id: String): List<CatalogSession> =
            snapshot.workspaces.flatMap { it.sessions }.filter { it.parent?.equals(id, ignoreCase = true) == true }
    }
}

/** Ответ мака на действие. Без ответа не повторяем: мак мог уже всё сделать. */
sealed interface ActionReply {
    data class Ok(val result: JsonObject?) : ActionReply {
        val id: String? get() = (result?.get("id") as? JsonPrimitive)?.content
    }
    data class Refused(val reason: UiText) : ActionReply
    data object TooOld : ActionReply
    data object Unanswered : ActionReply

    companion object {
        /** Команды, которых нет в старом маке: их отказ значит «обновите agterm» (iOS `refusesUnknown`). */
        private val newer = listOf("keymap.run.pane", "session.close.checked", "session.snooze", "session.unsnooze")

        fun parse(status: Int?, stdout: String): ActionReply {
            // старый agtermctl не знает флага и выходит с 64, ничего не напечатав
            if (status == 64 && stdout.isBlank()) return TooOld
            val line = stdout.lineSequence().lastOrNull { it.isNotBlank() } ?: return Unanswered
            val response = runCatching { catalogJson.parseToJsonElement(line).jsonObject }.getOrNull() ?: return Unanswered
            if ((response["ok"] as? JsonPrimitive)?.content == "true") return Ok(response["result"] as? JsonObject)
            val error = (response["error"] as? JsonPrimitive)?.content.orEmpty()
            if (error.startsWith("invalid request:") && newer.any { error.contains(it) }) return TooOld
            return Refused(if (error.isEmpty()) UiText.of(dev.agdroid.R.string.action_refused) else UiText.raw(error))
        }

        /** Имена своих команд мака из ответа `keymap list`. */
        fun commandNames(result: JsonObject?): List<String> =
            ((result?.get("keymap") as? JsonObject)?.get("commands") as? JsonArray).orEmpty()
                .mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.content }
    }
}
