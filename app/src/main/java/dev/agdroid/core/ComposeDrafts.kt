package dev.agdroid.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Неотправленный «Текст» хоста по панели, для которой его набрали (iOS ComposeDrafts, #1332): живёт, пока живёт
 * приложение, и только в памяти — в набранном может быть секрет.
 */
class ComposeDrafts {
    data class Draft(val session: String, val text: String)

    private val kept = MutableStateFlow<Map<String, Draft>>(emptyMap())
    val drafts: StateFlow<Map<String, Draft>> = kept

    fun keep(pane: String, session: String, text: String) {
        kept.value = if (text.isEmpty()) kept.value - pane else kept.value + (pane to Draft(session, text))
    }

    /** Отправленный черновик уходит: следующее «Отправить» не должно вставить его снова. */
    fun drop(pane: String) {
        kept.value = kept.value - pane
    }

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
