package dev.agdroid.core

import dev.agdroid.R
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Протокол каталога agterm-server (ios/App/Sessions/CatalogFeed.swift, CatalogCursor.swift, docs/protocol/01 §2.4):
 * один стрим без обёртки `catalog.window`, кадры идут напрямую в [CatalogCursor].
 */
class ServerFeed : CatalogFeed {
    private val cursor = CatalogCursor()

    override val windows: List<MacFeed.Window> = listOf(MacFeed.Window("", ""))
    override val refusals: Map<String, UiText> = emptyMap()
    override var versions: CatalogVersions? = null
        private set

    override fun snapshot(window: String): CatalogSnapshot? = if (window.isEmpty()) cursor.snapshot else null

    override fun hello(): String = buildJsonObject {
        putJsonObject("hello") { put("activity", true); put("pageRows", true); put("version", CatalogCursor.CODEC_VERSION) }
        put("kind", "hello")
    }.toString()

    override fun onLine(line: String): MacFeed.Result {
        val frame = runCatching { catalogJson.parseToJsonElement(line).jsonObject }.getOrNull() ?: return MacFeed.Result(restart = true)
        return when (frame.str("kind")) {
            "hello" -> {
                val versionsEl = (frame["hello"] as? JsonObject)?.get("versions") as? JsonObject
                    ?: return MacFeed.Result(hostRefused = UiText.of(R.string.agterm_cannot))
                val versions = runCatching { catalogJson.decodeFromJsonElement<CatalogVersions>(versionsEl) }.getOrNull()
                    ?: return MacFeed.Result(hostRefused = UiText.of(R.string.mac_unknown_format))
                this.versions = versions
                // правила совместимости iOS CatalogCursor.refusal: каталог 1..CODEC_VERSION, презентация >= 1
                if (versions.catalog !in 1..CatalogCursor.CODEC_VERSION || versions.protocol < 1)
                    return MacFeed.Result(hostRefused = UiText.of(R.string.mac_unknown_format))
                if (cursor.handle(frame) == CatalogCursor.Outcome.RESUBSCRIBE) MacFeed.Result(restart = true) else MacFeed.Result()
            }
            "ping" -> MacFeed.Result(send = listOf("""{"kind":"ack"}"""))
            "refused" -> {
                val reason = frame.str("reason")?.let(UiText::raw) ?: UiText.of(R.string.mac_refused)
                if (frame["final"]?.toString() == "true") MacFeed.Result(hostRefused = reason)
                else MacFeed.Result(restart = true, restartReason = reason)
            }
            else -> when (cursor.handle(frame)) {
                CatalogCursor.Outcome.NONE -> MacFeed.Result()
                CatalogCursor.Outcome.CHANGED -> MacFeed.Result(changed = true)
                // через backoff, как iOS CatalogFeed.swift: битый или слишком большой снапшот вернётся на каждой подписке
                CatalogCursor.Outcome.RESUBSCRIBE -> MacFeed.Result(restart = true)
            }
        }
    }
}
