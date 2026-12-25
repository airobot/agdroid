package dev.agdroid.core

import java.text.Normalizer

/**
 * Панель HUD мака (`agtermctl session hud`), как её показывает iPhone: кадр `hud` и поле `hud` снапшота
 * (agtermCore `PresentationFrames.swift` PresentationHud, `Hud.swift` HudSpec). Раскладка — `HudLayout.nativeLayout`.
 */
data class HudSpec(
    val message: String,
    val detail: String? = null,
    val spinner: HudSpinner? = null,
    val backgroundColor: String? = null,
    val textColor: String? = null,
    val sizePercent: Int? = null,
    val position: HudPosition = HudPosition.CENTER,
    val hideAfter: Double? = null,
    val markdown: Boolean = false,
    val fontSize: Double? = null,
    val sticky: Boolean = false,
    val frame: Boolean = true,
)

/** [pane] — панель, над которой висит HUD; null — вся сессия. [remaining] — секунд до снятия на маке; null — пока не снимут. */
data class Hud(val spec: HudSpec, val pane: String?, val generation: Int, val remaining: Double?) {
    /** Видна ли над панелью [shown]: панель скретча не телефонная, её HUD здесь не показываем. */
    fun over(shown: String) = pane == null || pane.equals(shown, ignoreCase = true)
}

enum class HudSpinner(val frames: List<String>, val intervalMs: Long) {
    BAR(listOf("|", "/", "-", "\\"), 100),
    BRAILLE(listOf("⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"), 80),
    CIRCLE(listOf("◐", "◓", "◑", "◒"), 120),
    BLOCKS(listOf("▁", "▃", "▄", "▅", "▆", "▇", "▆", "▅", "▄", "▃"), 80),
    DOT(listOf("●", "\u00A0"), 450);

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
    }
}

enum class HudPosition(val wire: String, val vertical: Band, val horizontal: Band) {
    TOP_LEFT("top-left", Band.LEADING, Band.LEADING), TOP_CENTER("top-center", Band.LEADING, Band.MIDDLE),
    TOP_RIGHT("top-right", Band.LEADING, Band.TRAILING), CENTER_LEFT("center-left", Band.MIDDLE, Band.LEADING),
    CENTER("center", Band.MIDDLE, Band.MIDDLE), CENTER_RIGHT("center-right", Band.MIDDLE, Band.TRAILING),
    BOTTOM_LEFT("bottom-left", Band.TRAILING, Band.LEADING), BOTTOM_CENTER("bottom-center", Band.TRAILING, Band.MIDDLE),
    BOTTOM_RIGHT("bottom-right", Band.TRAILING, Band.TRAILING);

    enum class Band { LEADING, MIDDLE, TRAILING }

    companion object {
        /** Старые написания `top`/`bottom` мак тоже принимает (`HudPosition.aliases`). */
        fun of(raw: String?) = when (raw) {
            "top" -> TOP_CENTER
            "bottom" -> BOTTOM_CENTER
            else -> entries.firstOrNull { it.wire == raw } ?: CENTER
        }
        /** Отступ от края панели терминала, % (`HudPosition.edgeMarginPercent`); sticky его снимает. */
        const val EDGE_MARGIN_PERCENT = 10
    }
}

/** Раскладка HUD в клетках, как `HudLayout` в agtermCore: ширина панели в % терминала, колонки текста, строки. */
object HudLayout {
    const val MAX_COLUMNS = 60
    const val MAX_SIZE_PERCENT = 80
    const val MIN_SIZE_PERCENT = 10
    const val HORIZONTAL_PADDING = 2
    const val VERTICAL_PADDING = 1
    const val SPINNER_WIDTH = 2

    data class Layout(val widthPercent: Int, val textColumns: Int, val rows: List<List<HudMarkdown.Run>>)

    fun verticalPadding(spec: HudSpec) = if (spec.frame) VERTICAL_PADDING else 0

