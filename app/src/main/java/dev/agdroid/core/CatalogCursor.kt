package dev.agdroid.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Base64

/**
 * Состояние каталога одного окна: hello → снапшот (целый или кусками) → дельты по rev (docs/protocol/01 §2.7–2.8).
 * Не знает про сеть: на вход кадры, на выход решение.
 */
class CatalogCursor {
    enum class Outcome { NONE, CHANGED, RESUBSCRIBE }

    var snapshot: CatalogSnapshot? = null
        private set
    private var helloEpoch: String? = null
    private val chunks = StringBuilder()
    private var nextChunk = 0

    companion object {
        private const val CHUNK_LIMIT = 8 * 1024 * 1024
        const val CODEC_VERSION = 1
    }

    fun handle(frame: JsonObject): Outcome {
        return when (frame.str("kind")) {
            "hello" -> {
                val hello = frame["hello"] as? JsonObject ?: return Outcome.RESUBSCRIBE
                val v = (hello["version"] as? JsonPrimitive)?.intOrNull ?: return Outcome.RESUBSCRIBE
                if (v < 1) return Outcome.RESUBSCRIBE
                helloEpoch = hello.str("epoch")
                Outcome.NONE
            }
            "snapshot" -> {
                chunks.setLength(0); nextChunk = 0
                val snap = runCatching { catalogJson.decodeFromJsonElement<CatalogSnapshot>(frame["snapshot"]!!) }
                    .getOrNull() ?: return Outcome.RESUBSCRIBE
                accept(snap)
            }
            "snapshot.chunk" -> {
                val index = (frame["index"] as? JsonPrimitive)?.intOrNull
                val data = frame.str("data")
                if (index != nextChunk || data == null || chunks.length + data.length > CHUNK_LIMIT) return Outcome.RESUBSCRIBE
                chunks.append(data).append('\n'); nextChunk++
                Outcome.NONE
            }
            "snapshot.commit" -> {
                val n = (frame["chunks"] as? JsonPrimitive)?.intOrNull
                if (n != nextChunk) return Outcome.RESUBSCRIBE
                val bytes = runCatching {
                    chunks.lineSequence().filter { it.isNotEmpty() }.map { Base64.getDecoder().decode(it) }
                        .fold(ByteArray(0)) { acc, b -> acc + b }
                }.getOrNull() ?: return Outcome.RESUBSCRIBE
                chunks.setLength(0); nextChunk = 0
                val snap = runCatching { catalogJson.decodeFromString<CatalogSnapshot>(bytes.toString(Charsets.UTF_8)) }
                    .getOrNull() ?: return Outcome.RESUBSCRIBE
                if (snap.epoch != frame.str("epoch") || snap.rev != frame.long("rev")) return Outcome.RESUBSCRIBE
                accept(snap)
            }
            "ping", "ack", "refused", "catalog.windows", "catalog.window" -> Outcome.NONE
            else -> delta(frame)
        }
    }

    private fun accept(snap: CatalogSnapshot): Outcome {
        if (snap.epoch != helloEpoch) return Outcome.RESUBSCRIBE
        snapshot = snap.copy(workspaces = snap.workspaces.map { w -> w.copy(sessions = w.sessions.map { it.normalized() }) })
        return Outcome.CHANGED
    }

    private fun delta(frame: JsonObject): Outcome {
        val snap = snapshot ?: return Outcome.NONE
        val epoch = frame.str("epoch")
        val rev = frame.long("rev")
        if (epoch == null || rev == null) return Outcome.NONE // неизвестный кадр без ревизии — не наше дело
        if (epoch != snap.epoch) return Outcome.RESUBSCRIBE
        if (rev <= snap.rev) return Outcome.NONE
        if (rev != snap.rev + 1) return Outcome.RESUBSCRIBE
        val applied = runCatching { CatalogDiff.apply(snap, frame) }.getOrElse { return Outcome.RESUBSCRIBE }
        snapshot = (applied ?: snap).copy(rev = rev)
        return if (applied != null) Outcome.CHANGED else Outcome.NONE
    }
}

