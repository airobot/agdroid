package dev.agdroid.terminal

import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSessionClient
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNull
import android.util.Base64
import java.lang.reflect.Proxy

/**
 * Claude Code в agterm рисует картинку ячейками U+10EEEE с диакритикой, а саму картинку шлёт командами APC `_G`:
 * без разбора на телефоне была каша символов.
 */
@RunWith(AndroidJUnit4::class)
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

    @Test fun aChunkedImageArrivesWithItsGridAndDeleteDropsIt() {
        val e = TerminalEmulator(out, 20, 3, 10, 20, 100, client)
        // 2×1 RGBA: красный и прозрачно-синий; передача двумя кусками, как шлёт Claude Code большие картинки
        val pixels = Base64.encodeToString(byteArrayOf(-1, 0, 0, -1, 0, 0, -1, 0x40), Base64.NO_WRAP)
        val half = pixels.length / 2
        fun feed(s: String) = s.toByteArray().let { e.append(it, it.size) }
        feed("\u001b_Ga=T,f=32,s=2,v=1,i=7,c=4,r=2,q=2,m=1;${pixels.substring(0, half)}\u001b\\")
        assertNull(e.kittyImages.get(7)) // пока не пришёл последний кусок, картинки нет
        feed("\u001b_Gm=0;${pixels.substring(half)}\u001b\\")
        val image = e.kittyImages.get(7)!!
        assertEquals(2, image.bitmap.width)
        assertEquals(0xffff0000.toInt(), image.bitmap.getPixel(0, 0))
        assertEquals(4, image.columns)
        assertEquals(2, image.rows)
        feed("\u001b_Ga=d,d=I,i=7\u001b\\")
        assertNull(e.kittyImages.get(7))
    }
}
