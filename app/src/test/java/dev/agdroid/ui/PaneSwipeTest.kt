package dev.agdroid.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.terminal.RemotePty
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.agdroid.core.CatalogEndpoint
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.PaneSides
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/** Касания терминала: свайп вбок переключает половину разделённой сессии, как на iPhone (agterm #1324); нажатие на картинку открывает её один раз. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w400dp-h800dp-mdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class PaneSwipeTest {
    private val end = CatalogEndpoint("/zmx", "/tmp")
    private fun split(heldRight: Boolean = false) = CatalogSession(id = "s", name = "split",
        panes = listOf(CatalogPane("A", "a", end), CatalogPane("B", "b", end, held = heldRight)))

    @Test fun theSwipeGoesToTheLivePaneBeside() {
        assertEquals("B", PaneSides.beside(split(), "A", 1))
        assertEquals("A", PaneSides.beside(split(), "B", -1))
        // за краем и на остановленную половину не уходим
        assertNull(PaneSides.beside(split(), "A", -1))
        assertNull(PaneSides.beside(split(), "B", 1))
        assertNull(PaneSides.beside(split(heldRight = true), "A", 1))
        assertNull(PaneSides.beside(split(), "missing", 1))
    }

    private val sent = StringBuilder()

    /** Терминал 400×800 dp с живым эмулятором: ответов от мака не ждёт, ввод копит в [sent]. */
    private fun terminal(switches: MutableList<Int>?, client: TerminalViewClient = stub(TerminalViewClient::class.java)): TerminalView {
        val pty = object : RemotePty {
            override fun start(columns: Int, rows: Int, sink: RemotePty.Sink) {}
            override fun write(data: ByteArray, offset: Int, count: Int) { sent.append(String(data, offset, count)) }
            override fun resize(columns: Int, rows: Int) {}
            override fun close() {}
        }
        // в окне: возврат после свайпа — анимация, а она идёт только у прикреплённого вида
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val view = TerminalView(activity, null)
        activity.setContentView(view)
        view.setTextSize(20)
        view.setTerminalViewClient(client)
        view.attachSession(TerminalSession(pty, 500, stub(TerminalSessionClient::class.java)))
        view.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 400, 800)
        if (switches != null) view.setPaneSwitch { switches += it }
        assertTrue(view.mEmulator != null)
        return view
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> stub(type: Class<T>): T = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, args ->
        when (m.returnType) {
            java.lang.Boolean.TYPE -> false
            java.lang.Float.TYPE -> args!![0]
            else -> null
        }
    } as T

    /** Один палец от ([x0], [y0]) до ([x1], [y1]) за [ms] миллисекунд, по 10 шагов. */
    private fun drag(view: TerminalView, x0: Float, y0: Float, x1: Float, y1: Float, ms: Long) {
        val t0 = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x0, y0, 0))
        for (i in 1..10) {
            val t = t0 + ms * i / 10
            view.dispatchTouchEvent(MotionEvent.obtain(t0, t, MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * i / 10, y0 + (y1 - y0) * i / 10, 0))
        }
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + ms, MotionEvent.ACTION_UP, x1, y1, 0))
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
    }

    @Test fun aLongSwipeLeftOpensTheRightPaneAndTheViewSettlesBack() {
        val switches = mutableListOf<Int>()
        val view = terminal(switches)
        drag(view, 350f, 400f, 100f, 410f, 600)
        assertEquals(listOf(1), switches)
        assertEquals(0f, view.translationX)
        drag(view, 50f, 400f, 300f, 400f, 600)
        assertEquals(listOf(1, -1), switches)
    }

    @Test fun aShortSlowPullStaysAndAFlickSwitches() {
        val switches = mutableListOf<Int>()
        val view = terminal(switches)
        drag(view, 300f, 400f, 200f, 400f, 1000)
        assertEquals(emptyList<Int>(), switches)
        drag(view, 300f, 400f, 200f, 400f, 40)
        assertEquals(listOf(1), switches)
    }

    @Test fun aDiagonalDragOrNoSplitNeverSwitchesNorTypes() {
        val switches = mutableListOf<Int>()
        drag(terminal(switches), 300f, 300f, 100f, 450f, 300)
        assertEquals(emptyList<Int>(), switches)
        // без разделения свайп ничего не переключает и в программу не уходит
        val single = terminal(null)
        drag(single, 350f, 400f, 50f, 400f, 300)
        assertEquals(0f, single.translationX)
        assertEquals("", sent.toString())
    }

    // Claude Code включает мышь: тогда нажатие обрабатывают и отпускание, и подтверждённый тап; второй открывал превью
    // поверх уже пришедшего оригинала (мак отказывал: страница уже открыта)
    @Test fun aTapOnAPictureUnderMouseTrackingOpensItOnce() {
        var opened = 0
        val client = Proxy.newProxyInstance(TerminalViewClient::class.java.classLoader, arrayOf(TerminalViewClient::class.java)) { _, m, args ->
            if (m.name == "onOpenImage" && args?.size == 4) opened++
            when (m.returnType) { java.lang.Boolean.TYPE -> false; java.lang.Float.TYPE -> args!![0]; else -> null }
        } as TerminalViewClient
        val view = terminal(null, client)
        val pixels = android.util.Base64.encodeToString(ByteArray(4 * 4) { -1 }, android.util.Base64.NO_WRAP)
        val marks = listOf("\u0305", "\u030D", "\u030E", "\u0310")
        val cells = marks.joinToString("") { "\uDBFB\uDEEE\u0305$it" }
        "\u001b[?1000h\u001b_Ga=T,f=32,s=2,v=2,i=7,c=4,r=1,q=2,U=1;$pixels\u001b\\\u001b[38;5;7m$cells\u001b[39m\r\n".toByteArray()
            .let { view.mEmulator.append(it, it.size) }
        // квадратная картинка стоит по центру своих четырёх клеток: нажимаем в её середину
        view.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(400, 800, android.graphics.Bitmap.Config.ARGB_8888)))
        val t0 = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 24f, 8f, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 50, MotionEvent.ACTION_UP, 24f, 8f, 0))
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1000))
        assertEquals(1, opened)
        assertEquals("", sent.toString()) // и щелчок мыши в программу не ушёл
    }

    // правка выше не должна задеть остальные нажатия: выбор варианта в Claude Code — щелчок мыши в программу, ссылка — один раз
    @Test fun underMouseTrackingATapOnTextClicksTheProgramAndALinkOpensOnce() {
        val links = mutableListOf<String>()
        val client = Proxy.newProxyInstance(TerminalViewClient::class.java.classLoader, arrayOf(TerminalViewClient::class.java)) { _, m, args ->
            if (m.name == "onOpenLink") links += args!![0] as String
            when (m.returnType) { java.lang.Boolean.TYPE -> false; java.lang.Float.TYPE -> args!![0]; else -> null }
        } as TerminalViewClient
        val view = terminal(null, client)
        "\u001b[?1000h❯ 1. Yes\r\n  2. No\r\nhttps://example.com/docs\r\n".toByteArray().let { view.mEmulator.append(it, it.size) }
        view.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(400, 800, android.graphics.Bitmap.Config.ARGB_8888)))
        fun tap(x: Float, y: Float) {
            val t0 = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x, y, 0))
            view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 50, MotionEvent.ACTION_UP, x, y, 0))
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1000))
        }
        val row = 800f / view.mEmulator.mRows
        tap(40f, row * 1.5f) // «2. No»
        assertEquals(2, Regex("\u001b\\[M").findAll(sent).count()) // нажатие и отпускание кнопки
        tap(40f, row * 2.5f) // ссылка
        assertEquals(listOf("https://example.com/docs"), links)
        assertEquals(2, Regex("\u001b\\[M").findAll(sent).count()) // ссылка не щёлкнула ещё и в программу
    }
}
