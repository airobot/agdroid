package dev.agdroid.device

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.terminal.RemotePty
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.agdroid.R
import dev.agdroid.core.ComposeSend
import dev.agdroid.core.PasteOutcome
import dev.agdroid.ssh.PaneController
import dev.agdroid.ui.ComposeState
import dev.agdroid.ui.TerminalChrome
import dev.agdroid.ui.TerminalInputController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Настоящие `TerminalView`, `TerminalChrome` и рабочий `TerminalInputController` на устройстве:
 * - отказ от многострочной вставки (CR/LF/VT/FF) при выключенном DEC 2004 и вставка в скобках при включённом;
 * - отказ от пустой после фильтрации вставки и отказа контроллера без потери черновика и без лишнего Enter;
 * - однострочный Send с Enter, защита от двойного Send, отмена Enter при смене поколения лидерства и при перекрытии;
 * - подавление одиночного касания при торможении активной инерционной прокрутки.
 */
@RunWith(AndroidJUnit4::class)
class TerminalPasteDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> stub(type: Class<T>): T = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, args ->
        when (m.returnType) {
            java.lang.Boolean.TYPE -> false
            java.lang.Float.TYPE -> args!![0]
            else -> null
        }
    } as T

    private fun until(timeoutMs: Long = 5000, check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (!check() && SystemClock.uptimeMillis() < end) Thread.sleep(20)
        assertTrue("timed out waiting for condition", check())
    }

    @Test fun pasteRefusalEmptyRejectionGenerationGuardAndCoverUsingProductionController() {
        val writes = CopyOnWriteArrayList<String>()
        val ptyAccepts = AtomicBoolean(true)
        val pty = object : RemotePty {
            override fun start(columns: Int, rows: Int, sink: RemotePty.Sink) {}
            override fun write(data: ByteArray, offset: Int, count: Int) {
                writeAccepted(data, offset, count)
            }
            override fun writeAccepted(data: ByteArray, offset: Int, count: Int): Boolean {
                if (!ptyAccepts.get() || count <= 0) return false
                writes += String(data, offset, count, Charsets.UTF_8)
                return true
            }
            override fun resize(columns: Int, rows: Int) {}
            override fun close() {}
        }
        val session = TerminalSession(pty, 500, stub(TerminalSessionClient::class.java))
        var covered by mutableStateOf(false)
        var inputGen by mutableLongStateOf(1L)
        val compose = ComposeState()
        lateinit var input: TerminalInputController
        lateinit var terminalView: TerminalView

        rule.setContent {
            val scope = rememberCoroutineScope()
            val openRef = rememberUpdatedState(!covered)
            val mainHandler = remember { Handler(Looper.getMainLooper()) }
            input = remember {
                TerminalInputController(
                    session = session,
                    inputOpen = { openRef.value },
                    inputGeneration = { inputGen },
                    writeReturn = { gen ->
                        if (gen != inputGen) false
                        else session.writeAccepted("\r".toByteArray(), 0, 1)
                    },
                    later = { ms, action -> val job = scope.launch { delay(ms); action() }; { job.cancel() } },
                    compose = compose,
                    onMain = { r -> if (Looper.myLooper() == Looper.getMainLooper()) r() else mainHandler.post(r) },
                    writeKeyIfGeneration = { gen, bytes ->
                        if (gen != inputGen) false
                        else session.writeAccepted(bytes, 0, bytes.size)
                    },
                )
            }
            LaunchedEffect(openRef.value, inputGen) { input.sync(openRef.value, inputGen) }
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome(
                    "device-test", PaneController.Phase.Live, ctrl = input.ctrl,
                    onTakeBack = {}, onKey = { key -> input.pressKey(key, terminalView) }, onCtrl = input::toggleCtrl,
                    covered = covered, inputGeneration = inputGen, readInputGeneration = { inputGen },
                    onRepeatKey = { key, gen -> input.pressKey(key, terminalView, gen) },
                    onDismissPendingCompose = input::dismissPending,
                    sending = input.sending, composeManaged = true,
                    pasteRefused = input.pasteRefused, onDismissPasteRefused = input::dismissPasteRefused,
                    compose = compose,
                    onCompose = input::composeSubmit,
                ) { modifier ->
                    AndroidView(modifier = modifier, factory = { ctx ->
                        TerminalView(ctx, null).apply {
                            terminalView = this
                            setTextSize(24)
                            setTerminalViewClient(stub(TerminalViewClient::class.java))
                            attachSession(session)
                        }
                    })
                }
            }
        }
        until { session.emulator != null }
        val composeDesc = rule.activity.getString(R.string.key_compose)

        // 1. DEC 2004 выключен: многострочный текст (CR/LF/VT/FF) отклоняется, 0 байтов, черновик сохранён
        rule.runOnUiThread {
            assertEquals(TerminalEmulator.PasteResult.REFUSED, session.emulator.pasteWithResult("a\rb"))
            assertEquals(TerminalEmulator.PasteResult.REFUSED, session.emulator.pasteWithResult("a\nb"))
            assertEquals(TerminalEmulator.PasteResult.REFUSED, session.emulator.pasteWithResult("a\u000Bb"))
            assertEquals(TerminalEmulator.PasteResult.REFUSED, session.emulator.pasteWithResult("a\u000Cb"))
            assertEquals(TerminalEmulator.PasteResult.REJECTED, session.emulator.pasteWithResult("\u001b"))
        }
        assertEquals(emptyList<String>(), writes.toList())

        rule.onNodeWithContentDescription(composeDesc).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("first\nsecond")
        rule.onNodeWithTag("compose-send").performClick()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertEquals(emptyList<String>(), writes.toList())
        assertEquals("first\nsecond", compose.text)
        rule.onNodeWithTag("compose-reason").assertExists()

        // 2. Отказ на границе pty (даже при включённом DEC 2004): 0 байтов, Enter не уходит, черновик сохранён
        rule.runOnUiThread {
            val enable = "\u001b[?2004h".toByteArray()
            session.emulator.append(enable, enable.size)
        }
        ptyAccepts.set(false)
        rule.onNodeWithTag("compose-send").performClick()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertEquals(emptyList<String>(), writes.toList())
        assertEquals("first\nsecond", compose.text)
        assertFalse(input.sending)
        ptyAccepts.set(true)

        // 3. DEC 2004 включён: многострочный Send уходит в скобках + один Enter; повторный Send в зазоре заблокирован
        rule.onNodeWithTag("compose-send").performClick()
        assertEquals(listOf("\u001b[200~first\rsecond\u001b[201~"), writes.toList())
        rule.onNodeWithTag("compose-send").assertIsNotEnabled()
        rule.onNodeWithTag("compose-cancel").assertIsNotEnabled()
        rule.runOnUiThread { assertEquals(PasteOutcome.CLOSED, input.sender.send("duplicate")) }
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertEquals(listOf("\u001b[200~first\rsecond\u001b[201~", "\r"), writes.toList())
        rule.onNodeWithTag("compose-panel").assertDoesNotExist()
        assertEquals("", compose.text)

        // 4. Однострочный Send при выключенном DEC 2004 работает штатно (текст + Enter)
        writes.clear()
        rule.runOnUiThread {
            val disable = "\u001b[?2004l".toByteArray()
            session.emulator.append(disable, disable.size)
        }
        rule.onNodeWithContentDescription(composeDesc).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("echo ok")
        rule.onNodeWithTag("compose-send").performClick()
        assertEquals(listOf("echo ok"), writes.toList())
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertEquals(listOf("echo ok", "\r"), writes.toList())

        // 5. Смена поколения лидерства (Live -> Live) во время GAP_MS отменяет Enter; следующая отправка проходит
        writes.clear()
        rule.onNodeWithContentDescription(composeDesc).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("before-regain")
        rule.onNodeWithTag("compose-send").performClick()
        assertEquals(listOf("before-regain"), writes.toList())
        assertTrue(input.sending)
        rule.runOnUiThread { inputGen = 2L }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertEquals(listOf("before-regain"), writes.toList())
        assertFalse(input.sending)

        // 6. Перекрытие во время GAP_MS отменяет Enter: 0 скрытых байтов после перекрытия
        writes.clear()
        rule.onNodeWithContentDescription(composeDesc).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("pwd")
        rule.onNodeWithTag("compose-send").performClick()
        assertEquals(listOf("pwd"), writes.toList())
        assertTrue(input.sending)
        rule.runOnUiThread { covered = true }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 150)
        rule.waitForIdle()
        assertEquals(listOf("pwd"), writes.toList())
        assertFalse(input.sending)
        assertTrue(terminalView.mEmulator != null)
    }

    @Test fun brakingAnActiveFlingSuppressesSingleTapOnRealTerminalView() {
        val pty = object : RemotePty {
            override fun start(columns: Int, rows: Int, sink: RemotePty.Sink) {}
            override fun write(data: ByteArray, offset: Int, count: Int) {}
            override fun resize(columns: Int, rows: Int) {}
            override fun close() {}
        }
        val taps = AtomicInteger()
        val client = Proxy.newProxyInstance(TerminalViewClient::class.java.classLoader, arrayOf(TerminalViewClient::class.java)) { _, m, args ->
            when (m.name) {
                "onSingleTapUp" -> { taps.incrementAndGet(); null }
                else -> when (m.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Float.TYPE -> args!![0]
                    else -> null
                }
            }
        } as TerminalViewClient
        val session = TerminalSession(pty, 500, stub(TerminalSessionClient::class.java))
        lateinit var view: TerminalView

        rule.setContent {
            AndroidView(factory = { ctx ->
                TerminalView(ctx, null).apply {
                    view = this
                    setTextSize(24)
                    setTerminalViewClient(client)
                    attachSession(session)
                }
            })
        }
        until { session.emulator != null && view.width > 0 && view.height > 0 }

        // контролируемый активный fling и немедленное торможение, пока isGliding == true
        val doubleTapWindowDrained = CountDownLatch(1)
        rule.runOnUiThread {
            val lines = (1..400).joinToString("\r\n") { "history line $it" }.toByteArray()
            view.mEmulator.append(lines, lines.size)
            val cx = view.width / 2f
            val cy = view.height / 2f
            val t0 = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, cx, view.height * 0.2f, 0))
            view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 20, MotionEvent.ACTION_MOVE, cx, view.height * 0.45f, 0))
            view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 40, MotionEvent.ACTION_MOVE, cx, view.height * 0.7f, 0))
            view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 60, MotionEvent.ACTION_UP, cx, view.height * 0.8f, 0))
            assertTrue("expected fling to be running", view.isGliding)

            val tBrake = t0 + 70
            view.dispatchTouchEvent(MotionEvent.obtain(tBrake, tBrake, MotionEvent.ACTION_DOWN, cx, cy, 0))
            assertFalse(view.isGliding)
            view.dispatchTouchEvent(MotionEvent.obtain(tBrake, tBrake + 20, MotionEvent.ACTION_UP, cx, cy, 0))
            // FIFO-сентинел в главном Looper строго после GestureDetector.DOUBLE_TAP_TIMEOUT
            Handler(Looper.getMainLooper()).postDelayed(
                { doubleTapWindowDrained.countDown() },
                ViewConfiguration.getDoubleTapTimeout().toLong() + 30L,
            )
        }
        assertTrue(doubleTapWindowDrained.await(3, TimeUnit.SECONDS))
        assertEquals(0, taps.get())

        // обычное касание после остановки снова вызывает onSingleTapUp
        rule.runOnUiThread {
            val cx = view.width / 2f
            val cy = view.height / 2f
            val tTap = SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(tTap, tTap, MotionEvent.ACTION_DOWN, cx, cy, 0))
            view.dispatchTouchEvent(MotionEvent.obtain(tTap, tTap + 20, MotionEvent.ACTION_UP, cx, cy, 0))
        }
        until { taps.get() == 1 }
    }
}
