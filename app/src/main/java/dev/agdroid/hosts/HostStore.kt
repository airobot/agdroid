package dev.agdroid.hosts

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Мак, с которым телефон сопряжён. `hostKey` — закреплённый ключ мака в форме `"<type> <base64>"`. */
@Serializable
data class Host(
    val name: String,
    val address: String,
    val port: Int,
    val user: String,
    val hostKey: String,
    val kind: String,
    val phoneId: String? = null,
    /** Сопряжён ключом с подтверждением личности ([dev.agdroid.ssh.DeviceKey]); false — прежним, до него. */
    val presence: Boolean = false,
) {
    /** Ключ общего потока каталога ([dev.agdroid.ssh.CatalogHub]): адрес, пиннинг и ключ телефона. */
    val streamKey get() = "$user@$address:$port#$hostKey" + if (presence) "#presence" else ""

    companion object {
        /** Имя, пока человек не дал своё (iOS `Host.name(at:)`): начало имени в сети, а у IP-адреса — он целиком. */
        fun nameAt(address: String): String =
            if (':' in address || address.none { it.isLetter() }) address else address.substringBefore('.').ifEmpty { address }
    }
}

/** Хранилище маков; в тестах подменяется памятью. */
interface HostRegistry {
    fun all(): List<Host>
    fun find(address: String, port: Int, user: String) =
        all().firstOrNull { it.address.equals(address, ignoreCase = true) && it.port == port && it.user == user }
    fun save(host: Host)
    fun remove(host: Host)
}

class HostStore(private val context: Context) : HostRegistry {
    private val prefs = context.getSharedPreferences("hosts", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override fun all(): List<Host> = prefs.getString("hosts", null)?.let { json.decodeFromString<List<Host>>(it) } ?: emptyList()

    override fun save(host: Host) {
        // тот же хост остаётся на своём месте в списке (переименование), новый — в конец
        val all = all()
        val at = all.indexOfFirst { it.address.equals(host.address, true) && it.port == host.port && it.user == host.user }
        val next = if (at < 0) all + host else all.toMutableList().also { it[at] = host }
        prefs.edit().putString("hosts", json.encodeToString(next)).apply()
        dev.agdroid.service.WatchService.sync(context)
    }

    override fun remove(host: Host) {
        prefs.edit().putString("hosts", json.encodeToString(all() - host)).apply()
        dev.agdroid.service.WatchService.sync(context)
    }
}

/** Когда хост последний раз был на связи (iOS `Host.lastSeen`): отдельно от [Host], чтобы смена не пересоздавала потоки. */
object LastSeen {
    private fun prefs(context: Context) = context.getSharedPreferences("last_seen", Context.MODE_PRIVATE)
    fun get(context: Context, host: Host): Long? = prefs(context).getLong(host.streamKey, 0L).takeIf { it > 0 }
    fun mark(context: Context, host: Host, at: Long = System.currentTimeMillis()) = prefs(context).edit().putLong(host.streamKey, at).apply()
}

/** Свёрнутые окна и папки списка сессий хоста (iOS `HostSessions.saveFolds`). */
/** Док панелей хоста: свёрнут ли (по умолчанию да, как в iOS) и какое окно выбрано. */
object PanelPrefs {
    private fun prefs(context: Context) = context.getSharedPreferences("panels", Context.MODE_PRIVATE)
    fun folded(context: Context, host: Host) = prefs(context).getBoolean("folded.${host.streamKey}", true)
    fun setFolded(context: Context, host: Host, on: Boolean) = prefs(context).edit().putBoolean("folded.${host.streamKey}", on).apply()
    fun tab(context: Context, host: Host): String? = prefs(context).getString("tab.${host.streamKey}", null)
    fun setTab(context: Context, host: Host, window: String?) = prefs(context).edit().apply {
        if (window == null) remove("tab.${host.streamKey}") else putString("tab.${host.streamKey}", window)
    }.apply()
}

object Folds {
    private fun prefs(context: Context) = context.getSharedPreferences("folds", Context.MODE_PRIVATE)
    fun get(context: Context, host: Host): Set<String> = prefs(context).getStringSet(host.streamKey, null)?.toSet() ?: emptySet()
    fun set(context: Context, host: Host, folded: Set<String>) = prefs(context).edit().putStringSet(host.streamKey, folded).apply()
}
