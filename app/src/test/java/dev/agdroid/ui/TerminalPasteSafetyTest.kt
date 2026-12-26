package dev.agdroid.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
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
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.viewinterop.AndroidView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.terminal.RemotePty
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import androidx.compose.ui.test.down
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.up
import dev.agdroid.core.ComposeDrafts
import dev.agdroid.core.CatalogEndpoint
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.ComposeSend
import dev.agdroid.ssh.FakeMac
import dev.agdroid.ssh.HostCheck
import dev.agdroid.ssh.HostConnection
import dev.agdroid.ssh.PaneController
import dev.agdroid.ssh.PresentStream
import dev.agdroid.ssh.ecKeyPair
import dev.agdroid.ssh.ecOpenSsh
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Безопасность вставки, отправки из «Текста», залипания Ctrl, средней кнопки мыши, скрытия страниц,
 * VT-ответов эмулятора, поколения лидерства и торможения инерционной прокрутки.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ru-w400dp-h800dp-mdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class TerminalPasteSafetyTest {
    @get:Rule val rule = createComposeRule()

    private fun recordingSession(
        writes: MutableList<String>,
        accepts: () -> Boolean = { true },
        onPaste: () -> Unit = {},
    ): TerminalSession {
        val pty = object : RemotePty {
            override fun start(columns: Int, rows: Int, sink: RemotePty.Sink) {}
            override fun write(data: ByteArray, offset: Int, count: Int) {
                writeAccepted(data, offset, count)
            }
            override fun writeAccepted(data: ByteArray, offset: Int, count: Int): Boolean {
                if (!accepts() || count <= 0) return false
                writes += String(data, offset, count, Charsets.UTF_8)
                return true
            }
            override fun resize(columns: Int, rows: Int) {}
            override fun close() {}
        }
        val client = Proxy.newProxyInstance(TerminalSessionClient::class.java.classLoader, arrayOf(TerminalSessionClient::class.java)) { _, m, args ->
            if (m.name == "onPasteTextFromClipboard") { onPaste(); return@newProxyInstance null }
            when (m.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Float.TYPE -> args!![0]
                else -> null
            }
        } as TerminalSessionClient
        return TerminalSession(pty, 500, client).apply {
            initializeEmulator(80, 24, 10, 20)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> stub(type: Class<T>): T = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, args ->
        when (m.returnType) {
            java.lang.Boolean.TYPE -> false
            java.lang.Float.TYPE -> args!![0]
            else -> null
        }
    } as T

    private fun feed(session: TerminalSession, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        session.emulator.append(bytes, bytes.size)
    }

    private fun mouseEvent(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float, buttonState: Int): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
        })
        return MotionEvent.obtain(downTime, eventTime, action, 1, props, coords, 0, buttonState, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
    }

    @Test fun multilineAndEmptyPasteSafetyWhenBracketedPasteOffAndOn() {
        val writes = mutableListOf<String>()
        val session = recordingSession(writes)
        val em = session.emulator

        // DEC 2004 выключен: все переводы строк, включая U+000B/U+000C, отклоняются с 0 байтов
        for (text in listOf("a\nb", "a\rb", "a\r\nb", "a\u000Bb", "a\u000Cb", "a\u0085b", "a\u2028b", "a\u2029b")) {
            assertEquals("expected REFUSED for ${text.map { it.code }}", TerminalEmulator.PasteResult.REFUSED, em.pasteWithResult(text))
            assertFalse(em.paste(text))
        }
        assertEquals(emptyList<String>(), writes)

        // текст, пустой после фильтрации ESC/C1, отклоняется и не считается SENT
        assertEquals(TerminalEmulator.PasteResult.REJECTED, em.pasteWithResult("\u001b"))
        assertEquals(TerminalEmulator.PasteResult.REJECTED, em.pasteWithResult("\u0080"))
        assertEquals(emptyList<String>(), writes)

        // однострочная вставка проходит и без DEC 2004
        assertEquals(TerminalEmulator.PasteResult.SENT, em.pasteWithResult("echo ok"))
        assertEquals(listOf("echo ok"), writes)
        writes.clear()

        // DEC 2004 включён: многострочный текст уходит в скобках одной записью; пустой после фильтрации — всё равно REJECTED
        feed(session, "\u001b[?2004h")
        assertEquals(TerminalEmulator.PasteResult.REJECTED, em.pasteWithResult("\u001b"))
        assertEquals(emptyList<String>(), writes)
        assertEquals(TerminalEmulator.PasteResult.SENT, em.pasteWithResult("echo one\necho two\r\necho three"))
        assertEquals(listOf("\u001b[200~echo one\recho two\recho three\u001b[201~"), writes)
        writes.clear()

        // DEC 2004 снова выключен — отказ возвращается
        feed(session, "\u001b[?2004l")
        assertEquals(TerminalEmulator.PasteResult.REFUSED, em.pasteWithResult("a\u000Cb"))
        assertEquals(emptyList<String>(), writes)
    }

    @Test fun productionInputControllerPreservesDraftOnEmptyOrControllerRejectionAndGuardsReturnByGeneration() {
        val writes = mutableListOf<String>()
        var ptyAccepts = true
        val session = recordingSession(writes, accepts = { ptyAccepts })
        var open by mutableStateOf(true)
        var covered by mutableStateOf(false)
        var inputGen by mutableLongStateOf(1L)
        val compose = ComposeState()
        lateinit var input: TerminalInputController

        rule.setContent {
            val scope = rememberCoroutineScope()
            val openRef = rememberUpdatedState(open && !covered)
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
                )
            }
            LaunchedEffect(openRef.value, inputGen) { input.sync(openRef.value, inputGen) }
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome(
                    "t", PaneController.Phase.Live, ctrl = input.ctrl,
                    onTakeBack = {}, onKey = {}, onCtrl = input::toggleCtrl,
                    presenceOk = open, covered = covered, inputGeneration = inputGen,
                    sending = input.sending, composeManaged = true,
                    pasteRefused = input.pasteRefused, onDismissPasteRefused = input::dismissPasteRefused,
                    compose = compose,
                    onCompose = input::composeSubmit,
                ) { androidx.compose.foundation.layout.Box(it) }
            }
        }

        // 1. Пустой после фильтрации черновик (только ESC): 0 байтов, Enter не запланирован, черновик сохранён
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").performTextInput("\u001b")
        rule.onNodeWithTag("compose-send").performClick()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertEquals(emptyList<String>(), writes)
        assertEquals("\u001b", compose.text)
        assertFalse(input.sending)
        rule.onNodeWithTag("compose-panel").assertExists()

        // 2. Отказ на границе контроллера (UI ещё считает ввод открытым, но pty отверг запись): 0 байтов, черновик цел
        ptyAccepts = false
        compose.text = "deploy"
        rule.waitForIdle()
        rule.onNodeWithTag("compose-send").performClick()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertEquals(emptyList<String>(), writes)
        assertEquals("deploy", compose.text)
        assertFalse(input.sending)
        rule.onNodeWithTag("compose-panel").assertExists()

        // 3. Многострочный отказ при выключенном DEC 2004: 0 байтов, черновик цел, показана причина
        ptyAccepts = true
        compose.text = "rm -rf /tmp/a\nls"
        rule.waitForIdle()
        rule.onNodeWithTag("compose-send").performClick()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertEquals(emptyList<String>(), writes)
        assertEquals("rm -rf /tmp/a\nls", compose.text)
        rule.onNodeWithTag("compose-reason").assertExists()

        // 4. DEC 2004 включён, вставка ушла, но поколение лидерства сдвинулось до Enter (Live -> Live): Enter не уходит
        feed(session, "\u001b[?2004h")
        rule.onNodeWithTag("compose-send").performClick()
        assertEquals(listOf("\u001b[200~rm -rf /tmp/a\rls\u001b[201~"), writes)
        assertTrue(input.sending)
        inputGen = 2L
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertEquals(listOf("\u001b[200~rm -rf /tmp/a\rls\u001b[201~"), writes)
        assertFalse(input.sending)

        // 5. Свежая отправка в новом поколении проходит с Enter
        writes.clear()
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").performTextInput("pwd")
        rule.onNodeWithTag("compose-send").performClick()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertEquals(listOf("\u001b[200~pwd\u001b[201~", "\r"), writes)
        rule.onNodeWithTag("compose-panel").assertDoesNotExist()
    }

    @Test fun middleMousePasteFiresOnceClearsCtrlAndShowsRefusalAlert() {
        val writes = mutableListOf<String>()
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        fun readClip() = ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
        val pasteAction = arrayOf<() -> Unit>({})
        val session = recordingSession(writes, onPaste = { pasteAction[0]() })
        lateinit var tv: TerminalView
        lateinit var input: TerminalInputController

        rule.setContent {
            val scope = rememberCoroutineScope()
            input = remember {
                TerminalInputController(
                    session = session,
                    inputOpen = { true },
                    inputGeneration = { 1L },
                    writeReturn = { session.writeAccepted("\r".toByteArray(), 0, 1) },
                    later = { ms, action -> val job = scope.launch { delay(ms); action() }; { job.cancel() } },
                )
            }
            pasteAction[0] = { input.pasteClipboard(::readClip) }
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome(
                    "t", PaneController.Phase.Live, ctrl = input.ctrl,
                    onTakeBack = {}, onCtrl = input::toggleCtrl,
                    pasteRefused = input.pasteRefused, onDismissPasteRefused = input::dismissPasteRefused,
                    onPaste = { input.pasteClipboard(::readClip) },
                    onKey = { key -> input.pressKey(key, tv) },
                ) { modifier ->
                    AndroidView(modifier = modifier, factory = { c ->
                        TerminalView(c, null).apply {
                            tv = this
                            setTextSize(20)
                            setTerminalViewClient(stub(TerminalViewClient::class.java))
                            attachSession(session)
                        }
                    })
                }
            }
        }
        rule.waitForIdle()

        // Ctrl + Влево -> \033[1;5D и сброс Ctrl; следующее Влево -> обычное \033[D; Ctrl + Esc сбрасывает Ctrl
        rule.onNodeWithText("Ctrl").performClick()
        assertTrue(input.ctrl)
        rule.onNodeWithContentDescription("Влево").performClick()
        assertFalse(input.ctrl)
        rule.onNodeWithContentDescription("Влево").performClick()
        assertEquals(listOf("\u001b[1;5D", "\u001b[D"), writes)

        writes.clear()
        rule.onNodeWithText("Ctrl").performClick()
        rule.onNodeWithText("Esc").performClick()
        assertFalse(input.ctrl)
        assertEquals(listOf("\u001b"), writes)

        // Средняя кнопка мыши (press -> move -> move -> release) при включённом mouse tracking вставляет ровно один раз
        writes.clear()
        feed(session, "\u001b[?1000h")
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("t", "once"))
        val t0 = SystemClock.uptimeMillis()
        rule.runOnUiThread {
            tv.dispatchTouchEvent(mouseEvent(t0, t0, MotionEvent.ACTION_DOWN, 50f, 50f, MotionEvent.BUTTON_TERTIARY))
            tv.dispatchTouchEvent(mouseEvent(t0, t0 + 10, MotionEvent.ACTION_MOVE, 60f, 60f, MotionEvent.BUTTON_TERTIARY))
            tv.dispatchTouchEvent(mouseEvent(t0, t0 + 20, MotionEvent.ACTION_MOVE, 70f, 70f, MotionEvent.BUTTON_TERTIARY))
            tv.dispatchTouchEvent(mouseEvent(t0, t0 + 30, MotionEvent.ACTION_UP, 70f, 70f, 0))
        }
        rule.waitForIdle()
        assertEquals(listOf("once"), writes)

        // Средняя кнопка мыши с залипшим Ctrl и многострочным буфером: Ctrl сброшен, 0 байтов, показан диалог отказа
        writes.clear()
        ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("t", "line1\nline2"))
        rule.onNodeWithText("Ctrl").performClick()
        assertTrue(input.ctrl)
        val t1 = t0 + 100
        rule.runOnUiThread {
            tv.dispatchTouchEvent(mouseEvent(t1, t1, MotionEvent.ACTION_DOWN, 50f, 50f, MotionEvent.BUTTON_TERTIARY))
            tv.dispatchTouchEvent(mouseEvent(t1, t1 + 20, MotionEvent.ACTION_UP, 50f, 50f, 0))
        }
        rule.waitForIdle()
        assertFalse(input.ctrl)
        assertEquals(emptyList<String>(), writes)
        rule.onNodeWithTag("paste-refused-dialog").assertExists()
        rule.onNodeWithTag("paste-refused-ok").performClick()
        rule.onNodeWithTag("paste-refused-dialog").assertDoesNotExist()
    }

    /**
     * Настоящий `TerminalScreen` против `FakeMac` + `PaneController` + `PresentStream`:
     * - две страницы → скрытие первой (ввод всё ещё закрыт) → скрытие последней (ввод вернулся!) → показ снова (закрыт) → вопрос поверх скрытых (закрыт);
     * - VT-запрос статуса `\033[5n` под видимой страницей отвечает `\033[0n` маку (и не шлёт typed), а клавиша пользователя не уходит;
     * - повторный `leader` большей generation без промежуточного `follower` отменяет отложенный Enter, следующая отправка проходит.
     */
    @Test fun realTerminalScreenPageVisibilityProtocolRepliesAndLeadRegain() {
        val mac = FakeMac()
        val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
        val paneId = "11111111-1111-1111-1111-111111111111"
        val pane = CatalogPane(paneId, "agterm-11111111111111111111111111111111", CatalogEndpoint("/zmx", "/tmp"))
        val connect = { HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }
        val controller = PaneController(connect, pane, agent = false, redrawDelayMs = 60_000, presenceEveryMs = 500, backoffMs = { 50 })
        val stream = PresentStream(connect, "S", paneId, backoffMs = { 50 })
        var rev = 10
        fun present(kind: String, body: String) {
            mac.presentOut!!("""{"gen":7,"kind":"$kind","rev":${rev++},$body}""")
        }
        fun drainInput(): String = buildString {
            while (true) {
                val b = mac.attachInput.poll() ?: break
                append(b.toChar())
            }
        }
        fun awaitInput(expected: String) {
            val got = StringBuilder()
            val end = System.currentTimeMillis() + 5000
            while (got.length < expected.length && System.currentTimeMillis() < end) {
                val b = mac.attachInput.poll(50, TimeUnit.MILLISECONDS)
                if (b != null) got.append(b.toChar())
            }
            assertEquals(expected, got.toString())
        }
        fun waitMain(timeoutMs: Long = 5000, check: () -> Boolean) {
            val end = System.currentTimeMillis() + timeoutMs
            while (!check() && System.currentTimeMillis() < end) {
                shadowOf(Looper.getMainLooper()).idle()
                rule.waitForIdle()
                Thread.sleep(20)
            }
            assertTrue("timed out waiting for condition", check())
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }

        try {
            rule.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    TerminalScreen("live", controller, stream = stream)
                }
            }
            waitMain { controller.state.value == PaneController.Phase.Live && controller.presence.value && stream.link.value == PresentStream.Link.LIVE }
            rule.onNodeWithText("Esc").assertIsEnabled()

            // Открываем две страницы поверх терминала
            val pageA = "6AC1F12D-6865-4A48-9E7D-51A055FFBBC1"
            val pageB = "6AC1F12D-6865-4A48-9E7D-51A055FFBBC2"
            present("page.request", """"page":{"page":"$pageA","offer":1,"token":"T1","identity":"one.example","javascript":false,"navigation":false,"pane":"$paneId","source":{"url":{"_0":"https://one.example/"}}}""")
            present("page.request", """"page":{"page":"$pageB","offer":2,"token":"T2","identity":"two.example","javascript":false,"navigation":false,"source":{"url":{"_0":"https://two.example/"}}}""")
            waitMain { stream.pages.shown.value.size == 2 }
            rule.onNodeWithText("Esc").assertIsNotEnabled()
            assertTrue(controller.covered)

            // Под видимой страницей VT-запрос статуса (\033[5n) отвечает \033[0n, а пользовательская запись блокируется
            drainInput()
            while (mac.presentReceived.poll() != null) {}
            assertFalse(controller.writeAccepted("u".toByteArray(), 0, 1))
            mac.attachWrite!!("\u001b[5n".toByteArray())
            waitMain {
                shadowOf(Looper.getMainLooper()).idle()
                mac.attachInput.size >= 4
            }
            assertEquals("\u001b[0n", drainInput())
            // дренируем pane-writer, затем ждём ack в PresentStream — проверяем все кадры до ack на отсутствие status.clear
            val writerDrained = java.util.concurrent.CountDownLatch(1)
            controller.submitWriterBarrier { writerDrained.countDown() }
            assertTrue(writerDrained.await(3, TimeUnit.SECONDS))
            present("page.command", """"page":{"page":"$pageB","seq":99,"action":"resize"}""")
            val seenPresent = mutableListOf<String>()
            waitMain {
                while (true) {
                    val f = mac.presentReceived.poll() ?: break
                    seenPresent += f
                }
                seenPresent.any { it.contains("\"appliedSeq\":99") }
            }
            assertTrue("VT reply must not send status.clear: $seenPresent", seenPresent.none { it.contains("status.clear") })

            // Скрываем верхнюю страницу (B): страница A всё ещё видна -> терминал по-прежнему заблокирован
            present("page.command", """"page":{"page":"$pageB","seq":1,"action":"hide"}""")
            waitMain { stream.pages.shown.value.first { it.page.page == pageB }.state.hidden }
            rule.onNodeWithText("Esc").assertIsNotEnabled()
            assertTrue(controller.covered)
            assertFalse(controller.writeAccepted("x".toByteArray(), 0, 1))

            // Скрываем последнюю видимую страницу (A): терминал виден и снова принимает ввод
            present("page.command", """"page":{"page":"$pageA","seq":2,"action":"hide"}""")
            waitMain { stream.pages.shown.value.all { it.state.hidden } }
            rule.onNodeWithText("Esc").assertIsEnabled()
            assertFalse(controller.covered)
            rule.onNodeWithText("Tab").performClick()
            awaitInput("\t")

            // Показ страницы снова блокирует ввод
            present("page.command", """"page":{"page":"$pageA","seq":3,"action":"show"}""")
            waitMain { !stream.pages.shown.value.first { it.page.page == pageA }.state.hidden }
            rule.onNodeWithText("Esc").assertIsNotEnabled()
            assertTrue(controller.covered)

            // Скрываем обратно, затем поверх всех скрытых страниц приходит вопрос -> ввод снова заблокирован
            present("page.command", """"page":{"page":"$pageA","seq":4,"action":"hide"}""")
            waitMain { stream.pages.shown.value.all { it.state.hidden } }
            rule.onNodeWithText("Esc").assertIsEnabled()
            present("ask.request", """"ask":{"id":"A1","owner":7,"offer":3,"title":"Подтвердить?","buttons":[{"id":"ok","label":"Да"}],"defaultID":"ok","pane":"$paneId"}""")
            waitMain { stream.ask.value != null }
            assertTrue(controller.covered)
            rule.onNodeWithText("Esc").assertIsNotEnabled()

            // Снимаем вопрос -> ввод снова открыт; проверяем отмену отложенного Enter при Live -> Live leader большей generation
            present("ask.dismiss", """"ask":{"id":"A1","owner":7}""")
            waitMain { stream.ask.value == null }
            rule.onNodeWithText("Esc").assertIsEnabled()

            drainInput()
            rule.onNodeWithContentDescription("Текст").performClick()
            rule.onNodeWithTag("compose-field").performTextInput("first")
            rule.onNodeWithTag("compose-send").performClick()
            awaitInput("first")
            val genBefore = controller.inputGeneration.value
            val nonce = mac.attachNonce!!
            mac.attachWrite!!("\u001b]2;zmx-role;$nonce:leader:42\u001b\\".toByteArray())
            waitMain { controller.inputGeneration.value > genBefore }
            assertEquals(PaneController.Phase.Live, controller.state.value)
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            rule.waitForIdle()
            assertEquals(null, mac.attachInput.poll(150, TimeUnit.MILLISECONDS))

            // Новая отправка после смены поколения доставляет текст и Enter (GAP_MS начинается после записи/flush)
            rule.onNodeWithContentDescription("Текст").performClick()
            rule.onNodeWithTag("compose-field").performTextInput("second")
            rule.onNodeWithTag("compose-send").performClick()
            awaitInput("second")
            waitMain { true } // пропускаем callback WRITTEN в главный Looper
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            rule.waitForIdle()
            awaitInput("\r")

            // Удерживаемая стрелка останавливается сразу при смене поколения (даже ДО следующего кадра Compose!)
            drainInput()
            rule.mainClock.autoAdvance = false
            rule.onNodeWithContentDescription("Вверх").performTouchInput { down(center) }
            rule.mainClock.advanceTimeBy(520)
            val beforeDone = java.util.concurrent.CountDownLatch(1)
            controller.submitWriterBarrier { beforeDone.countDown() }
            assertTrue(beforeDone.await(3, TimeUnit.SECONDS))
            awaitInput("\u001b[A\u001b[A\u001b[A")
            drainInput()
            val genArrow = controller.inputGeneration.value
            mac.attachWrite!!("\u001b]2;zmx-role;$nonce:leader:55\u001b\\".toByteArray())
            val endArrow = System.currentTimeMillis() + 5000
            while (controller.inputGeneration.value <= genArrow && System.currentTimeMillis() < endArrow) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            assertTrue(controller.inputGeneration.value > genArrow)
            // НЕ вызываем advanceTimeByFrame() — таймер повтора срабатывает до рекомпозиции и всё равно шлёт 0 байтов
            rule.mainClock.advanceTimeBy(500)
            val afterDone = java.util.concurrent.CountDownLatch(1)
            controller.submitWriterBarrier { afterDone.countDown() }
            assertTrue(afterDone.await(3, TimeUnit.SECONDS))
            assertEquals(null, mac.attachInput.poll(150, TimeUnit.MILLISECONDS))
            rule.onNodeWithContentDescription("Вверх").performTouchInput { up() }
            rule.mainClock.autoAdvance = true
        } finally {
            stream.close()
            controller.close()
            runBlocking { withTimeout(3000) { mac.close() } }
        }
    }

    /**
     * Барьер в writer для Send и Insert на настоящем `TerminalScreen`:
     * - pre-I/O отказ (перекрытие/смена поколения, пока writer заблокирован) сохраняет черновик и шлёт 0 байтов;
     * - после открытия ввода свежая отправка уходит ровно один раз;
     * - пауза GAP_MS для Send отсчитывается только ПОСЛЕ локальной записи/flush вставки.
     */
    @Test fun queuedSendAndInsertPreserveDraftOnWriterDiscardAndDelayGapUntilFlush() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mac = FakeMac()
        val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
        val paneId = "11111111-1111-1111-1111-111111111111"
        val pane = CatalogPane(paneId, "agterm-11111111111111111111111111111111", CatalogEndpoint("/zmx", "/tmp"))
        val connect = { HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }
        val controller = PaneController(connect, pane, agent = false, redrawDelayMs = 60_000, presenceEveryMs = 500, backoffMs = { 50 })
        val drafts = ComposeDrafts()
        fun awaitInput(expected: String) {
            val got = StringBuilder()
            val end = System.currentTimeMillis() + 5000
            while (got.length < expected.length && System.currentTimeMillis() < end) {
                val b = mac.attachInput.poll(50, TimeUnit.MILLISECONDS)
                if (b != null) got.append(b.toChar())
            }
            assertEquals(expected, got.toString())
        }
        fun waitMain(timeoutMs: Long = 5000, check: () -> Boolean) {
            val end = System.currentTimeMillis() + timeoutMs
            while (!check() && System.currentTimeMillis() < end) {
                shadowOf(Looper.getMainLooper()).idle()
                rule.waitForIdle()
                Thread.sleep(20)
            }
            assertTrue("timed out waiting for condition", check())
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }
        fun blockWriter(): java.util.concurrent.CountDownLatch {
            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            controller.submitWriterBarrier { entered.countDown(); release.await(5, TimeUnit.SECONDS) }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            return release
        }
        fun drainWriter() {
            val done = java.util.concurrent.CountDownLatch(1)
            controller.submitWriterBarrier { done.countDown() }
            assertTrue(done.await(3, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
        }

        try {
            ComposePrefs.setSends(ctx, true)
            rule.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    TerminalScreen("live", controller, drafts = drafts, draftPane = paneId, draftSession = "S")
                }
            }
            waitMain { controller.state.value == PaneController.Phase.Live && controller.presence.value && controller.sessionReady.value }

            // 1. Send с заблокированным writer -> смена поколения -> writer отбрасывает: 0 байтов, черновик цел
            val release1 = blockWriter()
            rule.onNodeWithContentDescription("Текст").performClick()
            rule.onNodeWithTag("compose-field").performTextInput("keep-send")
            rule.onNodeWithTag("compose-send").performClick()
            rule.onNodeWithTag("compose-send").assertIsNotEnabled()
            assertEquals("keep-send", drafts.text(paneId))
            val gen1 = controller.inputGeneration.value
            val nonce = mac.attachNonce!!
            mac.attachWrite!!("\u001b]2;zmx-role;$nonce:leader:10\u001b\\".toByteArray())
            waitMain { controller.inputGeneration.value > gen1 }
            release1.countDown()
            drainWriter()
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            rule.waitForIdle()
            assertEquals(null, mac.attachInput.poll(150, TimeUnit.MILLISECONDS))
            assertEquals("keep-send", drafts.text(paneId))
            rule.onNodeWithTag("compose-send").assertIsEnabled()

            // 2. Та же отправка с заблокированным writer дольше GAP_MS, но без инвалидации:
            // после разблокировки вставка всё равно получает полные GAP_MS перед Enter
            val release2 = blockWriter()
            rule.onNodeWithTag("compose-send").performClick()
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 200)
            rule.waitForIdle()
            assertEquals(null, mac.attachInput.poll(50, TimeUnit.MILLISECONDS))
            release2.countDown()
            awaitInput("keep-send")
            drainWriter()
            // сразу после записи/flush Enter ещё не ушёл
            assertEquals(null, mac.attachInput.poll(100, TimeUnit.MILLISECONDS))
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS - 50)
            rule.waitForIdle()
            assertEquals(null, mac.attachInput.poll(50, TimeUnit.MILLISECONDS))
            rule.mainClock.advanceTimeBy(100)
            rule.waitForIdle()
            awaitInput("\r")
            assertEquals(null, drafts.text(paneId))

            // 3. Insert с заблокированным writer -> cover/смена поколения -> writer отбрасывает: 0 байтов, черновик цел
            ComposePrefs.setSends(ctx, false)
            // перерисовываем экран, чтобы подхватить режим Insert
            controller.covered = true
            waitMain { true }
            controller.covered = false
            waitMain { true }

            val release3 = blockWriter()
            rule.onNodeWithContentDescription("Текст").performClick()
            rule.onNodeWithTag("compose-field").performTextInput("keep-insert")
            rule.onNodeWithTag("compose-send").performClick()
            assertEquals("keep-insert", drafts.text(paneId))
            controller.covered = true
            release3.countDown()
            drainWriter()
            assertEquals(null, mac.attachInput.poll(150, TimeUnit.MILLISECONDS))
            assertEquals("keep-insert", drafts.text(paneId))

            // после снятия перекрытия свежий Insert уходит ровно один раз без Enter
            controller.covered = false
            waitMain { true }
            rule.onNodeWithTag("compose-send").performClick()
            awaitInput("keep-insert")
            drainWriter()
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            rule.waitForIdle()
            assertEquals(null, mac.attachInput.poll(150, TimeUnit.MILLISECONDS))
            assertEquals(null, drafts.text(paneId))

            // 4. Зависший writer во время Send не запирает пользователя: «Скрыть» закрывает панель, а поздний WRITTEN не шлёт Enter
            ComposePrefs.setSends(ctx, true)
            controller.covered = true
            waitMain { true }
            controller.covered = false
            waitMain { true }
            val release4 = blockWriter()
            rule.onNodeWithContentDescription("Текст").performClick()
            rule.onNodeWithTag("compose-field").performTextInput("exit-while-queued")
            rule.onNodeWithTag("compose-send").performClick()
            rule.onNodeWithTag("compose-send").assertIsNotEnabled()
            rule.onNodeWithTag("compose-reason").assertExists()
            rule.onNodeWithTag("compose-cancel").assertIsEnabled()
            rule.onNodeWithTag("compose-cancel").performClick()
            rule.onNodeWithTag("compose-panel").assertDoesNotExist()
            // writer дописал позже — вставка ушла, но поздний автоматический Enter подавлен, черновик очищен
            release4.countDown()
            awaitInput("exit-while-queued")
            drainWriter()
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            rule.waitForIdle()
            assertEquals(null, mac.attachInput.poll(150, TimeUnit.MILLISECONDS))
            assertEquals(null, drafts.text(paneId))
        } finally {
            ComposePrefs.setSends(ctx, true)
            controller.close()
            runBlocking { withTimeout(3000) { mac.close() } }
        }
    }

    /**
     * Закрытый stdin (FAILED write/flush) через настоящий `TerminalInputController` + `ComposeState` + `ComposeDrafts`:
     * для Send и Insert черновик остаётся восстановимым, показывается предупреждение, Enter и автоповтор не уходят.
     */
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun failedWritePreservesDraftShowsUncertainDeliveryAndNeverAutoRetries() {
        val mac = FakeMac()
        val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
        val paneId = "11111111-1111-1111-1111-111111111111"
        val pane = CatalogPane(paneId, "agterm-11111111111111111111111111111111", CatalogEndpoint("/zmx", "/tmp"))
        val connect = { HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }
        val controller = PaneController(connect, pane, agent = false, redrawDelayMs = 60_000, presenceEveryMs = 500, backoffMs = { 50 })
        val drafts = ComposeDrafts()
        val compose = ComposeState(drafts = drafts, pane = paneId, session = "S")
        val typedEvents = java.util.concurrent.CopyOnWriteArrayList<String>()
        controller.onTyped = { typedEvents += String(it) }
        val session = TerminalSession(controller, 500, stub(TerminalSessionClient::class.java)).also { s ->
            s.setRoleListener { controller.onRoleReport(it) }
            s.initializeEmulator(80, 24, 10, 20)
        }
        lateinit var input: TerminalInputController
        var composeSends by mutableStateOf(true)

        try {
            val endLive = System.currentTimeMillis() + 5000
            while ((controller.state.value != PaneController.Phase.Live || !controller.presence.value || !controller.sessionReady.value) && System.currentTimeMillis() < endLive) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            assertTrue(controller.state.value == PaneController.Phase.Live && controller.presence.value && controller.sessionReady.value)

            rule.setContent {
                val scope = rememberCoroutineScope()
                val mainHandler = remember { android.os.Handler(Looper.getMainLooper()) }
                input = remember {
                    TerminalInputController(
                        session = session,
                        inputOpen = { controller.state.value == PaneController.Phase.Live && controller.presence.value && controller.sessionReady.value && !controller.covered },
                        inputGeneration = { controller.inputGeneration.value },
                        writeReturn = { gen -> controller.writeIfGeneration(gen, "\r".toByteArray()) },
                        later = { ms, action -> val job = scope.launch { delay(ms); action() }; { job.cancel() } },
                        compose = compose,
                        onMain = { r -> if (Looper.myLooper() == Looper.getMainLooper()) r() else mainHandler.post(r) },
                    )
                }
                MaterialTheme(colorScheme = darkColorScheme()) {
                    TerminalChrome(
                        "fail-test", PaneController.Phase.Live, ctrl = input.ctrl,
                        onTakeBack = {}, onKey = {}, onCtrl = input::toggleCtrl,
                        compose = compose, composeSends = composeSends,
                        sending = input.sending, composeManaged = true,
                        onCompose = input::composeSubmit,
                    ) { androidx.compose.foundation.layout.Box(it) }
                }
            }

            fun runFailedSubmit(sendsMode: Boolean, draftText: String) {
                composeSends = sendsMode
                rule.waitForIdle()
                val entered = java.util.concurrent.CountDownLatch(1)
                val release = java.util.concurrent.CountDownLatch(1)
                controller.submitWriterBarrier { entered.countDown(); release.await(5, TimeUnit.SECONDS) }
                assertTrue(entered.await(3, TimeUnit.SECONDS))

                if (!compose.open) rule.onNodeWithContentDescription("Текст").performClick()
                if (compose.text.isEmpty()) rule.onNodeWithTag("compose-field").performTextInput(draftText)
                else rule.onNodeWithTag("compose-field").performTextReplacement(draftText)
                rule.waitForIdle()
                rule.onNodeWithTag("compose-field").assertTextEquals(draftText)
                rule.onNodeWithTag("compose-send").performClick()
                runCatching { controller.currentSessionForTest!!.stdin.close() }
                release.countDown()
                val done = java.util.concurrent.CountDownLatch(1)
                controller.submitWriterBarrier { done.countDown() }
                assertTrue(done.await(3, TimeUnit.SECONDS))
                shadowOf(Looper.getMainLooper()).idle()
                rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
                rule.waitForIdle()

                // черновик и видимое поле ввода сохранены, статус UNCERTAIN записан в ComposeDrafts, Enter и onTyped не ушли
                rule.onNodeWithTag("compose-field").assertTextEquals(draftText)
                assertEquals(draftText, compose.text)
                assertEquals(draftText, drafts.text(paneId))
                assertEquals(ComposeDrafts.Delivery.UNCERTAIN, drafts.delivery(paneId))
                assertTrue(compose.deliveryUncertain)
                assertFalse(compose.locked)
                rule.onNodeWithTag("compose-reason").assertExists()
                assertTrue("failed write must not report onTyped", typedEvents.isEmpty())
                assertEquals(null, mac.attachInput.poll(150, TimeUnit.MILLISECONDS))
            }

            runFailedSubmit(sendsMode = true, draftText = "never-lose-send")
            runFailedSubmit(sendsMode = false, draftText = "never-lose-insert")

            // перемещение каретки / выделение в поле не меняет текст -> не создаёт новую ревизию и не сбрасывает UNCERTAIN
            val revBeforeSelect = drafts.revision(paneId)
            rule.onNodeWithTag("compose-field").performTextInputSelection(androidx.compose.ui.text.TextRange(0, 5))
            rule.waitForIdle()
            assertEquals(revBeforeSelect, drafts.revision(paneId))
            assertEquals(ComposeDrafts.Delivery.UNCERTAIN, drafts.delivery(paneId))
            assertTrue(compose.deliveryUncertain)
            rule.onNodeWithTag("compose-reason").assertExists()
            val recreated = ComposeState(drafts = drafts, pane = paneId, session = "S")
            assertEquals(revBeforeSelect, recreated.revision)
            assertTrue(recreated.deliveryUncertain)

            // реальная правка текста создаёт новую IDLE-ревизию и снимает предупреждение
            rule.onNodeWithTag("compose-field").performTextReplacement("edited-after-fail")
            rule.waitForIdle()
            assertTrue(drafts.revision(paneId) > revBeforeSelect)
            assertEquals(ComposeDrafts.Delivery.IDLE, drafts.delivery(paneId))
            assertFalse(compose.deliveryUncertain)
            rule.onNodeWithTag("compose-reason").assertDoesNotExist()
            rule.onNodeWithTag("compose-field").assertTextEquals("edited-after-fail")
        } finally {
            controller.close()
            runBlocking { withTimeout(3000) { mac.close() } }
        }
    }

    /**
     * Прямая отправка повтора стрелки со старым поколением нажатия после Live -> Live смены лидера (без ожидания кадров):
     * и `TerminalInputController.pressKey`, и `PaneController.writeIfGeneration` шлют 0 байтов, а свежее поколение работает.
     */
    @Test fun directStaleGenerationKeyDispatchEmitsZeroBytesAndFreshGenerationWrites() {
        val mac = FakeMac()
        val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
        val paneId = "11111111-1111-1111-1111-111111111111"
        val pane = CatalogPane(paneId, "agterm-11111111111111111111111111111111", CatalogEndpoint("/zmx", "/tmp"))
        val connect = { HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }
        val controller = PaneController(connect, pane, agent = false, redrawDelayMs = 60_000, presenceEveryMs = 500, backoffMs = { 50 })
        val session = TerminalSession(controller, 500, stub(TerminalSessionClient::class.java)).also { s ->
            s.setRoleListener { controller.onRoleReport(it) }
            s.initializeEmulator(80, 24, 10, 20)
        }
        try {
            val endLive = System.currentTimeMillis() + 5000
            while ((controller.state.value != PaneController.Phase.Live || !controller.presence.value || !controller.sessionReady.value) && System.currentTimeMillis() < endLive) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            assertTrue(controller.state.value == PaneController.Phase.Live && controller.presence.value && controller.sessionReady.value)

            val input = TerminalInputController(
                session = session,
                inputOpen = { controller.state.value == PaneController.Phase.Live && controller.presence.value && controller.sessionReady.value && !controller.covered },
                inputGeneration = { controller.inputGeneration.value },
                writeReturn = { gen -> controller.writeIfGeneration(gen, "\r".toByteArray()) },
                later = { _, _ -> ({}) },
                writeKeyIfGeneration = { gen, bytes -> controller.writeIfGeneration(gen, bytes) },
            )
            val pressedGen = controller.inputGeneration.value
            val nonce = mac.attachNonce!!
            controller.onRoleReport("$nonce:leader:88")
            assertTrue(controller.inputGeneration.value > pressedGen)

            // прямое срабатывание повтора со старым поколением до любого кадра Compose — 0 байтов
            input.pressKey(TerminalKey.UP, view = null, expectedGeneration = pressedGen)
            assertFalse(controller.writeIfGeneration(pressedGen, "\u001b[A".toByteArray()))
            val afterStale = java.util.concurrent.CountDownLatch(1)
            controller.submitWriterBarrier { afterStale.countDown() }
            assertTrue(afterStale.await(3, TimeUnit.SECONDS))
            assertEquals(null, mac.attachInput.poll(150, TimeUnit.MILLISECONDS))

            // новое нажатие с актуальным поколением отправляет стрелку вверх
            input.pressKey(TerminalKey.UP, view = null, expectedGeneration = controller.inputGeneration.value)
            val got = StringBuilder()
            val end = System.currentTimeMillis() + 5000
            while (got.length < 3 && System.currentTimeMillis() < end) {
                val b = mac.attachInput.poll(50, TimeUnit.MILLISECONDS)
                if (b != null) got.append(b.toChar())
            }
            assertEquals("\u001b[A", got.toString())
        } finally {
            controller.close()
            runBlocking { withTimeout(3000) { mac.close() } }
        }
    }

    /**
     * Общее хранилище `ComposeDrafts` при пересоздании панели:
     * - неизменённый черновик переносит статус `PENDING` (блокируя повторную отправку на новом контроллере),
     *   получает `FAILED` с предупреждением (и сохраняет его при повторном открытии) и очищается при `WRITTEN`;
     * - отредактированный новый черновик B остаётся полностью защищённым от запоздалых `FAILED` и `WRITTEN` от A.
     */
    @Test fun staleCompletionFromRecreatedPaneDoesNotDeleteNewerDraft() {
        val sharedDrafts = ComposeDrafts()
        val paneId = "P"
        val writes = mutableListOf<String>()
        val pendingCallbacks = mutableListOf<RemotePty.WriteCallback>()
        val pty = object : RemotePty {
            override fun start(columns: Int, rows: Int, sink: RemotePty.Sink) {}
            override fun write(data: ByteArray, offset: Int, count: Int) {
                writes += String(data, offset, count, Charsets.UTF_8)
            }
            override fun writeAccepted(data: ByteArray, offset: Int, count: Int, callback: RemotePty.WriteCallback?): Boolean {
                writes += String(data, offset, count, Charsets.UTF_8)
                if (callback != null) pendingCallbacks += callback
                return true
            }
            override fun resize(columns: Int, rows: Int) {}
            override fun close() {}
        }
        val session = TerminalSession(pty, 500, stub(TerminalSessionClient::class.java)).apply {
            initializeEmulator(80, 24, 10, 20)
        }
        val timers = mutableListOf<() -> Unit>()
        fun makeInput(compose: ComposeState) = TerminalInputController(
            session = session,
            inputOpen = { true },
            inputGeneration = { 1L },
            writeReturn = { session.writeAccepted("\r".toByteArray(), 0, 1) },
            later = { _, action -> timers += action; ({}) },
            compose = compose,
        )

        // 1. Неизменённый черновик через пересоздание: PENDING -> FAILED (предупреждение сохраняется) -> WRITTEN (очищается)
        val compose1 = ComposeState(drafts = sharedDrafts, pane = paneId, session = "S").apply {
            text = "same draft"
            open = true
        }
        val input1 = makeInput(compose1)
        assertEquals(dev.agdroid.core.PasteOutcome.SENT, input1.composeSubmit("same draft", send = true))
        assertEquals(ComposeDrafts.Delivery.PENDING, sharedDrafts.delivery(paneId))
        assertEquals(1, pendingCallbacks.size)

        // пересоздание во время PENDING: новый ComposeState заблокирован и свежий контроллер не отправит ревизию повторно
        val composeRestored = ComposeState(drafts = sharedDrafts, pane = paneId, session = "S").apply { open = true }
        val inputRestored = makeInput(composeRestored)
        assertEquals("same draft", composeRestored.text)
        assertTrue(composeRestored.queued)
        assertTrue(composeRestored.locked)
        assertFalse(composeRestored.deliveryUncertain)
        assertEquals(dev.agdroid.core.PasteOutcome.CLOSED, inputRestored.composeSubmit("same draft", send = true))
        assertEquals(1, pendingCallbacks.size)

        // исходная запись завершается FAILED -> статус UNCERTAIN доходит до восстановленного экрана и переживает ещё одно пересоздание
        pendingCallbacks.removeFirst().onResult(RemotePty.WriteResult.FAILED)
        assertEquals(ComposeDrafts.Delivery.UNCERTAIN, sharedDrafts.delivery(paneId))
        composeRestored.reconcile(sharedDrafts.draft(paneId))
        assertFalse(composeRestored.queued)
        assertTrue(composeRestored.deliveryUncertain)
        assertEquals("same draft", composeRestored.text)

        val composeAfterFail = ComposeState(drafts = sharedDrafts, pane = paneId, session = "S").apply { open = true }
        assertEquals("same draft", composeAfterFail.text)
        assertFalse(composeAfterFail.queued)
        assertTrue(composeAfterFail.deliveryUncertain)

        // повторная отправка той же ревизии -> пересоздание во время PENDING -> WRITTEN очищает неизменённую копию
        val inputAfterFail = makeInput(composeAfterFail)
        assertEquals(dev.agdroid.core.PasteOutcome.SENT, inputAfterFail.composeSubmit("same draft", send = true))
        assertEquals(ComposeDrafts.Delivery.PENDING, sharedDrafts.delivery(paneId))
        val composeUnchanged = ComposeState(drafts = sharedDrafts, pane = paneId, session = "S").apply { open = true }
        assertTrue(composeUnchanged.queued)
        pendingCallbacks.removeFirst().onResult(RemotePty.WriteResult.WRITTEN)
        assertEquals(null, sharedDrafts.text(paneId))
        composeUnchanged.reconcile(sharedDrafts.draft(paneId))
        assertEquals("", composeUnchanged.text)
        assertFalse(composeUnchanged.queued)
        assertFalse(composeUnchanged.deliveryUncertain)
        assertFalse(composeUnchanged.open)
        timers.clear()

        // 2. Отредактированный новый черновик B защищён от запоздалых FAILED и WRITTEN от старой отправки A
        val composeA = ComposeState(drafts = sharedDrafts, pane = paneId, session = "S").apply {
            text = "draft A"
            open = true
        }
        val inputA = makeInput(composeA)
        assertEquals(dev.agdroid.core.PasteOutcome.SENT, inputA.composeSubmit("draft A", send = true))
        assertEquals(1, pendingCallbacks.size)

        val composeB = ComposeState(drafts = sharedDrafts, pane = paneId, session = "S")
        composeB.text = "draft B"
        assertEquals("draft B", sharedDrafts.text(paneId))
        assertEquals(ComposeDrafts.Delivery.IDLE, sharedDrafts.delivery(paneId))

        // старый колбэк A завершается WRITTEN + таймер Return — черновик B и его статус остаются нетронутыми
        pendingCallbacks.removeFirst().onResult(RemotePty.WriteResult.WRITTEN)
        assertEquals("draft B", sharedDrafts.text(paneId))
        timers.toList().also { timers.clear() }.forEach { it() }
        assertEquals("draft B", sharedDrafts.text(paneId))
        assertEquals("draft B", composeB.text)
        assertEquals(ComposeDrafts.Delivery.IDLE, sharedDrafts.delivery(paneId))
        assertFalse(composeB.deliveryUncertain)

        // аналогично: старый FAILED от A не вешает предупреждение на новый черновик B
        val composeA2 = ComposeState(drafts = sharedDrafts, pane = paneId, session = "S").apply {
            text = "draft A2"
            open = true
        }
        val inputA2 = makeInput(composeA2)
        assertEquals(dev.agdroid.core.PasteOutcome.SENT, inputA2.composeSubmit("draft A2", send = true))
        val composeB2 = ComposeState(drafts = sharedDrafts, pane = paneId, session = "S")
        composeB2.text = "draft B2"
        pendingCallbacks.removeFirst().onResult(RemotePty.WriteResult.FAILED)
        composeB2.reconcile(sharedDrafts.draft(paneId))
        assertEquals("draft B2", sharedDrafts.text(paneId))
        assertEquals(ComposeDrafts.Delivery.IDLE, sharedDrafts.delivery(paneId))
        assertFalse(composeB2.deliveryUncertain)
    }

    @Test fun brakingAnActiveFlingSuppressesSingleTapUntilNextTap() {
        val writes = mutableListOf<String>()
        val pty = object : RemotePty {
            override fun start(columns: Int, rows: Int, sink: RemotePty.Sink) {}
            override fun write(data: ByteArray, offset: Int, count: Int) { writes += String(data, offset, count) }
            override fun resize(columns: Int, rows: Int) {}
            override fun close() {}
        }
        var taps = 0
        var links = 0
        val client = Proxy.newProxyInstance(TerminalViewClient::class.java.classLoader, arrayOf(TerminalViewClient::class.java)) { _, m, args ->
            when (m.name) {
                "onSingleTapUp" -> { taps++; null }
                "onOpenLink" -> { links++; null }
                else -> when (m.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Float.TYPE -> args!![0]
                    else -> null
                }
            }
        } as TerminalViewClient

        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val view = TerminalView(activity, null)
        activity.setContentView(view)
        view.setTextSize(20)
        view.setTerminalViewClient(client)
        val session = TerminalSession(pty, 500, stub(TerminalSessionClient::class.java))
        view.attachSession(session)
        view.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 400, 800)

        // наполняем историю, чтобы было куда прокручивать инерцией
        val lines = (1..400).joinToString("\r\n") { "line $it https://example.com/$it" }.toByteArray()
        view.mEmulator.append(lines, lines.size)

        // запускаем инерционную прокрутку вверх по истории
        val t0 = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 200f, 100f, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 20, MotionEvent.ACTION_MOVE, 200f, 250f, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 40, MotionEvent.ACTION_MOVE, 200f, 450f, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 60, MotionEvent.ACTION_UP, 200f, 550f, 0))
        assertTrue("expected active fling", view.isGliding)

        // касание для торможения инерции останавливает скольжение и не вызывает ни onSingleTapUp, ни onOpenLink
        val tBrake = t0 + 80
        view.dispatchTouchEvent(MotionEvent.obtain(tBrake, tBrake, MotionEvent.ACTION_DOWN, 200f, 400f, 0))
        assertFalse(view.isGliding)
        view.dispatchTouchEvent(MotionEvent.obtain(tBrake, tBrake + 30, MotionEvent.ACTION_UP, 200f, 400f, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(0, taps)
        assertEquals(0, links)

        // следующее обычное касание (инерции уже нет) работает штатно
        val tTap = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(tTap, tTap, MotionEvent.ACTION_DOWN, 10f, 400f, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(tTap, tTap + 30, MotionEvent.ACTION_UP, 10f, 400f, 0))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        assertEquals(1, taps)
    }
}
