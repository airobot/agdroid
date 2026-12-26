package dev.agdroid.core

/** Исход постановки вставки в терминал (iOS `PasteOutcome`). */
enum class PasteOutcome {
    SENT,
    CLOSED,
    REFUSED,
}

/** Итог поставленной в очередь пользовательской записи после проверки при извлечении и локального write/flush. */
enum class WriteOutcome {
    WRITTEN,
    DISCARDED,
    FAILED,
}

/** Итоговый результат попытки отправки/вставки из панели «Текст». */
enum class SendResult {
    /** Начальная вставка локально записана (и Enter ушёл или был отменён). */
    SENT,
    /** Отброшено до ввода-вывода — черновик сохранён без предупреждения. */
    DISCARDED,
    /** Локальная ошибка write/flush — доставка не подтверждена, черновик сохранён с предупреждением, Enter и повтор подавлены. */
    FAILED,
}

/**
 * Фаза отправки/вставки из панели «Текст»:
 * - [IDLE] — нет активной отправки;
 * - [QUEUED] — начальная вставка в очереди writer, черновик ещё не удалён и сохранится при pre-I/O отказе или ошибке I/O;
 * - [WAITING_RETURN] — начальная вставка локально записана и сброшена (flush), идёт пауза [ComposeSend.GAP_MS] до Enter.
 */
enum class ComposePhase {
    IDLE,
    QUEUED,
    WAITING_RETURN,
}

/**
 * «Отправить» / «Вставить» панели «Текст»: вставка, затем (для «Отправить») Enter отдельной записью через [GAP_MS]
 * после успешной локальной записи/flush вставки (iOS `PaneSession.send`, #1291).
 * Пока вставка стоит в очереди ([ComposePhase.QUEUED]), повторные нажатия заблокированы, а черновик не удаляется:
 * при pre-I/O отказе ([WriteOutcome.DISCARDED]) или ошибке I/O ([WriteOutcome.FAILED]) он сохраняется и Enter не планируется.
 * Пользователь может безопасно закрыть панель во время [ComposePhase.QUEUED] ([dismissPending]): защита от дубля
 * сохраняется до решения writer, а поздний автоматический Enter после закрытия подавляется.
 */
class ComposeSend(
    private val paste: (text: String, onDone: (WriteOutcome) -> Unit) -> PasteOutcome,
    private val enter: (generation: Long) -> Unit,
    private val later: (delayMs: Long, action: () -> Unit) -> () -> Unit,
    private val canSend: () -> Boolean = { true },
    private val generation: () -> Long = { 0L },
    private val onStateChanged: (ComposePhase) -> Unit = {},
    private val onDraftConsumed: () -> Unit = {},
    private val onFinished: (SendResult) -> Unit = {},
) {
    var phase: ComposePhase = ComposePhase.IDLE
        private set

    val sending: Boolean get() = phase != ComposePhase.IDLE

    private var submitId = 0L
    private var returnSuppressed = false
    private var pending: (() -> Unit)? = null

    /** Ставит вставку в очередь и, если [pressEnter], планирует Enter через [GAP_MS] после [WriteOutcome.WRITTEN]. */
    fun submit(text: String, pressEnter: Boolean = true): PasteOutcome {
        if (phase != ComposePhase.IDLE || !canSend()) return PasteOutcome.CLOSED
        val gen = generation()
        val id = ++submitId
        returnSuppressed = false
        phase = ComposePhase.QUEUED
        onStateChanged(ComposePhase.QUEUED)
        val outcome = paste(text) { result -> onPasteDone(id, gen, pressEnter, result) }
        if (outcome != PasteOutcome.SENT) {
            if (submitId == id && phase == ComposePhase.QUEUED) {
                phase = ComposePhase.IDLE
                onStateChanged(ComposePhase.IDLE)
            }
            return outcome
        }
        return PasteOutcome.SENT
    }

    /** Удобная обёртка для «Отправить» (вставка + Enter через [GAP_MS]). */
    fun send(text: String): PasteOutcome = submit(text, pressEnter = true)

    /**
     * Пользователь закрыл панель во время ожидания writer или паузы до Enter:
     * защита от повторной отправки остаётся до ответа writer, но автоматический Enter больше не уйдёт.
     */
    fun dismissPending() {
        when (phase) {
            ComposePhase.QUEUED -> returnSuppressed = true
            ComposePhase.WAITING_RETURN -> drop()
            ComposePhase.IDLE -> {}
        }
    }

    private fun onPasteDone(id: Long, gen: Long, pressEnter: Boolean, result: WriteOutcome) {
        if (id != submitId || phase != ComposePhase.QUEUED) return
        when (result) {
            WriteOutcome.DISCARDED -> {
                returnSuppressed = false
                phase = ComposePhase.IDLE
                onStateChanged(ComposePhase.IDLE)
                onFinished(SendResult.DISCARDED)
            }
            WriteOutcome.FAILED -> {
                returnSuppressed = false
                phase = ComposePhase.IDLE
                onStateChanged(ComposePhase.IDLE)
                onFinished(SendResult.FAILED)
            }
            WriteOutcome.WRITTEN -> {
                onDraftConsumed()
                if (!pressEnter || returnSuppressed || !canSend() || generation() != gen) {
                    returnSuppressed = false
                    phase = ComposePhase.IDLE
                    onStateChanged(ComposePhase.IDLE)
                    onFinished(SendResult.SENT)
                    return
                }
                phase = ComposePhase.WAITING_RETURN
                onStateChanged(ComposePhase.WAITING_RETURN)
                var active = true
                val cancel = later(GAP_MS) {
                    if (!active || id != submitId) return@later
                    active = false
                    pending = null
                    if (!returnSuppressed && canSend() && generation() == gen) {
                        enter(gen)
                    }
                    returnSuppressed = false
                    phase = ComposePhase.IDLE
                    onStateChanged(ComposePhase.IDLE)
                    onFinished(SendResult.SENT)
                }
                if (active) {
                    pending = {
                        active = false
                        cancel()
                    }
                }
            }
        }
    }

    /**
     * Отменяет ещё не ушедший Enter, если вставка уже локально записана ([ComposePhase.WAITING_RETURN]).
     * Пока вставка в очереди ([ComposePhase.QUEUED]), ждём решения writer, чтобы не потерять черновик при DISCARDED/FAILED.
     */
    fun drop() {
        if (phase != ComposePhase.WAITING_RETURN) return
        val cancel = pending
        pending = null
        cancel?.invoke()
        returnSuppressed = false
        phase = ComposePhase.IDLE
        onStateChanged(ComposePhase.IDLE)
        onFinished(SendResult.SENT)
    }

    companion object {
        const val GAP_MS = 300L
    }
}
