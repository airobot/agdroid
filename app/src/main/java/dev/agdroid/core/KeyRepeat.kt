package dev.agdroid.core

/**
 * Повтор удержанной клавиши (iOS `KeyRepeat`): сразу при нажатии, затем через [DELAY_MS] каждые [INTERVAL_MS],
 * пока палец не поднят, [isOpen] остаётся true и поколение [generation] совпадает с тем, в котором нажали.
 * Передаёт поколение нажатия в [send], чтобы запись проверялась по нему и на границе контроллера.
 * Остановившись при закрытии ввода или смене поколения, повтор не возобновляется до нового нажатия.
 */
class KeyRepeat<K>(
    private val send: (key: K, generation: Long) -> Unit,
    private val isOpen: () -> Boolean = { true },
    private val generation: () -> Long = { 0L },
    private val later: (delayMs: Long, action: () -> Unit) -> () -> Unit,
) {
    var held: K? = null
        private set
    private var heldGeneration: Long? = null
    private var pending: (() -> Unit)? = null

    fun press(key: K) {
        if (!isOpen()) {
            stop()
            return
        }
        if (key == held) return
        pending?.invoke()
        pending = null
        val gen = generation()
        held = key
        heldGeneration = gen
        send(key, gen)
        if (held == key && heldGeneration == gen) schedule(key, gen, DELAY_MS)
    }

    fun release(key: K) {
        if (key == held) stop()
    }

    fun stop() {
        pending?.invoke()
        pending = null
        held = null
        heldGeneration = null
    }

    private fun schedule(key: K, expectedGen: Long, delayMs: Long) {
        var active = true
        val cancel = later(delayMs) {
            if (!active || held != key || heldGeneration != expectedGen) return@later
            active = false
            pending = null
            if (!isOpen() || generation() != expectedGen) {
                stop()
                return@later
            }
            send(key, expectedGen)
            if (held == key && heldGeneration == expectedGen) schedule(key, expectedGen, INTERVAL_MS)
        }
        if (active) {
            pending = {
                active = false
                cancel()
            }
        }
    }

    companion object {
        const val DELAY_MS = 400L
        const val INTERVAL_MS = 90L
    }
}
