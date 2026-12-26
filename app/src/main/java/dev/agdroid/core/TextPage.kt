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
    /** Раскладка CSV разрастается от выравнивания: бюджет больше, чем у файла (`TextPage.maxTableBytes`). */
    const val MAX_TABLE_BYTES = 4 * MAX_BYTES
    /** Порог подсветки синтаксиса (`TextPage.maxHighlightBytes`): крупнее — без highlight.js, но с навигацией и поиском. */
    const val MAX_HIGHLIGHT_BYTES = 256 shl 10
    const val DEFAULT_TAIL = 5_000

    private const val DIFF_LANGUAGE = "diff"
    private const val RECORDS_LANGUAGE = "jsonl"
    private val TABLE_LANGUAGES = setOf("csv", "tsv")

    private val LANGUAGES = mapOf(
        "swift" to "swift", "go" to "go", "py" to "python", "rb" to "ruby", "rs" to "rust",
        "js" to "javascript", "mjs" to "javascript", "cjs" to "javascript", "ts" to "typescript",
        "c" to "c", "h" to "c", "cc" to "cpp", "cpp" to "cpp", "cxx" to "cpp", "hpp" to "cpp",
        "m" to "objectivec", "mm" to "objectivec",
        "java" to "java", "kt" to "kotlin", "kts" to "kotlin", "cs" to "csharp", "php" to "php",
        "pl" to "perl", "pm" to "perl",
        "lua" to "lua", "r" to "r", "sql" to "sql", "css" to "css", "scss" to "scss", "less" to "less",
        "graphql" to "graphql",
        "sh" to "bash", "bash" to "bash", "zsh" to "bash", "json" to "json",
        "jsonl" to RECORDS_LANGUAGE, "ndjson" to RECORDS_LANGUAGE,
        "yaml" to "yaml", "yml" to "yaml",
        "toml" to "ini", "ini" to "ini", "cfg" to "ini", "conf" to "ini", "xml" to "xml", "plist" to "xml",
        "csv" to "csv", "tsv" to "tsv", "diff" to DIFF_LANGUAGE, "patch" to DIFF_LANGUAGE,
        "mk" to "makefile", "vb" to "vbnet",
        "jsx" to "javascript", "tsx" to "typescript", "mts" to "typescript", "cts" to "typescript",
        "hh" to "cpp", "hxx" to "cpp", "c++" to "cpp", "h++" to "cpp", "gql" to "graphql", "jsonc" to "json",
        "mak" to "makefile",
        "gemspec" to "ruby", "podspec" to "ruby", "pyi" to "python", "pyw" to "python", "wat" to "wasm",
    )
    private val BASENAME_LANGUAGES = mapOf(
        "Makefile" to "makefile", "GNUmakefile" to "makefile",
        ".bashrc" to "bash", ".zshrc" to "bash", ".profile" to "bash", ".bash_profile" to "bash", ".zprofile" to "bash",
        ".gitconfig" to "ini", ".editorconfig" to "ini",
    )

    private fun baseName(path: String) = path.trimEnd('/').substringAfterLast('/')
    private fun ext(path: String): String {
        val name = baseName(path)
        val dot = name.lastIndexOf('.')
        return if (dot > 0) name.substring(dot + 1).lowercase() else ""
    }

    /** Язык файла по расширению или точному имени (как `TextPage.language(forFile:)` в agtermCore). */
    fun language(path: String): String? {
        val name = baseName(path)
        return LANGUAGES[ext(path)] ?: BASENAME_LANGUAGES[name]
    }

    /** Грамматика highlight.js для файла: `jsonl` подсвечивается как `json`, таблицы (`csv`/`tsv`) — без грамматики. */
    fun grammar(path: String): String? = grammarForLanguage(language(path))

    fun grammarForLanguage(language: String?): String? = when (language) {
        null -> null
        in TABLE_LANGUAGES -> null
        RECORDS_LANGUAGE -> "json"
        else -> language
    }

    /** Размер строки в UTF-8 без копирования байтов. */
    fun utf8Bytes(text: String): Int {
        var n = 0; var i = 0
        while (i < text.length) {
            val c = text[i].code
            when {
                c < 0x80 -> n += 1
                c < 0x800 -> n += 2
                c in 0xD800..0xDBFF && i + 1 < text.length && text[i + 1].code in 0xDC00..0xDFFF -> { n += 4; i++ }
                else -> n += 3
            }
            i++
        }
        return n
    }

    fun shouldHighlight(renderedText: String): Boolean = utf8Bytes(renderedText) <= MAX_HIGHLIGHT_BYTES

    /** Строгая проверка UTF-8 без NUL-байтов (как `TextPage.validate` в agtermCore); null — бинарный или битый UTF-8. */
    fun validate(bytes: ByteArray): String? {
        for (b in bytes) if (b == 0.toByte()) return null
        val dec = Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
        return runCatching { dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString() }.getOrNull()
    }

    fun isDiff(path: String) = language(path) == DIFF_LANGUAGE
    fun isJsonLines(path: String) = language(path) == RECORDS_LANGUAGE
    /** CSV или TSV: «Колонки» выравнивают ячейки (`TextPage.isTable`, вид `page.table`). */
    fun isTable(path: String) = language(path) in TABLE_LANGUAGES
    fun isTsv(path: String) = language(path) == "tsv"

    /** `toggle` команды мака: on / off / toggle (нет — toggle). */
    fun desired(toggle: String?, current: Boolean) = when (toggle) { "on" -> true; "off" -> false; else -> !current }
}

