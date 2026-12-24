package dev.agdroid.core

import kotlinx.serialization.Serializable

/** Информационная строка сессии из каталога (`agtermctl session info`, iOS #1378); срок жизни ведёт мак. */
@Serializable
data class CatalogInfo(val source: String, val markdown: Boolean = false, val hideAfter: Double = 0.0)

/**
 * Разбор строки info как `SessionInfoMarkup` agtermCore: без markdown — текст как есть; с markdown — строчная разметка
 * (`**жирный**`, `*курсив*`, `` `код` ``, ссылка остаётся подписью) и `^[текст](color: "green")`, `^[текст](dim: true)`.
 * Строку, которую мак принять не мог бы (больше 512 байт, перенос, управляющий символ, пустая, неизвестный цвет),
 * не показываем вовсе, как iPhone (`try? SessionInfo.make`), а не разметкой как есть.
 */
object SessionInfo {
    const val MAX_SOURCE_BYTES = 512
    /** Цвета agterm (`TintColor`). */
    val COLORS = setOf("red", "orange", "yellow", "green", "blue", "purple", "gray", "teal", "pink", "brown", "indigo", "mint")

    data class Span(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false,
                    val dim: Boolean = false, val color: String? = null) {
        fun sameStyle(o: Span) = bold == o.bold && italic == o.italic && code == o.code && dim == o.dim && color == o.color
    }

    private class Invalid : Exception()

    fun spans(info: CatalogInfo): List<Span>? = spans(info.source, info.markdown)

    fun spans(source: String, markdown: Boolean): List<Span>? {
        if (source.toByteArray(Charsets.UTF_8).size > MAX_SOURCE_BYTES) return null
        val spans = if (markdown) {
            // Foundation в строчном режиме не видит блоков: перенос в исходнике остаётся символом и строку отвергает
            if (source.any { it in BREAKS }) return null
            try { merged(inline(source, Span(""))) } catch (_: Invalid) { return null }
        } else listOf(Span(source))
        val text = spans.joinToString("") { it.text }
        if (text.any { it in BREAKS || Character.getType(it) == Character.CONTROL.toInt() } || text.isBlank()) return null
        return spans
    }

    private const val BREAKS = "\n\r\u2028\u2029\u0085"
    private const val ESCAPABLE = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"

    private fun inline(text: String, style: Span): List<Span> {
        val out = mutableListOf<Span>()
        val plain = StringBuilder()
        fun flush() { if (plain.isNotEmpty()) { out += style.copy(text = entities(plain.toString())); plain.clear() } }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length && text[i + 1] in ESCAPABLE) { plain.append(text[i + 1]); i += 2; continue }
            if (c == '`') {
                val ticks = text.drop(i).takeWhile { it == '`' }.length
                val end = text.indexOf("`".repeat(ticks), i + ticks)
                if (end > 0) {
                    flush()
                    out += style.copy(text = text.substring(i + ticks, end).let { if (it.length > 2 && it.startsWith(' ') && it.endsWith(' ')) it.substring(1, it.length - 1) else it }, code = true)
                    i = end + ticks; continue
                }
                plain.append("`".repeat(ticks)); i += ticks; continue
            }
            val attributed = c == '^' && text.startsWith("^[", i)
            if (attributed || c == '[') {
                val open = if (attributed) i + 1 else i
                val close = closing(text, open, '[', ']')
                if (close > 0 && close + 1 < text.length && text[close + 1] == '(') {
                    val end = closing(text, close + 1, '(', ')')
                    if (end > 0) {
                        flush()
                        val label = text.substring(open + 1, close)
                        val inner = if (attributed) attributes(text.substring(close + 2, end), style) else style
                        out += inline(label, inner)
                        i = end + 1; continue
                    }
                }
            }
            val token = when {
                text.startsWith("**", i) || text.startsWith("__", i) || text.startsWith("~~", i) -> text.substring(i, i + 2)
                c == '*' || c == '_' -> c.toString()
                else -> null
            }
            if (token != null) {
                val end = text.indexOf(token, i + token.length)
                // `_` внутри слова (snake_case) — не выделение, как в CommonMark
                val intraword = token[0] == '_' && i > 0 && text[i - 1].isLetterOrDigit()
                if (end > i + token.length && !intraword && !text[i + token.length].isWhitespace() && !text[end - 1].isWhitespace()) {
                    flush()
                    // зачёркивание Foundation распознаёт, но строка info его не рисует: остаётся текст без знаков
                    val inner = when (token) { "**", "__" -> style.copy(bold = true); "~~" -> style; else -> style.copy(italic = true) }
                    out += inline(text.substring(i + token.length, end), inner)
                    i = end + token.length; continue
                }
            }
            plain.append(c); i++
        }
        flush()
        return out
    }

    private fun closing(text: String, open: Int, a: Char, b: Char): Int {
        var depth = 0
        var i = open
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i++
                a -> depth++
                b -> if (--depth == 0) return i
            }
            i++
        }
        return -1
    }

    // `color: "green", dim: true`: значения в кавычках, неизвестный ключ отбрасывается, как у Foundation
    private val pair = Regex("""\s*([A-Za-z_][A-Za-z0-9_]*)\s*:\s*("([^"\\]*)"|'([^'\\]*)'|true|false)\s*""")

    private fun attributes(source: String, style: Span): Span {
        var out = style
        if (source.isBlank()) throw Invalid()
        for (part in source.split(',')) {
            val m = pair.matchEntire(part) ?: throw Invalid()
            val key = m.groupValues[1]
            val raw = m.groupValues[2]
            val string = m.groups[3]?.value ?: m.groups[4]?.value
            when (key) {
                "color" -> {
                    val name = string?.lowercase() ?: throw Invalid()
                    if (name !in COLORS) throw Invalid()
                    out = out.copy(color = name)
                }
                "dim" -> out = out.copy(dim = when (raw) { "true" -> true; "false" -> false; else -> throw Invalid() })
            }
        }
        return out
    }

    private val entity = Regex("""&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|amp|lt|gt|quot|apos|nbsp);""")

    private fun entities(text: String): String = entity.replace(text) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> "\u00A0"
            else -> {
                val cp = if (e[1] == 'x' || e[1] == 'X') e.substring(2).toInt(16) else e.substring(1).toInt()
                if (Character.isValidCodePoint(cp) && cp != 0) String(Character.toChars(cp)) else "\uFFFD"
            }
        }
    }

    private fun merged(spans: List<Span>): List<Span> = spans.filter { it.text.isNotEmpty() }.fold(mutableListOf()) { acc, s ->
        val last = acc.lastOrNull()
        if (last != null && last.sameStyle(s)) acc[acc.size - 1] = last.copy(text = last.text + s.text) else acc += s
        acc
    }
}
