package dev.agdroid.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Неотправленный «Текст» хоста по панели, для которой его набрали (iOS ComposeDrafts, #1332): живёт, пока живёт
 * приложение, и только в памяти — в набранном может быть секрет.
 */
class ComposeDrafts {
    /** Состояние доставки текущей ревизии черновика, переживающее пересоздание экрана панели. */
    enum class Delivery { IDLE, PENDING, UNCERTAIN }

    data class Draft(
        val session: String,
        val text: String,
        val revision: Long = 0L,
        val delivery: Delivery = Delivery.IDLE,
    )

    private val lock = Any()
    private var nextRevision = 0L
    private val kept = MutableStateFlow<Map<String, Draft>>(emptyMap())
    val drafts: StateFlow<Map<String, Draft>> = kept

    fun keep(pane: String, session: String, text: String): Long = synchronized(lock) {
        if (text.isEmpty()) {
            kept.value = kept.value - pane
            0L
        } else {
            val rev = ++nextRevision
            kept.value = kept.value + (pane to Draft(session, text, rev, Delivery.IDLE))
            rev
        }
    }

    fun draft(pane: String): Draft? = synchronized(lock) { kept.value[pane] }

    fun revision(pane: String): Long = synchronized(lock) { kept.value[pane]?.revision ?: 0L }

    fun delivery(pane: String): Delivery = synchronized(lock) { kept.value[pane]?.delivery ?: Delivery.IDLE }

    /** Обновляет статус доставки черновика, только если его ревизия всё ещё совпадает с [revision]. */
    fun setDeliveryIf(pane: String, revision: Long, delivery: Delivery): Boolean = synchronized(lock) {
        val current = kept.value[pane] ?: return false
        if (current.revision != revision) return false
        if (current.delivery == delivery) return true
        kept.value = kept.value + (pane to current.copy(delivery = delivery))
        true
    }

    /** Отправленный черновик уходит: следующее «Отправить» не должно вставить его снова. */
    fun drop(pane: String) = synchronized(lock) {
        kept.value = kept.value - pane
    }

    /** Удаляет черновик панели, только если его ревизия совпадает с [revision] (не затирает более новый черновик). */
    fun dropIf(pane: String, revision: Long): Boolean = synchronized(lock) {
        val current = kept.value[pane] ?: return false
        if (current.revision != revision) return false
        kept.value = kept.value - pane
        true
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
