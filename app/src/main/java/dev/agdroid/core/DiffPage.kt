package dev.agdroid.core

/**
 * Разбор патча для текстовой страницы (как iOS `TextPage.diffSections` и `text.js` `diffRows`/`changeBlocks`):
 * вид каждой строки, блоки изменений (подряд идущие `-`/`+` внутри ханка) и файлы патча.
 */
object DiffPage {
    /** Вид строки: ' ' — контекст ханка, '-' / '+' — изменение, '\\' — «No newline», 'h' — заголовок вне ханка. */
    fun kinds(lines: List<String>): CharArray {
        var old = 0; var added = 0
        return CharArray(lines.size) { i ->
            val row = lines[i]
            if (old > 0 || added > 0) {
                if (row.startsWith("\\")) return@CharArray '\\'
                val kind = if (row.startsWith("-") || row.startsWith("+")) row[0] else ' '
                if (kind != '+') old -= 1
                if (kind != '-') added -= 1
                if (old <= 0 && added <= 0) { old = 0; added = 0 }
                kind
            } else {
                hunkCounts(row)?.let { (o, a) -> old = o; added = a }
                'h'
            }
        }
    }

    /** Есть ли в патче унифицированный ханк (иначе рендерим как обычный текст/diff-грамматику). */
    fun hasHunk(kinds: CharArray): Boolean = kinds.any { it != 'h' }

    /** Языки файлов патча по строкам `--- `/`+++ ` (как `TextPage.diffLanguages` в agtermCore). */
    fun languages(text: String): Map<String, String> {
        val found = LinkedHashMap<String, String>()
        for (raw in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            val row = AnsiText.stripEscapes(raw)
            if (!row.startsWith("--- ") && !row.startsWith("+++ ")) continue
            val path = row.substring(4).substringBefore('\t')
            val file = if (path.length > 1 && path.startsWith("\"") && path.endsWith("\"")) path.substring(1, path.length - 1) else path
            val lang = TextPage.grammar(file)
            if (lang != null) found[path] = lang
        }
        return found
    }

    /** Блоки изменений: первая и последняя строка (с 0). «No newline» блок не рвёт. */
    fun blocks(kinds: CharArray): List<IntArray> {
        val out = mutableListOf<IntArray>()
        var first = -1; var last = -1
        kinds.forEachIndexed { i, k ->
            if (k == '\\') return@forEachIndexed
            if (k == '-' || k == '+') { if (first < 0) first = i; last = i; return@forEachIndexed }
            if (first >= 0) out += intArrayOf(first, last)
            first = -1
        }
        if (first >= 0) out += intArrayOf(first, last)
        return out
    }

    data class Section(val path: String, val line: Int)

    /** Файлы патча по порядку, каждый — со строки своего заголовка (с 0). */
    fun sections(text: String): List<Section> {
        val rows = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').map(::stripEscapes)
        val out = mutableListOf<Section>()
        var open: Pair<Int, Boolean>? = null
        var old = 0; var added = 0
        var i = 0
        while (i < rows.size) {
            val row = rows[i]
            if (old > 0 || added > 0) {
                if (!row.startsWith("\\")) {
                    if (!row.startsWith("+")) old -= 1
                    if (!row.startsWith("-")) added -= 1
                    if (old <= 0 && added <= 0) { old = 0; added = 0 }
                }
                i++; continue
            }
            when {
                row.startsWith("diff --git ") -> {
                    val (from, to) = gitPaths(row.substring(11))
                    val prefixed = from.startsWith("a/") && to.startsWith("b/")
                    out += Section(if (prefixed) to.substring(2) else to, i)
                    open = out.size - 1 to prefixed
                }
                row.startsWith("diff ") -> open = null
                row.startsWith("--- ") && i + 1 < rows.size && rows[i + 1].startsWith("+++ ") -> {
                    val from = headerPath(row); val to = headerPath(rows[i + 1])
                    var path = if (to == "/dev/null") from else to
                    val o = open
                    if (o != null) {
                        if (o.second && (path.startsWith("a/") || path.startsWith("b/"))) path = path.substring(2)
                        out[o.first] = Section(path, out[o.first].line)
                    } else out += Section(path, i)
                    open = null
                    i++
                }
                else -> hunkCounts(row)?.let { (o, a) -> old = o; added = a }
            }
            i++
        }
        return out
    }

    private val HUNK = Regex("^@@ -\\d+(?:,(\\d+))? \\+\\d+(?:,(\\d+))? @@")
    private fun hunkCounts(row: String): Pair<Int, Int>? = HUNK.find(row)?.let {
        (it.groupValues[1].toIntOrNull() ?: 1) to (it.groupValues[2].toIntOrNull() ?: 1)
    }

    private fun headerPath(row: String): String {
        val path = row.substring(4).substringBefore('\t')
        return if (path.startsWith("\"")) unquoted(path).first else path
    }

    private fun gitPaths(rest: String): Pair<String, String> {
        if (rest.startsWith("\"")) {
            val (first, end) = unquoted(rest)
            val tail = rest.substring(end).trimStart(' ')
            return first to (if (tail.startsWith("\"")) unquoted(tail).first else tail)
        }
        val q = rest.lastIndexOf(" \"")
        if (q >= 0) return rest.substring(0, q) to unquoted(rest.substring(q + 1)).first
        if (rest.length % 2 == 1 && rest[rest.length / 2] == ' ') {
            val from = rest.substring(0, rest.length / 2); val to = rest.substring(rest.length / 2 + 1)
            val prefixed = from.startsWith("a/") && to.startsWith("b/")
            if (from == to || (prefixed && from.substring(2) == to.substring(2))) return from to to
        }
        if (rest.startsWith("a/")) rest.lastIndexOf(" b/").takeIf { it >= 0 }?.let { return rest.substring(0, it) to rest.substring(it + 1) }
        val sp = rest.indexOf(' ')
        return if (sp < 0) rest to rest else rest.substring(0, sp) to rest.substring(sp + 1)
    }

