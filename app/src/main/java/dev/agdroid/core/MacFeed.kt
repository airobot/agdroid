package dev.agdroid.core

import dev.agdroid.R
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Общий интерфейс потока каталога: [MacFeed] для окон мака и [ServerFeed] для одного каталога agterm-server. */
interface CatalogFeed {
    val windows: List<MacFeed.Window>
    val refusals: Map<String, UiText>
    val versions: CatalogVersions?
    fun snapshot(window: String): CatalogSnapshot?
    fun hello(): String
    fun onLine(line: String): MacFeed.Result
}

/**
 * Протокол каталога мака в режиме «все окна» (docs/protocol/01 §2.5): один стрим, окна по одному,
 * кадры окна обёрнуты в `catalog.window`. Без сети: строка на вход, строки на отправку на выход.
 */
class MacFeed : CatalogFeed {
    data class Window(val id: String, val name: String)

    data class Result(
        val send: List<String> = emptyList(),
        val changed: Boolean = false,
        /** Стрим надо открыть заново (через backoff). */
        val restart: Boolean = false,
        /** Причина перезапуска, если её назвал хост (иначе покажем общую про нечитаемый кадр). */
        val restartReason: UiText? = null,
        /** Хост отказал насовсем (например, выключены Live sessions). */
        val hostRefused: UiText? = null,
    )

    override var windows: List<Window> = emptyList()
        private set
    private val cursors = mutableMapOf<String, CatalogCursor>()
    private val unanswered = mutableMapOf<String, Int>()
    private val rereads = mutableMapOf<String, Int>()
    override val refusals = mutableMapOf<String, UiText>()
    private val queue = ArrayDeque<String>()
    private var asking: String? = null

    override fun snapshot(window: String): CatalogSnapshot? = cursors[window]?.snapshot

    /** Версии из hello потока: что умеет мак. */
    override var versions: CatalogVersions? = null
        private set

    override fun hello(): String = buildJsonObject {
        putJsonObject("hello") { put("activity", true); put("version", CatalogCursor.CODEC_VERSION); put("windows", true) }
        put("kind", "hello")
    }.toString()

    override fun onLine(line: String): Result {
        val frame = runCatching { catalogJson.parseToJsonElement(line).jsonObject }.getOrNull() ?: return Result(restart = true)
        return when (frame.str("kind")) {
            "hello" -> {
                val versions = (frame["hello"] as? JsonObject)?.get("versions")
                    ?.let { runCatching { catalogJson.decodeFromJsonElement<CatalogVersions>(it) }.getOrNull() }
                this.versions = versions
                if (versions != null && versions.catalog < 1) Result(hostRefused = UiText.of(R.string.mac_unknown_format)) else Result()
            }
            "ping" -> Result(send = listOf("""{"kind":"ack"}"""))
            "refused" -> {
                val reason = frame.str("reason")?.let(UiText::raw) ?: UiText.of(R.string.mac_refused)
                if (frame["final"]?.toString() == "true") Result(hostRefused = reason) else Result(restart = true, restartReason = reason)
            }
            "catalog.windows" -> onWindows(frame)
            "catalog.window" -> onWindowFrame(frame)
            else -> Result()
        }
    }

    private fun onWindows(frame: JsonObject): Result {
        val list = runCatching {
            catalogJson.decodeFromJsonElement<List<CatalogWindowEntry>>(frame["windows"]!!)
        }.getOrNull() ?: return Result(restart = true)
        windows = list.map { Window(it.id.uppercase(), it.name) }
        val ids = windows.map { it.id }.toSet()
        for (gone in cursors.keys.filter { it !in ids }) { cursors.remove(gone); unanswered.remove(gone); rereads.remove(gone) }
        refusals.keys.retainAll(ids)
        queue.retainAll { it in ids }
        if (asking != null && asking !in ids) asking = null
        for (id in windows.map { it.id }) if (id !in cursors && id != asking && id !in queue && id !in refusals) queue.addLast(id)
        val send = askNext()
        return Result(send = send, changed = true)
    }

    private fun onWindowFrame(frame: JsonObject): Result {
        val window = frame.str("window")?.uppercase() ?: return Result()
        if (windows.none { it.id == window }) return Result()
        val inner = frame["frame"] as? JsonObject ?: return Result()
        val kind = inner.str("kind")
        if (kind == "ping") return Result(send = listOf(wrap(window, """{"kind":"ack"}""")))
        if (kind == "refused") {
            refusals[window] = inner.str("reason")?.let(UiText::raw) ?: UiText.of(R.string.window_unavailable)
            cursors.remove(window)
            return Result(send = advance(window), changed = true)
        }
        val waiting = unanswered[window] ?: 0
        if (waiting > 0) {
            if (kind != "hello") return Result() // хвост прошлой подписки
            unanswered[window] = waiting - 1
            if (waiting - 1 > 0) return Result()
        }
        val cursor = cursors[window] ?: return Result()
        return when (cursor.handle(inner)) {
            CatalogCursor.Outcome.NONE -> Result()
            CatalogCursor.Outcome.CHANGED -> { rereads.remove(window); Result(send = advance(window), changed = true) }
            CatalogCursor.Outcome.RESUBSCRIBE -> {
                val n = (rereads[window] ?: 0) + 1
                rereads[window] = n
                if (n > 2) {
                    refusals[window] = UiText.of(R.string.window_unreadable)
                    cursors.remove(window)
                    Result(send = advance(window), changed = true)
                } else Result(send = listOf(ask(window)))
            }
        }
    }

    private fun advance(window: String): List<String> {
        if (asking != window) return emptyList()
        asking = null
        return askNext()
    }

    private fun askNext(): List<String> {
        if (asking != null) return emptyList()
        val next = queue.removeFirstOrNull() ?: return emptyList()
        asking = next
        return listOf(ask(next))
    }

    private fun ask(window: String): String {
        cursors[window] = CatalogCursor()
        unanswered[window] = (unanswered[window] ?: 0) + 1
        return wrap(window, """{"hello":{"activity":true,"pageRows":true,"panel":true,"version":${CatalogCursor.CODEC_VERSION}},"kind":"hello"}""")
    }

    private fun wrap(window: String, inner: String) =
        buildJsonObject {
            put("frame", catalogJson.decodeFromString<JsonObject>(inner))
            put("kind", "catalog.window")
            put("window", window)
        }.toString()
}
