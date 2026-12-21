package dev.agdroid.ssh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PresenceGateTest {
    // три подключения сразу (каталог, панель, презентация) — одно окно, и ответ получают все
    @Test fun dialsWaitingTogetherShareOnePrompt() {
        val gate = PresenceGate()
        val asked = AtomicInteger()
        val answers = CopyOnWriteArrayList<(Boolean) -> Unit>()
        val shown = CountDownLatch(1)
        gate.asker = { done -> asked.incrementAndGet(); answers += done; shown.countDown(); true }
        val results = CopyOnWriteArrayList<Boolean>()
        val dials = (1..3).map { Thread { results += gate.await() }.apply { start() } }
        assertTrue(shown.await(5, TimeUnit.SECONDS))
        // отвечаем, когда ждут все три: опоздавшему после ответа Keystore и так подпишет без окна
        val end = System.currentTimeMillis() + 5000
        while (dials.any { it.state != Thread.State.TIMED_WAITING } && System.currentTimeMillis() < end) Thread.yield()
        answers.single()(true)
        dials.forEach { it.join(5000) }
        assertEquals(listOf(true, true, true), results.toList())
        assertEquals(1, asked.get())
    }

    // повтор потока после отказа не открывает окно снова, пока пользователь не вернётся в приложение
    @Test fun aDeclineStaysQuietUntilReset() {
        val gate = PresenceGate()
        val asked = AtomicInteger()
        gate.asker = { done -> asked.incrementAndGet(); done(false); true }
        assertFalse(gate.await())
        assertFalse(gate.await())
        assertEquals(1, asked.get())
        gate.reset()
        assertFalse(gate.await())
        assertEquals(2, asked.get())
    }

    // приложение не на экране (фоновое наблюдение): ответ сразу, без ожидания окна
    @Test fun aKeyThatStillFailsAfterYesStopsAskingUntilReset() {
        val gate = PresenceGate()
        val asked = AtomicInteger()
        gate.asker = { done -> asked.incrementAndGet(); done(true); true }
        assertTrue(gate.await())
        gate.quiet() // подтвердили, а ключ не подписал
        assertFalse(gate.await())
        assertEquals(1, asked.get())
        gate.reset()
        assertTrue(gate.await())
        assertEquals(2, asked.get())
    }

    @Test fun nobodyToAskAnswersAtOnce() {
        val gate = PresenceGate(waitMs = 60_000)
        assertFalse(gate.await())
        gate.asker = { false }
        assertFalse(gate.await())
    }

    // подключение из приложения не должно пройти по разблокировке экрана: только ответ в приложении, и не дольше 5 минут
    @Test fun onlyAYesInTheAppWithinFiveMinutesCountsAsFresh() {
        var clock = 1_000L
        val gate = PresenceGate(waitMs = 1000, now = { clock })
        assertFalse(gate.fresh())
        var answer = false
        gate.asker = { done -> done(answer); true }
        assertFalse(gate.await())
        assertFalse(gate.fresh())
        gate.reset(); answer = true
        assertTrue(gate.await())
        clock += PresenceGate.LIFETIME_MS - 1
        assertTrue(gate.fresh())
        clock += 1
        assertFalse(gate.fresh())
    }
}