/** Соответствие исходных строк файла показанным строкам (разложенный JSONL / CSV-TSV с `starts`). */
object LineMap {
    fun slotCount(starts: List<Int>?, shownLines: Int): Int =
        if (starts != null && starts.size >= 2) starts.size - 1 else shownLines

    /** 0-based исходная строка файла -> 0-based показанная строка. */
    fun shownLine(starts: List<Int>?, fileLine: Int): Int {
        if (starts == null || starts.size < 2) return fileLine.coerceAtLeast(0)
        return starts[fileLine.coerceIn(0, starts.size - 2)]
    }

    /** 1-based исходная строка файла -> диапазон 0-based показанных строк; null — вне файла. */
    fun shownRange(starts: List<Int>?, fileLineOneBased: Int, shownLines: Int): IntRange? {
        val count = slotCount(starts, shownLines)
        if (fileLineOneBased !in 1..count) return null
        if (starts == null) return (fileLineOneBased - 1)..(fileLineOneBased - 1)
        val first = starts[fileLineOneBased - 1]
        var end = fileLineOneBased
        while (end < count && starts[end] == first) end += 1
        val last = maxOf(first, starts[end] - 1)
        return first..last
    }

    /** 0-based показанная строка -> первая 0-based исходная строка файла, которая на ней начинается. */
    fun fileLine(starts: List<Int>?, shownLine: Int): Int {
        if (starts == null || starts.size < 2) return shownLine.coerceAtLeast(0)
        var low = 0; var high = starts.size - 2
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (starts[mid] <= shownLine) low = mid else high = mid - 1
        }
        while (low > 0 && starts[low - 1] == starts[low]) low -= 1
        return low
    }
}

/**
 * Разбор и снятие ANSI-последовательностей (как `text.js` `ansi`/`sgr` и `TerminalText.strippingEscapes`):
 * SGR 16/256/24-bit цветов и начертаний (bold/dim/italic/underline/reset), плюс чистое удаление CSI/OSC/DCS/charset.
 */
object AnsiText {
    data class Style(
        val fg: String? = null,
        val bg: String? = null,
        val bold: Boolean = false,
        val dim: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
    ) {
        val isPlain: Boolean get() = fg == null && bg == null && !bold && !dim && !italic && !underline
    }

    data class Run(val text: String, val style: Style)
    data class Parsed(val plain: String, val runs: List<Run>?, val styled: Boolean)

