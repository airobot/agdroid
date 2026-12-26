package dev.agdroid.core

/**
 * «Отправить» панели «Текст»: вставка, затем Enter отдельной записью через [GAP_MS] после фактической записи+flush
 * вставки (iOS `PaneSession.send`, #1291). Некоторые TUI читают Enter в пределах ~120 мс после потока символов как
 * перевод строки, а не отправку.
 *
 * [paste] ставит вставку в очередь и вызывает переданный колбэк с маркером [T] после успешной записи+flush, либо с
 * null при отказе/сбое; пока вставка или её Enter не завершились, повторный [send] возвращает false.
 * [cancelReturn] отменяет только последующий Enter (скрытие панели, Back, перекрытие страницей/вопросом), сохраняя
 * защиту от повторной отправки пока вставка летит; [drop] сбрасывает отправку целиком при потере лидерства/presence.
 */
class ComposeSend<T : Any, R>(
    private val paste: (text: String, done: (token: T?, result: R) -> Unit) -> Boolean,
    private val enter: (T) -> Unit,
    private val later: (delayMs: Long, action: () -> Unit) -> () -> Unit,
) {
    private var inFlight = false
    private var attempt = 0L
    private var returnEpoch = 0L
    private var pending: (() -> Unit)? = null

    val sending get() = inFlight || pending != null

    /**
     * false — предыдущая отправка ещё идёт или [paste] отклонён сразу: [onSettled] не вызывается, Enter не ставится.
     */
    fun send(text: String, onSettled: (R) -> Unit = {}): Boolean {
        if (sending) return false
        val mine = ++attempt
        val epoch = returnEpoch
        inFlight = true
        var settled = false
        val accepted = paste(text) { token, result ->
            if (settled) return@paste
            settled = true
            if (mine == attempt) {
                inFlight = false
                if (token != null && epoch == returnEpoch) {
                    pending = later(GAP_MS) {
                        if (mine != attempt || epoch != returnEpoch) return@later
                        pending = null
                        enter(token)
                    }
                }
            }
            onSettled(result)
        }
        if (!accepted && !settled) {
            settled = true
            if (mine == attempt) inFlight = false
        }
        return accepted
    }

    /** Отменить последующий Enter, не снимая [inFlight] и не ломая завершение уже отправленной вставки. */
    fun cancelReturn() {
        returnEpoch++
        pending?.invoke()
        pending = null
    }

    fun drop() {
        attempt++
        returnEpoch++
        inFlight = false
        pending?.invoke()
        pending = null
    }

    companion object {
        const val GAP_MS = 300L
    }
}
