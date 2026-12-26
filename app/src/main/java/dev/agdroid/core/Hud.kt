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
    val alignLeading: Boolean = false,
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

    /**
     * Ширина панели, колонки текста и строки, обрезанные до 80% высоты строкой «… N more» (`nativeLayout`).
     * Разбор Markdown и измерение таблиц выполняются один раз; в строки разворачивается только видимая часть.
     */
    fun nativeLayout(spec0: HudSpec, cellWidth: Double, cellHeight: Double, paneWidth: Double, paneHeight: Double): Layout {
        val spec = spec0.copy(sizePercent = spec0.sizePercent?.let { clampSizePercent(it, spec0) })
        val allLines = contentLines(spec)
        val initialWrap = contentWrap(spec, wrapColumns(spec, cellWidth, cellHeight, paneWidth, paneHeight))
        val cached = if (spec.sizePercent == null) HudMarkdown.prepare(allLines, initialWrap) else null
        val width = spec.sizePercent ?: run {
            val content = maxOf(cached!!.maxWidth + (if (spec.spinner != null) SPINNER_WIDTH else 0), 1)
            val box = (content + HORIZONTAL_PADDING * 2) to (maxOf(cached.totalRows, 1) + verticalPadding(spec) * 2)
            widthPercent(box, cellWidth, paneWidth, maxWidthPercent(spec))
        }
        val columns = if (cellWidth > 0) ((paneWidth * width / 100) / cellWidth).toInt() else MAX_COLUMNS
        val text = textColumns(maxOf(columns, 1), spec)
        val finalWrap = contentWrap(spec, wrapLimit(text, spec))
        val prepared = if (cached != null && finalWrap == initialWrap) cached else HudMarkdown.prepare(allLines, finalWrap)
        val capacity = if (cellHeight > 0) maxOf((paneHeight * MAX_SIZE_PERCENT / 100 / cellHeight).toInt() - verticalPadding(spec) * 2, 1)
        else Int.MAX_VALUE
        return Layout(width, text, HudMarkdown.fittedPrepared(prepared, text, capacity))
    }

    private fun contentLines(spec: HudSpec): List<HudMarkdown.Line> {
        val message = if (spec.markdown) HudMarkdown.lines(spec.message) else plainLines(spec.message, 0)
        val detail = spec.detail?.let { plainLines(it, HudMarkdown.DIM) }.orEmpty()
        return when {
            detail.isEmpty() -> message
            message.isEmpty() -> detail
            else -> message + listOf(HudMarkdown.Line.BLANK) + detail
        }
    }

    private fun plainLines(text: String, style: Int): List<HudMarkdown.Line> =
        Normalizer.normalize(text, Normalizer.Form.NFC).split('\n').mapNotNull { paragraph ->
            val content = paragraph.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
            if (content.isEmpty()) null else HudMarkdown.Line("", "", listOf(HudMarkdown.Run(content, style)))
        }

    private fun contentWrap(spec: HudSpec, columns: Int) = if (spec.markdown) columns else minOf(columns, MAX_COLUMNS)

    private fun maxWidthPercent(spec: HudSpec) = if (spec.sticky && spec.position != HudPosition.CENTER) 100 else MAX_SIZE_PERCENT

    private fun clampSizePercent(requested: Int, spec: HudSpec) = requested.coerceIn(MIN_SIZE_PERCENT, maxWidthPercent(spec))

    private fun wrapColumns(spec: HudSpec, cellWidth: Double, cellHeight: Double, paneWidth: Double, paneHeight: Double): Int {
        if (cellWidth <= 0 || cellHeight <= 0 || paneWidth <= 0 || paneHeight <= 0) return MAX_COLUMNS
        val columns = (paneWidth * (spec.sizePercent ?: maxWidthPercent(spec)) / 100 / cellWidth).toInt()
        return if (columns > 0) wrapLimit(textColumns(columns, spec), spec) else MAX_COLUMNS
    }

    /** Ширина под обрезку берёт всю сетку панели; ограничение авторазмера (60) действует только на перенос. */
    private fun textColumns(columns: Int, spec: HudSpec) =
        maxOf(columns - HORIZONTAL_PADDING * 2 - (if (spec.spinner != null) SPINNER_WIDTH else 0), 1)

    private fun wrapLimit(columns: Int, spec: HudSpec) =
        if (spec.sizePercent == null) minOf(columns, MAX_COLUMNS) else columns

    private fun widthPercent(box: Pair<Int, Int>, cellWidth: Double, paneWidth: Double, maxPercent: Int): Int {
        if (paneWidth <= 0) return maxPercent
        val measured = Math.ceil(box.first * cellWidth / paneWidth * 100).toInt()
        return measured.coerceIn(MIN_SIZE_PERCENT, maxPercent)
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

    /** Кодовые точки в строке, используется для подсчёта смещений по кодовым точкам. */
    fun cellCount(text: String) = text.codePointCount(0, text.length)
}

/**
 * Markdown панели в строки с начертаниями, как `HudMarkdown` agtermCore: абзацы, заголовки, списки, цитаты, код,
 * черта, таблицы в псевдографических рамках, **жирный**, *курсив*, ~~зачёркнутый~~, `код`, ссылки и обнаруженные
 * URL/пути (подчёркнуты, снимаются при обрезке по ширине или высоте).
 */
object HudMarkdown {
    const val BOLD = 1
    const val ITALIC = 2
    const val STRIKETHROUGH = 4
    const val DIM = 8
    const val UNDERLINE = 16
    /** Код в обратных кавычках: HUD моноширинный целиком и флаг не смотрит, текст вопроса рисует моноширинным. */
    const val CODE = 32
    /** Автоматически найденный URL или путь (в отличие от явной ссылки Markdown). */
    const val DETECTED_LINK = 64
    private const val ELLIPSIS = "…"
    private const val CODE_INDENT = "  "
    private const val QUOTE_BAR = "│ "
    private const val BULLET = "• "
    private const val MIN_RULE_WIDTH = 3