    private val XTERM = arrayOf(
        "#000000", "#cd0000", "#00cd00", "#cdcd00", "#0000ee", "#cd00cd", "#00cdcd", "#e5e5e5",
        "#7f7f7f", "#ff0000", "#00ff00", "#ffff00", "#5c5cff", "#ff00ff", "#00ffff", "#ffffff",
    )

    fun stripEscapes(value: String): String {
        if ('\u001B' !in value) return value
        val out = StringBuilder(value.length)
        var start = 0
        var at = value.indexOf('\u001B')
        while (at >= 0) {
            if (at > start) out.append(value, start, at)
            start = minOf(escapeEnd(value, at), value.length)
            at = value.indexOf('\u001B', start)
        }
        if (start < value.length) out.append(value, start, value.length)
        return out.toString()
    }

    fun parse(value: String): Parsed {
        if ('\u001B' !in value) return Parsed(value, null, styled = false)
        val runs = ArrayList<Run>()
        val plain = StringBuilder(value.length)
        var style = Style()
        var runStyle = style
        var runStart = 0
        var styled = false
        var start = 0

        fun flush() {
            if (plain.length > runStart) {
                if (!runStyle.isPlain) styled = true
                runs += Run(plain.substring(runStart, plain.length), runStyle)
                runStart = plain.length
            }
        }

        var at = value.indexOf('\u001B')
        while (at >= 0) {
            if (at > start) plain.append(value, start, at)
            val end = escapeEnd(value, at)
            if (at + 1 < value.length && value[at + 1] == '[' && end - 1 < value.length && value[end - 1] == 'm') {
                val params = value.substring(at + 2, end - 1)
                if (params.isEmpty() || params[0] !in "<=>?") {
                    val next = applySgr(style, params)
                    if (next != style) {
                        if (next != runStyle) {
                            flush()
                            runStyle = next
                        }
                        style = next
                    }
                }
            }
            start = minOf(end, value.length)
            at = value.indexOf('\u001B', start)
        }
        if (start < value.length) plain.append(value, start, value.length)
        flush()
        return Parsed(plain.toString(), runs, styled)
    }

    /** Инертный HTML из SGR-отрезков: текст полностью экранирован, стили собраны только из проверенных значений. */
    fun toHtml(runs: List<Run>): String = buildString {
        for (run in runs) {
            val text = MarkdownPage.escaped(run.text)
            val s = run.style
            if (s.isPlain) {
                append(text)
            } else {
                append("<span style=\"")
                var sep = false
                fun prop(p: String) { if (sep) append(';'); append(p); sep = true }
                s.fg?.let { prop("color:$it") }
                s.bg?.let { prop("background-color:$it") }
                if (s.bold) prop("font-weight:bold")
                if (s.dim) prop("opacity:.65")
                if (s.italic) prop("font-style:italic")
                if (s.underline) prop("text-decoration:underline")
                append("\">").append(text).append("</span>")
            }
        }
    }

    private fun escapeEnd(s: String, start: Int): Int {
        var i = start + 1
        if (i >= s.length) return s.length + 1
        val kind = s[i].code
        i += 1
        return when {
            kind == 0x5B -> { // CSI
                while (i < s.length && s[i].code !in 0x40..0x7E) i += 1
                i + 1
            }
            kind == 0x5D -> { // OSC: BEL or ESC \
                while (i < s.length && s[i].code != 0x07 && s[i].code != 0x1B) i += 1
                if (i < s.length && s[i].code == 0x1B) i + 2 else i + 1
            }
            kind == 0x50 || kind == 0x58 || kind == 0x5E || kind == 0x5F -> { // DCS/SOS/PM/APC (tmux doubles ESC)
                while (i < s.length) {
                    val next = if (i + 1 < s.length) s[i + 1].code else 0
                    if (s[i].code == 0x1B && next == 0x5C) break
                    i += if (s[i].code == 0x1B && next == 0x1B) 2 else 1
                }
                i + 2
            }
            kind in 0x20..0x2F -> { // intermediates + final byte (`ESC ( B`)
                while (i < s.length && s[i].code in 0x20..0x2F) i += 1
                i + 1
            }
            else -> i
        }
    }

