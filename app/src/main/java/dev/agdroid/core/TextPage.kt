package dev.agdroid.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Лог-страница: последние [tail] строк, [follow] — сразу следить за концом (04 §3.3.1 `textLog`). */
data class TextLog(val tail: Int, val follow: Boolean)

/** Что показывает лог: строк, обрезана ли первая строка, ждём ли файл, бинарный ли он (`TextLogReport`). */
data class LogReport(val lines: Int = 0, val clipped: Boolean = false, val waiting: Boolean = false, val unreadable: Boolean = false)

/** Состояние текстовой страницы для мака (`PresentationTextState`, 04 §3.3.3). */
/** `textSeed` из `page.request`: с чем страница продолжает после переноса (как `AppStore.seeded` в iOS). */
data class TextSeed(val following: Boolean?, val query: String?, val wrap: Boolean, val revision: Int, val expand: Boolean = false) {
    /** Начальное состояние: слежение — только у лога, пустой запрос — нет поиска. */
    fun state(base: TextState): TextState = base.copy(
        following = if (base.following != null) following ?: base.following else null,
        query = query?.takeIf { it.isNotEmpty() }?.take(TextState.MAX_QUERY), wrap = wrap, revision = revision,
        expand = if (base.expand != null) expand else null,
    )

    companion object {
        fun of(o: kotlinx.serialization.json.JsonObject): TextSeed {
            fun p(k: String) = o[k] as? kotlinx.serialization.json.JsonPrimitive
            return TextSeed(p("following")?.let { if (it.isString) null else it.content.toBooleanStrictOrNull() },
                p("query")?.takeIf { it.isString }?.content,
                p("wrap")?.content?.toBooleanStrictOrNull() ?: false,
                p("revision")?.content?.toIntOrNull() ?: 0,
                p("expand")?.content?.toBooleanStrictOrNull() ?: false)
        }
    }
}

data class TextState(
    val following: Boolean? = null, val log: LogReport? = null, val query: String? = null, val revision: Int = 0,
    val matches: Int? = null, val current: Int? = null, val wrap: Boolean = false,
    /** Только у JSON Lines: разложены ли записи. */
    val expand: Boolean? = null,
    /** Только у diff: число изменений и текущее (с 1, 0 — не выбрано). */
    val changes: Changes? = null,
    /** Только у diff с файлами: файл, который сейчас показан. */
    val files: Files? = null,
) {
    data class Changes(val count: Int, val current: Int)
    data class Files(val count: Int, val current: Int, val path: String)

    fun json(): JsonObject = buildJsonObject {
        changes?.let { c -> putJsonObject("changes") { put("count", c.count); put("current", c.current) } }
        current?.let { put("current", it) }
        if (expand == true) put("expand", true)
        files?.let { f -> putJsonObject("files") { put("count", f.count); put("current", f.current); put("path", f.path.take(4096)) } }
        following?.let { put("following", it) }
        log?.let { l -> putJsonObject("log") { put("clipped", l.clipped); put("lines", l.lines); put("unreadable", l.unreadable); put("waiting", l.waiting) } }
        matches?.let { put("matches", it) }
        query?.let { put("query", it.take(MAX_QUERY)) }
        put("revision", revision)
        put("wrap", wrap)
    }

    companion object { const val MAX_QUERY = 16_384 }
}

object TextPage {
    const val MAX_BYTES = 4 shl 20
    const val DEFAULT_TAIL = 5_000

    /** `toggle` команды мака: on / off / toggle (нет — toggle). */
    fun isDiff(path: String) = ext(path) in setOf("diff", "patch")
    fun isJsonLines(path: String) = ext(path) in setOf("jsonl", "ndjson")
    /** CSV или TSV: «Колонки» выравнивают ячейки (`TextPage.isTable`, вид `page.table`). */
    fun isTable(path: String) = ext(path) in setOf("csv", "tsv")
    fun isTsv(path: String) = ext(path) == "tsv"
    /** Раскладка CSV разрастается от выравнивания: бюджет больше, чем у файла (`TextPage.maxTableBytes`). */
    const val MAX_TABLE_BYTES = 4 * MAX_BYTES
    private fun ext(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    fun desired(toggle: String?, current: Boolean) = when (toggle) { "on" -> true; "off" -> false; else -> !current }
}

/** Хвост лога, как iOS `LogTail.snapshot`: целые строки, не больше [maxLines]; null — бинарные данные. */
object LogTail {
    data class Snapshot(val text: String, val lines: Int, val clipped: Boolean, val startOffset: Long)

    fun snapshot(data: ByteArray, offset: Long, maxLines: Int): Snapshot? {
        var b = data.toList()
        var clipped = false
        if (offset > 0 && b.isNotEmpty()) {
            val feed = b.indexOf(LF)
            if (feed >= 0 && feed < b.size - 1) b = b.drop(feed + 1)
            else { b = b.dropWhile { cont(it) }; clipped = b.isNotEmpty() }
        }
        val unfinished = unfinishedTail(b)
        b = b.dropLast(unfinished)
        // после copytruncate писатель оставляет дыру из NUL перед новым текстом
        val hole = b.takeWhile { it == 0.toByte() }.size
        if (hole in 1 until b.size) b = b.drop(hole)
        val feeds = b.indices.filter { b[it] == LF }
        val total = feeds.size + (if (b.isNotEmpty() && b.last() != LF) 1 else 0)
        val keep = maxOf(0, maxLines)
        if (total > keep) {
            val drop = total - keep
            b = if (drop <= feeds.size) b.drop(feeds[drop - 1] + 1) else emptyList()
            clipped = false
        }
        if (b.contains(0.toByte())) return null
        val bytes = b.toByteArray()
        val dec = Charsets.UTF_8.newDecoder()
        val text = runCatching { dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull() ?: return null
        return Snapshot(text, minOf(total, keep), clipped, offset + data.size - unfinished - bytes.size)
    }

    private const val LF: Byte = 0x0A
    private fun cont(x: Byte) = (x.toInt() and 0xC0) == 0x80

    private fun unfinishedTail(b: List<Byte>): Int {
        val start = maxOf(0, b.size - 3)
        val lead = (b.size - 1 downTo start).firstOrNull { !cont(b[it]) } ?: return 0
        val present = b.size - lead
        val l = b[lead].toInt() and 0xFF
        val needed = when (l) { in 0xC2..0xDF -> 2; in 0xE0..0xEF -> 3; in 0xF0..0xF4 -> 4; else -> return 0 }
        return if (present < needed) present else 0
    }
}
