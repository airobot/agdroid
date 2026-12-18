package dev.agdroid.terminal

import com.termux.view.ContrastFloor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Текст, подобранный под тёмный фон мака, на светлом фоне телефона читался с контрастом 1,5–2 (agterm #1266). */
class ContrastFloorTest {
    private fun contrast(a: Int, b: Int): Double {
        fun lin(c: Int) = (c / 255.0).let { if (it <= 0.03928) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        fun lum(c: Int) = 0.2126 * lin(c shr 16 and 0xff) + 0.7152 * lin(c shr 8 and 0xff) + 0.0722 * lin(c and 0xff)
        val (x, y) = lum(a) to lum(b)
        return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
    }

    @Test fun paleTextOnWhiteIsDarkenedUntilItReads() {
        val white = 0xffffffff.toInt()
        val lavender = 0xffb1b9f9.toInt()
        val raised = ContrastFloor.raise(lavender, white)
        assertTrue(contrast(raised, white) >= 7.0)
        // оттенок сохранён: синий канал остаётся самым ярким
        assertTrue((raised and 0xff) > (raised shr 16 and 0xff))
    }

    @Test fun readableTextIsLeftAlone() {
        val dark = 0xff1c1c1e.toInt()
        assertEquals(0xfff2f2f7.toInt(), ContrastFloor.raise(0xfff2f2f7.toInt(), dark))
    }
}
