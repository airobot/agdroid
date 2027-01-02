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
    /** Проверка документа или diff (agterm #1468); [format] — text, markdown, diff или html. */
    data class Review(val id: String, val title: String, val format: String) : PageSource {
        /** Diff без своего названия: ведущий зовёт его «git diff», в шапке это лишнее (agterm `isUntitledDiff`). */
        val isUntitledDiff get() = format == "diff" && title == "git diff"
        /** Проверка папки: страница файлов, на которых пишут заметки. */
        val isFolder get() = format == "folder"
    }
    /** Папка на маке: список файлов и выбранный файл (agterm #1497). */
    data class Folder(val root: String) : PageSource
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
                "review" -> s("id")?.let { Review(it, s("title").orEmpty(), (b["format"] as? JsonObject)?.keys?.singleOrNull() ?: "text") } ?: Other(kind)
                "folder" -> s("root")?.let { Folder(it) } ?: Other(kind)
                "forwarded" -> s("_0")?.let { Forwarded(it) } ?: Other(kind)
                else -> Other(kind)
            }
        }

        private val IMAGES = setOf("png", "jpg", "jpeg", "gif", "webp")

        /** Чем показать файл папки, по расширению (agterm `HtmlSource.viewing`): HTML — тоже текстом. */
        fun viewing(path: String): PageSource = when (path.substringAfterLast('/').substringAfterLast('.', "").lowercase()) {
            in IMAGES -> Image(path, null, null)
            "md", "markdown" -> Markdown(path)
            "pdf" -> Pdf(path)
            else -> Text(path, null)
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
    companion object {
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
    /** Слово ведущего о проверке, на запрос не отвечает ([id] всегда 0). */
    data class Review(override val id: Int, val push: ReviewPush) : PageServeFrame
    /** Неизвестные: телефон их не просит, пропускаем. */
    data class Other(override val id: Int, val kind: String) : PageServeFrame

    companion object {
        /** Предел строки, как у мака (`maxFrameBytes`): длиннее — канал битый. */
        const val MAX_LINE = 256 * 1024

        fun resource(id: Int, path: String) = buildJsonObject { put("id", id); put("kind", "resource"); put("path", path) }.toString()
        fun logTail(id: Int, stamp: JsonObject?) = buildJsonObject { put("id", id); put("kind", "log.tail"); stamp?.let { put("stamp", it) } }.toString()
        fun bridge(id: Int, request: String) = buildJsonObject { put("id", id); put("kind", "bridge"); put("request", request) }.toString()
        fun review(id: Int, request: String) = asked(id, "review", request)
        /** Вопрос о папке ([FolderRequest]); ответ приходит как файл. */
        fun folder(id: Int, request: String) = asked(id, "folder", request)
        private fun asked(id: Int, kind: String, request: String) =
            buildJsonObject { put("id", id); put("kind", kind); put("data", Base64.getEncoder().encodeToString(request.toByteArray())) }.toString()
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
                "review.push" -> runCatching { ReviewJson.push(Base64.getDecoder().decode(s("data").orEmpty())) }.getOrNull()?.let { Review(id, it) }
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

/**
 * Куда страница-ссылка без `browse` ходит сама (iOS `HtmlNavigationPolicy`): только свой адрес целиком — схема, хост и порт.
 * Один хост с другим портом — уже другой сервер. Переход http → https того же сайта пускаем: так отвечает обычный сервер.
 */
object PageRules {
    /**
     * Чей сайт на экране, для шапки (iOS `PageBar.title`): https — одним хостом, http — со схемой как предупреждением;
     * логин и путь не показываем. null — не веб-адрес.
     */
    fun site(url: String?): String? {
        val (scheme, host, port) = parts(url ?: return null) ?: return null
        val named = if (port == (if (scheme == "https") 443 else 80)) host else "$host:$port"
        return if (scheme == "https") named else "http://$named"
    }

    /** Сайт [site] на самом маке или в его сети: его адрес под заголовком лишний (iOS `HtmlSource.isLocalNetwork`). */
    fun isLocal(site: String): Boolean {
        val host = parts(if ("://" in site) site else "https://$site")?.second?.removeSurrounding("[", "]") ?: return false
        if (':' in host) return host == "::1" || Regex("f[cd][0-9a-f]{2}:.*|fe[89ab][0-9a-f]:.*").matches(host)
        val labels = host.split('.')
        // 134744072, 0x8080808 и 010.0.0.1 браузер читает как другой, внешний адрес
        if (host.all(Char::isDigit) || labels.any { it.length > 1 && it[0] == '0' }) return false
        if (labels.size == 1 || host.endsWith(".local") || host.endsWith(".localhost")) return true
        val b = labels.map { it.toIntOrNull()?.takeIf { n -> n in 0..255 } ?: return false }
        return b.size == 4 && (b[0] == 127 || b[0] == 10 || (b[0] == 172 && b[1] in 16..31) || (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254))
    }

    fun staysHome(url: String, first: String): Boolean {
        val to = parts(url) ?: return false
        val home = parts(first) ?: return false
        return to == home || (home.first == "http" && to.first == "https" && to.second == home.second && home.third == 80 && to.third == 443)
    }

    private fun parts(url: String): Triple<String, String, Int>? {
        // путь и запрос WebView отдаёт и с символами, которых java.net.URI не терпит
        val u = runCatching { java.net.URI(url.substringBefore('#').substringBefore('?').split("/").take(3).joinToString("/")) }.getOrNull() ?: return null
        val scheme = u.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        return Triple(scheme, u.host?.lowercase() ?: return null, if (u.port != -1) u.port else if (scheme == "https") 443 else 80)
    }
}
