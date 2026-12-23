package dev.agdroid.core

/**
 * Путь к оригиналу картинки из терминала. Claude Code шлёт в терминал только превью и пути рядом не печатает; хук
 * PostToolUse на Read (README, «Оригиналы картинок») выводит под ней строку `🖼 <путь>`. Ищем её ниже картинки до
 * следующего сообщения Claude (⏺) или поля ввода (❯): дальше начинается чужое, а у картинки из буфера пути нет.
 * Картинки группы чтений Claude Code ставит в ряд, показывая последние из них («… +1 image»), а строки хука идут по
 * всем: [index]-я из [count] картинок ряда — [index]-й из последних [count] путей.
 */
object ImagePath {
    private const val MARK = "\uD83D\uDDBC" // 🖼
    private val stops = listOf("⏺", "❯")
    private val images = Regex("\\.(png|jpe?g|gif|webp)$", RegexOption.IGNORE_CASE)

    fun find(below: String, index: Int = 0, count: Int = 1): String? {
        val paths = paths(below)
        // путей меньше, чем картинок в ряду: какой чей, не понять, а открыть не тот файл хуже, чем показать превью
        if (index !in 0 until count || paths.size < count) return null
        return paths[paths.size - count + index]
    }

    private fun paths(below: String): List<String?> {
        val lines = below.lines()
        val found = ArrayList<String?>()
        for ((i, line) in lines.withIndex()) {
            val text = line.trim()
            if (i > 0 && stops.any { text.startsWith(it) }) break
            val at = text.indexOf(MARK)
            if (at < 0) continue
            // длинный путь Claude Code переносит без пробела, продолжение — с отступом на следующих строках
            var path = text.substring(at + MARK.length).trim()
            for (next in lines.drop(i + 1)) {
                val part = next.trim()
                if (part.isEmpty() || part.contains(' ') || stops.any { part.startsWith(it) } || part.startsWith("⎿") || images.containsMatchIn(path)) break
                path += part
            }
            // негодный путь держит своё место в ряду, чтобы следующие не съехали
            found += path.takeIf { (it.startsWith("/") || it.startsWith("~/")) && images.containsMatchIn(it) }
        }
        return found
    }
}
