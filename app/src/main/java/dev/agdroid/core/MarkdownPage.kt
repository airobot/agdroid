package dev.agdroid.core

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.net.URLDecoder

/**
 * Markdown-страница по образцу agterm (`Core/MarkdownPage.swift`): телефон сам читает `.md` по каналу,
 * картинки из той же папки встраивает как `data:`, а HTML собирает тем же каркасом — текст в скрытом div,
 * рендер markdown-it + highlight.js + render.js из ассетов (они же в бандле agterm).
 */
object MarkdownPage {
    const val MAX_BYTES = 4 shl 20
    const val MAX_IMAGE_BYTES = 32 shl 20
    const val MAX_IMAGES = 256

    data class Image(val reference: String, val path: String)

    /** Картинки `![alt](src)` и `<img src>` в порядке появления, только файлы строго внутри [folder] (лексически). */
    fun imageReferences(markdown: String, folder: String): List<Image> {
        val found = mutableListOf<Image>()
        val seen = mutableSetOf<String>()
        val md = Regex("""!\[[^\]]*]\(\s*<?([^)\s>]+)>?(?:\s+["'][^"']*["'])?\s*\)""")
        val html = Regex("""<img\b[^>]*\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val refs = (md.findAll(markdown).map { it.range.first to it.groupValues[1] } +
            html.findAll(markdown).map { it.range.first to it.groupValues[1] }).sortedBy { it.first }.map { it.second }
        for (src in refs) {
            val reference = runCatching { URLDecoder.decode(src.replace("+", "%2B"), "UTF-8") }.getOrDefault(src)
            if (!seen.add(reference)) continue
            if (isMarkdown(reference)) continue // мак отдал бы его текстом
            val path = lexicalPath(reference, folder) ?: continue
            found += Image(reference, path)
            if (found.size >= MAX_IMAGES) break
        }
        return found
    }

    /** Путь [reference] относительно [folder] без чтения диска; null, если выходит за папку, `~`, схема или пусто. */
    fun lexicalPath(reference: String, folder: String): String? {
        if (!folder.startsWith("/") || reference.isEmpty()) return null
        if (reference.startsWith("~") || Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(reference)) return null
        val candidate = if (reference.startsWith("/")) reference else "$folder/$reference"
        val root = normalize(folder)
        val path = normalize(candidate)
        return if (path != root && path.startsWith(if (root == "/") "/" else "$root/")) path else null
    }

    fun normalize(path: String): String {
        val out = ArrayDeque<String>()
        for (part in path.split('/')) when (part) {
            "", "." -> {}
            ".." -> out.removeLastOrNull()
            else -> out.addLast(part)
        }
        return "/" + out.joinToString("/")
    }

    fun folderOf(path: String) = normalize(path).substringBeforeLast('/').ifEmpty { "/" }

    private fun isMarkdown(path: String) = path.substringAfterLast('.', "").lowercase() in setOf("md", "markdown")

    /**
     * Документ для WebView: markdown — текстом скрытого div (экранирован, в скрипт не попадает), картинки — JSON
     * `{uris, references}` в атрибуте. Политика: картинки только `data:`, стили встроенные, скрипты — только наши,
     * с [nonce] (встроенные обработчики из markdown не исполнятся, к тому же markdown-it собран с `html:false`).
     */
    /**
     * Переход по ссылке markdown-страницы с `markdownLinks` (`MarkdownPage.linkedDocument` в agterm): абсолютный путь
     * к `.md` строго внутри [root], не сама папка; null — ссылку не открываем. Мак проверит путь ещё раз при чтении.
     */
    fun linkedDocument(requested: String, root: String): String? {
        if (!requested.startsWith("/") || !isMarkdown(requested)) return null
        val path = lexicalPath(requested, root) ?: return null
        return path.takeIf { isMarkdown(it) }
    }

    fun html(markdown: String, images: List<Pair<String, String>>, style: String, scripts: List<String>, nonce: String, theme: String, links: Boolean = false): String {
        val map = buildJsonObject {
            put("uris", buildJsonArray { images.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.second)) } })
            putJsonObject("references") { images.forEachIndexed { i, (ref, _) -> put(ref, i) } }
        }.toString()
        val js = scripts.joinToString("") { "<script nonce=\"$nonce\">$it</script>" }
        return "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'; script-src 'nonce-$nonce'\">" +
            "<style id=\"agterm-theme\">$theme</style><style>$style</style><style>html { background-color: var(--agterm-background); }</style></head><body>" +
            "<div id=\"agterm-markdown\" hidden data-images=\"${escaped(map)}\"${if (links) " data-links=\"local\"" else ""}>${escaped(markdown)}</div>" +
            "<main id=\"agterm-page\"></main>$js</body></html>"
    }

    fun escaped(text: String): String = buildString(text.length) {
        for (c in text) when (c) {
            '&' -> append("&amp;"); '<' -> append("&lt;"); '>' -> append("&gt;")
            '"' -> append("&quot;"); '\'' -> append("&#39;"); else -> append(c)
        }
    }
}

/**
 * Тема страницы (04 §5.1): `<style id="agterm-theme">` с цветами телефона. color-scheme и color — только у
 * «оформленных» страниц (markdown и HTML-файл), у ссылок только переменные.
 */
object PageTheme {
    fun css(background: String, foreground: String, dark: Boolean, palette: List<String>, styled: Boolean): String {
        val vars = buildString {
            append("--agterm-background: $background; --agterm-foreground: $foreground;")
            palette.forEachIndexed { i, c -> append(" --agterm-color-$i: $c;") }
        }
        val scheme = if (styled) "color-scheme: ${if (dark) "dark" else "light"}; color: $foreground; background-color: $background; " else ""
        return ":where(html) { $scheme$vars }"
    }

    /** Палитра как у iPhone (`PhonePageTheme`): чёрный, red, green, yellow, blue, purple, cyan, gray, gray, те же 6, белый. */
    fun palette(dark: Boolean): List<String> {
        val six = if (dark) listOf("#ff453a", "#32d74b", "#ffd60a", "#0a84ff", "#bf5af2", "#64d2ff")
                  else listOf("#ff3b30", "#34c759", "#ffcc00", "#007aff", "#af52de", "#32ade6")
        val gray = if (dark) "#98989d" else "#8e8e93"
        return listOf("#000000") + six + listOf(gray, gray) + six + listOf("#ffffff")
    }
}