    data class Span(val offset: Int, val text: String)

    data class Run(
        val text: String,
        val style: Int = 0,
        val link: String? = null,
        val span: Span? = null,
    )

    enum class Kind { TEXT, CODE, TABLE, RULE }

    internal enum class Align { LEFT, CENTER, RIGHT }

    /** Разреженное представление таблицы: хранит только заполненные ячейки и разворачивает рамки лениво по окну. */
    class Table internal constructor(
        internal val aligns: List<Align>,
        internal val widths: IntArray,
        internal val header: List<List<Run>>,
        internal val body: List<List<List<Run>>>,
        internal val totalWidth: Int,
    ) {
        internal val rowCount: Int get() = body.size + 4

        override fun equals(other: Any?): Boolean = other is Table &&
            aligns == other.aligns && widths.contentEquals(other.widths) &&
            header == other.header && body == other.body && totalWidth == other.totalWidth

        override fun hashCode(): Int {
            var result = aligns.hashCode()
            result = 31 * result + widths.contentHashCode()
            result = 31 * result + header.hashCode()
            result = 31 * result + body.hashCode()
            result = 31 * result + totalWidth
            return result
        }
    }

    data class Line(
        val lead: String,
        val hang: String,
        val runs: List<Run>,
        val kind: Kind = Kind.TEXT,
        val table: Table? = null,
    ) {
        companion object { val BLANK = Line("", "", emptyList()) }
    }

    internal class Prepared(
        val lines: List<Line>,
        val laidOut: List<List<List<Run>>>,
        val maxWidth: Int,
        val totalRows: Int,
        val ruleWidth: Int,
    )

    private val fence = Regex("""^\s{0,3}(```|~~~)""")
    private val header = Regex("""^\s{0,3}#{1,6}\s+(.*)$""")
    /** Глубже цитата остаётся текстом: каждый уровень — вызов [lines], и строке из тысяч `>` нужен стек больше обычного. */
    private const val MAX_QUOTES = 16
    private val item = Regex("""^(\s*)([-*+]|\d{1,9}[.)])\s+(.*)$""")
    private val quote = Regex("""^\s{0,3}>\s?(.*)$""")

