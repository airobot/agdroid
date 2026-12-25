package dev.agdroid.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Модель каталога agterm (docs/protocol/01 §2.6). Неизвестные поля терпим: протокол растёт. */
val catalogJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = false }

@Serializable
data class CatalogVersions(
    val server: String = "",
    val protocol: Int = 0,
    val catalog: Int = 0,
    val live: Boolean? = null,
    val statusSince: Boolean? = null,
    val windows: Boolean? = null,
    /** Мак принимает закрытие с проверкой компаньонов (`session.close.checked`); старый не присылает. */
    val checkedClose: Boolean? = null,
)

@Serializable
data class CatalogStatus(
    val state: String,
    val pane: String? = null,
    val color: String? = null,
    val shape: String? = null,
    val blink: Boolean? = null,
) {
    /** Ранг внимания: blocked 0 < active 1 < completed 2 (idle = статуса нет = 3). */
    val rank get() = when (state) { "blocked" -> 0; "active" -> 1; "completed" -> 2; else -> 3 }
}

@Serializable
data class CatalogQuestion(
    val ask: JsonObject,
    val pane: String,
    val expires: Double? = null,
    val context: String? = null,
)

@Serializable
data class CatalogEndpoint(val executable: String, val socketDirectory: String)

@Serializable
data class CatalogPane(
    val identity: String,
    val daemon: String,
    val endpoint: CatalogEndpoint? = null,
    val pendingMessages: Int? = null,
    val held: Boolean? = null,
)

@Serializable
data class CatalogSession(
    val id: String,
    val name: String,
    val customName: String? = null,
    val parent: String? = null,
    val cwd: String = "",
    val primary: String = "",
    val axis: String? = null,
    val shown: Boolean = false,
    val lifecycle: String = "live",
    val page: JsonObject? = null,
    val flagged: Boolean? = null,
    val tint: String? = null,
    val context: String? = null,
    val status: CatalogStatus? = null,
    val statusSince: Double? = null,
    /** Строка `agtermctl session info` (iOS #1378); старый мак её не шлёт, истёкшую мак очищает сам. */
    val info: CatalogInfo? = null,
    val question: CatalogQuestion? = null,
    val panes: List<CatalogPane> = emptyList(),
    val snooze: CatalogSnooze? = null,
) {
    val isLive get() = lifecycle == "live"
    val needsYou get() = isLive && (question != null || status?.state == "blocked")
    /** Можно открыть как терминал: живая, есть панель с запущенным демоном (§2.11). */
    val openable get() = isLive && page == null && panes.any { it.held != true }
    /** Page-строка (04 §2): открывается экраном страницы, а не терминалом. */
    val isPage get() = isLive && page != null
    val rank get() = status?.rank ?: 3
    /** В сессии работает агент (есть статус или контекст): ему после смены размера нужен Ctrl+L. */
    val hasAgent get() = status != null || !context.isNullOrBlank()

    /** Панель для терминала (docs/protocol/01 §3.1): панель статуса, иначе первая с запущенным демоном. */
    fun attachPane(): CatalogPane? {
        val live = panes.filter { it.held != true && it.endpoint != null }
        return live.firstOrNull { it.identity.equals(status?.pane, ignoreCase = true) } ?: live.firstOrNull()
    }

    /** Почему нажатие на строку не откроет сессию; null — откроет (iOS `HostSessions.openPane`, #1423). */
    fun notOpening(host: String): UiText? = when {
        !isLive -> UiText.of(dev.agdroid.R.string.session_ended_on, name, host)
        page == null && attachPane() == null -> UiText.of(dev.agdroid.R.string.no_pane, name)
        else -> null
    }

    /** Первой идёт primary-панель (нормализация как в agterm). */
    fun normalized(): CatalogSession {
        val i = panes.indexOfFirst { it.identity.equals(primary, ignoreCase = true) }
        return if (i <= 0) this else copy(panes = listOf(panes[i]) + panes.filterIndexed { j, _ -> j != i })
    }
}

@Serializable
data class CatalogWorkspace(
    val id: String,
    val name: String,
    val tint: String? = null,
    val root: Boolean? = null,
    val sessions: List<CatalogSession> = emptyList(),
)

@Serializable
data class CatalogSnapshot(
    val epoch: String,
    val rev: Long,
    val catalogID: String = "",
    val workspaces: List<CatalogWorkspace> = emptyList(),
    /** Панель боковой колонки окна (agterm #1372): приходит, только если hello её просил. */
    val panel: CatalogPanel? = null,
    val versions: CatalogVersions? = null,
)

/**
 * Панель боковой колонки окна мака (`CatalogPanel`): страница для `sidebar.panel.attach`, заголовок, высота в точках и
 * [reload], который растёт с каждой перезагрузкой на маке. [error] — почему мак не может отдать страницу вовсе.
 */
@Serializable
data class CatalogPanel(val page: String, val title: String, val height: Int, val reload: Int = 0, val error: String? = null)

@Serializable
data class CatalogWindowEntry(val id: String, val name: String)
