package dev.agdroid.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Поток презентации `zmx present` (docs/protocol/02 §1–2, 04 §3): NDJSON, конверт `{kind, gen, rev, <тело>}`.
 * Телефон — активное зеркало: свои кадры шлёт с `gen` из hello хоста и `rev: 0`.
 */
object Presentation {
    const val VERSION = 1
    const val MAX_LINE = 256 * 1024

    /** Обязательный набор страниц: без любого из них мак страницы телефону не отдаёт (04 §3.1). */
    val PAGE_KINDS = listOf("page.request", "page.rejected", "page.close", "page.closed", "page.command", "page.state")

    /**
     * Что объявляет телефон. Только то, что умеет: вопросы с кнопками, полем ввода, списком и «Другое», страницы с картинкой,
     * markdown, текстом, документом и PDF, логи и текстовые действия (поиск, перенос, diff, JSON Lines), ссылки markdown,
     * проброс dev-сервера. `page.accept` — как у iPhone: страницу с `acceptFiles` берём, файлы в неё не пускаем (FILE_GUARD).
     */
    val PHONE_KINDS = listOf("status", "status.clear", "lead.report", "offer.id", "ended", "asks.only", "ask.form", "ask.other", "pending.snapshot", "page.content", "page.document", "page.pdf", "page.text", "page.links", "page.forward", "page.files", "page.expand", "page.table", "page.accept", "page.review", "page.folder", "page.review.folder", "appearance") + PAGE_KINDS

    fun cmd(session: String) = "zmx present ${Remote.shQuote(session)}"

    private fun frame(kind: String, gen: Int, body: JsonObjectBuilder.() -> Unit = {}) =
        buildJsonObject { put("gen", gen); put("kind", kind); put("rev", 0); body() }.toString()

    fun hello(device: String = "android") = frame("hello", 0) {
        putJsonObject("hello") {
            put("device", device)
            putJsonArray("kinds") { PHONE_KINDS.forEach { add(JsonPrimitive(it)) } }
            put("mode", "mirror"); put("version", VERSION)
        }
    }

    fun ack(gen: Int) = frame("ack", gen)

    /** Телефон увидел то, что может снять метку мака (iOS `PaneSession.clearStatus`); снимать ли, решает правило мака. */
    fun statusClear(gen: Int, reason: String, pane: String?) = frame("status.clear", gen) {
        putJsonObject("status") { pane?.let { put("pane", it) }; put("reason", reason) }
    }

    /** Показать на телефоне папку, в которой работает панель (agtermCore `PresentationFolderOpen`); отказ придёт `link.refused`. */
    fun folderOpen(gen: Int, pane: String) = frame("folder.open", gen) { putJsonObject("folder") { put("pane", pane) } }

    /** Статус агента сессии (`PresentationStatus`): idle, active, completed, blocked; [pane] — `scratch` или id. */
    data class Status(val status: String, val blink: Boolean, val color: String?, val shape: String?, val pane: String?, val changedAt: Double?)

    /** Полный набор панелей, которые ведёт телефон; каждый отчёт заменяет прошлый (02 §2.6). */
    fun leadReport(gen: Int, leaders: List<String>) = frame("lead.report", gen) {
        putJsonObject("lead") { putJsonArray("leaders") { leaders.forEach { add(JsonPrimitive(it)) } } }
    }

    fun askResolve(gen: Int, ask: Ask, answer: AskForm.Answer) = frame("ask.resolve", gen) {
        putJsonObject("ask") {
            answer.button?.let { put("button", it) }
            put("id", ask.id); ask.offer?.let { put("offer", it) }; put("owner", ask.owner)
            answer.selected?.let { sel -> putJsonArray("selected") { sel.forEach { add(JsonPrimitive(it)) } } }
            answer.text?.let { put("text", it) }
        }
    }

    fun askRejected(gen: Int, ask: Ask) = frame("ask.rejected", gen) {
        putJsonObject("ask") { put("id", ask.id); put("owner", ask.owner); ask.offer?.let { put("offer", it) } }
    }

    fun pageRejected(gen: Int, page: String, offer: Int?, reason: String) = frame("page.rejected", gen) {
        putJsonObject("page") { offer?.let { put("offer", it) }; put("page", page); put("reason", reason) }
    }

    fun pageClosed(gen: Int, page: String, offer: Int?, reason: String? = null) = frame("page.closed", gen) {
        putJsonObject("page") { offer?.let { put("offer", it) }; put("page", page); reason?.let { put("reason", it) } }
    }