    /** Ширина панели, колонки текста и строки, обрезанные до 80% высоты строкой «… N more» (`nativeLayout`). */
    fun nativeLayout(spec0: HudSpec, cellWidth: Double, cellHeight: Double, paneWidth: Double, paneHeight: Double): Layout {
        val spec = spec0.copy(sizePercent = spec0.sizePercent?.let { clampSizePercent(it, spec0) })
        val width = spec.sizePercent ?: widthPercent(box(spec, wrapColumns(spec, cellWidth, cellHeight, paneWidth, paneHeight)),
            cellWidth, paneWidth, maxWidthPercent(spec))
        val columns = if (cellWidth > 0) ((paneWidth * width / 100) / cellWidth).toInt() else MAX_COLUMNS
        val text = textColumns(maxOf(columns, 1), spec)
        val plain = minOf(text, MAX_COLUMNS)
        val rows = if (spec.markdown) markdownRows(spec, text)
        else wrap(spec.message, plain).map { listOf(HudMarkdown.Run(it)) } + detailRows(spec, plain)
        val height = if (cellHeight > 0) (paneHeight * MAX_SIZE_PERCENT / 100 / cellHeight).toInt() else rows.size
        return Layout(width, text, HudMarkdown.fitted(rows, text, maxOf(height - verticalPadding(spec) * 2, 1)))
    }

    private fun maxWidthPercent(spec: HudSpec) = if (spec.sticky && spec.position != HudPosition.CENTER) 100 else MAX_SIZE_PERCENT

    private fun clampSizePercent(requested: Int, spec: HudSpec) = requested.coerceIn(MIN_SIZE_PERCENT, maxWidthPercent(spec))

    private fun box(spec: HudSpec, wrapColumns: Int): Pair<Int, Int> {
        val widths = if (spec.markdown) markdownRows(spec, wrapColumns).map(HudMarkdown::width) else bodyLines(spec).map(::cellCount)
        val content = maxOf((widths.maxOrNull() ?: 0) + (if (spec.spinner != null) SPINNER_WIDTH else 0), 1)
        return (content + HORIZONTAL_PADDING * 2) to (maxOf(widths.size, 1) + verticalPadding(spec) * 2)
    }

    private fun wrapColumns(spec: HudSpec, cellWidth: Double, cellHeight: Double, paneWidth: Double, paneHeight: Double): Int {
        if (!spec.markdown || cellWidth <= 0 || cellHeight <= 0 || paneWidth <= 0 || paneHeight <= 0) return MAX_COLUMNS
        val columns = (paneWidth * (spec.sizePercent ?: maxWidthPercent(spec)) / 100 / cellWidth).toInt()
        return if (columns > 0) textColumns(columns, spec) else MAX_COLUMNS
    }

    private fun textColumns(columns: Int, spec: HudSpec): Int {
        val available = maxOf(columns - HORIZONTAL_PADDING * 2 - (if (spec.spinner != null) SPINNER_WIDTH else 0), 1)
        return if (spec.sizePercent == null) minOf(available, MAX_COLUMNS) else available
    }

    private fun widthPercent(box: Pair<Int, Int>, cellWidth: Double, paneWidth: Double, maxPercent: Int): Int {
        if (paneWidth <= 0) return maxPercent
        val measured = Math.ceil(box.first * cellWidth / paneWidth * 100).toInt()
        return measured.coerceIn(MIN_SIZE_PERCENT, maxPercent)
    }

    private fun markdownRows(spec: HudSpec, columns: Int) =
        HudMarkdown.rows(HudMarkdown.lines(spec.message), columns) + detailRows(spec, columns)

    private fun detailRows(spec: HudSpec, columns: Int): List<List<HudMarkdown.Run>> {
        val detail = wrap(spec.detail ?: "", columns)
        if (detail.isEmpty()) return emptyList()
        return listOf(emptyList<HudMarkdown.Run>()) + detail.map { listOf(HudMarkdown.Run(it, HudMarkdown.DIM)) }
    }

