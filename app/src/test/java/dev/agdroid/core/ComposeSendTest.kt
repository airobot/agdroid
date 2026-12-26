package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeSendTest {
    private val wrote = mutableListOf<String>()
    private val timers = mutableListOf<() -> Unit>()
    private val pendingPastes = mutableListOf<(Int?, String) -> Unit>()
    private var acceptImmediate = true
    private var nextToken = 0
    private val settled = mutableListOf<String>()

    private val send = ComposeSend<Int, String>(
        paste = { text, done ->
            if (!acceptImmediate) false else {
                wrote += text
                pendingPastes += done
                true
            }
        },
        enter = { token -> wrote += "\r#$token" },
        later = { _, action ->
            var live = true
            timers += { if (live) action() }
            ({ live = false })
        },
    )

    private fun settleNext(ok: Boolean, result: String = if (ok) "ok" else "fail") {
        val cb = pendingPastes.removeAt(0)
        cb(if (ok) ++nextToken else null, result)
    }

    private fun fire() = timers.toList().also { timers.clear() }.forEach { it() }

    @Test fun enterWaitsForPasteFlushAndNotOnceInputClosed() {
        assertTrue(send.send("hi") { settled += it })
        assertTrue(send.sending)
        assertEquals(listOf("hi"), wrote)
        // пока вставка не завершилась, таймер Return не поставлен и повторная отправка отклоняется
        assertTrue(timers.isEmpty())
        assertFalse(send.send("hi"))

        // после фактической записи+flush ставится Return
        settleNext(ok = true)
        assertEquals(listOf("ok"), settled)
        assertTrue(send.sending)
        assertFalse(send.send("hi"))
        fire()
        assertEquals(listOf("hi", "\r#1"), wrote)
        assertFalse(send.sending)

        assertTrue(send.send("rm -rf build") { settled += it })
        settleNext(ok = true)
        send.drop() // мак забрал панель до Enter
        fire()
        assertEquals(listOf("hi", "\r#1", "rm -rf build"), wrote)
        assertFalse(send.sending)
    }

    @Test fun rejectedOrFailedPasteNeverArmsReturn() {
        acceptImmediate = false
        assertFalse(send.send("draft") { settled += it })
        assertFalse(send.sending)
        assertTrue(timers.isEmpty())
        assertTrue(wrote.isEmpty())

        acceptImmediate = true
        assertTrue(send.send("draft") { settled += it })
        settleNext(ok = false, result = "failed")
        assertFalse(send.sending)
        assertTrue(timers.isEmpty())
        assertEquals(listOf("failed"), settled)
    }

    @Test fun dropDuringInFlightPasteStillSettlesCallbackWithoutArmingReturn() {
        assertTrue(send.send("cmd") { settled += it })
        send.drop()
        assertFalse(send.sending)
        settleNext(ok = true, result = "written")
        assertTrue(timers.isEmpty())
        assertEquals(listOf("written"), settled)
    }

    @Test fun cancelReturnPreventsFollowUpWhilePreservingDuplicateProtection() {
        assertTrue(send.send("cmd") { settled += it })
        send.cancelReturn()
        // Пока вставка ещё летит, повторный send заблокирован
        assertTrue(send.sending)
        assertFalse(send.send("cmd2"))

        // После завершения вставки Return не ставится, а защита от дублей снимается
        settleNext(ok = true, result = "written")
        assertFalse(send.sending)
        assertTrue(timers.isEmpty())
        assertEquals(listOf("written"), settled)

        // Также cancelReturn отменяет уже поставленный таймер Return
        assertTrue(send.send("cmd3") { settled += it })
        settleNext(ok = true, result = "written2")
        assertEquals(1, timers.size)
        send.cancelReturn()
        fire()
        assertFalse(send.sending)
        assertEquals(listOf("cmd", "cmd3"), wrote)
    }
}
