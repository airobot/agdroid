package dev.agdroid.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64

/** Что показывает страница (docs/protocol/04 §3.3.1). Телефон пока умеет ссылку, HTML-файл и markdown. */
sealed interface PageSource {
    data class Url(val url: String) : PageSource
    /** HTML-файл мака; [grantRoot] — папка, внутри которой мак отдаёт любой файл (без неё — только сам файл). */
    data class File(val path: String, val grantRoot: String?) : PageSource
    data class Markdown(val path: String) : PageSource
    /** Картинка (только страницы панели, kind `page.content`); размер в пикселях с учётом ориентации. */
    data class Image(val path: String, val width: Int?, val height: Int?) : PageSource
    /** Текстовый файл, [line] — строка, к которой прокрутить. */
    data class Text(val path: String, val line: Int?) : PageSource
    /** HTML-файл, кликнутый в выводе: без скриптов и без сети. */
    data class Document(val path: String) : PageSource
    data class Pdf(val path: String) : PageSource
    /** Loopback-адрес мака (dev-сервер): открывается через проброс порта (`page.forward`). */
    data class Forwarded(val url: String) : PageSource
    /** forwarded и будущие: показать «не умею». */
    data class Other(val kind: String) : PageSource

    /** Нужен ли канал `page-serve`: ссылку WebView грузит сам. */
    val usesChannel get() = this !is Url && this !is Other && this !is Forwarded

    companion object {
        fun of(o: JsonObject?): PageSource {
            val (kind, body) = o?.entries?.firstOrNull() ?: return Other("?")
            val b = body as? JsonObject ?: return Other(kind)
            fun s(k: String) = (b[k] as? JsonPrimitive)?.contentOrNull
            return when (kind) {
                "url" -> s("_0")?.let { Url(it) } ?: Other(kind)
                "file" -> s("path")?.let { File(it, s("grantRoot")) } ?: Other(kind)
                "markdown" -> s("path")?.let { Markdown(it) } ?: Other(kind)
                "image" -> s("path")?.let { Image(it, (b["width"] as? JsonPrimitive)?.intOrNull, (b["height"] as? JsonPrimitive)?.intOrNull) } ?: Other(kind)
                "text" -> s("path")?.let { Text(it, (b["line"] as? JsonPrimitive)?.intOrNull) } ?: Other(kind)
                "document" -> s("path")?.let { Document(it) } ?: Other(kind)
                "pdf" -> s("path")?.let { Pdf(it) } ?: Other(kind)
                "forwarded" -> s("_0")?.let { Forwarded(it) } ?: Other(kind)
                else -> Other(kind)
            }
        }
    }
}

