package dev.agdroid.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Неотправленный «Текст» хоста по панели, для которой его набрали (iOS ComposeDrafts, #1332): живёт, пока живёт
 * приложение, и только в памяти — в набранном может быть секрет.
 */
class ComposeDrafts {
    data class Draft(val session: String, val text: String, val revision: Long = 0L)

    private val lock = Any()
    private var nextRevision = 1L
    private val kept = MutableStateFlow<Map<String, Draft>>(emptyMap())
    val drafts: StateFlow<Map<String, Draft>> = kept

    fun keep(pane: String, session: String, text: String): Long = synchronized(lock) {
        val rev = nextRevision++
        kept.value = if (text.isEmpty()) kept.value - pane else kept.value + (pane to Draft(session, text, rev))
        rev
    }

    /** Отправленный черновик уходит: следующее «Отправить» не должно вставить его снова. */
    fun drop(pane: String) = synchronized(lock) {
        nextRevision++
        kept.value = kept.value - pane
    }

    /** Удалить черновик только если ревизия не сменилась с момента отправки (защита от пересоздания экрана). */
    fun dropIfRevision(pane: String, expectedRevision: Long): Boolean = synchronized(lock) {
        val cur = kept.value[pane] ?: return false
        if (cur.revision != expectedRevision) return false
        nextRevision++
        kept.value = kept.value - pane
        true
    }

    fun revision(pane: String): Long? = kept.value[pane]?.revision

    fun text(pane: String): String? = kept.value[pane]?.text

    /**
     * Панель [session] с текстом, которой больше нет, пока [shown] ещё в списке. Остановленная половина (held) в списке
     * есть: она может снова запуститься под тем же именем.
     */
    fun stranded(session: String, shown: String, listed: Collection<String>): String? {
        if (shown !in listed) return null
        return kept.value.entries.firstOrNull { (pane, d) -> d.session == session && pane !in listed }?.key
    }

    companion object {
        private val byHost = HashMap<String, ComposeDrafts>()

        /** Черновики хоста: один набор на хост на всё время жизни процесса. */
        @Synchronized fun of(host: String): ComposeDrafts = byHost.getOrPut(host) { ComposeDrafts() }
    }
}