    /** [folderChange] уходит один раз: по нему мак запоминает место, а не по [PageState.folder]. */
    fun pageState(gen: Int, s: PageState, folderChange: FolderChange? = null) = frame("page.state", gen) {
        putJsonObject("page") {
            s.folder?.let { put("folder", it.json()) }
            folderChange?.let { put("folderChange", it.json()) }
            s.address?.let { put("address", it.take(8192)) }
            put("appliedSeq", s.appliedSeq); put("canGoBack", s.canGoBack); put("canGoForward", s.canGoForward)
            s.error?.let { put("error", it.take(1024)) }
            put("hidden", s.hidden); put("load", s.load)
            s.offer?.let { put("offer", it) }
            put("page", s.page)
            s.text?.let { put("text", it.json()) }
            s.title?.let { put("title", it.take(1024)) }
        }
    }

    /** Ответ на текстовую команду мака (04 §3.3.7). */
    fun pageResult(gen: Int, page: String, offer: Int?, seq: Int, ok: Boolean, text: String? = null, error: String? = null, state: TextState? = null, folder: FolderState? = null) =
        frame("page.result", gen) {
            putJsonObject("page") {
                folder?.let { put("folder", it.json()) }
                error?.let { put("error", it.take(1024)) }
                offer?.let { put("offer", it) }
                put("ok", ok); put("page", page); put("seq", seq)
                state?.let { put("state", it.json()) }
                text?.let { put("text", it.take(1024)) }
            }
        }

    /** Состояние страницы для мака (04 §3.3.3); `load`: loading | loaded | failed. */
    data class PageState(
        val page: String, val offer: Int?, val load: String = "loading", val title: String? = null, val address: String? = null,
        val error: String? = null, val canGoBack: Boolean = false, val canGoForward: Boolean = false,
        val hidden: Boolean = false, val appliedSeq: Int = 0, val text: TextState? = null,
        /** Только у страницы файлов. */
        val folder: FolderState? = null,
    )

    data class Button(val id: String, val label: String)

    /** Вопрос `agtermctl ask` (02 §2.7): кнопки и, возможно, поле ввода или список выбора. */
    data class Ask(
        val id: String, val owner: Int, val offer: Int?, val title: String, val message: String?,
        val buttons: List<Button>, val defaultId: String?, val cancelId: String?, val destructiveId: String?,
        val pane: String?, val remaining: Double?,
        val input: AskForm.Input? = null, val choices: AskForm.Choices? = null,
    )

    data class PageCommand(
        val page: String, val seq: Int, val action: String,
        val toggle: String? = null, val query: String? = null, val step: String? = null, val file: String? = null,
    ) {
        /** Текстовые действия отвечают `page.result`, а не `appliedSeq`. */
        val isText get() = action in TEXT_ACTIONS
    }

    val TEXT_ACTIONS = setOf("follow", "search", "wrap", "expand", "changes", "files", "openFile", "diff")

