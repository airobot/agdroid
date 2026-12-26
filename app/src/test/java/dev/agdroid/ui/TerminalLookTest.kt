package dev.agdroid.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.terminal.RemotePty
import com.termux.terminal.TerminalColors
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.view.TerminalRenderer
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.agdroid.core.HostLook
import dev.agdroid.core.PageSource
import dev.agdroid.core.Presentation
import dev.agdroid.core.PresentationPage
import dev.agdroid.ssh.PaneController
import dev.agdroid.ssh.PanePages
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import java.lang.reflect.Proxy
import java.time.Duration

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TerminalLookTest {

    private val looper = shadowOf(Looper.getMainLooper())
    private val createdViews = mutableListOf<TerminalView>()

    @After fun resetStaticState() {
        // Stop any cursor blinkers started on the shared main looper so subsequent Robolectric tests stay idle.
        createdViews.forEach { it.setTerminalCursorBlinkerState(false, false) }
        createdViews.clear()
        looper.idle()
        TerminalColors.COLOR_SCHEME.updateWith(terminalColors(ThemeMode.DARK))
        TerminalLook.background = null
        TerminalLook.hostDark = null
        TerminalLook.lockOverlay = false
        AppLock.locked.value = false
        Appearance.theme.value = ThemeMode.SYSTEM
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

    private fun hostView(
        cursorStyle: () -> Int = { TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE },
        onCursorState: (TerminalView, Boolean) -> Unit = { _, _ -> },
    ): Triple<ComponentActivity, TerminalView, RemotePty.Sink> {
        lateinit var sink: RemotePty.Sink
        val pty = object : RemotePty {
            override fun start(columns: Int, rows: Int, s: RemotePty.Sink) { sink = s }
            override fun write(data: ByteArray, offset: Int, count: Int) {}
            override fun resize(columns: Int, rows: Int) {}
            override fun close() {}
        }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val view = TerminalView(activity, null).also { createdViews += it }
        view.setTerminalViewClient(proxyClient<TerminalViewClient>())
        view.setTextSize(24)
        view.setTerminalCursorBlinkerRate(600)
        activity.setContentView(view)
        looper.idle()
        val sessionClient = proxyClient<TerminalSessionClient> { name, args ->
            when (name) {
                "getTerminalCursorStyle" -> cursorStyle()
                "onTerminalCursorStateChange" -> {
                    onCursorState(view, args?.get(0) as Boolean)
                    Unit
                }
                else -> null
            }
        }
        view.attachSession(TerminalSession(pty, 100, sessionClient))
        view.updateSize()
        looper.idle()
        return Triple(activity, view, sink)
    }

    private fun RemotePty.Sink.feed(seq: String) {
        val bytes = seq.toByteArray()
        onBytes(bytes, bytes.size)
        looper.idle()
    }

    @Test fun cursorStyleMapsHostValuesAndHollowDrawsOutline() {
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK, terminalCursorStyle("block"))
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, terminalCursorStyle("bar"))
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE, terminalCursorStyle("underline"))
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK_HOLLOW, terminalCursorStyle("block_hollow"))
        assertEquals(TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE, terminalCursorStyle(null))
        assertEquals(TerminalEmulator.DEFAULT_TERMINAL_CURSOR_STYLE, terminalCursorStyle("unknown"))

        var style = TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK_HOLLOW
        val (_, view, _) = hostView(cursorStyle = { style })
        val emu = view.mEmulator
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK_HOLLOW, emu.cursorStyle)

        val renderer = TerminalRenderer(24, Typeface.MONOSPACE)
        val bg = emu.mColors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND]
        fun renderCell(): Bitmap {
            val bmp = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            renderer.render(emu, canvas, 0, -1, -1, -1, -1)
            return bmp
        }

        val hollowBmp = renderCell()
        style = TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK
        emu.applyDefaultCursorStyle()
        val blockBmp = renderCell()

        fun litPixels(bmp: Bitmap): Int {
            var n = 0
            for (y in 0 until bmp.height) for (x in 0 until bmp.width) if (bmp.getPixel(x, y) != bg) n++
            return n
        }
        val hollowPixels = litPixels(hollowBmp)
        val blockPixels = litPixels(blockBmp)
        assertTrue("hollow cursor drew nothing", hollowPixels > 0)
        assertTrue("hollow cursor ($hollowPixels px) should fill less than solid block ($blockPixels px)", hollowPixels < blockPixels)
    }

    @Test fun decscusrAndDec12ControlBlinkIndependentlyAndSurvivePaletteUpdates() {
        var hostLook = HostLook(cursorStyle = "block_hollow", cursorBlink = true)
        var live = true
        var covered = false

        fun sync(v: TerminalView) {
            val emu = v.mEmulator ?: return
            val active = shouldBlinkCursor(hostLook, live, covered, programBlink = emu.programCursorBlink)
            v.setTerminalCursorBlinkerState(active, true)
        }

        val (_, view, sink) = hostView(
            cursorStyle = { terminalCursorStyle(hostLook.cursorStyle) },
            onCursorState = { v, _ -> sync(v) },
        )
        val emu = view.mEmulator
        sync(view)
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BLOCK_HOLLOW, emu.cursorStyle)
        assertTrue(emu.isCursorBlinkingEnabled)

        // DECSCUSR 6 (steady bar) overrides host default cursorBlink=true
        sink.feed("\u001b[6 q")
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, emu.cursorStyle)
        assertEquals(false, emu.programCursorBlink)
        assertFalse(emu.isCursorBlinkingEnabled)
        assertTrue(emu.shouldCursorBeVisible())

        // Palette-only host update preserves both bar shape and steady blink intent
        hostLook = hostLook.copy(foreground = "#657b83", background = "#fdf6e3", cursorStyle = "underline")
        TerminalColors.COLOR_SCHEME.updateWith(terminalColors(ThemeMode.DARK, hostLook))
        emu.mColors.applyDefaults()
        emu.applyDefaultCursorStyle()
        sync(view)
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, emu.cursorStyle)
        assertEquals(false, emu.programCursorBlink)
        assertFalse(emu.isCursorBlinkingEnabled)

        // Opposite host default (cursorBlink=false) + DECSCUSR 5 (blinking bar) starts blinking
        hostLook = hostLook.copy(cursorBlink = false)
        sink.feed("\u001b[5 q")
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_BAR, emu.cursorStyle)
        assertEquals(true, emu.programCursorBlink)
        assertTrue(emu.isCursorBlinkingEnabled)

        // DEC 12 off survives ?25l -> ?25h hide/show cycle
        sink.feed("\u001b[?12l")
        assertEquals(false, emu.programCursorBlink)
        assertFalse(emu.isCursorBlinkingEnabled)
        sink.feed("\u001b[?25l")
        assertFalse(emu.isCursorEnabled)
        sink.feed("\u001b[?25h")
        assertTrue(emu.isCursorEnabled)
        assertEquals(false, emu.programCursorBlink)
        assertFalse(emu.isCursorBlinkingEnabled)

        // DEC 12 on under host cursorBlink=false survives cover/uncover
        sink.feed("\u001b[?12h")
        assertTrue(emu.isCursorBlinkingEnabled)
        covered = true; sync(view)
        assertFalse(emu.isCursorBlinkingEnabled)
        covered = false; sync(view)
        assertTrue(emu.isCursorBlinkingEnabled)

        // DECSCUSR 0 restores client default shape (underline) and host default blink (false)
        sink.feed("\u001b[0 q")
        assertNull(emu.programCursorBlink)
        assertEquals(TerminalEmulator.TERMINAL_CURSOR_STYLE_UNDERLINE, emu.cursorStyle)
        assertFalse(emu.isCursorBlinkingEnabled)
    }

    @Test fun unrelatedDecModesKeepBlinkRunningAndRisRestartsBlinkAfterHide() {
        var cursorCallbacks = 0
        val (_, view, sink) = hostView(
            onCursorState = { v, _ ->
                cursorCallbacks++
                val active = shouldBlinkCursor(HostLook(cursorBlink = true), live = true, covered = false, programBlink = v.mEmulator?.programCursorBlink)
                v.setTerminalCursorBlinkerState(active, true)
            },
        )
        val emu = view.mEmulator
        view.setTerminalCursorBlinkerState(true, true)
        cursorCallbacks = 0
        assertTrue(emu.isCursorBlinkingEnabled)

        // Unrelated DEC modes (?7 autowrap, ?8, ?9) must NOT fire cursor callback or stop blinking
        sink.feed("\u001b[?7l\u001b[?8l\u001b[?9l\u001b[?7h")
        assertEquals(0, cursorCallbacks)
        assertTrue(emu.isCursorEnabled)
        assertTrue(emu.isCursorBlinkingEnabled)

        // Hiding cursor (?25l) stops blinking; RIS (\ec) restores visibility AND restarts blinking via real callback
        sink.feed("\u001b[?25l")
        assertFalse(emu.isCursorEnabled)
        assertFalse(emu.isCursorBlinkingEnabled)

        sink.feed("\u001bc")
        assertTrue(emu.isCursorEnabled)
        assertTrue(emu.isCursorBlinkingEnabled)
    }

    @Test fun oscColorsSurviveThemeUpdatesAndBareOsc104KeepsDynamicColors() {
        TerminalColors.COLOR_SCHEME.updateWith(terminalColors(ThemeMode.DARK))
        val (_, view, sink) = hostView()
        val colors = view.mEmulator.mColors

        // Program overrides palette slots 1 & 2 (OSC 4) plus dynamic fg/bg/cursor (OSC 10/11/12)
        sink.feed("\u001b]4;1;#123456\u0007\u001b]4;2;#234567\u0007\u001b]10;#abcdef\u0007\u001b]11;#112233\u0007\u001b]12;#445566\u0007")
        assertEquals(0xFF123456.toInt(), colors.mCurrentColors[1])
        assertEquals(0xFF234567.toInt(), colors.mCurrentColors[2])
        assertEquals(0xFFABCDEF.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND])
        assertEquals(0xFF112233.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND])
        assertEquals(0xFF445566.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR])

        // Host theme 1 arrives: all 5 overridden slots survive, untouched slot 0 takes new theme
        val solarizedLight = HostLook(
            foreground = "#657b83",
            background = "#fdf6e3",
            cursor = "#586e75",
            palette = listOf("#073642", "#dc322f", "#859900"),
        )
        TerminalColors.COLOR_SCHEME.updateWith(terminalColors(ThemeMode.DARK, solarizedLight))
        colors.applyDefaults()
        assertEquals(0xFF073642.toInt(), colors.mCurrentColors[0])
        assertEquals(0xFF123456.toInt(), colors.mCurrentColors[1])
        assertEquals(0xFF234567.toInt(), colors.mCurrentColors[2])
        assertEquals(0xFFABCDEF.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND])
        assertEquals(0xFF112233.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND])
        assertEquals(0xFF445566.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR])

        // Selective OSC 104;1 resets slot 1 only, keeping slot 2 and dynamic OSC 10/11/12 intact
        sink.feed("\u001b]104;1\u0007")
        assertEquals(0xFFDC322F.toInt(), colors.mCurrentColors[1])
        assertEquals(0xFF234567.toInt(), colors.mCurrentColors[2])
        assertEquals(0xFFABCDEF.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND])

        // Trailing semicolon and invalid final token on OSC 104 must not crash and still reset valid preceding slots
        sink.feed("\u001b]4;1;#123456\u0007\u001b]104;1;\u0007\u001b]104;2;bad\u0007")
        assertEquals(0xFFDC322F.toInt(), colors.mCurrentColors[1])
        assertEquals(0xFF859900.toInt(), colors.mCurrentColors[2])

        // Bare OSC 104 resets 0..255 ONLY, keeping OSC 10/11/12 intact even across a subsequent theme update
        sink.feed("\u001b]4;1;#123456\u0007\u001b]4;2;#234567\u0007\u001b]104\u0007")
        val theme2 = HostLook(
            foreground = "#eeeeee",
            background = "#101010",
            cursor = "#ffaa00",
            palette = listOf("#111111", "#aa1111", "#11aa11"),
        )
        TerminalColors.COLOR_SCHEME.updateWith(terminalColors(ThemeMode.DARK, theme2))
        colors.applyDefaults()
        assertEquals(0xFFAA1111.toInt(), colors.mCurrentColors[1])
        assertEquals(0xFF11AA11.toInt(), colors.mCurrentColors[2])
        assertEquals(0xFFABCDEF.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND])
        assertEquals(0xFF112233.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND])
        assertEquals(0xFF445566.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR])

        // Out-of-palette OSC 104;256 must not clear foreground; OSC 110/111/112 restore dynamic defaults
        sink.feed("\u001b]104;256\u0007")
        assertEquals(0xFFABCDEF.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND])
        sink.feed("\u001b]110\u0007\u001b]111\u0007\u001b]112\u0007")
        assertEquals(0xFFEEEEEE.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_FOREGROUND])
        assertEquals(0xFF101010.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_BACKGROUND])
        assertEquals(0xFFFFAA00.toInt(), colors.mCurrentColors[TextStyle.COLOR_INDEX_CURSOR])
    }

    @Test fun osc11BackgroundPaintsBlankCellsAcrossHostThemeSwitchUntilOsc111() {
        val lightHost = HostLook(foreground = "#000000", background = "#ffffff")
        TerminalColors.COLOR_SCHEME.updateWith(terminalColors(ThemeMode.DARK, lightHost))
        val (_, view, sink) = hostView()
        val emu = view.mEmulator

        // Program prints glyph at (0,0) with OSC 10 black text on OSC 11 white background
        sink.feed("\u001b]10;#000000\u0007\u001b]11;#ffffff\u0007X")

        fun renderView(prefill: Int = android.graphics.Color.MAGENTA): Bitmap {
            val bmp = Bitmap.createBitmap(view.width.coerceAtLeast(200), view.height.coerceAtLeast(100), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            // Prefill with a distinct sentinel color so a skipped background fill can never match white or black.
            canvas.drawColor(prefill)
            view.draw(canvas)
            return bmp
        }

        // Blank cell away from cursor and glyph (bottom-right corner) must be painted white (OSC 11)
        val afterOsc11 = renderView()
        val blankX = afterOsc11.width - 10
        val blankY = afterOsc11.height - 10
        assertEquals(0xFFFFFFFF.toInt(), afterOsc11.getPixel(blankX, blankY))

        // Switch host theme to black: retained OSC 11 white background MUST still paint blank cells white
        // and OSC 10 black glyph in cell (0,0) must remain readable (dark pixels drawn over white)
        val blackHost = HostLook(foreground = "#ffffff", background = "#000000")
        TerminalColors.COLOR_SCHEME.updateWith(terminalColors(ThemeMode.DARK, blackHost))
        emu.mColors.applyDefaults()

        val afterBlackHost = renderView()
        assertEquals(0xFFFFFFFF.toInt(), afterBlackHost.getPixel(blankX, blankY))
        val cellW = view.mRenderer.fontWidth.toInt().coerceAtLeast(1)
        val cellH = (view.mRenderer.fontLineSpacing + 8).coerceAtMost(afterBlackHost.height)
        var darkGlyphPixels = 0
        for (y in 0 until cellH) for (x in 0 until cellW) if (isDarkColor(afterBlackHost.getPixel(x, y))) darkGlyphPixels++
        assertTrue("OSC 10 black text must remain readable over retained OSC 11 white bg", darkGlyphPixels > 0)

        // OSC 111 resets background: blank cell now paints the new black host background
        sink.feed("\u001b]111\u0007")
        val afterOsc111 = renderView()
        assertEquals(0xFF000000.toInt(), afterOsc111.getPixel(blankX, blankY))
    }

    @Test fun hiddenPagesRestoreBlinkAndViewResumesBlinkOnReattachWithoutLeakingWhileDetached() {
        val page = PresentationPage("p1", "tok", "notes.md", PageSource.Markdown("/notes.md"))
        val visiblePage = PanePages.Shown(page, null, "pane", null, Presentation.PageState("p1", null, hidden = false))
        val hiddenPage = visiblePage.copy(state = visiblePage.state.copy(hidden = true))

        assertTrue(hasVisiblePage(listOf(visiblePage)))
        assertFalse(shouldBlinkCursor(null, live = true, covered = hasVisiblePage(listOf(visiblePage))))
        assertFalse(hasVisiblePage(listOf(hiddenPage)))
        assertTrue(shouldBlinkCursor(null, live = true, covered = hasVisiblePage(listOf(hiddenPage))))
        assertTrue(hasVisiblePage(listOf(hiddenPage, visiblePage)))
        assertFalse(shouldBlinkCursor(null, live = true, covered = hasVisiblePage(listOf(hiddenPage, visiblePage))))

        val (activity, view, _) = hostView()
        val emu = view.mEmulator
        view.setTerminalCursorBlinkerState(true, true)
        assertTrue(emu.isCursorBlinkingEnabled)
        assertTrue(emu.shouldCursorBeVisible())
        looper.idleFor(Duration.ofMillis(600))
        assertFalse(emu.shouldCursorBeVisible())

        // Detach stops timer; a late callback while detached cannot resurrect it
        activity.setContentView(View(activity))
        looper.idle()
        assertFalse(view.isAttachedToWindow)
        assertFalse(emu.isCursorBlinkingEnabled)
        assertTrue(emu.shouldCursorBeVisible())

        view.setTerminalCursorBlinkerState(true, true)
        assertFalse(emu.isCursorBlinkingEnabled)
        looper.idleFor(Duration.ofMillis(1200))
        assertTrue(emu.shouldCursorBeVisible())

        // Reattaching the same view resumes blinking automatically
        activity.setContentView(view)
        looper.idle()
        assertTrue(view.isAttachedToWindow)
        assertTrue(emu.isCursorBlinkingEnabled)
        looper.idleFor(Duration.ofMillis(600))
        assertFalse(emu.shouldCursorBeVisible())

        // Explicitly disabling while detached keeps timer off on reattach
        activity.setContentView(View(activity))
        looper.idle()
        view.setTerminalCursorBlinkerState(false, false)
        activity.setContentView(view)
        looper.idle()
        assertFalse(emu.isCursorBlinkingEnabled)
    }

    @Test fun oppositeAppAndHostThemesMatchFullTerminalChromeAndRestoreOnExit() {
        assertEquals(false, hostDark(HostLook(background = "#fdf6e3")))
        assertEquals(true, hostDark(HostLook(background = "#002b36")))
        assertNull(hostDark(null))
        assertNull(hostDark(HostLook(foreground = "#ffffff")))
        assertNotEquals(isDarkColor(0xFFFFFFFF.toInt()), isDarkColor(0xFF000000.toInt()))

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var shown by mutableStateOf(true)
        var look by mutableStateOf<HostLook?>(HostLook(background = "#fdf6e3"))
        var chromeSurface = 0
        var chromeBackground = 0

        val composeView = ComposeView(activity).apply {
            setContent {
                AgTheme {
                    val locked = AppLock.locked.value
                    Box(Modifier.fillMaxSize()) {
                        if (shown) {
                            val mode = resolveTheme(Appearance.theme.value, false)
                            TerminalPaneTheme(mode, hostDark(look)) {
                                TerminalChrome(
                                    title = "pane",
                                    phase = PaneController.Phase.Live,
                                    ctrl = false,
                                    onTakeBack = {},
                                    onKey = {},
                                    onCtrl = {},
                                    header = {
                                        chromeSurface = MaterialTheme.colorScheme.surface.toArgb()
                                        chromeBackground = MaterialTheme.colorScheme.background.toArgb()
                                    },
                                ) { Box(it) }
                            }
                        }
                        if (locked) LockScreen(onUnlock = { AppLock.locked.value = false }, onBack = {})
                    }
                }
            }
        }
        fun settle() {
            repeat(3) {
                looper.idleFor(Duration.ofMillis(50))
                composeView.requestLayout()
                composeView.measure(
                    View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                )
                composeView.layout(0, 0, 480, 800)
            }
            looper.idle()
        }
        // Pairing 1: Dark app + Light host -> light chrome (TopAppBar/Scaffold) + dark status/nav icons
        Appearance.theme.value = ThemeMode.DARK
        activity.setContentView(composeView)
        settle()

        val controller = WindowCompat.getInsetsController(activity.window, composeView)
        assertEquals(false, TerminalLook.hostDark)
        assertFalse("TopAppBar surface should be light for light host", isDarkColor(chromeSurface))
        assertFalse("Scaffold background should be light for light host", isDarkColor(chromeBackground))
        assertTrue(controller.isAppearanceLightStatusBars)
        assertTrue(controller.isAppearanceLightNavigationBars)

        // LockScreen over mounted light-host terminal under dark app -> dark lock surface gets light icons
        AppLock.locked.value = true
        settle()
        assertFalse("LockScreen under dark app must use light status bar icons", controller.isAppearanceLightStatusBars)
        assertFalse("LockScreen under dark app must use light nav bar icons", controller.isAppearanceLightNavigationBars)

        // Unlock -> restores light-host terminal system bar contrast
        AppLock.locked.value = false
        settle()
        assertEquals(false, TerminalLook.hostDark)
        assertTrue("Unlocking over light host must restore dark status bar icons", controller.isAppearanceLightStatusBars)
        assertTrue("Unlocking over light host must restore dark nav bar icons", controller.isAppearanceLightNavigationBars)

        // Exit restores dark app system bars
        shown = false
        settle()
        assertNull(TerminalLook.hostDark)
        assertFalse(controller.isAppearanceLightStatusBars)
        assertFalse(controller.isAppearanceLightNavigationBars)

        // Pairing 2: Light app + Dark host -> dark chrome (TopAppBar/Scaffold) + light status/nav icons
        Appearance.theme.value = ThemeMode.LIGHT
        look = HostLook(background = "#002b36")
        shown = true
        settle()

        assertEquals(true, TerminalLook.hostDark)
        assertTrue("TopAppBar surface should be dark for dark host", isDarkColor(chromeSurface))
        assertTrue("Scaffold background should be dark for dark host", isDarkColor(chromeBackground))
        assertFalse(controller.isAppearanceLightStatusBars)
        assertFalse(controller.isAppearanceLightNavigationBars)

        // Exit restores light app system bars
        shown = false
        settle()
        assertNull(TerminalLook.hostDark)
        assertTrue(controller.isAppearanceLightStatusBars)
        assertTrue(controller.isAppearanceLightNavigationBars)
    }
}
