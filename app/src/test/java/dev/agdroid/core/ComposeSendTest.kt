package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeSendTest {
    private val wrote = mutableListOf<String>()
    private val enterGenerations = mutableListOf<Long>()
    private val timers = mutableListOf<() -> Unit>()
    private val phases = mutableListOf<ComposePhase>()
    private val finished = mutableListOf<SendResult>()
    private var draftConsumedCount = 0
    private var open = true
    private var gen = 1L
    private var nextPasteOutcome = PasteOutcome.SENT
    private var deferWrite = false
    private val pendingWrites = mutableListOf<Pair<String, (WriteOutcome) -> Unit>>()

    private val send = ComposeSend(
        paste = { text, onDone ->
            if (nextPasteOutcome != PasteOutcome.SENT) {
                nextPasteOutcome
            } else if (deferWrite) {
                pendingWrites += text to onDone
                PasteOutcome.SENT
            } else {
                wrote += text
                onDone(WriteOutcome.WRITTEN)
                PasteOutcome.SENT
            }
        },
        enter = { g ->
            enterGenerations += g
            wrote += "\r"
        },
        later = { _, action ->
            var live = true
            timers += { if (live) action() }
            ({ live = false })
        },
        canSend = { open },
        generation = { gen },
        onStateChanged = { phases += it },
        onDraftConsumed = { draftConsumedCount++ },
        onFinished = { finished += it },
    )

    private fun fireTimers() = timers.toList().also { timers.clear() }.forEach { it() }

    private fun resolveWrite(result: WriteOutcome) {
        val (text, done) = pendingWrites.removeFirst()
        if (result == WriteOutcome.WRITTEN) wrote += text
        done(result)
    }

    @Test fun enterGoesSeparatelyAfterThePasteAndNotOnceInputClosed() {
        assertEquals(PasteOutcome.SENT, send.send("hi"))
        assertTrue(send.sending)
        assertEquals(ComposePhase.WAITING_RETURN, send.phase)
        assertEquals(listOf("hi"), wrote)
        assertEquals(1, draftConsumedCount)
        // второй «Отправить», пока Enter первого не ушёл, не вставляет текст ещё раз
        assertEquals(PasteOutcome.CLOSED, send.send("hi"))
        fireTimers()
        assertEquals(listOf("hi", "\r"), wrote)
        assertEquals(listOf(1L), enterGenerations)
        assertFalse(send.sending)
        assertEquals(listOf(SendResult.SENT), finished)

        assertEquals(PasteOutcome.SENT, send.send("rm -rf build"))
        send.drop() // мак забрал панель или открылась страница до Enter
        fireTimers()
        assertEquals(listOf("hi", "\r", "rm -rf build"), wrote)
        assertFalse(send.sending)
        assertEquals(listOf(SendResult.SENT, SendResult.SENT), finished)
    }

    @Test fun refusedMultilinePasteEmitsNothingAndSchedulesNoReturn() {
        nextPasteOutcome = PasteOutcome.REFUSED
        assertEquals(PasteOutcome.REFUSED, send.send("echo one\necho two"))
        assertFalse(send.sending)
        assertEquals(ComposePhase.IDLE, send.phase)
        assertTrue(timers.isEmpty())
        assertTrue(wrote.isEmpty())
        assertEquals(0, draftConsumedCount)
        assertTrue(finished.isEmpty())
        fireTimers()
        assertTrue(wrote.isEmpty())
    }

    @Test fun closedInputBlocksBothPasteAndPendingReturn() {
        open = false
        assertEquals(PasteOutcome.CLOSED, send.send("ls"))
        assertFalse(send.sending)
        assertTrue(wrote.isEmpty())

        open = true
        assertEquals(PasteOutcome.SENT, send.send("ls"))
        assertEquals(listOf("ls"), wrote)
        // ввод закрылся прямо перед срабатыванием таймера — Enter не уходит
        open = false
        fireTimers()
        assertEquals(listOf("ls"), wrote)
        assertFalse(send.sending)
    }

    @Test fun generationBumpCancelsPendingReturnEvenWhileInputStaysOpen() {
        assertEquals(PasteOutcome.SENT, send.send("echo first"))
        assertEquals(listOf("echo first"), wrote)
        // мак перехватил и отдал лидерство без промежуточного follower: open остался true, generation вырос
        gen = 2L
        fireTimers()
        assertEquals(listOf("echo first"), wrote)
        assertFalse(send.sending)

        // следующая отправка в новом поколении проходит целиком
        assertEquals(PasteOutcome.SENT, send.send("echo second"))
        fireTimers()
        assertEquals(listOf("echo first", "echo second", "\r"), wrote)
        assertEquals(listOf(2L), enterGenerations)
    }

    @Test fun queuedSendAndInsertPreserveDraftOnDiscardOrFailureAndSuppressReturnOnDismiss() {
        deferWrite = true

        // 1. Send в очереди: таймер GAP_MS ещё не запущен, черновик не удалён, повторный submit заблокирован
        assertEquals(PasteOutcome.SENT, send.submit("important", pressEnter = true))
        assertEquals(ComposePhase.QUEUED, send.phase)
        assertEquals(0, draftConsumedCount)
        assertTrue("GAP_MS timer must not start before write+flush", timers.isEmpty())
        assertEquals(PasteOutcome.CLOSED, send.submit("important", pressEnter = true))

        // drop() во время QUEUED не стирает черновик до решения writer
        send.drop()
        assertEquals(ComposePhase.QUEUED, send.phase)
        assertEquals(0, draftConsumedCount)

        // writer отбросил до I/O -> черновик сохранён (DISCARDED), 0 байтов, Enter не запланирован
        resolveWrite(WriteOutcome.DISCARDED)
        assertEquals(ComposePhase.IDLE, send.phase)
        assertTrue(wrote.isEmpty())
        assertTrue(timers.isEmpty())
        assertEquals(0, draftConsumedCount)
        assertEquals(listOf(SendResult.DISCARDED), finished)

        // 2. Insert в очереди: при DISCARDED черновик также сохранён, 0 байтов
        assertEquals(PasteOutcome.SENT, send.submit("insert-me", pressEnter = false))
        assertEquals(ComposePhase.QUEUED, send.phase)
        resolveWrite(WriteOutcome.DISCARDED)
        assertEquals(ComposePhase.IDLE, send.phase)
        assertTrue(wrote.isEmpty())
        assertEquals(0, draftConsumedCount)
        assertEquals(listOf(SendResult.DISCARDED, SendResult.DISCARDED), finished)

        // 3. Ошибка I/O (FAILED): черновик НЕ удаляется (onDraftConsumed == 0), Enter не планируется, SendResult.FAILED
        assertEquals(PasteOutcome.SENT, send.submit("broken", pressEnter = true))
        resolveWrite(WriteOutcome.FAILED)
        assertEquals(ComposePhase.IDLE, send.phase)
        assertTrue(timers.isEmpty())
        assertEquals(0, draftConsumedCount)
        assertEquals(listOf(SendResult.DISCARDED, SendResult.DISCARDED, SendResult.FAILED), finished)

        // 4. Безопасный выход во время QUEUED (dismissPending): дубль всё ещё заблокирован, поздний WRITTEN не шлёт Enter
        assertEquals(PasteOutcome.SENT, send.submit("stalled", pressEnter = true))
        send.dismissPending()
        assertEquals(ComposePhase.QUEUED, send.phase)
        assertEquals(PasteOutcome.CLOSED, send.submit("duplicate", pressEnter = true))
        resolveWrite(WriteOutcome.WRITTEN)
        assertEquals(ComposePhase.IDLE, send.phase)
        assertEquals(listOf("stalled"), wrote)
        assertTrue("dismissed queued send must not schedule late Return", timers.isEmpty())
        assertEquals(1, draftConsumedCount)

        // 5. Успешный Send после задержки writer: GAP_MS запускается только ПОСЛЕ WRITTEN
        assertEquals(PasteOutcome.SENT, send.submit("ok", pressEnter = true))
        assertTrue(timers.isEmpty())
        resolveWrite(WriteOutcome.WRITTEN)
        assertEquals(listOf("stalled", "ok"), wrote)
        assertEquals(2, draftConsumedCount)
        assertEquals(ComposePhase.WAITING_RETURN, send.phase)
        assertEquals(1, timers.size)
        fireTimers()
        assertEquals(listOf("stalled", "ok", "\r"), wrote)
        assertEquals(ComposePhase.IDLE, send.phase)
    }
}