    /** Путь в кавычках, как его пишет git (восьмеричные байты UTF-8), и где кончается закрывающая кавычка. */
    private fun unquoted(q: String): Pair<String, Int> {
        val bytes = java.io.ByteArrayOutputStream()
        var i = 1
        while (i < q.length) {
            val c = q[i++]
            if (c == '"') return bytes.toString(Charsets.UTF_8.name()) to i
            if (c != '\\' || i >= q.length) { bytes.write(c.toString().toByteArray()); continue }
            val e = q[i++]
            val oct = e.toString() + q.substring(i, minOf(i + 2, q.length))
            if (oct.length == 3 && oct.all { it in '0'..'7' }) { bytes.write(oct.toInt(8)); i += 2; continue }
            val named = mapOf('n' to 0x0A, 't' to 0x09, 'r' to 0x0D, 'a' to 0x07, 'b' to 0x08, 'f' to 0x0C, 'v' to 0x0B)
            named[e]?.let { bytes.write(it) } ?: bytes.write(e.toString().toByteArray())
        }
        return bytes.toString(Charsets.UTF_8.name()) to q.length
    }

    fun stripEscapes(s: String) = AnsiText.stripEscapes(s)
}

/**
 * Раскладка JSON Lines (как iOS `JSONLines.format`): строка с объектом или массивом расходится по строкам с отступом
 * из её же токенов (порядок ключей, повторы, экранирование и числа как в файле). Остальное — как написано.
 * [starts] — для каждой строки файла первая строка раскладки, в конце — их число.
 */
object JsonLines {
    data class Formatted(val text: String, val starts: List<Int>)

    fun format(text: String, budget: Int): Formatted {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        val all = normalized.toByteArray()
        val lines = split(all)
        val trailing = lines.size > 1 && lines.last().isEmpty()
        val src = if (trailing) lines.dropLast(1) else lines
        val out = java.io.ByteArrayOutputStream(all.size)
        val starts = ArrayList<Int>(src.size + 1)
        var row = 0
        var rest = all.size
        src.forEachIndexed { index, line ->
            starts += row
            val sep = if (index < src.size - 1 || trailing) 1 else 0
            rest -= line.size + sep
            val laid = laidOut(line, budget - out.size() - rest - sep)
            if (laid != null) { out.write(laid.first); row += laid.second } else { out.write(line); row += 1 }
            if (sep == 1) out.write(0x0A)
        }
        starts += row
        return Formatted(out.toString(Charsets.UTF_8.name()), starts)
    }

    private fun split(b: ByteArray): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        var s = 0
        for (i in b.indices) if (b[i] == 0x0A.toByte()) { out += b.copyOfRange(s, i); s = i + 1 }
        out += b.copyOfRange(s, b.size)
        return out
    }

    private fun space(b: Int) = b == 0x20 || b == 0x09 || b == 0x0A || b == 0x0D

    private fun laidOut(line: ByteArray, limit: Int): Pair<ByteArray, Int>? {
        val first = line.firstOrNull { !space(it.toInt()) }?.toInt() ?: return null
        if (first != 0x7B && first != 0x5B) return null
        if (!valid(line)) return null
        val out = java.io.ByteArrayOutputStream(line.size * 2)
        var rows = 1; var depth = 0; var inString = false; var escaped = false
        fun newline() { out.write(0x0A); repeat(depth * 2) { out.write(0x20) }; rows += 1 }
        var i = 0
        while (i < line.size) {
            val b = line[i].toInt() and 0xFF
            i++
            if (inString) {
                out.write(b)
                if (escaped) escaped = false else if (b == 0x5C) escaped = true else if (b == 0x22) inString = false
                continue
            }
            when {
                space(b) -> continue
                b == 0x22 -> { inString = true; out.write(b) }
                b == 0x7B || b == 0x5B -> {
                    out.write(b)
                    val close = if (b == 0x7B) 0x7D else 0x5D
                    var n = i; while (n < line.size && space(line[n].toInt())) n++
                    if (n < line.size && line[n].toInt() == close) { out.write(close); i = n + 1 } else { depth += 1; newline() }
                }
                b == 0x7D || b == 0x5D -> { depth -= 1; newline(); out.write(b) }
                b == 0x2C -> { out.write(b); newline() }
                b == 0x3A -> { out.write(0x3A); out.write(0x20) }
                else -> out.write(b)
            }
            if (out.size() > limit) return null
        }
        return if (out.size() > limit) null else out.toByteArray() to rows
    }

    /** Строгий JSON (без висящей запятой): строка разбирается целиком. */
    private fun valid(line: ByteArray): Boolean = runCatching {
        val e = kotlinx.serialization.json.Json.parseToJsonElement(line.toString(Charsets.UTF_8))
        e is kotlinx.serialization.json.JsonObject || e is kotlinx.serialization.json.JsonArray
    }.getOrDefault(false) && !trailingComma(line)

    private fun trailingComma(line: ByteArray): Boolean {
        var inString = false; var escaped = false; var lastSig = 0
        for (x in line) {
            val b = x.toInt() and 0xFF
            if (inString) { if (escaped) escaped = false else if (b == 0x5C) escaped = true else if (b == 0x22) inString = false; lastSig = b; continue }
            if (space(b)) continue
            if ((b == 0x7D || b == 0x5D) && lastSig == 0x2C) return true
            if (b == 0x22) inString = true
            lastSig = b
        }
        return false
    }
}
