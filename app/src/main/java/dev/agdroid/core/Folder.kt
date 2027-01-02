package dev.agdroid.core

import dev.agdroid.R
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

private val json = Json { ignoreUnknownKeys = true }
private fun JsonObjectBuilder.strings(key: String, all: Collection<String>) =
    put(key, json.encodeToJsonElement(ListSerializer(String.serializer()), all.sorted()))

/** Вопрос страницы файлов маку, у которого папка (agtermCore `FolderRequest`); [root] — открытая папка или другая рабочая копия. */
sealed interface FolderRequest {
    /** Что это за папка и откуда страница начинает; null — показанная последней. */
    data class Open(val root: String?) : FolderRequest
    /** [known] — версия списка на телефоне, [shown] — файл на экране: его отпечаток придёт вместе со списком. */
    data class List(val root: String, val open: Set<String>, val whole: Boolean, val ignored: Boolean, val known: Int?, val shown: String?) : FolderRequest
    data class Find(val root: String, val path: String) : FolderRequest
    data class File(val root: String, val path: String, val showsDiff: Boolean) : FolderRequest
    /** Версия файла, которую показать в проверке папки; [Keeps] — только какие версии нужны странице. */
    data class Copy(val path: String, val reading: ReviewReading) : FolderRequest
    data class Keeps(val reading: ReviewReading) : FolderRequest

    fun json(): String = buildJsonObject {
        when (val r = this@FolderRequest) {
            is Open -> putJsonObject("open") { r.root?.let { put("root", it) } }
            is List -> putJsonObject("list") {
                r.known?.let { put("known", it) }
                put("root", r.root)
                putJsonObject("scope") { put("ignored", r.ignored); strings("open", r.open); put("whole", r.whole) }
                r.shown?.let { put("shown", it) }
            }
            is Find -> putJsonObject("find") { put("path", r.path); put("root", r.root) }
            is File -> putJsonObject("file") { put("path", r.path); put("root", r.root); put("showsDiff", r.showsDiff) }
            is Copy -> putJsonObject("copy") { put("path", r.path); put("_1", r.reading.json()) }
            is Keeps -> putJsonObject("keeps") { put("_0", r.reading.json()) }
        }
    }.toString()
}

/**
 * Какие версии файлов нужны странице проверки папки (agtermCore `ReviewReading`); более позднее чтение заменяет прежнее.
 * [pending] — версии заметок, которых ведущий ещё не взял, [editing] — версия под открытым редактором.
 */
data class ReviewReading(val number: Int, val kept: Set<Int>, val pending: Set<Int> = emptySet(), val editing: Int? = null) {
    fun json(): JsonObject = buildJsonObject {
        editing?.let { put("editing", it) }
        fun numbers(key: String, all: Set<Int>) = put(key, json.encodeToJsonElement(ListSerializer(Int.serializer()), all.sorted()))
        numbers("kept", kept + pending + setOfNotNull(editing))
        put("number", number)
        numbers("pending", pending)
    }
}

/** Ответ на [FolderRequest] (agtermCore `FolderAnswer`). */
sealed interface FolderAnswer {
    data class Opened(val root: String, val isGit: Boolean, val worktrees: List<FileListing.Worktree>, val start: Start) : FolderAnswer
    /** [listing] null — версия на телефоне ещё верна. */
    data class Listed(val version: Int, val listing: FileListing?, val stamp: JsonObject?) : FolderAnswer
    data class Found(val entry: FileListing.Entry?) : FolderAnswer
    /** [path] null — папка этот файл показать не может. [entry] и [base] — из чего сделаны [changes]. */
    data class File(val path: String?, val stamp: JsonObject?, val changes: Changes?, val entry: FileListing.Entry?, val base: FileListing.Base?) : FolderAnswer
    /**
     * Версия файла в проверке папки: [content] — где у мака лежит её текст. [isCopy] — на ней есть карточка или заметка, и
     * проверка показывает её, что бы ни было в файле. [problem] — показать нечего, [refusal] — почему на ней нет места заметке.
     */
    data class Copied(val path: String, val version: Int, val content: String, val problem: String?, val isCopy: Boolean, val refusal: String?, val stamp: JsonObject?) : FolderAnswer
    data class Kept(val refusal: String?) : FolderAnswer
    data class Failed(val reason: UiText) : FolderAnswer

