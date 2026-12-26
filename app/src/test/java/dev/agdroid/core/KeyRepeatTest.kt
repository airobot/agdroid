package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class KeyRepeatTest {
    private val sent = mutableListOf<Pair<String, Long>>()
    private val delays = mutableListOf<Long>()
    private val timers = mutableListOf<() -> Unit>()
    private var open = true
    private var gen = 1L

    private val repeat = KeyRepeat<String>(
        send = { key, g -> sent += key to g },
        isOpen = { open },
        generation = { gen },
        later = { ms, action ->
            delays += ms
            var live = true
            timers += { if (live) action() }
            ({ live = false })
        },
    )

    private fun tick() {
        val next = timers.removeFirstOrNull() ?: return
        next()
    }

    @Test fun repeatsAfterDelayUntilReleased() {
        repeat.press("up")
        assertEquals(listOf("up" to 1L), sent)
        assertEquals(listOf(KeyRepeat.DELAY_MS), delays)

        tick()
        assertEquals(listOf("up" to 1L, "up" to 1L), sent)
        assertEquals(listOf(KeyRepeat.DELAY_MS, KeyRepeat.INTERVAL_MS), delays)

        tick()
        assertEquals(listOf("up" to 1L, "up" to 1L, "up" to 1L), sent)

        repeat.release("up")
        assertNull(repeat.held)
        tick()
        assertEquals(listOf("up" to 1L, "up" to 1L, "up" to 1L), sent)
    }

    @Test fun stopsForGoodWhenInputCloses() {
        open = false
        repeat.press("left")
        assertEquals(emptyList<Pair<String, Long>>(), sent)
        assertNull(repeat.held)

        open = true
        repeat.press("left")
        assertEquals(listOf("left" to 1L), sent)
        open = false
        tick()
        assertEquals(listOf("left" to 1L), sent)
        assertNull(repeat.held)

        // ввод снова открылся, пока палец не поднимали — повтор не возобновляется
        open = true
        tick()
        assertEquals(listOf("left" to 1L), sent)
    }

    @Test fun stopsForGoodWhenGenerationChangesEvenWhileInputStaysOpen() {
        repeat.press("up")
        assertEquals(listOf("up" to 1L), sent)
        tick()
        assertEquals(listOf("up" to 1L, "up" to 1L), sent)

        // Live -> Live повторный leader: open остаётся true, но поколение сменилось
        gen = 2L
        tick()
        assertEquals(listOf("up" to 1L, "up" to 1L), sent)
        assertNull(repeat.held)

        // без нового нажатия повтор не возвращается
        tick()
        assertEquals(listOf("up" to 1L, "up" to 1L), sent)

        // новое нажатие в новом поколении снова повторяется с новым поколением
        repeat.press("up")
        tick()
        assertEquals(listOf("up" to 1L, "up" to 1L, "up" to 2L, "up" to 2L), sent)
    }
}
