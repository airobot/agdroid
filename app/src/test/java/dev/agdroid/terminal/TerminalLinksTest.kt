package dev.agdroid.terminal

import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.lang.reflect.Proxy

/** A tap on a link must open the page the text names, not a cut or padded one. */
class TerminalLinksTest {
    private val client = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(TerminalSessionClient::class.java)) { _, m, _ ->
        when (m.returnType) { Integer.TYPE -> 0; java.lang.Boolean.TYPE -> false; else -> null }
    } as TerminalSessionClient
    private val out = object : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) {}
        override fun titleChanged(oldTitle: String?, newTitle: String?) {}
        override fun onCopyTextToClipboard(text: String?) {}
        override fun onPasteTextFromClipboard() {}
        override fun onBell() {}
        override fun onColorsChanged() {}
    }

    private fun screen(columns: Int, text: String): TerminalEmulator {
        val e = TerminalEmulator(out, columns, 6, 10, 20, 100, client)
        val bytes = text.toByteArray()
        e.append(bytes, bytes.size)
        return e
    }

    private fun TerminalEmulator.linkAt(column: Int, row: Int) = TerminalLinks.at(screen, mColumns, mRows, column, row)

    @Test fun sentenceAndMarkdownAroundALinkStayOut() {
        assertEquals(
            listOf("https://example.com/a", "https://example.com/b_(c)", "http://example.com/d"),
            TerminalLinks.inText("see https://example.com/a. [x](https://example.com/b_(c)) │http://example.com/d│"),
        )
    }

    @Test fun aLinkClaudeCodeBrokeAtTheEdgeOpensWhole() {
        // Claude Code breaks a long link itself: the next row goes on after the reply's indent
        val e = screen(20, "  https://example.co\r\n  m/a/b/c done\r\n")
        assertEquals("https://example.com/a/b/c", e.linkAt(3, 1))
        assertEquals("https://example.com/a/b/c", e.linkAt(10, 0))
        assertNull(e.linkAt(13, 1))
    }

    @Test fun aLinkTheTerminalWrappedOpensWhole() {
        val e = screen(10, "https://example.com/wrapped\r\n")
        assertEquals("https://example.com/wrapped", e.linkAt(2, 2))
    }

    @Test fun aNewLinkOnTheNextRowStaysApart() {
        val e = screen(20, "https://example.com/\r\nhttps://example.org\r\n")
        assertEquals("https://example.com/", e.linkAt(0, 0))
        assertEquals("https://example.org", e.linkAt(0, 1))
    }
}