    private fun bodyLines(spec: HudSpec): List<String> {
        val lines = wrap(spec.message, MAX_COLUMNS).toMutableList()
        val detail = wrap(spec.detail ?: "", MAX_COLUMNS)
        if (detail.isEmpty()) return lines
        if (lines.isNotEmpty()) lines += ""
        return lines + detail
    }

    /** Строки не длиннее [columns] клеток; перевод строки — жёсткий разрыв, пустые строки выпадают (`HudLayout.wrap`). */
    fun wrap(text: String, columns: Int): List<String> {
        val width = maxOf(columns, 1)
        val lines = mutableListOf<String>()
        for (paragraph in Normalizer.normalize(text, Normalizer.Form.NFC).split('\n').filter { it.isNotEmpty() }) {
            var current = ""
            for (chunk in paragraph.split(' ').filter { it.isNotEmpty() }) {
                var word = chunk
                while (cellCount(word) > width) {
                    if (current.isNotEmpty()) { lines += current; current = "" }
                    val cut = word.offsetByCodePoints(0, width)
                    lines += word.substring(0, cut)
                    word = word.substring(cut)
                }
                if (word.isEmpty()) continue
                current = when {
                    current.isEmpty() -> word
                    cellCount(current) + 1 + cellCount(word) <= width -> "$current $word"
                    else -> { lines += current; word }
                }
            }
            if (current.isNotEmpty()) lines += current
        }
        return lines
    }

    /** Клетки считаются кодовыми точками, как у мака: широкие символы он тоже считает за одну. */
    fun cellCount(text: String) = text.codePointCount(0, text.length)
}

/**
 * Markdown панели в строки с начертаниями, как `HudMarkdown` agtermCore. Мак разбирает его парсером Apple; здесь —
 * та часть, что встречается в панели: абзацы, заголовки, списки, цитаты, код, черта, **жирный**, *курсив*,
 * ~~зачёркнутый~~, `код`, ссылки (подчёркнуты). Таблица остаётся строками исходника.
 */
object HudMarkdown {
    const val BOLD = 1
    const val ITALIC = 2
    const val STRIKETHROUGH = 4
    const val DIM = 8
    const val UNDERLINE = 16
    /** Код в обратных кавычках: HUD моноширинный целиком и флаг не смотрит, текст вопроса рисует моноширинным. */
    const val CODE = 32
    private const val ELLIPSIS = "…"
    private const val CODE_INDENT = "  "
    private const val QUOTE_BAR = "│ "
    private const val BULLET = "• "
    private const val MIN_RULE_WIDTH = 3

    data class Run(val text: String, val style: Int = 0)

    enum class Kind { TEXT, CODE, RULE }

    data class Line(val lead: String, val hang: String, val runs: List<Run>, val kind: Kind = Kind.TEXT) {
        companion object { val BLANK = Line("", "", emptyList()) }
    }

    private val fence = Regex("""^\s{0,3}(```|~~~)""")
    private val header = Regex("""^\s{0,3}#{1,6}\s+(.*)$""")
    /** Глубже цитата остаётся текстом: каждый уровень — вызов [lines], и строке из тысяч `>` нужен стек больше обычного. */
    private const val MAX_QUOTES = 16
    private val item = Regex("""^(\s*)([-*+]|\d{1,9}[.)])\s+(.*)$""")
    private val quote = Regex("""^\s{0,3}>\s?(.*)$""")

    /** Черта: три и больше `-`, `*` или `_` через пробелы. Не регулярным выражением: в JVM длинная черта переполняет ему стек. */
    private fun isRule(raw: String): Boolean {
        val marks = raw.filterNot { it.isWhitespace() }
        return marks.length >= 3 && marks[0] in "-*_" && marks.all { it == marks[0] } && raw.indexOf(marks[0]) <= 3
    }

