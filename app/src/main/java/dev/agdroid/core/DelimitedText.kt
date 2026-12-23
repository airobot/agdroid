package dev.agdroid.core

/**
 * CSV или TSV колонками (`agtermCore/DelimitedText.swift`, #1339): запись — строка, ячейки без кавычек и добиты
 * пробелами до ширины колонки. Первую строку страница рисует жирной и держит наверху.
 */
object DelimitedText {
    /** Шире колонка не бывает: длинная ячейка показана целиком и сдвигает остаток своей строки, поиск её не теряет. */
    const val MAX_COLUMN = 80
    private const val GAP = 2
    private const val COMMA = 0x2C.toByte()
    private const val SEMICOLON = 0x3B.toByte()
    private const val TAB = 0x09.toByte()
    private const val QUOTE = 0x22.toByte()
    private const val LF = 0x0A.toByte()
    private const val SPACE = 0x20.toByte()
    private val BREAK_MARK = "↵".toByteArray()
    private val LTR_MARK = "\u200E".toByteArray()
    private val BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    /**
     * Раскладка [text] в пределах [budget] байт UTF-8; запись, которая не влезает, остаётся как написана. С [tabs]
     * ячейки делятся табуляцией, иначе запятой или точкой с запятой. Запись в несколько строк (перенос в кавычках)
     * начинает их все на своей одной строке.
     */
    fun format(text: String, tabs: Boolean, budget: Int): JsonLines.Formatted {
        val source = droppingDirectionControls(strippingEscapes(text.replace("\r\n", "\n").replace('\r', '\n')).toByteArray())
        val table = Table(source, if (tabs) TAB else separator(source))
        val out = java.io.ByteArrayOutputStream(minOf(budget, source.size * 2).coerceAtLeast(16))
        val starts = mutableListOf<Int>()
        var row = 0
        table.records.forEach { record ->
            val ended = record.end < source.size
            val left = budget - out.size() - (source.size - record.end)
            if (table.size(record) <= left) {
                table.write(record, out)
                repeat(record.lines) { starts += row }
                row += 1
            } else {
                out.write(source, record.start, record.end - record.start)
                for (r in row until row + record.lines) starts += r
                row += record.lines
            }
            if (ended) out.write(LF.toInt())
        }
        starts += row
        return JsonLines.Formatted(out.toString(Charsets.UTF_8), starts)
    }

    // escape-последовательности терминала в файле не текст и сбили бы ширину колонок
    private fun strippingEscapes(s: String) = s.replace(Regex("\u001B(\\[[0-?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(\u0007|\u001B\\\\)|[@-Z\\\\-_])"), "")

    // U+202A…U+202E и U+2066…U+2069 действуют дальше своей ячейки и переставили бы колонки после неё
    private fun droppingDirectionControls(source: ByteArray): ByteArray {
        val kept = java.io.ByteArrayOutputStream(source.size)
        var at = 0
        while (at < source.size) {
            if (source[at] == 0xE2.toByte() && at + 2 < source.size) {
                val mid = source[at + 1].toInt() and 0xFF
                val last = source[at + 2].toInt() and 0xFF
                if (mid == 0x80 && last in 0xAA..0xAE || mid == 0x81 && last in 0xA6..0xA9) { at += 3; continue }
            }
            kept.write(source[at].toInt())
            at += 1
        }
        return kept.toByteArray()
    }

    // Excel пишет точку с запятой там, где запятая — десятичный знак: побеждает та, что чаще в первой записи
    private fun separator(source: ByteArray): Byte {
        // один проход на оба: ячейка в кавычках прячет разделители внутри, какой бы файл ни выбрал
        val either = byteArrayOf(COMMA, SEMICOLON)
        var at = contentStart(source)
        var commas = 0
        var semicolons = 0
        while (true) {
            at = quotedEnd(source, at, either) ?: at
            while (at < source.size && source[at] !in either && source[at] != LF) at += 1
            if (at >= source.size || source[at] == LF) return if (semicolons > commas) SEMICOLON else COMMA
            if (source[at] == COMMA) commas += 1 else semicolons += 1
            at += 1
        }
    }

    // метка порядка байтов от Excel прячет кавычку, открывающую первую ячейку
    private fun contentStart(source: ByteArray) =
        if (source.size >= 3 && source[0] == BOM[0] && source[1] == BOM[1] && source[2] == BOM[2]) 3 else 0

    // где кончается ячейка в кавычках, открытая в [open], — после закрывающей кавычки; null, если кавычки там нет или
    // следующая одиночная кавычка не кончает ячейку: незакрытая кавычка — текст и не съедает записи после себя
    private fun quotedEnd(source: ByteArray, open: Int, separators: ByteArray): Int? {
        if (open >= source.size || source[open] != QUOTE) return null
        var at = open + 1
        while (at < source.size) {
            if (source[at] != QUOTE) { at += 1; continue }
            at += 1
            if (at >= source.size || source[at] != QUOTE) {
                return if (at == source.size || source[at] in separators || source[at] == LF) at else null
            }
            at += 1
        }
        return null
    }

