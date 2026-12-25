package dev.agdroid.core

import kotlinx.serialization.Serializable

/** Snooze сессии в каталоге мака (agtermCore `SnoozeWire`): время возврата, режим пробуждения, показан ли эпизод. */
@Serializable
data class CatalogSnooze(val until: Double? = null, val mode: String? = null, val showing: Boolean = false)

/** Режимы пробуждения; имена — как у `agtermctl session snooze --wake` (agtermCore `SnoozeWakeMode`). */
enum class SnoozeWake(val wire: String) {
    QUIET("never"), WHILE_BLOCKED("while-blocked"), ON_BLOCKED("on-blocked");

    companion object {
        fun of(wire: String?) = entries.firstOrNull { it.wire == wire } ?: QUIET
    }
}

/** Snooze строки списка: когда вернётся, режим; [owner] — чей snooze меняют меню (свой или родителя). */
data class RowSnooze(val returns: Double, val mode: SnoozeWake, val held: Boolean, val owner: String, val wakesParent: Boolean)

/**
 * Правило snooze по сессиям одного окна в момент [now] (agtermCore `SnoozeVisibility`): какие усыплены, какие скрыты
 * из дерева, у каких мак держит уведомления. Id сравниваются без регистра.
 */
class SnoozeVisibility(snapshot: CatalogSnapshot, private val now: Double) {
    private data class Entry(val id: String, val parent: String?, val until: Double?, val mode: SnoozeWake, val showing: Boolean)

    private val entries: Map<String, Entry>
    val hidden: Set<String>

    init {
        val list = snapshot.workspaces.flatMap { it.sessions }.map { s ->
            Entry(s.id.uppercase(), s.parent?.uppercase(), s.snooze?.until?.takeIf { it.isFinite() }, SnoozeWake.of(s.snooze?.mode), s.snooze?.showing == true)
        }
        entries = list.associateBy { it.id }
        val hide = mutableSetOf<String>()
        val context = mutableSetOf<String>()
        for (e in list) {
            val parent = e.parent?.let { entries[it] }
            val inherited = parent?.let(::active)
            if (active(e) == null && inherited == null) continue
            if (e.showing) {
                if (parent != null && inherited != null) context += parent.id
                continue
            }
            if (active(e) == null && parent?.showing == true) continue
            hide += e.id
        }
        hidden = hide - context
    }

    private fun active(e: Entry) = e.until?.takeIf { it > now }
    private fun own(id: String) = entries[id.uppercase()]?.takeIf { active(it) != null }
    private fun parentSnooze(id: String) = entries[id.uppercase()]?.parent?.let(::own)

    fun isHidden(id: String) = id.uppercase() in hidden
    fun isSnoozed(id: String) = own(id) != null || parentSnooze(id) != null
    /** Мак держит уведомления и «ждёт вас»: усыплена, и её эпизод не показан. */
    fun holdsDelivery(id: String) = isSnoozed(id) && entries[id.uppercase()]?.showing != true

    fun of(id: String): RowSnooze? {
        val mine = own(id)
        val parent = parentSnooze(id)
        val governing = mine ?: parent ?: return null
        val returns = listOfNotNull(mine?.until, parent?.until).max()
        return RowSnooze(returns, governing.mode, holdsDelivery(id), (mine ?: parent!!).id, parent != null)
    }
}

object Snooze {
    /** Сроки, что предлагает каждое меню, по именам `--for` (`SessionSnooze.presets`). */
    val PRESETS = listOf("1h", "4h", "8h", "1d", "2d", "1w")

    fun snoozeArguments(id: String, window: String?, preset: String?, wake: SnoozeWake?) =
        listOf("session", "snooze", "--target", id) + (window?.takeIf { it.isNotEmpty() }?.let { listOf("--window", it) } ?: emptyList()) +
            (preset?.let { SessionAction.optionArgument("--for", it) } ?: emptyList()) +
            (wake?.let { SessionAction.optionArgument("--wake", it.wire) } ?: emptyList())

    fun unsnoozeArguments(id: String, window: String?) =
        listOf("session", "unsnooze", "--target", id) + (window?.takeIf { it.isNotEmpty() }?.let { listOf("--window", it) } ?: emptyList())

    /** Когда вернётся (`SnoozeReturnTime`): меньше часа — минуты, меньше 12 ч — часы, дальше — время и день. */
    sealed interface Back {
        data class Minutes(val n: Int) : Back
        data class Hours(val n: Int) : Back
        data class At(val epochSeconds: Double) : Back
    }

    fun back(until: Double, now: Double): Back {
        val seconds = until - now
        val minutes = maxOf(1.0, Math.ceil(seconds / 60)).toInt()
        if (minutes < 60) return Back.Minutes(minutes)
        if (seconds < 12 * 3600) return Back.Hours(Math.round(seconds / 3600).toInt())
        return Back.At(until)
    }
}