    private fun applySgr(style: Style, params: String): Style {
        var fg = style.fg; var bg = style.bg
        var bold = style.bold; var dim = style.dim; var italic = style.italic; var underline = style.underline
        val codes = params.split(';')
        var i = 0
        while (i < codes.size) {
            val token = codes[i]
            if (':' in token) {
                val parts = token.split(':')
                val first = parts[0].toIntOrNull() ?: 0
                val sub = parts.drop(1)
                when (first) {
                    38 -> extendedColor(sub)?.let { fg = it }
                    48 -> extendedColor(sub)?.let { bg = it }
                    4 -> underline = (sub.firstOrNull()?.toIntOrNull() ?: 1) != 0
                }
                i += 1
                continue
            }
            val n = if (token.isEmpty()) 0 else token.toIntOrNull() ?: -1
            when (n) {
                0 -> { fg = null; bg = null; bold = false; dim = false; italic = false; underline = false }
                1 -> bold = true
                2 -> dim = true
                3 -> italic = true
                4 -> underline = true
                22 -> { bold = false; dim = false }
                23 -> italic = false
                24 -> underline = false
                in 30..37 -> fg = indexed(n - 30)
                in 90..97 -> fg = indexed(n - 82)
                39 -> fg = null
                in 40..47 -> bg = indexed(n - 40)
                in 100..107 -> bg = indexed(n - 92)
                49 -> bg = null
                38, 48 -> {
                    val sel = codes.getOrNull(i + 1)?.toIntOrNull()
                    val used = when (sel) { 5 -> 2; 2 -> 4; else -> codes.size }
                    val color = extendedColor(codes.subList(minOf(i + 1, codes.size), minOf(i + 1 + used, codes.size)))
                    if (color != null) { if (n == 38) fg = color else bg = color }
                    i += used
                }
            }
            i += 1
        }
        return Style(fg, bg, bold, dim, italic, underline)
    }

    private fun extendedColor(args: List<String>): String? = when (args.firstOrNull()?.toIntOrNull()) {
        5 -> args.getOrNull(1)?.toIntOrNull()?.let(::indexed)
        2 -> if (args.size >= 4) {
            val r = args[args.size - 3].toIntOrNull()
            val g = args[args.size - 2].toIntOrNull()
            val b = args[args.size - 1].toIntOrNull()
            if (r != null && g != null && b != null) rgb(r, g, b) else null
        } else null
        else -> null
    }

    private fun indexed(n: Int): String? = when {
        n !in 0..255 -> null
        n < 16 -> "var(--agterm-color-$n, ${XTERM[n]})"
        n >= 232 -> { val v = 8 + (n - 232) * 10; rgb(v, v, v) }
        else -> {
            val c = n - 16
            fun lvl(v: Int) = if (v == 0) 0 else 55 + v * 40
            rgb(lvl(c / 36), lvl((c / 6) % 6), lvl(c % 6))
        }
    }

    private fun rgb(r: Int, g: Int, b: Int): String? =
        if (r in 0..255 && g in 0..255 && b in 0..255) "rgb($r, $g, $b)" else null
}

/**
 * Состояние чтения хвоста лога (как `LogFollower.swift`): держит `stamp` вместе с показанным снимком через
 * паузу/скрытие/возврат, отбрасывает запоздалые чтения после паузы и считает сдвиг строк для якоря поиска.
 */
