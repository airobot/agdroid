package dev.agdroid.core

import dev.agdroid.core.SessionInfo.Span
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Строка info как её рисует мак (`SessionInfoMarkup`): разметка, цвета, и строка, которую мак не принял бы, не видна вовсе. */
class SessionInfoTest {
    @Test fun markupBecomesStylesAndColorsAsOnTheMac() {
        assertEquals(listOf(Span("deploy "), Span("ok", bold = true, color = "green"), Span(" · "),
            Span("v1.2", code = true), Span(" отчёт"), Span(" fresh", dim = true)),
            SessionInfo.spans("""deploy ^[**ok**](color: "Green") · `v1.2` [отчёт](https://example.com)^[ fresh](dim: true)""", markdown = true))
        // без markdown разметка — просто текст
        assertEquals(listOf(Span("**not bold** snake_case")), SessionInfo.spans("**not bold** snake_case", markdown = false))
        assertEquals(listOf(Span("a_b_c & d")), SessionInfo.spans("a_b_c &amp; d", markdown = true))
    }

    @Test fun aLineTheMacWouldRefuseShowsNothingRatherThanRawMarkup() {
        assertNull(SessionInfo.spans("""^[x](color: "magenta")""", markdown = true))
        assertNull(SessionInfo.spans("""^[x](color: green)""", markdown = true))
        assertNull(SessionInfo.spans("one\ntwo", markdown = true))
        assertNull(SessionInfo.spans("one&#10;two", markdown = true))
        assertNull(SessionInfo.spans("   ", markdown = false))
        assertNull(SessionInfo.spans("я".repeat(257), markdown = false))
    }
}