    /**
     * Текст заголовка без закрывающих `#`; они отделены пробелом, «C#» остаётся целым. Не регулярным выражением:
     * на длинном ряду пробелов оно перебирало варианты минутами, и приложение не отвечало.
     */
    private fun headerText(raw: String): String {
        val text = header.find(raw)!!.groupValues[1].trim()
        val open = text.trimEnd('#')
        return if (open.isEmpty() || open.last().isWhitespace()) open.trimEnd() else text
    }

    fun lines(source: String): List<Line> = lines(source, 0)

    private fun lines(source: String, quotes: Int): List<Line> {
        val src = Normalizer.normalize(source, Normalizer.Form.NFC).replace("\r\n", "\n").split('\n')
        val out = mutableListOf<Line>()
        var paragraph = mutableListOf<String>()
        var paraLead = ""; var paraHang = ""; var inList = false; var prevList = false
        fun emit(lines: List<Line>, list: Boolean) {
            if (lines.isEmpty()) return
            // между блоками пустая строка, кроме пунктов одного списка
            if (out.isNotEmpty() && !(list && prevList)) out += Line.BLANK
            prevList = list
            out += lines
        }
        fun flush() {
            if (paragraph.isEmpty()) return
            emit(textLines(inlineRows(paragraph, 0), paraLead, paraHang), inList)
            paragraph = mutableListOf(); paraLead = ""; paraHang = ""; inList = false
        }
        var i = 0
        while (i < src.size) {
            val raw = src[i]
            val fenced = fence.find(raw)
            when {
                fenced != null -> {
                    flush()
                    val mark = fenced.groupValues[1]
                    val body = mutableListOf<String>()
                    i++
                    while (i < src.size && !src[i].trimStart().startsWith(mark)) { body += src[i]; i++ }
                    emit(body.map { Line(CODE_INDENT, CODE_INDENT, listOf(Run(sanitized(expandTabs(it)))), Kind.CODE) }, false)
                }
                raw.isBlank() -> flush()
                isRule(raw) -> { flush(); emit(listOf(Line("", "", emptyList(), Kind.RULE)), false) }
                header.matches(raw) -> { flush(); emit(textLines(inlineRows(listOf(headerText(raw)), BOLD), "", ""), false) }
                item.matches(raw) -> {
                    flush()
                    val m = item.find(raw)!!
                    val depth = m.groupValues[1].replace("\t", "    ").length / 2
                    val marker = m.groupValues[2].let { if (it[0].isDigit()) it.dropLast(1) + ". " else BULLET }
                    val indent = "  ".repeat(depth)
                    paraLead = indent + marker; paraHang = indent + " ".repeat(HudLayout.cellCount(marker)); inList = true
                    paragraph += m.groupValues[3]
                }
                quote.matches(raw) && paragraph.isEmpty() && quotes < MAX_QUOTES -> {
                    val body = mutableListOf<String>()
                    while (i < src.size && quote.matches(src[i]) && src[i].isNotBlank()) { body += quote.find(src[i])!!.groupValues[1]; i++ }
                    emit(lines(body.joinToString("\n"), quotes + 1).map { Line(QUOTE_BAR + it.lead, QUOTE_BAR + it.hang, it.runs, it.kind) }, false)
                    continue
                }
                else -> paragraph += raw
            }
            i++
        }
        flush()
        return out
    }

    private fun textLines(rows: List<List<Run>>, lead: String, hang: String) =
        rows.mapIndexed { n, runs -> Line(if (n == 0) lead else hang, hang, runs) }

    /** Строки абзаца: мягкий перенос — пробел, два пробела или `\` в конце — новая строка. */
    /**
     * Только строчная разметка с сохранёнными переносами строк (iOS `inlineOnlyPreservingWhitespace`): для текста
     * Claude перед вопросом. Ссылка остаётся подписью без подчёркивания — цель не открывается.
     */
    fun inlineLines(text: String): List<List<Run>> =
        text.split('\n').map { line -> merged(inline(line.trimEnd('\r'), 0)).map { it.copy(style = it.style and UNDERLINE.inv()) } }