class LogTracker {
    data class Displayed(val snapshot: LogTail.Snapshot, val stamp: JsonObject)
    data class Shift(val dropped: Int = 0, val cut: Boolean = false, val replaced: Boolean = false)
    data class Ticket(val sequence: Int, val epoch: Int, val stamp: JsonObject?)
    data class Outcome(val report: LogReport, val text: String?, val shift: Shift)
    data class StagedRead(
        val ticket: Ticket,
        val initial: Boolean,
        val stamp: JsonObject?,
        val snapshot: LogTail.Snapshot?,
        val report: LogReport,
        val shift: Shift,
        val fromKey: String?,
        val toKey: String?,
    )

    var displayed: Displayed? = null
        private set
    var stamp: JsonObject? = null
        private set
    var report: LogReport = LogReport()
        private set

    private var readSequence = 0
    private var pauseEpoch = 0

    fun beginRead(initial: Boolean = false): Ticket {
        readSequence += 1
        return Ticket(readSequence, pauseEpoch, if (initial) null else stamp)
    }

    /** Пауза или скрытие: чтение в полёте больше не может обновить `stamp` или экран. */
    fun invalidateInFlight() {
        pauseEpoch += 1
    }

    fun isCurrent(ticket: Ticket, initial: Boolean = false): Boolean =
        ticket.sequence == readSequence && (initial || ticket.epoch == pauseEpoch)

    /**
     * Разбор ответа `log.tail` без фиксации `stamp`/`displayed` (как `LogFollower` + `withdraw` при отмене):
     * если рендер отменят до завершения, `stamp` останется на показанном снимке и при возврате не потеряет правки.
     */
    fun stageRead(
        ticket: Ticket,
        stamp: JsonObject?,
        offset: Long,
        bytes: ByteArray?,
        maxLines: Int,
        initial: Boolean = false,
    ): StagedRead? {
        if (!isCurrent(ticket, initial)) return null
        val prev = displayed
        val prevKey = prev?.let { snapshotKey(it.snapshot, it.stamp) }
        if (stamp == null || bytes == null) {
            return StagedRead(ticket, initial, stamp = null, snapshot = null, report = report, shift = Shift(), fromKey = prevKey, toKey = prevKey)
        }
        val snap = LogTail.snapshot(bytes, offset, maxLines)
        if (snap == null) {
            val next = report.copy(unreadable = true, waiting = false)
            return StagedRead(ticket, initial, stamp = stamp, snapshot = null, report = next, shift = Shift(), fromKey = prevKey, toKey = null)
        }
        val shift = shift(prev?.snapshot, prev?.stamp, snap, stamp)
        val nextKey = snapshotKey(snap, stamp)
        return StagedRead(ticket, initial, stamp = stamp, snapshot = snap, report = LogReport(snap.lines, snap.clipped), shift = shift, fromKey = prevKey, toKey = nextKey)
    }

    private fun snapshotKey(snap: LogTail.Snapshot, stamp: JsonObject): String =
        "${stamp["device"]}|${stamp["inode"]}|${stamp["size"]}|${stamp["modifiedSeconds"]}|${stamp["modifiedNanoseconds"]}|${snap.startOffset}|${snap.text.length}"

    /** Зафиксировать `stamp` и `displayed` после того, как страница реально приняла рендер и билет ещё актуален. */
    fun commitRead(staged: StagedRead): LogReport? {
        if (!isCurrent(staged.ticket, staged.initial)) return null
        if (staged.stamp == null) return report
        stamp = staged.stamp
        staged.snapshot?.let { displayed = Displayed(it, staged.stamp) }
        report = staged.report
        return staged.report
    }

    /** Применить ответ `log.tail` за один шаг (удобно для синхронных вызовов). Null — чтение устарело. */
    fun applyRead(
        ticket: Ticket,
        stamp: JsonObject?,
        offset: Long,
        bytes: ByteArray?,
        maxLines: Int,
        initial: Boolean = false,
    ): Outcome? {
        val staged = stageRead(ticket, stamp, offset, bytes, maxLines, initial) ?: return null
        val committed = commitRead(staged) ?: return null
        return Outcome(committed, text = staged.snapshot?.text, shift = staged.shift)
    }

