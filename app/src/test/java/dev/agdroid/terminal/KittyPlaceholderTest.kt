package dev.agdroid.terminal

import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSessionClient
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

/** Claude Code в agterm рисует картинку ячейками U+10EEEE с диакритикой: на телефоне это была каша символов. */
class KittyPlaceholderTest {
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

    @Test fun placeholderCellsAreBlankAndTextAroundStays() {
        val e = TerminalEmulator(out, 20, 3, 10, 20, 100, client)
        // строка картинки: placeholder + диакритики строки и столбца, затем обычный текст
        val cell = "\uDBFB\uDEEE\u0305\u030D"
        val bytes = "ab$cell$cell${cell}cd\r\n".toByteArray()
        e.append(bytes, bytes.size)
        assertEquals("ab   cd", e.screen.getSelectedText(0, 0, 19, 0).trimEnd())
    }
}