/** Применение одной дельты; null — вид неизвестен (например `catalog.skip`), ревизия просто сдвигается. */
object CatalogDiff {
    fun apply(s: CatalogSnapshot, f: JsonObject): CatalogSnapshot? {
        // панель окна заменяется целиком, null — закрыта
        if (f.str("kind") == "panel.changed")
            return s.copy(panel = f["panel"]?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.let { catalogJson.decodeFromJsonElement<CatalogPanel>(it) })
        val ws = s.workspaces
        fun session(key: String) = catalogJson.decodeFromJsonElement<CatalogSession>(f[key]!!)
        fun ids() = f["ids"]!!.jsonArray.map { it.jsonPrimitive.content }
        fun index() = (f["index"] as? JsonPrimitive)?.intOrNull ?: Int.MAX_VALUE
        fun mapSessions(id: String?, fn: (CatalogSession) -> CatalogSession) =
            ws.map { w -> w.copy(sessions = w.sessions.map { if (it.id.eq(id)) fn(it) else it }) }

        val out: List<CatalogWorkspace> = when (f.str("kind")) {
            "workspace.added" -> {
                val w = catalogJson.decodeFromJsonElement<CatalogWorkspace>(f["workspace"]!!).copy(sessions = emptyList())
                ws.filterNot { it.id.eq(w.id) }.insertAt(index(), w)
            }
            "workspace.changed" -> ws.map { if (it.id.eq(f.str("id"))) it.copy(name = f.str("name") ?: it.name, tint = f.str("tint")) else it }
            "workspace.removed" -> ws.filterNot { it.id.eq(f.str("id")) }
            "workspace.order" -> ws.reorder(ids()) { it.id }
            "session.added" -> {
                val sess = session("session").normalized()
                val target = f.str("workspace")
                ws.map { w ->
                    val rest = w.sessions.filterNot { it.id.eq(sess.id) }
                    w.copy(sessions = if (w.id.eq(target)) rest.insertAt(index(), sess) else rest)
                }
            }
            "session.changed" -> {
                val fields = session("session")
                mapSessions(fields.id) { old -> fields.copy(panes = old.panes).normalized() }
            }
            "session.removed" -> ws.map { w -> w.copy(sessions = w.sessions.filterNot { it.id.eq(f.str("id")) }) }
            "session.moved" -> {
                val id = f.str("id")
                val moving = ws.flatMap { it.sessions }.firstOrNull { it.id.eq(id) } ?: return s
                val target = f.str("workspace")
                if (ws.none { it.id.eq(target) }) return s
                ws.map { w ->
                    val rest = w.sessions.filterNot { it.id.eq(id) }
                    w.copy(sessions = if (w.id.eq(target)) rest.insertAt(index(), moving) else rest)
                }
            }
            "session.order" -> ws.map { w -> if (w.id.eq(f.str("workspace"))) w.copy(sessions = w.sessions.reorder(ids()) { it.id }) else w }
            "pane.added", "pane.changed" -> {
                val pane = catalogJson.decodeFromJsonElement<CatalogPane>(f["pane"]!!)
                mapSessions(f.str("session")) { old ->
                    val i = old.panes.indexOfFirst { it.identity.eq(pane.identity) }
                    old.copy(panes = if (i >= 0) old.panes.toMutableList().also { it[i] = pane } else old.panes + pane).normalized()
                }
            }
            "pane.removed" -> mapSessions(f.str("session")) { old -> old.copy(panes = old.panes.filterNot { it.identity.eq(f.str("identity")) }) }
            "recent.changed" -> ws
            else -> return null
        }
        return s.copy(workspaces = out)
    }

    private fun String.eq(other: String?) = other != null && equals(other, ignoreCase = true)
    private fun <T> List<T>.insertAt(index: Int, item: T) = toMutableList().also { it.add(index.coerceIn(0, size), item) }
    private fun <T> List<T>.reorder(ids: List<String>, key: (T) -> String): List<T> {
        val first = ids.mapNotNull { id -> firstOrNull { key(it).eq(id) } }
        return first + filterNot { it in first }
    }
}

internal fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
internal fun JsonObject.long(key: String) = (this[key] as? JsonPrimitive)?.longOrNull
