package dev.agdroid.device

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.terminal.RemotePty
import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.agdroid.core.HostLook
import dev.agdroid.ssh.PaneController
import dev.agdroid.ui.AgTheme
import dev.agdroid.ui.AppLock
import dev.agdroid.ui.Appearance
import dev.agdroid.ui.LockScreen
import dev.agdroid.ui.TerminalChrome
import dev.agdroid.ui.TerminalLook
import dev.agdroid.ui.TerminalPaneTheme
import dev.agdroid.ui.ThemeMode
import dev.agdroid.ui.hostDark
import dev.agdroid.ui.isDarkColor
import dev.agdroid.ui.resolveTheme
import dev.agdroid.ui.shouldBlinkCursor
import dev.agdroid.ui.terminalColors
import dev.agdroid.ui.terminalCursorStyle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Proxy

/**
 * Реальный TerminalView + TerminalChrome на устройстве:
 * - OSC 4/10/11/12 переживают смену HostLook, пустой OSC 104 сбрасывает только 0..255, OSC 110/111/112 возвращают дефолты;
 * - стили курсора (`block_hollow`, `bar`, `underline`, `block`), DECSCUSR 5/6, ?7l и ?25l → RIS работают с реальным коллбэком и Canvas;
 * - противоположные пары тема приложения ↔ тема мака согласуют хром TerminalChrome и системные бары и возвращают их при уходе.
 */
