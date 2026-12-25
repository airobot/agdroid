package dev.agdroid.ui

import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.terminal.RemotePty
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import com.termux.view.textselection.TextSelectionHandleView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy

/**
 * Ручки выделения видны с первого же долгого нажатия. Терминал рисуется раньше, чем система разложит окно новой ручки,
 * и сдвиг ручки при рисовании давал её окну размер 0×0: до второго выделения тянуть было не за что.
 */
@RunWith(AndroidJUnit4::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class SelectionHandlesTest {
    private inline fun <reified T> client() = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, m, _ ->
        when (m.returnType) { Integer.TYPE -> 0; java.lang.Boolean.TYPE -> false; java.lang.Float.TYPE -> 1f; else -> null }
    } as T

    private val looper = shadowOf(Looper.getMainLooper())

    private fun terminal(text: String): TerminalView {
        lateinit var sink: RemotePty.Sink
        val pty = object : RemotePty {
            override fun start(columns: Int, rows: Int, s: RemotePty.Sink) { sink = s }
            override fun write(data: ByteArray, offset: Int, count: Int) {}
            override fun resize(columns: Int, rows: Int) {}
            override fun close() {}
        }
        val activity = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        val view = TerminalView(activity, null)
        view.isFocusableInTouchMode = true
        view.setTerminalViewClient(client<TerminalViewClient>())
        view.setTextSize(20)
        activity.setContentView(view)
        looper.idle()
        view.attachSession(TerminalSession(pty, 100, client<TerminalSessionClient>()))
        view.updateSize()
        text.toByteArray().let { sink.onBytes(it, it.size) }
        looper.idle()
        return view
    }

    private val down = SystemClock.uptimeMillis()
    private fun TerminalView.event(action: Int, column: Int, row: Int) =
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, getPointX(column) + 1f, getPointY(row + 1) - 5f, 0)

    @Test fun theFirstSelectionHasHandlesToDrag() {
        val view = terminal("\r\n\r\nselect some words")
        view.startTextSelectionMode(view.event(MotionEvent.ACTION_DOWN, 2, 2))
        view.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)))
        looper.idle()

        assertEquals("select", view.selectedText)
        val handles = WindowInspector.getGlobalWindowViews().flatMap(::inside).filterIsInstance<TextSelectionHandleView>()
        assertEquals(2, handles.size)
        assertTrue(handles.joinToString { "${it.rootView.width}x${it.rootView.height}" }, handles.all { it.rootView.width > 0 && it.rootView.height > 0 })
    }

    // палец ещё не поднят: слова добавляются в обе стороны от первого, а после отрыва выделение двигают только ручки
    @Test fun draggingOnAfterTheLongPressAddsWords() {
        val view = terminal("\r\n\r\none (two) three\r\nfour five")
        view.dispatchTouchEvent(view.event(MotionEvent.ACTION_DOWN, 6, 2))
        looper.idleFor(java.time.Duration.ofSeconds(1))
        assertEquals("two", view.selectedText)
        view.dispatchTouchEvent(view.event(MotionEvent.ACTION_MOVE, 1, 3))
        assertEquals("two) three\nfour", view.selectedText)
        view.dispatchTouchEvent(view.event(MotionEvent.ACTION_MOVE, 1, 2))
        assertEquals("one (two", view.selectedText)
        view.dispatchTouchEvent(view.event(MotionEvent.ACTION_UP, 1, 2))
        looper.idle()
        assertEquals("one (two", view.selectedText)
    }

    private fun inside(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { inside(v.getChildAt(it)) } else emptyList()
}