    sealed interface Frame {
        val gen: Int
        val rev: Int
        data class Hello(override val gen: Int, override val rev: Int, val kinds: List<String>) : Frame
        data class Ping(override val gen: Int, override val rev: Int) : Frame
        data class Ended(override val gen: Int, override val rev: Int) : Frame
        data class AskRequest(override val gen: Int, override val rev: Int, val ask: Ask) : Frame
        data class AskDismiss(override val gen: Int, override val rev: Int, val id: String, val owner: Int, val offer: Int?) : Frame
        /** [page] null — тело не разобралось (нет токена и т.п.): отвечаем отказом, а не рвём поток. */
        data class PageRequest(override val gen: Int, override val rev: Int, val pageId: String, val offer: Int?, val pane: String?, val page: PresentationPage?) : Frame
        data class PageClose(override val gen: Int, override val rev: Int, val page: String, val reason: String?) : Frame
        data class Command(override val gen: Int, override val rev: Int, val command: PageCommand) : Frame
        /** Панель HUD сессии; [hud] null — мак её снял. */
        data class HudShown(override val gen: Int, override val rev: Int, val hud: Hud?) : Frame
        /** Снапшот: из него телефону нужны HUD и статус (нет поля — нет и их). */
        data class Snapshot(override val gen: Int, override val rev: Int, val hud: Hud?, val status: Status?, val look: HostLook? = null) : Frame
        /** Тема терминала мака (agtermCore `PresentationAppearance`); null — мак её не делит, рисуем свою. */
        data class LookChanged(override val gen: Int, override val rev: Int, val look: HostLook?) : Frame
        data class StatusShown(override val gen: Int, override val rev: Int, val status: Status?) : Frame
        /** Мак не открыл папку: ссылок телефон не шлёт, поэтому отказ всегда о ней. */
        data class FolderRefused(override val gen: Int, override val rev: Int, val reason: String?) : Frame
        /** status, notify… — телефону пока не нужны. */
        data class Other(override val gen: Int, override val rev: Int, val kind: String) : Frame
        /** Кусок пачки уже открытой работы (agterm-server, 02 §1.4): base64 части JSON-массива кадров. */
        data class PendingChunk(override val gen: Int, override val rev: Int, val index: Int, val data: String) : Frame
        data class PendingCommit(override val gen: Int, override val rev: Int) : Frame
    }

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.i(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.o(k: String) = this[k] as? JsonObject

    /** null — строка не кадр (битый JSON, нет kind): такой кадр пропускаем. */
    fun parse(line: String): Frame? {
        if (line.length > MAX_LINE) return null
        val o = runCatching { Json.parseToJsonElement(line).jsonObject }.getOrNull() ?: return null
        val kind = o.s("kind") ?: return null
        val gen = o.i("gen") ?: 0
        val rev = o.i("rev") ?: 0
        return when (kind) {
            "hello" -> Frame.Hello(gen, rev, (o.o("hello")?.get("kinds") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty())
            "ping" -> Frame.Ping(gen, rev)
            "ended" -> Frame.Ended(gen, rev)
            "ask.request" -> o.o("ask")?.let(::ask)?.let { Frame.AskRequest(gen, rev, it) } ?: Frame.Other(gen, rev, kind)
            "ask.dismiss" -> o.o("ask")?.let { a -> a.s("id")?.let { Frame.AskDismiss(gen, rev, it, a.i("owner") ?: -1, a.i("offer")) } } ?: Frame.Other(gen, rev, kind)
            "page.request" -> o.o("page")?.let { p ->
                Frame.PageRequest(gen, rev, p.s("page") ?: "", p.i("offer"), p.s("pane"), PresentationPage.of(p))
            } ?: Frame.Other(gen, rev, kind)
            "page.close" -> o.o("page")?.let { p -> p.s("page")?.let { Frame.PageClose(gen, rev, it, p.s("reason")) } } ?: Frame.Other(gen, rev, kind)
            "page.command" -> o.o("page")?.let { p ->
                val page = p.s("page"); val seq = p.i("seq"); val action = p.s("action")
                if (page != null && seq != null && action != null) Frame.Command(gen, rev, PageCommand(page, seq, action, p.s("toggle"), p.s("query"), p.s("step"), p.s("file")?.take(4096))) else null
            } ?: Frame.Other(gen, rev, kind)
            "pending.chunk" -> o.o("pending")?.let { p -> p.i("index")?.let { i -> p.s("data")?.let { Frame.PendingChunk(gen, rev, i, it) } } } ?: Frame.Other(gen, rev, kind)
            "pending.commit" -> Frame.PendingCommit(gen, rev)
            "hud" -> Frame.HudShown(gen, rev, o.o("hud")?.let(::hud))
            "snapshot" -> o.o("snapshot").let { s -> Frame.Snapshot(gen, rev, s?.o("hud")?.let(::hud), s?.o("status")?.let(::status), s?.o("appearance")?.let(::look)) }
            "appearance" -> Frame.LookChanged(gen, rev, o.o("appearance")?.let(::look))
            "status" -> Frame.StatusShown(gen, rev, o.o("status")?.let(::status))
            "link.refused" -> Frame.FolderRefused(gen, rev, o.o("link")?.s("reason"))
            else -> Frame.Other(gen, rev, kind)
        }
    }

    /**
     * Сборка пачки `pending.chunk`…`pending.commit`: куски по порядку, на commit — кадры пачки по одному. Пропуск
     * или битый кусок — вся пачка отбрасывается (как `PresentationPendingBatch` в iOS).
     */
    class PendingBatch {
        private val data = java.io.ByteArrayOutputStream()
        private var count = 0
        private var broken = false

        fun add(c: Frame.PendingChunk) {
            if (broken) return
            val bytes = runCatching { java.util.Base64.getDecoder().decode(c.data) }.getOrNull()
            if (c.index != count || bytes == null || data.size() + bytes.size > MAX_BATCH) { broken = true; return }
            data.write(bytes); count++
        }

        /** null — пачка битая; пусто — commit без кусков. */
        fun commit(): List<Frame>? {
            try {
                if (broken) return null
                if (count == 0) return emptyList()
                val arr = runCatching { Json.parseToJsonElement(data.toString(Charsets.UTF_8)) as JsonArray }.getOrNull() ?: return null
                return arr.mapNotNull { e -> parse(e.toString())?.takeIf { it !is Frame.PendingChunk && it !is Frame.PendingCommit } }
            } finally { data.reset(); count = 0; broken = false }
        }

        private companion object { const val MAX_BATCH = 8 * 1024 * 1024 }
    }

    /** Пустая тема (`{"palette":[]}`) — мак её не делит: как отсутствие. */
    private fun look(a: JsonObject): HostLook? {
        val palette = (a["palette"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        return HostLook(a.s("foreground"), a.s("background"), a.s("cursor"), palette, a.s("cursorStyle"),
            (a["cursorBlink"] as? JsonPrimitive)?.booleanOrNull, a.s("sidebarBackground")).takeIf { it != HostLook.EMPTY }
    }

    private fun status(s: JsonObject): Status? {
        val status = s.s("status") ?: return null
        return Status(status, (s["blink"] as? JsonPrimitive)?.booleanOrNull == true, s.s("color"), s.s("shape"), s.s("pane"),
            (s["changedAt"] as? JsonPrimitive)?.doubleOrNull)
    }

    /** HUD без текста не разобрался: такой кадр снимает панель, а не рисует пустую. */
    private fun hud(h: JsonObject): Hud? {
        val s = h.o("spec") ?: return null
        val message = s.s("message") ?: return null
        fun b(k: String) = (s[k] as? JsonPrimitive)?.booleanOrNull
        fun d(k: String) = (s[k] as? JsonPrimitive)?.doubleOrNull
        val spec = HudSpec(
            message = message, detail = s.s("detail"), spinner = HudSpinner.of(s.s("spinner")),
            backgroundColor = s.s("backgroundColor"), textColor = s.s("textColor"), sizePercent = s.i("sizePercent"),
            position = HudPosition.of(s.s("position")), hideAfter = d("hideAfter"), markdown = b("markdown") ?: false,
            fontSize = d("fontSize"), sticky = b("sticky") ?: false, frame = b("frame") ?: true,
            alignLeading = b("alignLeading") ?: false,
        )
        return Hud(spec, h.s("pane"), h.i("generation") ?: 0, (h["remaining"] as? JsonPrimitive)?.doubleOrNull)
    }

    private fun ask(a: JsonObject): Ask? {
        val id = a.s("id") ?: return null
        val buttons = (a["buttons"] as? JsonArray)?.mapNotNull { b -> (b as? JsonObject)?.let { o -> o.s("id")?.let { Button(it, o.s("label") ?: it) } } }.orEmpty()
        val input = a.o("input")?.let { AskForm.Input(it.s("mode") == "multiline", it.s("value").orEmpty(), it.s("placeholder")) }
        val choices = a.o("choices")?.let { c ->
            AskForm.Choices(
                (c["choices"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { o -> o.s("id")?.let { id -> AskForm.Choice(id, o.s("label") ?: id, o.s("subtitle")) } } }.orEmpty(),
                (c["multiple"] as? JsonPrimitive)?.booleanOrNull == true,
                (c["checked"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty(),
                c.s("other"),
            )
        }
        return Ask(id, a.i("owner") ?: -1, a.i("offer"), a.s("title").orEmpty(), a.s("message"), buttons,
            a.s("defaultID"), a.s("cancelID"), a.s("destructiveID"), a.s("pane"),
            (a["remaining"] as? JsonPrimitive)?.doubleOrNull, input, choices)
    }

    /**
     * Фильтр кадров хоста (02 §1.3): первый hello задаёт `gen`; дальше берём только тот же `gen` со строго
     * растущим `rev`. Новое соединение — новый фильтр.
     */
    class Gate {
        var gen: Int? = null
            private set
        private var rev = -1

        fun accept(f: Frame): Boolean {
            if (f is Frame.Hello && gen == null) { gen = f.gen; rev = f.rev; return true }
            if (f.gen != gen || f.rev <= rev) return false
            rev = f.rev
            return true
        }
    }
}

/**
 * Тема терминала мака для телефона (agtermCore `PresentationAppearance`): цвета `#rrggbb`, кроме [cursor] — сырое
 * значение ghostty; [palette] — первые 16 цветов. Мак шлёт её, только когда в его настройках телефонам дана тема.
 */
data class HostLook(
    val foreground: String? = null, val background: String? = null, val cursor: String? = null,
    val palette: List<String> = emptyList(), val cursorStyle: String? = null, val cursorBlink: Boolean? = null,
    val sidebarBackground: String? = null,
) {
    companion object { val EMPTY = HostLook() }
}
