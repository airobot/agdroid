package dev.agdroid.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.terminal.RemotePty
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy
import java.time.Duration

/**
 * agy стирает экран и печатает весь разговор заново через 150 мс после нового размера: при открытии сессии и клавиатуры
 * он пролистывался на глазах (agterm #1422). Смотрим на то, что нарисовано, а не на флаги.
 */
@RunWith(AndroidJUnit4::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ReplayHoldTest {
    private lateinit var sink: RemotePty.Sink
    private val pty = object : RemotePty {
        override fun start(columns: Int, rows: Int, s: RemotePty.Sink) { sink = s }
        override fun write(data: ByteArray, offset: Int, count: Int) {}
        override fun resize(columns: Int, rows: Int) {}
        override fun close() {}
    }
    private val view = TerminalView(ApplicationProvider.getApplicationContext(), null)
    private val hold = ReplayHold { view }

    private inline fun <reified T> client(crossinline on: (String) -> Unit = {}) = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, m, _ ->
        on(m.name)
        when (m.returnType) { Integer.TYPE -> 0; java.lang.Boolean.TYPE -> false; java.lang.Float.TYPE -> 1f; else -> null }
    } as T

    private fun height(px: Int) {
        view.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY))
        view.layout(0, 0, 400, px)
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun print(text: String) { text.toByteArray().let { sink.onBytes(it, it.size) }; shadowOf(Looper.getMainLooper()).idle() }

    private fun conversation(lines: Int, word: String = "line") = "\u001b[2J\u001b[3J\u001b[H" + (1..lines).joinToString("\r\n") { "$word $it" }

    private fun drawn(): Bitmap = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    private val nothing: Bitmap = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)

    /** Панель подключилась, и её история показана. */
    private fun open() {
        view.setTerminalViewClient(client<TerminalViewClient>())
        view.setTextSize(20)
        view.setHoldListener(hold)
        val session = TerminalSession(pty, 5000, client<TerminalSessionClient> { if (it == "onTextChanged") { hold.output(); view.onScreenUpdated() } })
        view.attachSession(session)
        height(800)
        hold.opened()
    }

    private fun live() { open(); hold.attached(); print(conversation(100)); pass(ReplayHold.SETTLE_MS); assertFalse(hold.opening) }

    @Test fun anOpeningPaneShowsOnceItsHistoryStopsScrolling() {
        open()
        print("\u001b[2J\u001b[H")
        pass(1000) // роль ещё не названа: история может опоздать
        assertTrue(hold.opening)
        hold.attached()
        print(conversation(100))
        pass(200)
        print(conversation(80)) // программа печатает всё заново под размер телефона
        pass(200)
        assertTrue(drawn().sameAs(nothing))
        pass(100)
        assertFalse(hold.opening)
        assertFalse(drawn().sameAs(nothing))
    }

    @Test fun aResizedPaneKeepsItsPictureWhileTheProgramPrintsAgain() {
        live()
        height(400)
        val still = drawn()
        pass(1000) // ответ программы идёт через медленную сеть
        print("\u001b[2J\u001b[3J\u001b[H")
        assertTrue(drawn().sameAs(still))
        pass(150)
        print(conversation(100, "again"))
        pass(200)
        assertTrue(drawn().sameAs(still))
        pass(100)
        assertFalse(drawn().sameAs(still))
    }

    @Test fun outputThatNeverStopsStillShowsInTwoSeconds() {
        live()
        height(400)
        val still = drawn()
        repeat(19) { print("\r\nmore $it"); pass(100) }
        assertTrue(drawn().sameAs(still))
        pass(100)
        assertFalse(drawn().sameAs(still))
    }

    @Test fun aTouchShowsTheLiveTextAtOnce() {
        live()
        height(400)
        val still = drawn()
        print(conversation(100, "again"))
        assertTrue(drawn().sameAs(still))
        MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 10f, 10f, 0).let { view.onTouchEvent(it); it.recycle() }
        assertFalse(drawn().sameAs(still))
    }

    /** Полноэкранная программа перерисовывается на месте: замершая картинка только задержала бы её. */
    @Test fun aFullScreenProgramIsNeverHeld() {
        live()
        print("\u001b[?1049h\u001b[2J\u001b[Hbefore")
        height(400)
        val before = drawn()
        print("\u001b[2J\u001b[Hafter")
        assertFalse(drawn().sameAs(before))
    }
}
