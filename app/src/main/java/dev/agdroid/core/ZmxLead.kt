package dev.agdroid.core

import java.util.UUID

/**
 * Лидерство в zmx (docs/protocol/01 §3.2–3.5): кто из подключённых клиентов задаёт размер и принимает ввод.
 * Телефон открывает сессию с захватом (claim), после обрыва возвращает лидерство своим старым nonce (reclaim).
 */
object ZmxLead {
    enum class Role { UNOWNED, LEADER, FOLLOWER }

    data class Report(val nonce: String, val role: Role, val generation: Long)

    private val daemonRe = Regex("^agterm-(scratch-)?[0-9a-f]{32}$")
    private val nonceRe = Regex("^[A-Za-z0-9-]{1,64}$")

    fun newNonce(): String = UUID.randomUUID().toString().replace("-", "").lowercase()

    /** Разбор заголовка без префикса `zmx-role;`: `<nonce>:<role>:<generation>`. */
    fun parse(report: String): Report? {
        val parts = report.split(':')
        if (parts.size != 3 || parts[0].isEmpty()) return null
        val role = when (parts[1]) { "unowned" -> Role.UNOWNED; "leader" -> Role.LEADER; "follower" -> Role.FOLLOWER; else -> return null }
        val gen = parts[2].toLongOrNull()?.takeIf { it in 0..0xFFFFFFFFL } ?: return null
        return Report(parts[0], role, gen)
    }

    /**
     * Exec-строка attach. Хвост `/bin/sh -c …` не даёт zmx создать новый shell, если демон пропал.
     * @throws IllegalArgumentException на подозрительном имени демона, пути или nonce.
     */
    fun attachCommand(pane: CatalogPane, nonce: String, claim: Boolean, reclaim: String?): String {
        val ep = requireNotNull(pane.endpoint) { "у панели нет адреса zmx" }
        require(daemonRe.matches(pane.daemon)) { "странное имя демона: ${pane.daemon}" }
        require(ep.executable.none { it.isISOControl() } && ep.socketDirectory.none { it.isISOControl() }) { "управляющие символы в пути" }
        require(nonceRe.matches(nonce) && (reclaim == null || nonceRe.matches(reclaim))) { "неверный nonce" }
        val lead = buildList {
            add("ZMX_MANAGED=$nonce")
            if (claim && reclaim == null) add("ZMX_MANAGED_CLAIM=1")
            if (reclaim != null) add("ZMX_MANAGED_RECLAIM=$reclaim")
        }.sorted()
        val argv = listOf("/usr/bin/env", "ZMX_SESSION=", "ZMX_SESSION_PREFIX=", "ZMX_NO_DETACH_KEY=1", "ZMX_DIR=${ep.socketDirectory}") +
            lead + listOf(ep.executable, "attach", pane.daemon, "/bin/sh", "-c", "printf '%s\\n' 'agterm: remote session is gone'; exit 1")
        return argv.joinToString(" ") { Remote.shQuote(it) }
    }

    /**
     * Работает ли в панели агент (Claude) прямо сейчас: первая программа переднего плана из `zmx tree`.
     * Нужен для Ctrl+L после смены размера; сессия могла запустить Claude уже после открытия.
     */
    fun agentInForeground(treeJson: String, daemon: String): Boolean {
        val tree = runCatching { catalogJson.parseToJsonElement(treeJson) as kotlinx.serialization.json.JsonObject }.getOrNull() ?: return false
        val sessions = ((tree["result"] as? kotlinx.serialization.json.JsonObject)?.get("remote") as? kotlinx.serialization.json.JsonObject)
            ?.get("sessions") as? kotlinx.serialization.json.JsonArray ?: return false
        val pane = sessions.flatMap { (it as? kotlinx.serialization.json.JsonObject)?.get("panes") as? kotlinx.serialization.json.JsonArray ?: emptyList() }
            .mapNotNull { it as? kotlinx.serialization.json.JsonObject }
            .firstOrNull { it.str("daemon") == daemon } ?: return false
        val first = ((pane["foreground"] as? kotlinx.serialization.json.JsonArray)?.firstOrNull() as? kotlinx.serialization.json.JsonPrimitive)?.content ?: return false
        return first.substringAfterLast('/') in AGENTS
    }

    private val AGENTS = setOf("claude", "codex", "gemini", "opencode")

    /** Разовая команда: напечатать байты в панель (для Ctrl+L маку после того, как телефон отпустил сессию). */
    /** Снимок экрана панели (agtermCore RemoteSession.screenCommand): первая строка — ревизия, размер, курсор. */
    fun screenCommand(pane: CatalogPane): String {
        val ep = requireNotNull(pane.endpoint) { "у панели нет адреса zmx" }
        require(daemonRe.matches(pane.daemon)) { "странное имя демона: ${pane.daemon}" }
        require(ep.executable.none { it.isISOControl() } && ep.socketDirectory.none { it.isISOControl() }) { "управляющие символы в пути" }
        return listOf("/usr/bin/env", "ZMX_SESSION=", "ZMX_SESSION_PREFIX=", "ZMX_DIR=${ep.socketDirectory}", ep.executable, "screen", pane.daemon)
            .joinToString(" ") { Remote.shQuote(it) }
    }

    /**
     * Размер панели из заголовка `zmx screen` (agtermCore ZmxScreen): шесть чисел, столбцы и строки — второе и третье.
     * Заголовок пришёл с хоста: размер вне 2…1000 × 2…500 или больше 200 000 клеток не берём.
     */
    fun screenGrid(output: String): Pair<Int, Int>? {
        val fields = output.substringBefore('\n').split(' ').map { it.toULongOrNull() ?: return null }
        if (fields.size != 6) return null
        val cols = fields[1].takeIf { it <= 1000u }?.toInt() ?: return null
        val rows = fields[2].takeIf { it <= 500u }?.toInt() ?: return null
        return (cols to rows).takeIf { cols >= 2 && rows >= 2 && cols * rows <= 200_000 }
    }

    fun typeCommand(pane: CatalogPane): String {
        val ep = requireNotNull(pane.endpoint)
        require(daemonRe.matches(pane.daemon))
        return listOf("/usr/bin/env", "ZMX_DIR=${ep.socketDirectory}", ep.executable, "type", pane.daemon).joinToString(" ") { Remote.shQuote(it) }
    }
}

/**
 * Следит за отчётами о роли текущего attach: принимает только свой nonce и не старее последней generation.
 * Возвращает новую роль, если она сменилась (или лидерство вернулось с большей generation).
 */
class LeadTracker(val nonce: String) {
    var role: ZmxLead.Role? = null
        private set
    private var generation = -1L
    /** Был ли этот attach лидером хоть раз (для reclaim после обрыва). */
    var wasLeader = false
        private set

    fun accept(report: ZmxLead.Report): ZmxLead.Role? {
        if (report.nonce != nonce || report.generation < generation) return null
        val regained = report.role == ZmxLead.Role.LEADER && role == ZmxLead.Role.LEADER && report.generation > generation
        val changed = report.role != role
        generation = report.generation
        role = report.role
        if (report.role == ZmxLead.Role.LEADER) wasLeader = true
        return if (changed || regained) report.role else null
    }

    /** Чем делать reclaim после обрыва (docs §3.4 `reclaimAfterDrop`). */
    fun reclaimAfterDrop(claimed: Boolean, cameWith: String?): String? = when (role) {
        ZmxLead.Role.LEADER -> nonce
        null -> if (claimed) nonce else cameWith
        else -> null
    }
}