/** `PresentationPage` из ответа `page-attach` (`companionPage`) или кадра `page.request`. */
data class PresentationPage(
    val page: String,
    val token: String,
    val identity: String,
    val source: PageSource,
    val javascript: Boolean = false,
    val navigation: Boolean = false,
    val browse: Boolean = false,
    val persistent: Boolean = false,
    val backgroundColor: String? = null,
    /** Лог-страница: читать хвост через `log.tail` (только с `page.text`). */
    val textLog: TextLog? = null,
    /** Состояние текста, с которым страница была открыта до переноса к телефону (поиск, перенос, слежение). */
    val textSeed: TextSeed? = null,
    /** Markdown-страница со ссылками на соседние `.md` внутри [MarkdownLinks.root] (только с `page.links`). */
    val markdownLinks: MarkdownLinks? = null,
) {
    /**
     * Verified identity from the loaded source or current document address, never `<title>`
     * (agtermCore `HtmlOverlay.identity`):
     * - `file` / `markdown`: basename of current [address] when present, else source basename.
     * - `image` / `text` / `document` / `pdf`: source basename.
     * - `url` / `forwarded`: origin of current [address] when committed (or `about:blank` / safe host fallback
     *   without credentials, path or query), else origin of the source URL.
     */
    fun currentIdentity(address: String? = null): String {
        val cur = address?.takeIf { it.isNotBlank() }
        return when (val s = source) {
            is PageSource.File -> basename(cur ?: s.path)
            is PageSource.Markdown -> basename(cur ?: s.path)
            is PageSource.Image -> basename(s.path)
            is PageSource.Text -> basename(s.path)
            is PageSource.Document -> basename(s.path)
            is PageSource.Pdf -> basename(s.path)
            is PageSource.Url -> {
                val shown = cur?.let { safeWebIdentity(it) }
                shown ?: safeWebIdentity(s.url) ?: identity.ifEmpty { "about:blank" }
            }
            is PageSource.Forwarded -> {
                val shown = cur?.let { safeWebIdentity(it) }
                shown ?: safeWebIdentity(s.url) ?: identity.ifEmpty { "about:blank" }
            }
            is PageSource.Other -> identity.ifEmpty { s.kind }
        }
    }

    /** Verified identity for narrow bars: drop https://, keep http:// as plain-HTTP warning (iOS PageLayer.title). */
    fun displayIdentity(address: String? = null): String =
        currentIdentity(address).let { id -> id.replaceFirst(HTTPS_PREFIX, "").ifEmpty { id } }

    val displayIdentity: String
        get() = displayIdentity(null)

    companion object {
        private val HTTPS_PREFIX = Regex("^https://", RegexOption.IGNORE_CASE)

        /** HTTP(S) origin with lowercase scheme/host and non-default port, stripping credentials/path/query/fragment. */
        fun webOrigin(url: String): String? {
            val u = runCatching { java.net.URI(url) }.getOrNull() ?: return null
            val scheme = u.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val rawHost = u.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")?.takeIf { it.isNotEmpty() } ?: return null
            val defaultPort = if (scheme == "https") 443 else 80
            val port = if (u.port != -1) u.port else defaultPort
            if (port !in 1..65535) return null
            val host = if (':' in rawHost) "[$rawHost]" else rawHost
            return if (port == defaultPort) "$scheme://$host" else "$scheme://$host:$port"
        }

        /** Safe identity for a URL address: parsed origin, `about:blank`, or authority-only fallback without credentials/path/query. */
        private fun safeWebIdentity(url: String): String? {
            webOrigin(url)?.let { return it }
            if (url.equals("about:blank", ignoreCase = true)) return "about:blank"
            val lower = url.lowercase()
            val scheme = when {
                lower.startsWith("https://") -> "https://"
                lower.startsWith("http://") -> "http://"
                else -> return url
            }
            val rest = url.substring(scheme.length)
            val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
            val hostPort = authority.substringAfterLast('@').trim().lowercase()
            return if (hostPort.isNotEmpty()) "$scheme$hostPort" else null
        }

        private fun basename(path: String): String {
            val clean = path.trimEnd('/')
            return clean.substringAfterLast('/').ifEmpty { path }
        }

        fun of(o: JsonObject): PresentationPage? {
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            fun b(k: String) = (o[k] as? JsonPrimitive)?.booleanOrNull ?: false
            return PresentationPage(
                page = s("page") ?: return null, token = s("token") ?: return null,
                identity = s("identity").orEmpty(), source = PageSource.of(o["source"] as? JsonObject),
                javascript = b("javascript"), navigation = b("navigation"), browse = b("browse"),
                persistent = b("persistent"), backgroundColor = s("backgroundColor"),
                textLog = (o["textLog"] as? JsonObject)?.let { t ->
                    TextLog(((t["tail"] as? JsonPrimitive)?.intOrNull ?: TextPage.DEFAULT_TAIL).coerceIn(1, 100_000), (t["follow"] as? JsonPrimitive)?.booleanOrNull ?: false)
                },
                textSeed = (o["textSeed"] as? JsonObject)?.let(TextSeed::of),
                markdownLinks = (o["markdownLinks"] as? JsonObject)?.let { m ->
                    val path = (m["path"] as? JsonPrimitive)?.contentOrNull; val root = (m["root"] as? JsonPrimitive)?.contentOrNull
                    if (path != null && root != null && root.startsWith("/")) MarkdownLinks(path, root) else null
                },
            )
        }
    }
}

/** Открытие page-строки каталога: разовая команда, ответ — страница с токеном на 30 с (04 §2.2). */
object PageAttach {
    sealed interface Result {
        data class Ok(val page: PresentationPage) : Result
        /** Мак отказал: строка не страница, loopback, контентная страница… — [reason] как прислал мак. */
        data class Refused(val reason: String, val loopback: Boolean) : Result
        /** Мак не ответил (недоступен, agterm перезапускается): повторить позже. */
        data object NoAnswer : Result
    }

    /** `--accept-files` всегда: без него мак отказал бы странице, которая принимает файлы (сами файлы телефон не пускает). */
    fun args(session: String) = "session overlay page-attach --accept-files --target ${Remote.shQuote(session)} --json"