    /** Что файл изменил: патч git, если есть строки, и чего они не говорят — или почему их нет. */
    data class Changes(val patch: String?, val notes: List<UiText>)

    /** Откуда страница начинает: [state] — где она была до обрыва или переноса на другой экран, иначе [place] — где её оставили. */
    data class Start(val place: Place, val folder: String?, val state: FolderState?, val text: TextSeed?)
    @Serializable data class Place(val open: Set<String> = emptySet(), val selected: String? = null, val ignored: Boolean = false)

    companion object {
        /** null — ответ, которого телефон не понимает. */
        fun parse(text: String): FolderAnswer? = runCatching {
            val (name, value) = json.parseToJsonElement(text).jsonObject.entries.single()
            val body = value.jsonObject
            fun <T> JsonObject.at(key: String, read: (JsonElement) -> T): T? = this[key]?.takeIf { it !is JsonNull }?.let(read)
            when (name) {
                "opened" -> body.getValue("_0").jsonObject.let { o ->
                    val start = o.at("start") { it.jsonObject } ?: JsonObject(emptyMap())
                    Opened((o.getValue("root") as JsonPrimitive).content, (o.getValue("isGit") as JsonPrimitive).content.toBoolean(),
                        o.at("worktrees") { json.decodeFromJsonElement<List<FileListing.Worktree>>(it) }.orEmpty(),
                        Start(start.at("place") { json.decodeFromJsonElement<Place>(it) } ?: Place(), start.at("folder") { (it as JsonPrimitive).content },
                            start.at("state") { json.decodeFromJsonElement<FolderState>(it) }, start.at("text") { TextSeed.of(it.jsonObject) }))
                }
                "listed" -> Listed((body.getValue("version") as JsonPrimitive).content.toInt(), body.at("listing") { json.decodeFromJsonElement<FileListing>(it) },
                    body.at("stamp") { it.jsonObject })
                "found" -> Found(body.at("_0") { json.decodeFromJsonElement<FileListing.Entry>(it) })
                "file" -> body.getValue("_0").jsonObject.let { o ->
                    File(o.at("path") { (it as JsonPrimitive).contentOrNull }, o.at("stamp") { it.jsonObject },
                        o.at("changes") { c -> changes(c.jsonObject) }, o.at("entry") { json.decodeFromJsonElement<FileListing.Entry>(it) },
                        o.at("base") { json.decodeFromJsonElement<FileListing.Base>(it) })
                }
                "copied" -> body.getValue("_0").jsonObject.let { o ->
                    val file = o.getValue("file").jsonObject
                    fun JsonObject.text(key: String) = at(key) { (it as JsonPrimitive).contentOrNull }
                    Copied(file.text("path")!!, file.text("version")!!.toInt(), file.text("content")!!, file.text("problem"), o.text("isCopy").toBoolean(), o.text("refusal"), o.at("stamp") { it.jsonObject })
                }
                "kept" -> Kept(body.at("refusal") { (it as JsonPrimitive).contentOrNull })
                "failed" -> Failed(UiText.raw((body.getValue("_0") as JsonPrimitive).content))
                else -> null
            }
        }.getOrNull()

        private fun changes(o: JsonObject): Changes {
            val patch = (o["patch"] as? JsonPrimitive)?.contentOrNull?.let { Base64.getDecoder().decode(it).toString(Charsets.UTF_8) }
            return patch?.let(::changes) ?: Changes(null, (o["note"] as? JsonPrimitive)?.contentOrNull?.let { listOf(NOTES[it]?.let { id -> UiText.of(id) } ?: UiText.raw(it)) }.orEmpty())
        }

        private val NOTES = mapOf("no changes" to R.string.files_no_changes, "ignored by git" to R.string.files_ignored,
            "git could not compare it" to R.string.files_not_compared, "too large to compare" to R.string.files_too_large)

        /** Патч называет и то, чего строками не показать: новый файл, переименование, двоичный (agterm `FileChanges.init`). */
        internal fun changes(patch: String): Changes {
            // цвета и переводы строк страница убирает так же ([DiffPage]): номера строк должны совпасть
            val text = DiffPage.stripEscapes(patch.replace("\r\n", "\n").replace('\r', '\n'))
            val files = ReviewDiff(ReviewPatch(text)).files
            // файл, ставший ссылкой, или наоборот, git печатает удалённым и новым
            val kinds = if (files.size > 1) listOf(R.string.files_type_changed) else files.mapNotNull {
                when (it.status) { ReviewDiff.Status.ADDED -> R.string.files_new; ReviewDiff.Status.DELETED -> R.string.files_deleted; else -> null }
            }
            val notes = kinds.map { UiText.of(it) } + files.flatMap { it.facts }
            return Changes(text.takeIf { files.any { f -> f.lines.isNotEmpty() } }, if (files.isEmpty()) listOf(UiText.of(R.string.files_no_changes)) else notes)
        }
    }
}

