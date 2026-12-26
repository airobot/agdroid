package dev.agdroid.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Неотправленный «Текст» хоста по панели, для которой его набрали (iOS ComposeDrafts, #1332): живёт, пока живёт
 * приложение, и только в памяти — в набранном может быть секрет.
 *
 * Хранит ревизию и состояние доставки ([Delivery]), чтобы завершение записи+flush атомарно очищало доставленную
 * ревизию или фиксировало [Delivery.UNCERTAIN], даже если экран панели уже закрыли или переключили.
 */
class ComposeDrafts {
    enum class Delivery { IDLE, PENDING, UNCERTAIN }

    data class Draft(
        val session: String,
        val text: String,
        val revision: Long = 1L,
        val delivery: Delivery = Delivery.IDLE,
    )

    private val kept = MutableStateFlow<Map<String, Draft>>(emptyMap())
    val drafts: StateFlow<Map<String, Draft>> = kept
    private var nextRevision = 0L

    @Synchronized
    fun keep(pane: String, session: String, text: String): Draft? {
        if (text.isEmpty()) {
            kept.value = kept.value - pane
            return null
        }
        val cur = kept.value[pane]
        // Неизменённый текст (движение каретки/выделения) не создаёт новую ревизию и не сбрасывает Delivery.
        if (cur != null && cur.session == session && cur.text == text) return cur
        val draft = Draft(session, text, revision = ++nextRevision, delivery = Delivery.IDLE)
        kept.value = kept.value + (pane to draft)
        return draft
    }

    /**
     * Атомарно перевести черновик в [Delivery.PENDING], если он существует и ещё не отправляется.
     * Возвращает пару `(revision, previousDelivery)` либо null, если черновика нет или он уже [Delivery.PENDING].
     */
    @Synchronized
    fun beginPending(pane: String): Pair<Long, Delivery>? {
        val cur = kept.value[pane] ?: return null
        if (cur.delivery == Delivery.PENDING) return null
        kept.value = kept.value + (pane to cur.copy(delivery = Delivery.PENDING))
        return cur.revision to cur.delivery
    }

    /** Изменить состояние доставки, только если в хранилище всё ещё ровно эта ревизия [revision]. */
    @Synchronized
    fun setDeliveryIf(pane: String, revision: Long, delivery: Delivery): Boolean {
        val cur = kept.value[pane] ?: return false
        if (cur.revision != revision) return false
        if (cur.delivery == delivery) return true
        kept.value = kept.value + (pane to cur.copy(delivery = delivery))
        return true
    }

    /** Удалить черновик, только если в хранилище всё ещё ровно эта ревизия [revision] (новый черновик не трогаем). */
    @Synchronized
    fun dropIfRevision(pane: String, revision: Long): Boolean {
        val cur = kept.value[pane] ?: return false
        if (cur.revision != revision) return false
        kept.value = kept.value - pane
        return true
    }

    /** Отправленный черновик уходит: следующее «Отправить» не должно вставить его снова. */
    @Synchronized
    fun drop(pane: String) {
        kept.value = kept.value - pane
    }

    fun draft(pane: String): Draft? = kept.value[pane]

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