    /** Страница панели окна: мак отдаёт её под id окна (`sidebar.panel.attach`). */
    fun panelArgs(window: String) = "sidebar panel attach --window ${Remote.shQuote(window)} --json"

    /** Отказ, если мак отдал не ту страницу панели, что в каталоге: новая придёт своим кадром и своим захватом. */
    fun expect(result: Result, page: String?): Result =
        if (page != null && result is Result.Ok && !result.page.page.equals(page, ignoreCase = true)) Result.Refused(PANEL_CHANGED, false) else result
    const val PANEL_CHANGED = "The panel changed on the Mac"

    fun parse(status: Int?, stdout: String): Result {
        val last = stdout.lines().lastOrNull { it.isNotBlank() } ?: return Result.NoAnswer
        val o = runCatching { Json.parseToJsonElement(last).jsonObject }.getOrNull() ?: return Result.NoAnswer
        if ((o["ok"] as? JsonPrimitive)?.booleanOrNull == true) {
            val page = (o["result"] as? JsonObject)?.get("companionPage") as? JsonObject
            return page?.let(PresentationPage::of)?.let { Result.Ok(it) } ?: Result.Refused("malformed page", false)
        }
        if (status == null || status < 0) return Result.NoAnswer
        val err = (o["error"] as? JsonPrimitive)?.contentOrNull ?: "refused"
        return Result.Refused(err, err.contains("loopback"))
    }
}

/** Кадры канала `page-serve` (04 §4.2): NDJSON, мультиплекс по `id`. */
sealed interface PageServeFrame {
    val id: Int
    data class Head(override val id: Int, val mimeType: String) : PageServeFrame
    data class Chunk(override val id: Int, val data: ByteArray) : PageServeFrame
    data class End(override val id: Int) : PageServeFrame
    data class Failure(override val id: Int, val error: String) : PageServeFrame
    /** Начало ответа на `log.tail`: [stamp] — отпечаток файла (вернуть маку в следующем запросе), [offset] — откуда байты. */
    data class LogHead(override val id: Int, val stamp: JsonObject, val offset: Long) : PageServeFrame
    /** Файл не менялся с переданного отпечатка. */
    data class LogUnchanged(override val id: Int) : PageServeFrame
    /** Ответ мака на `bridge`: строка JSON `{ok, result?, error?}`. */
    data class Reply(override val id: Int, val response: String) : PageServeFrame
    /** Неизвестные: телефон их не просит, пропускаем. */
    data class Other(override val id: Int, val kind: String) : PageServeFrame

    companion object {
        /** Предел строки, как у мака (`maxFrameBytes`): длиннее — канал битый. */
        const val MAX_LINE = 256 * 1024

        fun resource(id: Int, path: String) = buildJsonObject { put("id", id); put("kind", "resource"); put("path", path) }.toString()
        fun logTail(id: Int, stamp: JsonObject?) = buildJsonObject { put("id", id); put("kind", "log.tail"); stamp?.let { put("stamp", it) } }.toString()
        fun bridge(id: Int, request: String) = buildJsonObject { put("id", id); put("kind", "bridge"); put("request", request) }.toString()
        fun cancel(id: Int) = buildJsonObject { put("id", id); put("kind", "cancel") }.toString()

        /** null — строка не кадр (битая): канал закрываем. */
        fun parse(line: String): PageServeFrame? {
            val o = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return null
            val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
            return when (val kind = s("kind")) {
                "head" -> Head(id, s("mimeType") ?: "application/octet-stream")
                "chunk" -> runCatching { Chunk(id, Base64.getDecoder().decode(s("data").orEmpty())) }.getOrNull()
                "end" -> End(id)
                "failure" -> Failure(id, s("error").orEmpty())
                "log.head" -> LogHead(id, o["stamp"] as? JsonObject ?: return null, (o["offset"] as? JsonPrimitive)?.longOrNull ?: 0)
                "log.unchanged" -> LogUnchanged(id)
                "reply" -> Reply(id, s("response") ?: return null)
                null -> null
                else -> Other(id, kind)
            }
        }
    }
}

/** Адреса страниц в WebView: выдуманный https-origin на страницу, путь — абсолютный путь на маке. */
data class MarkdownLinks(val path: String, val root: String)

object PageOrigin {
    /** `.invalid` никогда не резолвится в сети: всё под этим хостом отдаёт телефон из канала. */
    fun host(page: String) = page.lowercase() + ".agterm-page.invalid"
    fun url(page: String, path: String) = "https://" + host(page) + encodePath(path)
    private fun encodePath(path: String) = path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
}
