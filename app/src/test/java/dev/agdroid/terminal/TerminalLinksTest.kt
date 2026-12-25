package dev.agdroid.terminal

import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalLinks
import com.termux.view.TerminalWords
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

    @Test fun linksInAListWithoutSpacesOpenEachOnItsOwn() {
        // read as one, the second link's Open went to an address on the first site
        assertEquals(listOf("https://a.io/x", "https://b.io/y"), TerminalLinks.inText("https://a.io/x,https://b.io/y"))
    }

    @Test fun aLinkShortenedWithAnEllipsisOrAnImpossiblePortIsNoLink() {
        assertEquals(listOf<String>(), TerminalLinks.inText("see https://example.com/docs/ver… for more"))
        assertEquals(listOf<String>(), TerminalLinks.inText("at http://localhost:517300/app"))
        assertEquals(listOf("http://localhost:5173/app"), TerminalLinks.inText("at http://localhost:5173/app"))
    }

    @Test fun aLinkRunningOffTheLastRowIsNoLink() {
        // it may go on past what the terminal holds, so the part shown can name another page
        val e = screen(10, "\r\n\r\n\r\n\r\n\r\nhttps://ex")
        assertNull(e.linkAt(2, 5))
    }

    private fun TerminalEmulator.press(column: Int, row: Int) = TerminalWords.at(screen, mColumns, mRows, column, row)
        .let { (x1, y1, x2, y2) -> screen.getSelectedText(x1, y1, x2, y2) }

    // скобка, попавшая в выделение, уходила в буфер обмена вместе со словом, а у ссылки прятала «Открыть»
    @Test fun aLongPressTakesTheWordWithoutWhatStandsAroundIt() {
        val e = screen(60, "run \"make\" in (~/src/a-b_c.txt): --force 日本語, ok\r\nsee (https://example.com/a?b=c:d).")
        assertEquals("make", e.press(6, 0))
        assertEquals("~/src/a-b_c.txt", e.press(20, 0))
        assertEquals("--force", e.press(36, 0))
        for (half in 41..46) assertEquals("日本語", e.press(half, 0))
        assertEquals("(", e.press(14, 0))
        assertEquals("https://example.com/a?b=c:d", e.press(8, 1)) // двоеточие слово кончает, ссылку — нет
        assertEquals("", e.press(59, 3).trim())
    }

    @Test fun aLongPressFollowsWrappedRows() {
        val e = screen(10, "a longword-over-rows b\r\nhttps://example.com/wrapped")
        for ((x, y) in listOf(5 to 0, 3 to 1)) assertEquals("longword-over-rows", e.press(x, y))
        assertEquals("https://example.com/wrapped", e.press(2, 4))
        // ссылку разорвала сама программа: берётся часть этой строки, без отступа следующей; адрес в меню целый
        val broken = screen(20, "  https://example.co\r\n  m/a/b/c done\r\n")
        assertEquals("m/a/b/c", broken.press(4, 1))
        assertEquals("https://example.co", broken.press(4, 0))
    }

    @Test fun aSelectionOffersTheLinkOnlyWhenItLiesInOne() {
        val e = screen(30, "go https://example.com/a now\r\n")
        assertEquals("https://example.com/a", TerminalLinks.selected(e.screen, 30, 6, 3, 0, 23, 0))
        assertEquals("https://example.com/a", TerminalLinks.selected(e.screen, 30, 6, 10, 0, 12, 0))
        assertNull(TerminalLinks.selected(e.screen, 30, 6, 0, 0, 23, 0))
    }
}
