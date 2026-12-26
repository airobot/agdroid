package dev.agdroid.core

/**
 * «Отправить» панели «Текст»: вставка, затем Enter отдельной записью через [GAP_MS] (iOS `PaneSession.send`, #1291).
 * Некоторые TUI читают Enter в пределах ~120 мс после потока символов как перевод строки, а не отправку.
 * [drop] отменяет ещё не ушедший Enter: ввод закрылся (мак забрал панель, связь оборвалась) — он ушёл бы не туда.
 *
 * [later] откладывает действие и возвращает его отмену: в приложении — корутина, в тестах — ручные часы.
 */
class ComposeSend(
    private val paste: (String) -> Unit,
    private val enter: () -> Unit,
    private val later: (delayMs: Long, action: () -> Unit) -> () -> Unit,
) {
    private var pending: (() -> Unit)? = null
    private var onDrop: (() -> Unit)? = null
    private var isEligible: (() -> Boolean)? = null

    val sending get() = pending != null

    /** false — предыдущий Enter ещё не ушёл: второй вставки до него не будет. */
    fun send(text: String): Boolean {
        if (pending != null) return false
        paste(text)
        return scheduleEnter()
    }

    /** Отложить Enter после уже подтверждённой записи вставки; [onSettled] вызывается при отправке или отмене. */
    fun scheduleEnter(
        enterAction: () -> Unit = enter,
        onSettled: () -> Unit = {},
        eligible: () -> Boolean = { true },
    ): Boolean {
        if (pending != null) return false
        onDrop = onSettled
        isEligible = eligible
        pending = later(GAP_MS) {
            pending = null
            onDrop = null
            isEligible = null
            try {
                enterAction()
            } finally {
                onSettled()
            }
        }
        return true
    }

    /** Отменяет ожидающий Enter только если [eligible] уже неверен: свежая отправка новой эпохи остаётся в силе. */
    fun dropIfInvalid() {
        if (pending != null && isEligible?.invoke() == false) drop()
    }

    fun drop() {
        val cancel = pending
        val settled = onDrop
        pending = null
        onDrop = null
        isEligible = null
        cancel?.invoke()
        settled?.invoke()
    }

    companion object {
        const val GAP_MS = 300L
    }
}
