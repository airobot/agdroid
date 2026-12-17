package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** Размер шрифта терминала — как iOS `TerminalFontSize`: 8…20, целые, по умолчанию 11. */
class TerminalFontSizeTest {
    @Test fun clampsAndRounds() {
        assertEquals(11f, TerminalFontSize.STANDARD)
        assertEquals(8f, TerminalFontSize.clamped(3f))
        assertEquals(20f, TerminalFontSize.clamped(40f))
        assertEquals(12f, TerminalFontSize.clamped(11.6f))
        assertEquals(11f, TerminalFontSize.clamped(11.4f)) // мелкий жест не меняет размер, масштаб копится
    }
}