@RunWith(AndroidJUnit4::class)
class TerminalLookDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @After fun cleanup() {
        rule.runOnUiThread {
            TerminalColors.COLOR_SCHEME.updateWith(terminalColors(ThemeMode.DARK))
            TerminalLook.background = null
            TerminalLook.hostDark = null
            TerminalLook.lockOverlay = false
            AppLock.locked.value = false
            Appearance.theme.value = ThemeMode.SYSTEM
        }
    }

    private inline fun <reified T> proxyClient(crossinline onCall: (String, Array<Any?>?) -> Any? = { _, _ -> null }): T =
        Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, m, args ->
            onCall(m.name, args) ?: when (m.returnType) {
                Integer.TYPE -> 0
                java.lang.Boolean.TYPE -> false
                java.lang.Float.TYPE -> 1f
                else -> null
            }
        } as T

    @Test fun fullScreenContrastOscPaletteAndCursorCallbacksWorkOnDevice() {
        var hostStyle = terminalCursorStyle("block_hollow")
        var hostLook by mutableStateOf<HostLook?>(HostLook(background = "#fdf6e3", cursorBlink = true))
        var paneOpen by mutableStateOf(true)
        var chromeSurface = 0
        var chromeBackground = 0
        var view: TerminalView? = null
        var sink: RemotePty.Sink? = null

        fun syncBlink() {
            val v = view ?: return
            val active = shouldBlinkCursor(hostLook, live = true, covered = false, programBlink = v.mEmulator?.programCursorBlink)
            v.setTerminalCursorBlinkerState(active, true)
        }

        rule.runOnUiThread {
            Appearance.theme.value = ThemeMode.DARK
            TerminalColors.COLOR_SCHEME.updateWith(terminalColors(ThemeMode.DARK))
        }

        val pty = object : RemotePty {
            override fun start(columns: Int, rows: Int, s: RemotePty.Sink) { sink = s }
            override fun write(data: ByteArray, offset: Int, count: Int) {}
            override fun resize(columns: Int, rows: Int) {}
            override fun close() {}
        }
        val sessionClient = proxyClient<TerminalSessionClient> { name, _ ->
            when (name) {
                "getTerminalCursorStyle" -> hostStyle
                "onTerminalCursorStateChange" -> { syncBlink(); Unit }
                else -> null
            }
        }
        val session = TerminalSession(pty, 100, sessionClient)

        rule.setContent {
            AgTheme {
                val locked = AppLock.locked.value
                Box {
                    if (paneOpen) {
                        val mode = resolveTheme(Appearance.theme.value, false)
                        TerminalPaneTheme(mode, hostDark(hostLook)) {
                            TerminalChrome(
                                title = "device-test",
                                phase = PaneController.Phase.Live,
                                ctrl = false,
                                onTakeBack = {},
                                onKey = {},
                                onCtrl = {},
                                header = {
                                    chromeSurface = MaterialTheme.colorScheme.surface.toArgb()
                                    chromeBackground = MaterialTheme.colorScheme.background.toArgb()
                                },
                            ) { modifier ->
                                AndroidView(
                                    modifier = modifier,
                                    factory = { ctx ->
                                        TerminalView(ctx, null).apply {
                                            view = this
                                            setTerminalViewClient(proxyClient<TerminalViewClient> { name, _ ->
                                                if (name == "onEmulatorSet") { syncBlink(); Unit } else null
                                            })
                                            setTextSize(28)
                                            setTerminalCursorBlinkerRate(600)
                                            attachSession(session)
                                        }
                                    },
                                )
                            }
                        }
                    }
                    if (locked) LockScreen(onUnlock = { AppLock.locked.value = false }, onBack = {})
                }
            }
        }

        rule.waitUntil(5_000) { view?.mEmulator != null && sink != null }
        rule.waitForIdle()

        // 1. Opposite pairing A: Dark app + Light host -> light chrome + dark icons; lock -> light icons; unlock -> dark icons
        rule.runOnUiThread {
            val ctrl = WindowCompat.getInsetsController(rule.activity.window, rule.activity.window.decorView)
            assertFalse("TopAppBar surface must be light", isDarkColor(chromeSurface))
            assertFalse("Scaffold background must be light", isDarkColor(chromeBackground))
            assertTrue(ctrl.isAppearanceLightStatusBars)
            assertTrue(ctrl.isAppearanceLightNavigationBars)
            AppLock.locked.value = true
        }
        rule.waitForIdle()
        rule.runOnUiThread {
            val ctrl = WindowCompat.getInsetsController(rule.activity.window, rule.activity.window.decorView)
            assertFalse("LockScreen over light host under dark app must show light status icons", ctrl.isAppearanceLightStatusBars)
            assertFalse("LockScreen over light host under dark app must show light nav icons", ctrl.isAppearanceLightNavigationBars)
            AppLock.locked.value = false
        }
        rule.waitForIdle()
        rule.runOnUiThread {
            val ctrl = WindowCompat.getInsetsController(rule.activity.window, rule.activity.window.decorView)
            assertTrue("Unlock must restore light-host status icons", ctrl.isAppearanceLightStatusBars)
            assertTrue("Unlock must restore light-host nav icons", ctrl.isAppearanceLightNavigationBars)
        }

        // 2. OSC 4/10/11/12 survive HostLook switch; blank-cell pixels reflect OSC 11 across black host switch until OSC 111
        fun feed(seq: String) {
            val bytes = seq.toByteArray()
            rule.runOnUiThread { sink!!.onBytes(bytes, bytes.size) }
            rule.waitForIdle()
        }

        fun blankCellPixel(prefill: Int = android.graphics.Color.MAGENTA): Int {
            var pixel = 0
            rule.runOnUiThread {
                val v = view!!
                val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(100), v.height.coerceAtLeast(100), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.drawColor(prefill)
                v.draw(canvas)
                pixel = bmp.getPixel(bmp.width - 10, bmp.height - 10)
                bmp.recycle()
            }
            return pixel
        }

        feed("hello\u001b]4;1;#123456\u0007\u001b]4;2;#234567\u0007\u001b]10;#000000\u0007\u001b]11;#ffffff\u0007\u001b]12;#445566\u0007")
        assertEquals("Blank cell must paint OSC 11 white", 0xFFFFFFFF.toInt(), blankCellPixel())

        rule.runOnUiThread {
            val blackHost = HostLook(
                foreground = "#ffffff",
                background = "#000000",
                cursor = "#586e75",
                palette = listOf("#073642", "#dc322f", "#859900"),
            )
            TerminalColors.COLOR_SCHEME.updateWith(terminalColors(ThemeMode.DARK, blackHost))
            val colors = view!!.mEmulator.mColors
            colors.applyDefaults()
            assertEquals(0xFF123456.toInt(), colors.mCurrentColors[1])
            assertEquals(0xFF234567.toInt(), colors.mCurrentColors[2])
            assertEquals(0xFF000000.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND])
            assertEquals(0xFFFFFFFF.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND])
            assertEquals(0xFF445566.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR])
            assertEquals(0xFF073642.toInt(), colors.mCurrentColors[0])
        }
        assertEquals("Blank cell must stay OSC 11 white after switching host to black", 0xFFFFFFFF.toInt(), blankCellPixel())

        // Selective OSC 104;1 + malformed trailing/invalid tokens; bare OSC 104 keeps OSC 10/11/12; OSC 111 restores black bg
        feed("\u001b]104;1\u0007")
        rule.runOnUiThread {
            val colors = view!!.mEmulator.mColors
            assertEquals(0xFFDC322F.toInt(), colors.mCurrentColors[1])
            assertEquals(0xFF234567.toInt(), colors.mCurrentColors[2])
        }
        feed("\u001b]104;2;\u0007\u001b]104;2;bad\u0007\u001b]4;1;#123456\u0007\u001b]104\u0007")
        rule.runOnUiThread {
            val colors = view!!.mEmulator.mColors
            assertEquals(0xFFDC322F.toInt(), colors.mCurrentColors[1])
            assertEquals(0xFF859900.toInt(), colors.mCurrentColors[2])
            assertEquals(0xFF000000.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND])
            assertEquals(0xFFFFFFFF.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND])
            assertEquals(0xFF445566.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR])
        }

        feed("\u001b]110\u0007\u001b]111\u0007\u001b]112\u0007")
        rule.runOnUiThread {
            val colors = view!!.mEmulator.mColors
            assertEquals(0xFFFFFFFF.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND])
            assertEquals(0xFF000000.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND])
            assertEquals(0xFF586E75.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR])
        }
        assertEquals("Blank cell must paint new black host bg after OSC 111", 0xFF000000.toInt(), blankCellPixel())

        // 3. Cursor blink callbacks on ?7l (unaffected), ?25l -> RIS (restarts blink), DECSCUSR 6 vs 5, and real Canvas draws
        rule.runOnUiThread {
            syncBlink()
            assertTrue(view!!.mEmulator.isCursorBlinkingEnabled)
        }
        feed("\u001b[?7l")
        rule.runOnUiThread { assertTrue("?7l must not stop cursor blinking", view!!.mEmulator.isCursorBlinkingEnabled) }

        feed("\u001b[?25l")
        rule.runOnUiThread {
            val emu = view!!.mEmulator
            assertFalse(emu.isCursorEnabled)
            assertFalse(emu.isCursorBlinkingEnabled)
        }
        feed("\u001bc")
        rule.runOnUiThread {
            val emu = view!!.mEmulator
            assertTrue("RIS must restore cursor visibility", emu.isCursorEnabled)
            assertTrue("RIS must restart cursor blinking", emu.isCursorBlinkingEnabled)
        }

        feed("\u001b[6 q")
        rule.runOnUiThread {
            val emu = view!!.mEmulator
            assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, emu.cursorStyle)
            assertFalse("DECSCUSR 6 steady bar must stop blink", emu.isCursorBlinkingEnabled)
        }
        feed("\u001b[0 q")

        rule.runOnUiThread {
            val v = view!!
            val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(100), v.height.coerceAtLeast(100), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val styles = listOf(
                "block_hollow" to TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK_HOLLOW,
                "bar" to TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR,
                "underline" to TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE,
                "block" to TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK,
            )
            for ((name, expected) in styles) {
                hostStyle = terminalCursorStyle(name)
                v.mEmulator.applyDefaultCursorStyle()
                assertEquals(expected, v.mEmulator.cursorStyle)
                v.draw(canvas)
            }
            bmp.recycle()
        }

        // 4. Opposite pairing B: Light app + Dark host -> dark chrome + light system bar icons, restored on exit
        rule.runOnUiThread {
            Appearance.theme.value = ThemeMode.LIGHT
            hostLook = HostLook(background = "#002b36", cursorBlink = true)
        }
        rule.waitForIdle()
        rule.runOnUiThread {
            val ctrl = WindowCompat.getInsetsController(rule.activity.window, rule.activity.window.decorView)
            assertTrue("TopAppBar surface must be dark", isDarkColor(chromeSurface))
            assertTrue("Scaffold background must be dark", isDarkColor(chromeBackground))
            assertFalse(ctrl.isAppearanceLightStatusBars)
            assertFalse(ctrl.isAppearanceLightNavigationBars)
        }

        rule.runOnUiThread { paneOpen = false }
        rule.waitForIdle()
        rule.runOnUiThread {
            val ctrl = WindowCompat.getInsetsController(rule.activity.window, rule.activity.window.decorView)
            assertNull(TerminalLook.hostDark)
            assertTrue(ctrl.isAppearanceLightStatusBars)
            assertTrue(ctrl.isAppearanceLightNavigationBars)
        }
    }
}
