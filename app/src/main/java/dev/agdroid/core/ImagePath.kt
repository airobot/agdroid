package dev.agdroid.core

/**
 * Путь к оригиналу картинки из терминала. Claude Code шлёт в терминал только превью и пути рядом не печатает; хук
 * PostToolUse на Read (README, «Оригиналы картинок») выводит под ней строку `🖼 <путь>`. Ищем её ниже картинки до
 * следующего сообщения Claude (⏺) или поля ввода (❯): дальше начинается чужое, а у картинки из буфера пути нет.
 */
object ImagePath {
    private const val MARK = "\uD83D\uDDBC" // 🖼
    private val stops = listOf("⏺", "❯")
    private val images = Regex("\\.(png|jpe?g|gif|webp)$", RegexOption.IGNORE_CASE)

    fun find(below: String): String? {
        val lines = below.lines()
        for ((i, line) in lines.withIndex()) {
            val text = line.trim()
            if (i > 0 && stops.any { text.startsWith(it) }) return null
            val at = text.indexOf(MARK)
            if (at < 0) continue
            // длинный путь Claude Code переносит без пробела, продолжение — с отступом на следующих строках
            var path = text.substring(at + MARK.length).trim()
            for (next in lines.drop(i + 1)) {
                val part = next.trim()
                if (part.isEmpty() || part.contains(' ') || stops.any { part.startsWith(it) } || part.startsWith("⎿") || images.containsMatchIn(path)) break
                path += part
            }
            return path.takeIf { (it.startsWith("/") || it.startsWith("~/")) && images.containsMatchIn(it) }
        }
        return null
    }
}