    /** Запись как написана — от [start] до [end] без перевода строки; её ячейки — с [firstCell] до [lastCell] (не включая). */
    private class Record(val start: Int, val end: Int, val firstCell: Int, val lastCell: Int, val lines: Int)

    private class Table(source: ByteArray, separator: Byte) {
        val records = mutableListOf<Record>()
        // текст всех ячеек подряд и где кончается каждая
        private val text = Buf(source.size)
        private val ends = mutableListOf<Int>()
        private val widths = mutableListOf<Int>()
        private val columns = mutableListOf<Int>()

        init {
            var at = contentStart(source)
            val seps = byteArrayOf(separator)
            while (at < source.size) {
                val start = at
                val firstCell = ends.size
                var lines = 1
                while (true) {
                    val end = quotedEnd(source, at, seps)
                    if (end != null) {
                        lines += appendQuoted(source, at + 1, end - 1)
                        at = end
                    }
                    while (at < source.size && source[at] != separator && source[at] != LF) {
                        text.write((if (source[at] == TAB) SPACE else source[at]).toInt())
                        at += 1
                    }
                    endCell()
                    if (at >= source.size || source[at] != separator) break
                    at += 1
                }
                records += Record(start, at, firstCell, ends.size, lines)
                at += 1
            }
            records.forEach { r ->
                // последняя ячейка строки не добивается, ей место не нужно: строка-комментарий колонки не трогает
                for ((column, cell) in (r.firstCell until r.lastCell - 1).withIndex()) {
                    if (column == columns.size) columns += 0
                    if (widths[cell] <= MAX_COLUMN) columns[column] = maxOf(columns[column], widths[cell])
                }
            }
        }

        // ячейка без внешних кавычек; возвращает число переводов строки в ней
        private fun appendQuoted(source: ByteArray, from: Int, until: Int): Int {
            var breaks = 0
            var at = from
            while (at < until) {
                when (source[at]) {
                    QUOTE -> { text.write(QUOTE.toInt()); at += 1 }
                    LF -> { text.write(BREAK_MARK); breaks += 1 }
                    TAB -> text.write(SPACE.toInt())
                    else -> text.write(source[at].toInt())
                }
                at += 1
            }
            return breaks
        }

        private fun endCell() {
            val start = ends.lastOrNull() ?: 0
            val cell = String(text.data, start, text.size - start, Charsets.UTF_8)
            widths += width(cell)
            // пробелы между двумя ячейками справа налево сливают их в один отрезок, нарисованный с ячейками наоборот
            if (isRightToLeft(cell)) text.write(LTR_MARK)
            ends += text.size
        }

        private fun cellStart(cell: Int) = if (cell == 0) 0 else ends[cell - 1]

        private fun padding(r: Record, cell: Int) =
            if (cell == r.lastCell - 1) 0 else maxOf(0, columns[cell - r.firstCell] - widths[cell]) + GAP

        fun size(r: Record) = (r.firstCell until r.lastCell).sumOf { ends[it] - cellStart(it) + padding(r, it) }

        fun write(r: Record, out: java.io.ByteArrayOutputStream) {
            for (cell in r.firstCell until r.lastCell) {
                out.write(text.data, cellStart(cell), ends[cell] - cellStart(cell))
                repeat(padding(r, cell)) { out.write(SPACE.toInt()) }
            }
        }
    }

    /** Растущий массив байт: ByteArrayOutputStream копирует весь буфер на каждое чтение. */
    private class Buf(capacity: Int) {
        var data = ByteArray(maxOf(16, capacity))
        var size = 0
        fun write(b: Int) { if (size == data.size) data = data.copyOf(data.size * 2); data[size++] = b.toByte() }
        fun write(bs: ByteArray) = bs.forEach { write(it.toInt()) }
    }

    private fun width(cell: String): Int {
        var w = 0
        var i = 0
        while (i < cell.length) {
            val cp = cell.codePointAt(i)
            w += when {
                cp == 0x200E || cp == 0x200F -> 0
                // вариант-селектор U+FE0F просит эмодзи у знака перед ним: тот уже посчитан за одну колонку
                cp == 0xFE0F -> 1
                Character.getType(cp) == Character.NON_SPACING_MARK.toInt() -> 0
                isWide(cp) -> 2
                else -> 1
            }
            i += Character.charCount(cp)
        }
        return w
    }

    private fun isRightToLeft(cell: String) = cell.codePoints().anyMatch {
        it in 0x0590..0x08FF || it == 0x200F || it in 0xFB1D..0xFDFF || it in 0xFE70..0xFEFC || it in 0x10800..0x10FFF || it in 0x1E800..0x1EFFF
    }

    private fun isWide(cp: Int) = cp in 0x1100..0x115F || cp in 0x2E80..0xA4CF || cp in 0xAC00..0xD7A3 || cp in 0xF900..0xFAFF ||
        cp in 0xFE30..0xFE6F || cp in 0xFF00..0xFF60 || cp in 0xFFE0..0xFFE6 || cp in 0x1F300..0x1FAFF || cp in 0x20000..0x3FFFD
}