    private val permittedSchemes = setOf("http", "https", "ftp", "mailto")
    private val automountRoots = listOf(
        "/net", "/network", "/system/volumes/data/home", "/system/volumes/data/net", "/system/volumes/data/network/servers",
    )
    private val urlPrefixes = listOf("https://", "http://", "ftp://", "mailto:", "file:")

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
        fun consumeTable(headerCells: List<String>, aligns: List<Align>, lead: String, hang: String, list: Boolean, startIndex: Int): Int {
            var idx = startIndex
            val body = mutableListOf<List<String>>()
            while (idx < src.size && !startsNonTableBlock(src[idx])) {
                val rowCells = splitTableRow(src[idx]) ?: break
                body += rowCells
                idx++
            }
            emit(listOf(Line(lead, hang, emptyList(), Kind.TABLE, parseTable(headerCells, aligns, body))), list)
            return idx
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
                    val lead = indent + marker
                    val hang = indent + " ".repeat(HudLayout.cellCount(marker))
                    val firstText = m.groupValues[3]
                    if (i + 1 < src.size) {
                        val headerCells = splitTableRow(firstText)
                        val aligns = if (headerCells != null) tableAlignments(src[i + 1]) else null
                        if (headerCells != null && aligns != null && headerCells.size == aligns.size) {
                            i = consumeTable(headerCells, aligns, lead, hang, true, i + 2)
                            continue
                        }
                    }
                    paraLead = lead; paraHang = hang; inList = true
                    paragraph += firstText
                }
                quote.matches(raw) && paragraph.isEmpty() && quotes < MAX_QUOTES -> {
                    val body = mutableListOf<String>()
                    while (i < src.size && quote.matches(src[i]) && src[i].isNotBlank()) { body += quote.find(src[i])!!.groupValues[1]; i++ }
                    emit(lines(body.joinToString("\n"), quotes + 1).map {
                        Line(QUOTE_BAR + it.lead, QUOTE_BAR + it.hang, it.runs, it.kind, it.table)
                    }, false)
                    continue
                }
                i + 1 < src.size -> {
                    val headerCells = splitTableRow(raw)
                    val aligns = if (headerCells != null) tableAlignments(src[i + 1]) else null
                    if (headerCells != null && aligns != null && headerCells.size == aligns.size) {
                        flush()
                        i = consumeTable(headerCells, aligns, "", "", false, i + 2)
                        continue
                    }
                    paragraph += raw
                }
                else -> paragraph += raw
            }
            i++
        }
        flush()
        return out
    }

    private fun startsNonTableBlock(raw: String): Boolean =
        raw.isBlank() || fence.find(raw) != null || isRule(raw) || header.matches(raw) || quote.matches(raw) || item.matches(raw)

    /** Делит строку GFM-таблицы по неэкранированным `|`; возвращает null, если `|` нет или ячеек нет. */
    private fun splitTableRow(raw: String): List<String>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val cells = mutableListOf<String>()
        val cur = StringBuilder()
        var pipes = 0
        var i = 0
        if (trimmed[0] == '|') { pipes++; i = 1 }
        while (i < trimmed.length) {
            val c = trimmed[i]
            if (c == '\\' && i + 1 < trimmed.length) {
                val next = trimmed[i + 1]
                if (next == '|') cur.append('|') else { cur.append('\\'); cur.append(next) }
                i += 2
                continue
            }
            if (c == '|') {
                pipes++
                cells += cur.toString().trim()
                cur.clear()
                i++
                continue
            }
            cur.append(c)
            i++
        }
        if (pipes == 0) return null
        val endedWithPipe = i > 0 && cur.isEmpty() && trimmed.last() == '|' && !(trimmed.length >= 2 && isEscapedPipeAtEnd(trimmed))
        if (!endedWithPipe) cells += cur.toString().trim()
        return cells.takeIf { it.isNotEmpty() }
    }

    private fun isEscapedPipeAtEnd(s: String): Boolean {
        var backslashes = 0
        var k = s.length - 2
        while (k >= 0 && s[k] == '\\') { backslashes++; k-- }
        return backslashes % 2 == 1
    }

    /** Разделительная строка GFM (`|---|:---:|---:|`): без регулярного выражения, линейно по длине. */
    private fun tableAlignments(raw: String): List<Align>? {
        val cells = splitTableRow(raw) ?: return null
        val aligns = ArrayList<Align>(cells.size)
        for (cell in cells) {
            if (cell.isEmpty()) return null
            val left = cell[0] == ':'
            val right = cell.length > 1 && cell[cell.length - 1] == ':'
            val start = if (left) 1 else 0
            val end = cell.length - if (right) 1 else 0
            if (end <= start) return null
            for (k in start until end) if (cell[k] != '-') return null
            aligns += when {
                left && right -> Align.CENTER
                right -> Align.RIGHT
                else -> Align.LEFT
            }
        }
        return aligns
    }

    /** Разбирает только заполненные ячейки и один раз считает ширину столбцов без раздувания пробелами. */
    private fun parseTable(headerCells: List<String>, aligns: List<Align>, bodyRows: List<List<String>>): Table {
        val cols = aligns.size
        val widths = IntArray(cols)
        val header = List(cols) { c ->
            val runs = merged(inline(headerCells[c], BOLD))
            widths[c] = maxOf(widths[c], width(runs))
            runs
        }
        val body = bodyRows.map { r ->
            val limit = minOf(r.size, cols)
            List(limit) { c ->
                val runs = merged(inline(r[c], 0))
                widths[c] = maxOf(widths[c], width(runs))
                runs
            }
        }
        var totalWidth = 1
        for (w in widths) totalWidth += w + 3
        return Table(aligns, widths, header, body, totalWidth)
    }

    /** Материализует одну строку таблицы; при заданном [maxColumns] останавливается на границе обрезки без лишних аллокаций. */
    private fun materializeTableRow(table: Table, rowIndex: Int, prefix: String, maxColumns: Int?): List<Run> {
        val lastIndex = table.rowCount - 1
        return when {
            rowIndex == 0 -> tableBorder(table, prefix, '┌', '┬', '┐', maxColumns)
            rowIndex == 1 -> tableFramed(table, prefix, table.header, maxColumns)
            rowIndex == lastIndex -> tableBorder(table, prefix, '└', '┴', '┘', maxColumns)
            rowIndex == 2 -> tableBorder(table, prefix, '├', '┼', '┤', maxColumns)
            else -> tableFramed(table, prefix, table.body[rowIndex - 3], maxColumns)
        }
    }

    private fun tableBorder(table: Table, prefix: String, left: Char, join: Char, right: Char, maxColumns: Int?): List<Run> {
        val prefixWidth = displayWidth(prefix)
        val fullWidth = prefixWidth + table.totalWidth
        val clip = maxColumns != null && fullWidth > maxColumns
        if (maxColumns != null && maxColumns <= 0) return emptyList()
        val budget = if (clip) maxColumns - 1 else Int.MAX_VALUE
        val sb = StringBuilder(minOf(fullWidth, maxColumns ?: fullWidth))
        var used = 0
        if (prefix.isNotEmpty()) {
            if (!clip) { sb.append(prefix); used += prefixWidth }
            else used += appendClippedText(sb, prefix, budget)
        }
        if (used < budget) { sb.append(left); used++ }
        for (c in table.widths.indices) {
            if (used >= budget) break
            if (c > 0) {
                sb.append(join); used++
                if (used >= budget) break
            }
            val seg = minOf(table.widths[c] + 2, budget - used)
            repeat(seg) { sb.append('─') }
            used += seg
        }
        if (used < budget) sb.append(right)
        return when {
            !clip -> listOf(Run(sb.toString()))
            sb.isEmpty() -> listOf(Run(ELLIPSIS))
            else -> listOf(Run(sb.toString()), Run(ELLIPSIS))
        }
    }

    private fun tableFramed(table: Table, prefix: String, cellsByCol: List<List<Run>>, maxColumns: Int?): List<Run> {
        if (maxColumns != null && maxColumns <= 0) return emptyList()
        val prefixWidth = displayWidth(prefix)
        val fullWidth = prefixWidth + table.totalWidth
        val clip = maxColumns != null && fullWidth > maxColumns
        val budget = if (clip) maxColumns - 1 else Int.MAX_VALUE
        val runs = mutableListOf<Run>()
        val plain = StringBuilder()
        var used = 0
        fun flushPlain() {
            if (plain.isNotEmpty()) {
                runs += Run(plain.toString())
                plain.clear()
            }
        }
        fun appendPlain(s: String) {
            if (s.isEmpty()) return
            if (!clip) { plain.append(s); used += displayWidth(s); return }
            if (used >= budget) return
            used += appendClippedText(plain, s, budget - used)
        }
        fun appendSpaces(count: Int) {
            val take = if (clip) minOf(count, (budget - used).coerceAtLeast(0)) else count
            if (take <= 0) return
            repeat(take) { plain.append(' ') }
            used += take
        }
        fun appendCell(cellRuns: List<Run>) {
            if (cellRuns.isEmpty() || (clip && used >= budget)) return
            val linked = placingLinks(cellRuns.flatMap(::detectingLinks))
            for (run in linked) {
                if (clip && used >= budget) break
                val rw = displayWidth(run.text)
                if (!clip || used + rw <= budget) {
                    if (run.style == 0 && run.link == null && run.span == null) {
                        plain.append(run.text)
                    } else {
                        flushPlain()
                        runs += run
                    }
                    used += rw
                } else {
                    val part = StringBuilder()
                    val taken = appendClippedText(part, run.text, budget - used)
                    if (part.isNotEmpty()) {
                        if (run.style == 0 && run.link == null && run.span == null) plain.append(part)
                        else {
                            flushPlain()
                            runs += Run(part.toString(), run.style, run.link, run.span)
                        }
                    }
                    used += taken
                    // оставшийся бюджет < ширины следующего широкого символа — останавливаемся
                    used = budget
                    break
                }
            }
        }

        if (prefix.isNotEmpty()) appendPlain(prefix)
        appendPlain("│")
        for (c in table.widths.indices) {
            if (clip && used >= budget) break
            val cell = if (c < cellsByCol.size) cellsByCol[c] else emptyList()
            val pad = (table.widths[c] - width(cell)).coerceAtLeast(0)
            val (leftPad, rightPad) = when (table.aligns[c]) {
                Align.LEFT -> 0 to pad
                Align.RIGHT -> pad to 0
                Align.CENTER -> (pad / 2) to (pad - pad / 2)
            }
            appendSpaces(leftPad + 1)
            appendCell(cell)
            appendSpaces(rightPad + 1)
            appendPlain("│")
        }
        if (clip) { flushPlain(); runs += Run(ELLIPSIS) } else flushPlain()
        return runs
    }

    /** Добавляет префикс [text], укладывающийся в [limit] клеток; не рвёт комбинируемые символы и ZWJ-склейки. */
    private fun appendClippedText(out: StringBuilder, text: String, limit: Int): Int {
        var used = 0
        var i = 0
        var afterZwj = false
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val w = codePointWidth(cp, afterZwj)
            if (used + w > limit) break
            val next = i + Character.charCount(cp)
            out.append(text, i, next)
            used += w
            afterZwj = cp == 0x200D
            i = next
        }
        return used
    }

    private fun textLines(rows: List<List<Run>>, lead: String, hang: String) =
        rows.mapIndexed { n, runs -> Line(if (n == 0) lead else hang, hang, runs) }

    /**
     * Только строчная разметка с сохранёнными переносами строк (iOS `inlineOnlyPreservingWhitespace`): для текста
     * Claude перед вопросом. Ссылка остаётся подписью без подчёркивания — цель не открывается.
     */
    fun inlineLines(text: String): List<List<Run>> =
        text.split('\n').map { line -> merged(inline(line.trimEnd('\r'), 0)).map { it.copy(style = it.style and UNDERLINE.inv(), link = null) } }

    /** Строки абзаца: мягкий перенос — пробел, два пробела или `\` в конце — новая строка. */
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
        var noBacktick = false
        var noLink = false
        var noBoldStar = false
        var noBoldUnder = false
        var noStrike = false
        var noItalicStar = false
        var noItalicUnder = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length && text[i + 1] in "\\`*_~[]()#+-.!>|") { plain.append(text[i + 1]); i += 2; continue }
            if (c == '`' && !noBacktick) {
                val end = text.indexOf('`', i + 1)
                if (end > i) { flushText(base); out += Run(sanitized(text.substring(i + 1, end)), base or CODE); i = end + 1; continue }
                noBacktick = true
            }
            if (c == '<') {
                // автоссылка не содержит пробелов и других `<`: остановка на первом же невалидном символе держит сканер линейным
                var end = i + 1
                while (end < text.length && text[end].code in 0x21..0x7e && text[end] != '<' && text[end] != '>') end++
                if (end < text.length && text[end] == '>' && end > i + 1) {
                    val inner = text.substring(i + 1, end)
                    val target = linkTarget(inner)
                    if (target != null && !inner.startsWith("/") && !inner.startsWith("~/")) {
                        flushText(base)
                        out += Run(sanitized(inner), base or UNDERLINE, link = target)
                        i = end + 1; continue
                    }
                }
            }
            if (c == '[' && !noLink) {
                val close = text.indexOf("](", i + 1)
                if (close < 0) {
                    noLink = true
                } else {
                    val end = text.indexOf(')', close + 2)
                    if (end < 0) {
                        noLink = true
                    } else if (close > 0 && end > 0) {
                        flushText(base)
                        val target = linkTarget(text.substring(close + 2, end))
                        val inner = inline(text.substring(i + 1, close), base or (if (target != null) UNDERLINE else 0))
                        out += if (target != null) inner.map { it.copy(link = target) } else inner
                        i = end + 1; continue
                    }
                }
            }
            val mark = when {
                text.startsWith("**", i) -> if (noBoldStar) null else "**" to BOLD
                text.startsWith("__", i) -> if (noBoldUnder) null else "__" to BOLD
                text.startsWith("~~", i) -> if (noStrike) null else "~~" to STRIKETHROUGH
                c == '*' -> if (noItalicStar) null else "*" to ITALIC
                c == '_' -> if (noItalicUnder) null else "_" to ITALIC
                else -> null
            }
            if (mark != null) {
                val (token, style) = mark
                // `_` внутри слова (snake_case) — не курсив
                val wordy = token == "_" && i > 0 && text[i - 1].isLetterOrDigit()
                if (!wordy && i + token.length < text.length && !text[i + token.length].isWhitespace()) {
                    val end = text.indexOf(token, i + token.length)
                    if (end > i + token.length) {
                        flushText(base)
                        out += inline(text.substring(i + token.length, end), base or style)
                        i = end + token.length; continue
                    } else if (end < 0) {
                        when (token) {
                            "**" -> noBoldStar = true
                            "__" -> noBoldUnder = true
                            "~~" -> noStrike = true
                            "*" -> noItalicStar = true
                            "_" -> noItalicUnder = true
                        }
                    }
                }
            }
            plain.append(c); i++
        }
        flushText(base)
        return out
    }

    /** Явная цель ссылки должна быть печатным ASCII и допустимой по политике ссылок (`HudMarkdown.linkTarget`). */
    fun linkTarget(raw: String): String? {
        if (raw.isEmpty() || !raw.all { it.code in 0x21..0x7e }) return null
        return raw.takeIf(::isPermittedLink)
    }

    private fun isPermittedLink(raw: String): Boolean {
        if (raw.isEmpty() || raw.any { it.code < 0x20 || it.code == 0x7f }) return false
        if (raw.startsWith("/") || raw.startsWith("~/")) {
            val expanded = if (raw.startsWith("~/")) "/user" + raw.substring(1) else raw
            return guardedLocalPath(expanded) != null
        }
        val colon = raw.indexOf(':')
        if (colon <= 0) return false
        val scheme = raw.substring(0, colon).lowercase()
        val rest = raw.substring(colon + 1)
        if (rest.isEmpty()) return false
        if (scheme in permittedSchemes) {
            return if (scheme == "mailto") true else rest.startsWith("//") && rest.length > 2
        }
        if (scheme != "file") return false
        val path = when {
            rest.startsWith("///") -> rest.substring(2)
            rest.startsWith("//") -> {
                val slash = rest.indexOf('/', 2)
                if (slash < 0) return false
                val host = rest.substring(2, slash).lowercase().removeSuffix(".")
                if (host.isNotEmpty() && host != "localhost") return false
                rest.substring(slash)
            }
            rest.startsWith("/") -> rest
            else -> return false
        }
        return guardedLocalPath(path) != null
    }

    private fun guardedLocalPath(path: String): String? {
        if (!path.startsWith("/") || path.startsWith("//")) return null
        if (path.any { it.code < 0x20 || it.code == 0x7f }) return null
        val parts = mutableListOf<String>()
        for (comp in path.split('/')) {
            when (comp) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts += comp
            }
        }
        val norm = "/" + parts.joinToString("/")
        val lower = norm.lowercase()
        return if (automountRoots.any { lower == it || lower.startsWith("$it/") }) null else norm
    }

    /**
     * Линейный сканер голых URL и корневых путей (`HudMarkdown.detectingLinks`): без откатов регулярного выражения
     * и без повторного сканирования уже проверенных хвостов. Поддерживает юникодные буквы/цифры в путях и URL.
     */
    internal fun detectingLinks(run: Run): List<Run> {
        if (run.link != null) return listOf(run)
        val text = run.text
        if (text.isEmpty()) return listOf(run)
        val result = mutableListOf<Run>()
        var start = 0
        var i = 0
        while (i < text.length) {
            if (!isPreBoundary(text, i)) { i += Character.charCount(text.codePointAt(i)); continue }
            val urlPrefix = matchUrlPrefix(text, i)
            if (urlPrefix > 0) {
                var end = i + urlPrefix
                while (end < text.length) {
                    val cp = text.codePointAt(end)
                    if (!isUrlCodePoint(cp)) break
                    end += Character.charCount(cp)
                }
                if (end > i + urlPrefix) {
                    val trimmedEnd = trimUrlDestinationEnd(text, i, end)
                    if (trimmedEnd > i + urlPrefix) {
                        val raw = text.substring(i, trimmedEnd)
                        if (isPermittedLink(raw)) {
                            if (start < i) result += Run(text.substring(start, i), run.style)
                            result += Run(raw, run.style or DETECTED_LINK or UNDERLINE, link = raw)
                            start = trimmedEnd
                            i = end
                            continue
                        }
                    }
                    // кандидат не прошёл (например, `file://remote/...` или одни знаки препинания): не сканируем его тело повторно
                    i = end
                    continue
                }
                i += urlPrefix
                continue
            }
            val pathPrefix = when {
                text.startsWith("~/", i) -> 2
                text[i] == '/' -> 1
                else -> 0
            }
            if (pathPrefix > 0) {
                val bodyStart = i + pathPrefix
                if (bodyStart < text.length && text[bodyStart] != '/' && isPathPartCodePoint(text.codePointAt(bodyStart))) {
                    var end = bodyStart
                    var hasDot = false
                    while (end < text.length) {
                        val cp = text.codePointAt(end)
                        if (!isPathPartCodePoint(cp)) break
                        if (cp == '.'.code) hasDot = true
                        end += Character.charCount(cp)
                    }
                    while (end + 1 < text.length && text[end] == ' ' && text[end - 1] != ':' && !startsSchemeOrPath(text, end + 1)) {
                        var next = end + 1
                        var segHasDotOrSlash = false
                        while (next < text.length) {
                            val cp = text.codePointAt(next)
                            if (!isPathPartCodePoint(cp)) break
                            if (cp == '.'.code || cp == '/'.code) segHasDotOrSlash = true
                            next += Character.charCount(cp)
                        }
                        if (next == end + 1) break
                        if (hasDot && !segHasDotOrSlash) break
                        end = next
                    }
                    val scannedEnd = end
                    while (end > bodyStart && (text[end - 1] == ':' || text[end - 1] == ' ')) end--
                    if (end > bodyStart) {
                        if (isSlashCommand(text, i, end)) { i = scannedEnd; continue }
                        val raw = text.substring(i, end)
                        if (isPermittedLink(raw)) {
                            if (start < i) result += Run(text.substring(start, i), run.style)
                            result += Run(raw, run.style or DETECTED_LINK or UNDERLINE, link = raw)
                            start = end
                            i = end
                            continue
                        }
                    }
                    i = scannedEnd
                    continue
                }
            }
            i += Character.charCount(text.codePointAt(i))
        }
        if (result.isEmpty()) return listOf(run)
        if (start < text.length) result += Run(text.substring(start), run.style)
        return result
    }

    private fun isPreBoundary(text: String, index: Int): Boolean {
        if (index == 0) return true
        val prev = text.codePointBefore(index)
        return !(isWordCodePoint(prev) || prev == ':'.code || prev == '/'.code || prev == '.'.code)
    }

    private fun matchUrlPrefix(text: String, index: Int): Int {
        for (prefix in urlPrefixes) {
            if (text.regionMatches(index, prefix, 0, prefix.length, ignoreCase = true)) return prefix.length
        }
        return 0
    }

    /** Соответствует `\w` в ICU/NSRegularExpression: юникодные буквы, цифры, объединяющие знаки и `_`. */
    private fun isWordCodePoint(cp: Int): Boolean =
        Character.isLetterOrDigit(cp) || cp == '_'.code ||
            Character.getType(cp).let {
                it == Character.NON_SPACING_MARK.toInt() ||
                    it == Character.COMBINING_SPACING_MARK.toInt() ||
                    it == Character.ENCLOSING_MARK.toInt() ||
                    it == Character.CONNECTOR_PUNCTUATION.toInt()
            }

    private fun isUrlCodePoint(cp: Int): Boolean =
        isWordCodePoint(cp) || (cp < 128 && cp.toChar() in "-.~:/?#@!$&*+,;=%()[]")

    private fun isPathPartCodePoint(cp: Int): Boolean =
        isWordCodePoint(cp) || (cp < 128 && cp.toChar() in "-.~:/?#@!$&*+;=%")

    private fun startsSchemeOrPath(text: String, pos: Int): Boolean {
        if (text.startsWith("/", pos) || text.startsWith("./", pos) || text.startsWith("../", pos) || text.startsWith("~/", pos)) return true
        var k = pos
        while (k < text.length) {
            val cp = text.codePointAt(k)
            if (!isWordCodePoint(cp)) break
            k += Character.charCount(cp)
        }
        return k > pos && text.startsWith("://", k)
    }

    /** Сохраняет сбалансированные скобки в URL (включая IPv6 `[::1]`) и сдвигает конец перед `.` / `,` без копий строк. */
    private fun trimUrlDestinationEnd(text: String, start: Int, rawEnd: Int): Int {
        val brackets = ArrayDeque<Pair<Char, Int>>()
        var end = rawEnd
        for (idx in start until rawEnd) {
            when (val ch = text[idx]) {
                '(' -> brackets.addLast(')' to idx)
                '[' -> brackets.addLast(']' to idx)
                ')', ']' -> {
                    if (brackets.lastOrNull()?.first != ch) { end = idx; break }
                    brackets.removeLast()
                }
            }
        }
        var trimmed = brackets.firstOrNull()?.second ?: end
        while (trimmed > start && (text[trimmed - 1] == '.' || text[trimmed - 1] == ',')) trimmed--
        return trimmed
    }

    /** Отличает слеш-команду `/help` от пути: первое слово без вложенного `/` и без `.`, без аллокаций. */
    private fun isSlashCommand(text: String, start: Int, end: Int): Boolean {
        if (text[start] != '/') return false
        var headEnd = start
        while (headEnd < end && text[headEnd] != ' ') headEnd++
        while (headEnd > start && text[headEnd - 1] in ".,;:!?") headEnd--
        for (k in (start + 1) until headEnd) {
            val ch = text[k]
            if (ch == '/' || ch == '.') return false
        }
        return true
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

    /** Измеряет строки и переносит только не-табличный текст; таблицы дают ширину и число строк за O(1). */
    internal fun prepare(lines: List<Line>, width: Int): Prepared {
        var widest = 0
        var totalRows = 0
        val laidOut = lines.map { line ->
            when {
                line.kind == Kind.RULE -> { totalRows++; emptyList() }
                line.table != null -> {
                    val prefixW = maxOf(displayWidth(line.lead), displayWidth(line.hang))
                    widest = maxOf(widest, prefixW + line.table.totalWidth)
                    totalRows += line.table.rowCount
                    emptyList()
                }
                else -> {
                    val linked = line.copy(runs = placingLinks(line.runs.flatMap(::detectingLinks)))
                    val result = wrapped(linked, width)
                    widest = maxOf(widest, result.maxOfOrNull(::width) ?: 0)
                    totalRows += result.size
                    result
                }
            }
        }
        val ruleWidth = minOf(maxOf(widest, MIN_RULE_WIDTH), width)
        var maxWidth = widest
        for (line in lines) {
            if (line.kind == Kind.RULE) maxWidth = maxOf(maxWidth, displayWidth(line.lead) + maxOf(ruleWidth - displayWidth(line.lead), MIN_RULE_WIDTH))
        }
        return Prepared(lines, laidOut, maxWidth, totalRows, ruleWidth)
    }

    /** Разворачивает только видимые [limit] строк и обрезает их до [columns], не аллоцируя скрытые строки и хвосты таблиц. */
    internal fun fittedPrepared(prepared: Prepared, columns: Int, limit: Int): List<List<Run>> {
        if (limit <= 0 || columns <= 0) return emptyList()
        val overflow = prepared.totalRows > limit
        val keep = if (overflow) limit - 1 else prepared.totalRows
        val kept = ArrayList<List<Run>>(minOf(prepared.totalRows, limit))
        var emitted = 0
        for (idx in prepared.lines.indices) {
            if (emitted >= keep) break
            val line = prepared.lines[idx]
            when {
                line.kind == Kind.RULE -> {
                    for (row in wrapped(line, prepared.ruleWidth)) {
                        if (emitted >= keep) break
                        kept += clipped(row, columns)
                        emitted++
                    }
                }
                line.table != null -> {
                    val take = minOf(line.table.rowCount, keep - emitted)
                    for (r in 0 until take) {
                        kept += materializeTableRow(line.table, r, if (r == 0) line.lead else line.hang, columns)
                        emitted++
                    }
                }
                else -> {
                    for (row in prepared.laidOut[idx]) {
                        if (emitted >= keep) break
                        kept += clipped(row, columns)
                        emitted++
                    }
                }
            }
        }
        if (overflow) kept += clipped(listOf(Run("$ELLIPSIS ${prepared.totalRows - keep} more", DIM)), columns)
        return unlinkingCutTargets(kept)
    }

    /** Строки по ширине: текст — по словам, код — жёстко, таблица — без переноса, черта — по самой широкой строке. */
    fun rows(lines: List<Line>, width: Int): List<List<Run>> {
        val prepared = prepare(lines, width)
        return prepared.lines.indices.flatMap { idx ->
            val line = prepared.lines[idx]
            when {
                line.kind == Kind.RULE -> wrapped(line, prepared.ruleWidth)
                line.table != null -> List(line.table.rowCount) { r ->
                    materializeTableRow(line.table, r, if (r == 0) line.lead else line.hang, null)
                }
                else -> prepared.laidOut[idx]
            }
        }
    }

    /** Помечает каждое вхождение ссылки полным видимым текстом и смещением, чтобы отследить обрезку. */
    private fun placingLinks(runs: List<Run>): List<Run> {
        val out = runs.toMutableList()
        var start = 0
        while (start < out.size) {
            val link = out[start].link
            if (link == null) { start++; continue }
            var end = start + 1
            while (end < out.size && out[end].link == link) end++
            val text = out.subList(start, end).joinToString("") { it.text }
            var offset = 0
            for (idx in start until end) {
                out[idx] = out[idx].copy(span = Span(offset, text))
                offset += out[idx].text.codePointCount(0, out[idx].text.length)
            }
            start = end
        }
        return out
    }

    /** Не больше [limit] строк (последняя — «… N more») и не шире [columns] (обрезка с «…», обрезанные ссылки снимаются). */
    fun fitted(rows: List<List<Run>>, columns: Int, limit: Int): List<List<Run>> {
        if (limit <= 0 || columns <= 0) return emptyList()
        var kept = rows
        if (rows.size > limit) {
            kept = rows.take(limit - 1)
            kept = kept + listOf(listOf(Run("$ELLIPSIS ${rows.size - kept.size} more", DIM)))
        }
        return unlinkingCutTargets(kept.map { clipped(it, columns) })
    }

    /** Снимает цель и подчёркивание у каждой ссылки, чей видимый текст был обрезан по ширине или высоте (`HudMarkdown.unlinkingCutTargets`). */
    private fun unlinkingCutTargets(rows: List<List<Run>>): List<List<Run>> {
        fun blank(cps: IntArray, from: Int, to: Int): Boolean {
            for (k in from until to) if (cps[k] != ' '.code) return false
            return true
        }
        class Chain(val link: String, val label: String, val cps: IntArray, val whole: Boolean, var reached: Int) {
            var complete = false
        }
        val chains = mutableListOf<Chain>()
        val chainOf = mutableListOf<Int>()
        for (row in rows) for (run in row) {
            val span = run.span ?: continue
            val link = run.link ?: continue
            val end = span.offset + run.text.codePointCount(0, run.text.length)
            val last = chains.lastOrNull()
            if (last != null && last.link == link && last.label == span.text &&
                last.reached <= span.offset && blank(last.cps, last.reached, span.offset)) {
                last.reached = end
            } else {
                val cps = span.text.codePoints().toArray()
                chains += Chain(link, span.text, cps, blank(cps, 0, span.offset), end)
            }
            chainOf += chains.lastIndex
        }
        for (chain in chains) chain.complete = chain.whole && blank(chain.cps, chain.reached, chain.cps.size)
        var next = 0
        val strip = (DETECTED_LINK or UNDERLINE).inv()
        return rows.map { row ->
            row.map { run ->
                if (run.span == null || run.link == null) return@map run
                if (chains[chainOf[next++]].complete) run
                else Run(run.text, run.style and strip)
            }
        }
    }

    private fun clipped(row: List<Run>, columns: Int): List<Run> {
        if (width(row) <= columns) return row
        val budget = columns - 1
        val kept = mutableListOf<Cell>()
        var used = 0
        for (c in cells(row)) {
            if (used + c.width > budget) break
            kept += c
            used += c.width
        }
        return merged(kept) + Run(ELLIPSIS)
    }

    /** Ширина строки в клетках моноширинного шрифта. */
    fun width(row: List<Run>) = row.sumOf { displayWidth(it.text) }

    /** Визуальная ширина строки в клетках: CJK и эмодзи — 2, комбинируемые и ZWJ-склейки — 0. */
    fun displayWidth(text: String): Int {
        var total = 0
        var i = 0
        var afterZwj = false
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            total += codePointWidth(cp, afterZwj)
            afterZwj = cp == 0x200D
        }
        return total
    }

    private fun codePointWidth(cp: Int, afterZwj: Boolean): Int {
        if (cp == 0x200D || cp == 0x200C) return 0
        if (cp in 0x1F3FB..0x1F3FF || cp in 0xFE00..0xFE0F || cp in 0xE0100..0xE01EF) return 0
        val type = Character.getType(cp)
        if (type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.FORMAT.toInt() || type == Character.CONTROL.toInt()) return 0
        if (afterZwj) return 0
        return if (isWide(cp)) 2 else 1
    }

    private fun isWide(cp: Int): Boolean =
        cp in 0x1100..0x115F ||
            cp == 0x2329 || cp == 0x232A ||
            cp in 0x231A..0x231B || cp in 0x23E9..0x23F3 || cp in 0x23F8..0x23FA ||
            cp in 0x25FD..0x25FE ||
            cp in 0x2600..0x27BF ||
            cp == 0x2B50 || cp == 0x2B55 ||
            cp in 0x2E80..0x303E ||
            cp in 0x3040..0xA4CF ||
            cp in 0xA960..0xA97C ||
            cp in 0xAC00..0xD7A3 ||
            cp in 0xF900..0xFAFF ||
            cp in 0xFE10..0xFE19 ||
            cp in 0xFE30..0xFE6F ||
            cp in 0xFF00..0xFF60 ||
            cp in 0xFFE0..0xFFE6 ||
            cp in 0x1F300..0x1FAFF ||
            cp in 0x20000..0x3FFFD

    private data class Cell(val cp: Int, val width: Int, val style: Int, val link: String? = null, val span: Span? = null)

    private fun cells(runs: List<Run>): List<Cell> {
        val out = mutableListOf<Cell>()
        for (run in runs) {
            var afterZwj = false
            var index = 0
            var i = 0
            while (i < run.text.length) {
                val cp = run.text.codePointAt(i)
                i += Character.charCount(cp)
                val w = codePointWidth(cp, afterZwj)
                afterZwj = cp == 0x200D
                val cellSpan = run.span?.let { Span(it.offset + index, it.text) }
                out += Cell(cp, w, run.style, run.link, cellSpan)
                index++
            }
        }
        return out
    }

    private fun merged(cells: List<Cell>): List<Run> {
        val runs = mutableListOf<Run>()
        val text = StringBuilder()
        var style = -1
        var link: String? = null
        var span: Span? = null
        var count = 0
        fun flush() {
            if (text.isNotEmpty()) {
                runs += Run(text.toString(), style, link, span)
                text.clear()
                count = 0
            }
        }
        for (c in cells) {
            val contiguousSpan = span == null && c.span == null ||
                (span != null && c.span != null && span.text == c.span.text && span.offset + count == c.span.offset)
            if (text.isNotEmpty() && (c.style != style || c.link != link || !contiguousSpan)) flush()
            if (text.isEmpty()) { style = c.style; link = c.link; span = c.span }
            text.appendCodePoint(c.cp)
            count++
        }
        flush()
        return runs
    }

    @JvmName("mergedRuns")
    private fun merged(runs: List<Run>) = merged(cells(runs.filter { it.text.isNotEmpty() }))

    private fun prefixed(prefix: String, runs: List<Run>) = if (prefix.isEmpty()) runs else listOf(Run(prefix)) + runs

    private fun wrapped(line: Line, width: Int): List<List<Run>> {
        val leadWidth = displayWidth(line.lead)
        if (line.kind == Kind.RULE) return listOf(prefixed(line.lead, listOf(Run("─".repeat(maxOf(width - leadWidth, MIN_RULE_WIDTH))))))
        if (line.kind == Kind.TABLE) return listOf(prefixed(line.lead, line.runs))
        val first = maxOf(width - leadWidth, 1)
        val rest = maxOf(width - displayWidth(line.hang), 1)
        val all = cells(line.runs)
        val broken = if (line.kind == Kind.CODE) hardWrapped(all, first, rest) else wordWrapped(all, first, rest)
        return broken.mapIndexed { n, row -> prefixed(if (n == 0) line.lead else line.hang, merged(row)) }
    }

    private fun takePrefix(cells: List<Cell>, from: Int, limit: Int): Int {
        var idx = from
        var used = 0
        while (idx < cells.size) {
            val w = cells[idx].width
            if (idx > from && used + w > limit) break
            used += w
            idx++
            // приклеиваем к уже взятому символу все следующие символы нулевой ширины (комбинируемые / ZWJ)
            while (idx < cells.size && cells[idx].width == 0) idx++
        }
        return idx
    }

    private fun hardWrapped(cells: List<Cell>, first: Int, rest: Int): List<List<Cell>> {
        val rows = mutableListOf<List<Cell>>()
        var pos = 0
        do {
            val limit = if (rows.isEmpty()) first else rest
            val next = takePrefix(cells, pos, limit)
            rows += cells.subList(pos, next)
            pos = next
        } while (pos < cells.size)
        return rows
    }

    private fun wordWrapped(cells: List<Cell>, first: Int, rest: Int): List<List<Cell>> {
        val rows = mutableListOf<List<Cell>>()
        var current = listOf<Cell>()
        var currentWidth = 0
        fun limit() = if (rows.isEmpty()) first else rest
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
            val piece = if (index == 0) s + w else w
            val pieceWidth = piece.sumOf { it.width }
            val sepWidth = s.sumOf { it.width }
            if (current.isNotEmpty()) {
                if (currentWidth + sepWidth + pieceWidth <= limit()) {
                    current = current + s + piece
                    currentWidth += sepWidth + pieceWidth
                    return@forEachIndexed
                }
                rows += current; current = emptyList(); currentWidth = 0
            }
            var pos = 0
            var remWidth = pieceWidth
            while (pos < piece.size && remWidth > limit()) {
                val next = takePrefix(piece, pos, limit())
                val slice = piece.subList(pos, next)
                rows += slice
                remWidth -= slice.sumOf { it.width }
                pos = next
            }
            if (pos < piece.size) {
                current = piece.subList(pos, piece.size)
                currentWidth = remWidth
            }
        }
        if (current.isNotEmpty() || rows.isEmpty()) rows += current
        return rows
    }
}