    private fun inlineRows(source: List<String>, base: Int): List<List<Run>> {
        val rows = mutableListOf<MutableList<Run>>(mutableListOf())
        source.forEachIndexed { n, raw ->
            val hard = raw.endsWith("  ") || raw.endsWith("\\")
            val text = raw.trim().removeSuffix("\\").trimEnd()
            if (n > 0 && rows.last().isNotEmpty()) rows.last() += Run(" ", base)
            rows.last() += inline(text, base)
            if (hard && n < source.size - 1) rows += mutableListOf<Run>()
        }
        return rows.map { merged(it) }
    }

    private fun inline(text: String, base: Int): List<Run> {
        val out = mutableListOf<Run>()
        val plain = StringBuilder()
        fun flushText(style: Int) { if (plain.isNotEmpty()) { out += Run(sanitized(plain.toString()), style); plain.clear() } }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length && text[i + 1] in "\\`*_~[]()#+-.!>") { plain.append(text[i + 1]); i += 2; continue }
            if (c == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i) { flushText(base); out += Run(sanitized(text.substring(i + 1, end)), base or CODE); i = end + 1; continue }
            }
            if (c == '[') {
                val close = text.indexOf("](", i + 1)
                val end = if (close > 0) text.indexOf(')', close + 2) else -1
                if (close > 0 && end > 0) {
                    flushText(base)
                    val url = text.substring(close + 2, end)
                    val linked = url.matches(Regex("""[a-zA-Z][a-zA-Z0-9+.-]*:\S+"""))
                    out += inline(text.substring(i + 1, close), base or (if (linked) UNDERLINE else 0))
                    i = end + 1; continue
                }
            }
            val mark = when {
                text.startsWith("**", i) || text.startsWith("__", i) -> text.substring(i, i + 2) to BOLD
                text.startsWith("~~", i) -> "~~" to STRIKETHROUGH
                c == '*' || c == '_' -> c.toString() to ITALIC
                else -> null
            }
            if (mark != null) {
                val (token, style) = mark
                val end = text.indexOf(token, i + token.length)
                // `_` внутри слова (snake_case) — не курсив
                val wordy = token == "_" && i > 0 && text[i - 1].isLetterOrDigit()
                if (end > i + token.length && !wordy && !text[i + token.length].isWhitespace()) {
                    flushText(base)
                    out += inline(text.substring(i + token.length, end), base or style)
                    i = end + token.length; continue
                }
            }
            plain.append(c); i++
        }
        flushText(base)
        return out
    }

    private fun sanitized(text: String) = buildString {
        text.forEach { ch ->
            when {
                ch == '\t' -> append(' ')
                ch.code < 0x20 || ch.code == 0x7f -> append('\uFFFD')
                else -> append(ch)
            }
        }
    }

    private fun expandTabs(line: String): String {
        val out = StringBuilder(); var column = 0
        line.codePoints().forEach { cp ->
            if (cp == '\t'.code) { val pad = 4 - column % 4; repeat(pad) { out.append(' ') }; column += pad }
            else { out.appendCodePoint(cp); column++ }
        }
        return out.toString()
    }

    /** Строки по ширине: текст — по словам, код — жёстко, черта — по самой широкой строке (`HudMarkdown.rows`). */
    fun rows(lines: List<Line>, width: Int): List<List<Run>> {
        val widest = lines.filter { it.kind != Kind.RULE }.flatMap { wrapped(it, width) }.maxOfOrNull(::width) ?: 0
        val ruleWidth = minOf(maxOf(widest, MIN_RULE_WIDTH), width)
        return lines.flatMap { wrapped(it, if (it.kind == Kind.RULE) ruleWidth else width) }
    }

    /** Не больше [limit] строк (последняя — «… N more») и не шире [columns] (обрезка с «…»). */
    fun fitted(rows: List<List<Run>>, columns: Int, limit: Int): List<List<Run>> {
        if (limit <= 0 || columns <= 0) return emptyList()
        var kept = rows
        if (rows.size > limit) {
            kept = rows.take(limit - 1)
            kept = kept + listOf(listOf(Run("$ELLIPSIS ${rows.size - kept.size} more", DIM)))
        }
        return kept.map { clipped(it, columns) }
    }

    private fun clipped(row: List<Run>, columns: Int): List<Run> {
        if (width(row) <= columns) return row
        return merged(cells(row).take(columns - 1)) + Run(ELLIPSIS)
    }

    fun width(row: List<Run>) = row.sumOf { HudLayout.cellCount(it.text) }

    private data class Cell(val cp: Int, val style: Int)

    private fun cells(runs: List<Run>) = runs.flatMap { run -> run.text.codePoints().toArray().map { Cell(it, run.style) } }

    private fun merged(cells: List<Cell>): List<Run> {
        val runs = mutableListOf<Run>()
        val text = StringBuilder(); var style = -1
        for (c in cells) {
            if (c.style != style && text.isNotEmpty()) { runs += Run(text.toString(), style); text.clear() }
            style = c.style; text.appendCodePoint(c.cp)
        }
        if (text.isNotEmpty()) runs += Run(text.toString(), style)
        return runs
    }

    @JvmName("mergedRuns")
    private fun merged(runs: List<Run>) = merged(cells(runs.filter { it.text.isNotEmpty() }))

    private fun prefixed(prefix: String, runs: List<Run>) = if (prefix.isEmpty()) runs else listOf(Run(prefix)) + runs

    private fun wrapped(line: Line, width: Int): List<List<Run>> {
        val leadWidth = HudLayout.cellCount(line.lead)
        if (line.kind == Kind.RULE) return listOf(prefixed(line.lead, listOf(Run("─".repeat(maxOf(width - leadWidth, MIN_RULE_WIDTH))))))
        val first = maxOf(width - leadWidth, 1)
        val rest = maxOf(width - HudLayout.cellCount(line.hang), 1)
        val all = cells(line.runs)
        val broken = if (line.kind == Kind.CODE) hardWrapped(all, first, rest) else wordWrapped(all, first, rest)
        return broken.mapIndexed { n, row -> prefixed(if (n == 0) line.lead else line.hang, merged(row)) }
    }

    private fun hardWrapped(cells: List<Cell>, first: Int, rest: Int): List<List<Cell>> {
        val rows = mutableListOf<List<Cell>>()
        var left = cells
        do {
            val limit = if (rows.isEmpty()) first else rest
            rows += left.take(limit); left = left.drop(limit)
        } while (left.isNotEmpty())
        return rows
    }

    private fun wordWrapped(cells: List<Cell>, first: Int, rest: Int): List<List<Cell>> {
        val rows = mutableListOf<List<Cell>>()
        var current = listOf<Cell>()
        fun limit() = if (rows.isEmpty()) first else rest
        // слова с пробелами перед ними
        val words = mutableListOf<Pair<List<Cell>, List<Cell>>>()
        var word = mutableListOf<Cell>(); var sep = mutableListOf<Cell>()
        for (c in cells) {
            if (c.cp == ' '.code) {
                if (word.isNotEmpty()) { words += word to sep; word = mutableListOf(); sep = mutableListOf() }
                sep += c; continue
            }
            word += c
        }
        if (word.isNotEmpty()) words += word to sep
        words.forEachIndexed { index, (w, s) ->
            var piece = if (index == 0) s + w else w
            if (current.isNotEmpty()) {
                if (current.size + s.size + piece.size <= limit()) { current = current + s + piece; return@forEachIndexed }
                rows += current; current = emptyList()
            }
            while (piece.size > limit()) { rows += piece.take(limit()); piece = piece.drop(limit()) }
            current = piece
        }
        if (current.isNotEmpty() || rows.isEmpty()) rows += current
        return rows
    }
}