    /** Ошибка чтения (файл исчез/недоступен); устаревший ответ игнорируется. */
    fun applyFailure(ticket: Ticket, initial: Boolean = false): Outcome? {
        if (!isCurrent(ticket, initial)) return null
        stamp = null
        val next = report.copy(waiting = true, unreadable = false)
        report = next
        return Outcome(next, text = null, shift = Shift())
    }

    /** Вернуть состояние к [to], если пауза не пустила более свежее чтение на экран (`LogFollower.withdraw`). */
    fun withdraw(to: Displayed? = displayed) {
        displayed = to
        stamp = to?.stamp
        report = report.copy(lines = to?.snapshot?.lines ?: 0, clipped = to?.snapshot?.clipped ?: false)
    }

    companion object {
        private const val LF: Byte = 0x0A
        private const val CR: Byte = 0x0D

        /** Сдвиг между двумя снимками одного файла (`LogFollower.shift`). */
        fun shift(old: LogTail.Snapshot?, oldStamp: JsonObject?, new: LogTail.Snapshot?, newStamp: JsonObject?): Shift {
            if (old == null || new == null || (old == new && oldStamp == newStamp)) return Shift()
            if (oldStamp == null || newStamp == null) return Shift(replaced = true)
            val oldDev = stampULong(oldStamp, "device") ?: return Shift(replaced = true)
            val newDev = stampULong(newStamp, "device") ?: return Shift(replaced = true)
            val oldIno = stampULong(oldStamp, "inode") ?: return Shift(replaced = true)
            val newIno = stampULong(newStamp, "inode") ?: return Shift(replaced = true)
            val oldSize = stampLong(oldStamp, "size") ?: return Shift(replaced = true)
            val newSize = stampLong(newStamp, "size") ?: return Shift(replaced = true)
            if (oldDev != newDev || oldIno != newIno || newSize < oldSize || new.startOffset < old.startOffset) {
                return Shift(replaced = true)
            }
            val bytes = old.text.toByteArray(Charsets.UTF_8)
            val gone = minOf(new.startOffset - old.startOffset, bytes.size.toLong()).toInt()
            if (gone >= bytes.size) {
                val unterminated = bytes.lastOrNull()?.let { it != LF && it != CR } ?: false
                return Shift(dropped = lineBreaks(bytes, bytes.size) + if (unterminated) 1 else 0)
            }
            return Shift(dropped = lineBreaks(bytes, gone), cut = gone > 0 && !breakEnds(bytes, gone))
        }

        /** Размеры строк исходного текста в байтах UTF-8 (включая `\n`/`\r\n`/`\r`) для точного сдвига по raw `startOffset`. */
        fun rawLineBytes(text: String): List<Int> {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty()) return emptyList()
            val out = ArrayList<Int>()
            var start = 0
            var i = 0
            while (i < bytes.size) {
                if (bytes[i] == LF) {
                    out += (i - start + 1)
                    start = i + 1
                } else if (bytes[i] == CR) {
                    val end = if (i + 1 < bytes.size && bytes[i + 1] == LF) i + 1 else i
                    out += (end - start + 1)
                    start = end + 1
                    i = end
                }
                i += 1
            }
            if (start < bytes.size) out += (bytes.size - start)
            return out
        }

        private fun stampULong(obj: JsonObject, key: String): ULong? =
            (obj[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toULongOrNull()

        private fun stampLong(obj: JsonObject, key: String): Long? =
            (obj[key] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()

        private fun isLoneCr(bytes: ByteArray, index: Int): Boolean =
            bytes[index] == CR && (index + 1 == bytes.size || bytes[index + 1] != LF)

        private fun lineBreaks(bytes: ByteArray, before: Int): Int {
            var count = 0
            for (i in 0 until before) if (bytes[i] == LF || isLoneCr(bytes, i)) count += 1
            return count
        }

        private fun breakEnds(bytes: ByteArray, at: Int): Boolean =
            bytes[at - 1] == LF || isLoneCr(bytes, at - 1)
    }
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