/** Что страница файлов показывает (agtermCore `FolderState`): мак держит это у страницы и возвращает её на то же место. */
@Serializable
data class FolderState(
    val root: String, val open: Set<String> = emptySet(), val selected: String? = null, val kind: FileListing.Kind? = null,
    val narrowed: String? = null, val ignored: Boolean = false,
    /** Переключатель «Diff»; [showsChanges] — на экране правда изменения: файл без них показан сам. */
    val diff: Boolean = false, val shown: String? = null, val showsChanges: Boolean = false, val base: String? = null, val error: String? = null,
) {
    /** Для отчёта маку: открытые папки ограничены, чтобы кадр влез. */
    fun json(): JsonObject = buildJsonObject {
        base?.let { put("base", it) }
        put("diff", diff)
        error?.let { put("error", it.take(1024)) }
        put("ignored", ignored)
        kind?.let { put("kind", json.encodeToJsonElement(FileListing.Kind.serializer(), it)) }
        narrowed?.let { put("narrowed", it) }
        strings("open", within(MAX_OPEN_BYTES))
        put("root", root)
        selected?.let { put("selected", it) }
        shown?.let { put("shown", it) }
        put("showsChanges", showsChanges)
    }

    /** Открытые папки для запроса списка: он едет в base64 одной строкой. */
    val listed: Set<String> get() = within(MAX_LISTED_BYTES)

    // первыми идут папки, без которых странице не обойтись
    private fun within(limit: Int): Set<String> {
        fun size(folder: String) = folder.toByteArray().sumOf { b -> (when { b in 0..0x1F -> 6; b.toInt().toChar() in "/\"\\" -> 2; else -> 1 }).toInt() } + 3
        if (open.sumOf(::size) <= limit) return open
        val first = listOfNotNull(selected, shown, narrowed).flatMapTo(HashSet()) { FileTree.parents(it) + it }.intersect(open)
        var left = limit
        return (first.sorted() + (open - first).sorted()).takeWhile { left -= size(it); left >= 0 }.toSet()
    }

    // не private: сериализатор берётся через companion, и закрытый роняет разбор ответа
    companion object { private const val MAX_OPEN_BYTES = 32 * 1024; private const val MAX_LISTED_BYTES = 160 * 1024 }
}

/** Что человек сделал с прошлого отчёта (`FilePlaces.Change`): мак запоминает место репозитория только по этому. */
data class FolderChange(val opened: Set<String> = emptySet(), val closed: Set<String> = emptySet(), val selected: String? = null, val ignored: Boolean? = null) {
    fun then(later: FolderChange) = FolderChange(opened - later.closed + later.opened, closed - later.opened + later.closed, later.selected ?: selected, later.ignored ?: ignored)

    fun json(): JsonObject = buildJsonObject {
        strings("closed", closed)
        ignored?.let { put("ignored", it) }
        strings("opened", opened)
        selected?.let { put("selected", it) }
    }
}
