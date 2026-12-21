package dev.agdroid.ssh

import dev.agdroid.R
import dev.agdroid.core.HasUiText
import dev.agdroid.core.UiText
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Запрос подтверждения личности для ключа телефона (iOS Keys/PresenceGate.swift). Пять минут ответа держит сам
 * Keystore; здесь — один запрос на все подключения, что ждут его одновременно, и тишина после отказа, пока
 * пользователь не вернётся в приложение ([reset]): иначе каждый повтор потока снова открывал бы окно.
 */
class PresenceGate(private val waitMs: Long = 180_000) {
    /** Показывает запрос и отвечает через done один раз; false — показать негде (приложение не на экране). */
    @Volatile var asker: ((done: (Boolean) -> Unit) -> Boolean)? = null

    private class Attempt {
        val latch = CountDownLatch(1)
        @Volatile var ok = false
    }

    private var pending: Attempt? = null
    private var declined = false

    @Synchronized
    private fun attempt(): Attempt? {
        pending?.let { return it }
        if (declined) return null
        val ask = asker ?: return null
        val a = Attempt()
        pending = a
        if (!runCatching { ask { ok -> finish(a, ok) } }.getOrDefault(false)) {
            if (pending === a) pending = null
            return null
        }
        return a
    }

    @Synchronized
    private fun finish(a: Attempt, ok: Boolean) {
        if (pending === a) {
            pending = null
            if (!ok) declined = true
        }
        a.ok = ok
        a.latch.countDown()
    }

    /** Ждёт ответа; false — отказались, спросить негде или ответа нет за [waitMs]. */
    fun await(): Boolean {
        val a = attempt() ?: return false
        if (!a.latch.await(waitMs, TimeUnit.MILLISECONDS)) finish(a, false)
        return a.ok
    }

    /** Не спрашивать, пока пользователь не вернётся в приложение: ответ уже был, а ключ не подписал. */
    @Synchronized
    fun quiet() { declined = true }

    /** Пользователь снова в приложении: после отказа можно спросить ещё раз. */
    @Synchronized
    fun reset() { declined = false }
}

/**
 * Ключ не подписал без подтверждения личности; [invalidated] — Android сделал ключ недействительным насовсем;
 * [refused] — подтвердили, а Keystore всё равно не подписал.
 */
class PresenceNeeded(val invalidated: Boolean = false, val refused: Boolean = false) : IOException("presence needed"), HasUiText {
    override val text: UiText get() = UiText.of(when {
        invalidated -> R.string.presence_key_invalidated
        refused -> R.string.presence_refused
        else -> R.string.presence_needed
    })
}
