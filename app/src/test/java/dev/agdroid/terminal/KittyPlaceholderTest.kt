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
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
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

    /** Нажатие на картинку открывает её, а не клавиатуру: промах мимо картинки увёл бы нажатие на текст не туда. */
    @Test fun aTapFindsTheImageOnlyWhereItIsDrawn() {
        val e = TerminalEmulator(out, 20, 3, 10, 20, 100, client)
        val pixels = Base64.encodeToString(ByteArray(4 * 4) { -1 }, Base64.NO_WRAP)
        val cells = (0 until 4).joinToString("") { "\uDBFB\uDEEE\u0305" + listOf("\u0305", "\u030D", "\u030E", "\u0310")[it] }
        "\u001b_Ga=T,f=32,s=2,v=2,i=7,c=4,r=1,q=2,U=1;$pixels\u001b\\\u001b[38;5;7mab$cells\u001b[39mcd\r\n".toByteArray().let { e.append(it, it.size) }
        val renderer = com.termux.view.TerminalRenderer(20, android.graphics.Typeface.MONOSPACE)
        renderer.render(e, android.graphics.Canvas(android.graphics.Bitmap.createBitmap(400, 200, android.graphics.Bitmap.Config.ARGB_8888)), 0, -1, -1, -1, -1)
        val width = renderer.fontWidth
        val y = renderer.fontLineSpacing / 2f
        assertEquals(7, renderer.imageAt(width * 4f, y))
        assertEquals(0, renderer.imageAt(width * 0.5f, y)) // «a» слева
        assertEquals(0, renderer.imageAt(width * 6.5f, y)) // «c» справа
        assertEquals(0, renderer.imageAt(width * 3.5f, y + renderer.fontLineSpacing)) // строка ниже
    }

    /** Claude Code ставит картинки группы в ряд: место нажатой в ряду выбирает её файл, иначе откроется соседняя. */
    @Test fun aTappedImageKnowsItsPlaceInARow() {
        val e = TerminalEmulator(out, 20, 3, 10, 20, 100, client)
        val pixels = Base64.encodeToString(ByteArray(4 * 4) { -1 }, Base64.NO_WRAP)
        val cells = (0 until 2).joinToString("") { "\uDBFB\uDEEE\u0305" + listOf("\u0305", "\u030D")[it] }
        val row = StringBuilder()
        for (id in 7..9) {
            "\u001b_Ga=T,f=32,s=2,v=2,i=$id,c=2,r=1,q=2,U=1;$pixels\u001b\\".toByteArray().let { e.append(it, it.size) }
            row.append("\u001b[38;5;${id}m$cells\u001b[39m ")
        }
        "$row\r\n".toByteArray().let { e.append(it, it.size) }
        val renderer = com.termux.view.TerminalRenderer(20, android.graphics.Typeface.MONOSPACE)
        renderer.render(e, android.graphics.Canvas(android.graphics.Bitmap.createBitmap(400, 200, android.graphics.Bitmap.Config.ARGB_8888)), 0, -1, -1, -1, -1)
        val y = renderer.fontLineSpacing / 2f
        val places = listOf(1f, 4f, 7f).map { x -> renderer.imageOrder(renderer.imageAt(renderer.fontWidth * x, y)).toList() }
        assertEquals(listOf(listOf(0, 3), listOf(1, 3), listOf(2, 3)), places)
    }
}
