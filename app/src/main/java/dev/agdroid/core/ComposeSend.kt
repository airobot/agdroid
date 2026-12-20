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

    val sending get() = pending != null

    /** false — предыдущий Enter ещё не ушёл: второй вставки до него не будет. */
    fun send(text: String): Boolean {
        if (pending != null) return false
        paste(text)
        pending = later(GAP_MS) {
            pending = null
            enter()
        }
        return true
    }

    fun drop() {
        pending?.invoke()
        pending = null
    }

    companion object {
        const val GAP_MS = 300L
    }
}
