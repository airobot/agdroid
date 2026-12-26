package dev.agdroid.ui

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.view.TerminalView
import dev.agdroid.R
import dev.agdroid.core.CatalogEndpoint
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.ComposeDrafts
import dev.agdroid.core.ComposeSend
import dev.agdroid.ssh.FakeMac
import dev.agdroid.ssh.HostCheck
import dev.agdroid.ssh.HostConnection
import dev.agdroid.ssh.PaneChannel
import dev.agdroid.ssh.PaneController
import dev.agdroid.ssh.PaneLink
import dev.agdroid.ssh.PresentStream
import dev.agdroid.ssh.ecKeyPair
import dev.agdroid.ssh.ecOpenSsh
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Проверки [TerminalScreen] + [ComposePanel] + [PaneController]:
 * - замороженный кадр при отклонённых нажатиях «Вставить» и «Отправить» не стирает черновики и не шлёт Return;
 * - отложенный Return не уходит после loss->recovery при замороженном кадре;
 * - очистка черновика и запуск 300 мс задержки Return привязаны к фактическому write+flush (отброс на dequeue,
 *   сбой первой записи с предупреждением без автоповтора, сохранение UNCERTAIN при отклонённом повторе и сброс при
 *   правке, долгий стопор > 300 мс, блокировка правок во время отправки);
 * - переключение панелей во время полётной записи атомарно доводит завершение в общий [ComposeDrafts];
 * - явное скрытие (Скрыть, Back) и перекрытие страницей/вопросом (включая cover->uncover) отменяют Return;
 * - ввод, опустевший после удаления ESC/C1 в режиме DEC 2004, не шлёт маркеры и сохраняет черновик.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class TerminalPresenceComposeTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val pane = CatalogPane(
        "11111111-1111-1111-1111-111111111111",
        "agterm-11111111111111111111111111111111",
        CatalogEndpoint("/Applications/agterm.app/Contents/MacOS/zmx", "/Users/me/zmx"),
    )
    private val paneB = CatalogPane(
        "22222222-2222-2222-2222-222222222222",
        "agterm-22222222222222222222222222222222",
        CatalogEndpoint("/Applications/agterm.app/Contents/MacOS/zmx", "/Users/me/zmx"),
    )
    private val controllers = CopyOnWriteArrayList<PaneController>()

    @After
    fun tearDown() {
        controllers.forEach { it.close() }
        ComposePrefs.setSends(rule.activity, true)
    }

    private fun View.findTerminalView(): TerminalView? = this as? TerminalView
        ?: (this as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { g.getChildAt(it).findTerminalView() } }

    private fun waitFor(what: String, timeoutMs: Long = 5_000, cond: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < end) {
            if (cond()) return
            Thread.sleep(15)
        }
        throw AssertionError("Timed out waiting for: $what")
    }

    private fun testController(
        presenceAllowed: AtomicBoolean,
        received: CopyOnWriteArrayList<String>,
        typed: CopyOnWriteArrayList<String>,
        targetPane: CatalogPane = pane,
        writer: Executor? = null,
        failNextWrite: AtomicBoolean = AtomicBoolean(false),
        initialBanner: String = "READY\r\n",
        onTypedHook: ((ByteArray) -> Unit)? = null,
        onWriteHook: ((ByteArray) -> Unit)? = null,
    ): PaneController = PaneController.withLink(
        openLink = {
            val outPipe = PipedOutputStream()
            val inPipe = PipedInputStream(outPipe, 64 * 1024)
            object : PaneLink {
                override fun openAttach(command: String, pty: HostConnection.Pty): PaneChannel {
                    val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(command)!!.groupValues[1]
                    outPipe.write("$initialBanner\u001b]2;zmx-role;$nonce:leader:1\u001b\\".toByteArray())
                    outPipe.flush()
                    return object : PaneChannel {
                        override val stdout: InputStream get() = inPipe
                        override fun write(bytes: ByteArray) {
                            onWriteHook?.invoke(bytes)
                            if (failNextWrite.compareAndSet(true, false)) {
                                throw IOException("simulated transient write failure")
                            }
                            received += String(bytes, Charsets.UTF_8)
                        }
                        override fun resize(columns: Int, rows: Int) {}
                        override fun awaitExit(timeoutMs: Long): Int? = null
                        override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                    }
                }
                override fun questionPresence(paneId: String, viewer: String, close: Boolean): Boolean =
                    if (close) true else presenceAllowed.get()
                override fun run(command: String, stdin: String?, timeoutMs: Long) =
                    HostConnection.Result(0, "", "")
                override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
            }
        },
        pane = targetPane,
        agent = false,
        redrawDelayMs = 50,
        presenceEveryMs = 50,
        backoffMs = { 50 },
        writer = writer,
    ).also {
        it.onTyped = { bytes ->
            typed += String(bytes, Charsets.UTF_8)
            onTypedHook?.invoke(bytes)
        }
        controllers += it
    }

    @Test
    fun frozenFrameRejectedComposeTapPreservesDraftForBothInsertAndSendThenSubmitsAfterRecovery() {
        val presenceAllowed = AtomicBoolean(true)
        val received = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val drafts = ComposeDrafts()
        val c = testController(presenceAllowed, received, typed)

        // 1. Режим «Вставить» (composeSends = false) с замороженным кадром при потере presence
        ComposePrefs.setSends(rule.activity, false)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalScreen(
                    title = "dev",
                    controller = c,
                    drafts = drafts,
                    draftPane = pane.identity,
                    draftSession = "session-1",
                )
            }
        }
        waitFor("Live & presenceOk") { c.state.value == PaneController.Phase.Live && c.presenceOk }
        rule.waitForIdle()

        val composeDesc = rule.activity.getString(R.string.key_compose)
        rule.onNodeWithContentDescription(composeDesc).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("deploy --check")
        rule.waitForIdle()
        assertEquals("deploy --check", drafts.text(pane.identity))
        rule.onNodeWithTag("compose-send").assertIsEnabled()

        // Замораживаем кадр Compose, роняем presence и жмём ещё активную «Вставить» до рекомпозиции
        rule.mainClock.autoAdvance = false
        presenceAllowed.set(false)
        waitFor("presenceOk == false") { !c.presenceOk }
        rule.onNodeWithTag("compose-send").performClick()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        assertTrue(c.awaitWriterIdle())

        rule.onNodeWithTag("compose-panel").assertExists()
        rule.onNodeWithTag("compose-field").assertTextEquals("deploy --check")
        assertEquals("deploy --check", drafts.text(pane.identity))
        assertTrue("при отклонённой вставке ничего не ушло", received.isEmpty())
        assertTrue("onTyped не вызывался", typed.isEmpty())

        // 2. Переключаем на «Отправить» и восстанавливаем presence
        ComposePrefs.setSends(rule.activity, true)
        presenceAllowed.set(true)
        waitFor("presenceOk recovered") { c.presenceOk }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithTag("compose-send").assertIsEnabled()

        // Снова замораживаем кадр, роняем presence и жмём ещё активную «Отправить» до рекомпозиции
        rule.mainClock.autoAdvance = false
        presenceAllowed.set(false)
        waitFor("presenceOk == false (send)") { !c.presenceOk }
        rule.onNodeWithTag("compose-send").performClick()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 200)
        assertTrue(c.awaitWriterIdle())

        rule.onNodeWithTag("compose-panel").assertExists()
        rule.onNodeWithTag("compose-field").assertTextEquals("deploy --check")
        assertEquals("deploy --check", drafts.text(pane.identity))
        assertTrue("при отклонённом Send не должно уйти ни текста, ни Return", received.isEmpty())
        assertTrue("onTyped не вызывался", typed.isEmpty())

        // 3. Восстанавливаем presence и отправляем ровно тот же сохранённый черновик
        presenceAllowed.set(true)
        waitFor("presenceOk recovered for final submit") { c.presenceOk }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        rule.onNodeWithTag("compose-send").assertIsEnabled()
        rule.onNodeWithTag("compose-send").performClick()
        assertTrue(c.awaitWriterIdle())
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
        rule.waitForIdle()
        assertTrue(c.awaitWriterIdle())

        rule.onNodeWithTag("compose-panel").assertDoesNotExist()
        assertNull("общий черновик очищен только после успешной отправки", drafts.text(pane.identity))
        assertEquals(listOf("deploy --check", "\r"), received.toList())
        assertEquals(listOf("deploy --check", "\r"), typed.toList())
    }

    @Test
    fun frozenFramePendingReturnDoesNotFireAcrossPresenceLossThenRecovery() {
        val presenceAllowed = AtomicBoolean(true)
        val received = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val c = testController(presenceAllowed, received, typed)

        ComposePrefs.setSends(rule.activity, true)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalScreen(title = "dev", controller = c)
            }
        }
        waitFor("Live & presenceOk") { c.state.value == PaneController.Phase.Live && c.presenceOk }
        rule.waitForIdle()

        val composeDesc = rule.activity.getString(R.string.key_compose)
        rule.onNodeWithContentDescription(composeDesc).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("ls")
        rule.waitForIdle()

        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("compose-send").performClick()
        assertTrue(c.awaitWriterIdle())
        rule.mainClock.advanceTimeBy(16)
        assertEquals("вставка ушла до потери presence", listOf("ls"), received.toList())

        // Пока UI-кадр заморожен (LaunchedEffect НЕ видит false!), presence падает и восстанавливается
        presenceAllowed.set(false)
        waitFor("presenceOk dropped") { !c.presenceOk }
        presenceAllowed.set(true)
        waitFor("presenceOk recovered while UI frame frozen") { c.presenceOk }
        assertTrue(c.presenceOk)

        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 200)
        assertTrue(c.awaitWriterIdle())
        assertEquals("устаревший Return не должен уйти после потери->восстановления presence", listOf("ls"), received.toList())
        assertEquals(listOf("ls"), typed.toList())

        // Свежая клавиша после восстановления проходит ровно один раз
        c.write("x".toByteArray(), 0, 1)
        assertTrue(c.awaitWriterIdle())
        assertEquals(listOf("ls", "x"), received.toList())
        assertEquals(listOf("ls", "x"), typed.toList())
        assertFalse(received.contains("\r"))
    }

    @Test
    fun queuedComposeDiscardFailureUncertaintyPreservationAndStallThroughRealComposeCallback() {
        val backing = Executors.newSingleThreadExecutor { r -> Thread(r, "test-compose-writer").apply { isDaemon = true } }
        val gate = AtomicReference<Pair<CountDownLatch, CountDownLatch>?>(null)
        val barrierWriter = Executor { task ->
            backing.execute {
                gate.getAndSet(null)?.let { (enter, release) ->
                    enter.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                task.run()
            }
        }

        val presenceAllowed = AtomicBoolean(true)
        val failNextWrite = AtomicBoolean(false)
        val received = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val drafts = ComposeDrafts()
        val c = testController(presenceAllowed, received, typed, writer = barrierWriter, failNextWrite = failNextWrite)

        try {
            ComposePrefs.setSends(rule.activity, false)
            rule.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    TerminalScreen(
                        title = "dev",
                        controller = c,
                        drafts = drafts,
                        draftPane = pane.identity,
                        draftSession = "session-1",
                    )
                }
            }
            waitFor("Live & presenceOk") { c.state.value == PaneController.Phase.Live && c.presenceOk }
            rule.waitForIdle()

            val composeDesc = rule.activity.getString(R.string.key_compose)
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("keep-me")
            rule.waitForIdle()

            // 1. Insert поставлен в очередь, затем presence падает ДО dequeue -> правка заблокирована, черновик цел
            val enterInsert = CountDownLatch(1)
            val releaseInsert = CountDownLatch(1)
            gate.set(enterInsert to releaseInsert)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue("Insert у барьера перед dequeue", enterInsert.await(5, TimeUnit.SECONDS))
            rule.waitForIdle()
            rule.onNodeWithTag("compose-send").assertIsNotEnabled()
            rule.onNodeWithTag("compose-hide").assertExists()
            assertEquals(ComposeDrafts.Delivery.PENDING, drafts.draft(pane.identity)!!.delivery)
            // Поле readOnly во время отправки: Compose семантика снимает SetText и ставит IsEditable=false
            rule.onNodeWithTag("compose-field").assert(SemanticsMatcher.expectValue(SemanticsProperties.IsEditable, false))
            rule.onNodeWithTag("compose-field").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.SetText))
            rule.onNodeWithTag("compose-field").assertTextEquals("keep-me")
            assertEquals("keep-me", drafts.text(pane.identity))
            assertEquals(ComposeDrafts.Delivery.PENDING, drafts.draft(pane.identity)!!.delivery)

            presenceAllowed.set(false)
            waitFor("presence dropped during queued Insert") { !c.presenceOk }
            releaseInsert.countDown()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()

            rule.onNodeWithTag("compose-panel").assertExists()
            rule.onNodeWithTag("compose-field").assertTextEquals("keep-me")
            assertEquals("keep-me", drafts.text(pane.identity))
            assertEquals(ComposeDrafts.Delivery.IDLE, drafts.draft(pane.identity)!!.delivery)
            assertTrue(received.isEmpty())
            assertTrue(typed.isEmpty())

            // 2. Send поставлен в очередь, затем presence падает ДО dequeue -> черновик цел, Return не ставится
            ComposePrefs.setSends(rule.activity, true)
            presenceAllowed.set(true)
            waitFor("presence recovered for queued Send discard") { c.presenceOk }
            rule.waitForIdle()
            rule.onNodeWithTag("compose-send").assertIsEnabled()

            val enterSend = CountDownLatch(1)
            val releaseSend = CountDownLatch(1)
            gate.set(enterSend to releaseSend)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue("Send у барьера перед dequeue", enterSend.await(5, TimeUnit.SECONDS))

            presenceAllowed.set(false)
            waitFor("presence dropped during queued Send") { !c.presenceOk }
            releaseSend.countDown()
            assertTrue(c.awaitWriterIdle())
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 150)
            rule.waitForIdle()

            rule.onNodeWithTag("compose-panel").assertExists()
            rule.onNodeWithTag("compose-field").assertTextEquals("keep-me")
            assertEquals("keep-me", drafts.text(pane.identity))
            assertTrue("ни текста, ни Return при отбросе Send", received.isEmpty())
            assertTrue(typed.isEmpty())

            // 3. Первая запись бросает IOException -> UNCERTAIN предупреждение, нет голого Return и автоповтора
            presenceAllowed.set(true)
            waitFor("presence recovered for write exception") { c.presenceOk }
            rule.waitForIdle()
            failNextWrite.set(true)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(c.awaitWriterIdle())
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 150)
            rule.waitForIdle()

            val uncertainMsg = rule.activity.getString(R.string.compose_delivery_uncertain)
            rule.onNodeWithTag("compose-panel").assertExists()
            rule.onNodeWithTag("compose-reason").assertTextEquals(uncertainMsg)
            assertEquals(ComposeDrafts.Delivery.UNCERTAIN, drafts.draft(pane.identity)!!.delivery)
            assertTrue(received.isEmpty())

            // 3b. Повтор неизменённого UNCERTAIN черновика, отклонённый сразу (замороженный кадр + потеря presence),
            // сохраняет предупреждение UNCERTAIN!
            rule.mainClock.autoAdvance = false
            presenceAllowed.set(false)
            waitFor("presence dropped before refused retry") { !c.presenceOk }
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(c.awaitWriterIdle())
            rule.mainClock.autoAdvance = true
            presenceAllowed.set(true)
            waitFor("presence recovered after refused retry") { c.presenceOk }
            rule.waitForIdle()
            assertEquals(ComposeDrafts.Delivery.UNCERTAIN, drafts.draft(pane.identity)!!.delivery)
            rule.onNodeWithTag("compose-reason").assertTextEquals(uncertainMsg)

            // 3c. Повтор неизменённого UNCERTAIN черновика, отброшенный на dequeue, тоже сохраняет UNCERTAIN!
            val enterRetry = CountDownLatch(1)
            val releaseRetry = CountDownLatch(1)
            gate.set(enterRetry to releaseRetry)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(enterRetry.await(5, TimeUnit.SECONDS))
            presenceAllowed.set(false)
            waitFor("presence dropped before dequeue of uncertain retry") { !c.presenceOk }
            releaseRetry.countDown()
            assertTrue(c.awaitWriterIdle())
            presenceAllowed.set(true)
            waitFor("presence recovered after discarded uncertain retry") { c.presenceOk }
            rule.waitForIdle()
            assertEquals(ComposeDrafts.Delivery.UNCERTAIN, drafts.draft(pane.identity)!!.delivery)
            rule.onNodeWithTag("compose-reason").assertTextEquals(uncertainMsg)

            // 3d. Только фактическая правка сбрасывает UNCERTAIN в новую IDLE-ревизию
            val prevRev = drafts.draft(pane.identity)!!.revision
            rule.onNodeWithTag("compose-field").performTextReplacement("keep-me-v2")
            rule.waitForIdle()
            assertTrue(drafts.draft(pane.identity)!!.revision > prevRev)
            assertEquals(ComposeDrafts.Delivery.IDLE, drafts.draft(pane.identity)!!.delivery)
            rule.onNodeWithTag("compose-reason").assertDoesNotExist()

            // 4. Стопор writer длиннее 300 мс (500 мс): полная задержка 300 мс начинается ТОЛЬКО после flush!
            rule.mainClock.autoAdvance = false
            val enterStall = CountDownLatch(1)
            val releaseStall = CountDownLatch(1)
            gate.set(enterStall to releaseStall)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue("Send у барьера перед 500мс стопором", enterStall.await(5, TimeUnit.SECONDS))

            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 200)
            assertTrue("пока writer стоит, ни текста, ни Return нет", received.isEmpty())
            assertEquals("keep-me-v2", drafts.text(pane.identity))

            releaseStall.countDown()
            assertTrue(c.awaitWriterIdle())
            rule.mainClock.advanceTimeBy(16)
            assertEquals("paste ушёл, но Return ещё ждёт полные 300 мс", listOf("keep-me-v2"), received.toList())
            assertNull("черновик очищен после flush", drafts.text(pane.identity))

            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS - 50)
            assertTrue(c.awaitWriterIdle())
            assertEquals("Return не должен схлопнуть паузу 300 мс", listOf("keep-me-v2"), received.toList())

            rule.mainClock.advanceTimeBy(100)
            assertTrue(c.awaitWriterIdle())
            assertEquals(listOf("keep-me-v2", "\r"), received.toList())
        } finally {
            backing.shutdownNow()
        }
    }

    @Test
    fun paneSwitchDuringPendingWriteReconcilesCompletionAndBlocksDuplicateSubmit() {
        val backing = Executors.newSingleThreadExecutor { r -> Thread(r, "test-switch-writer").apply { isDaemon = true } }
        val gate = AtomicReference<Pair<CountDownLatch, CountDownLatch>?>(null)
        val barrierWriter = Executor { task ->
            backing.execute {
                gate.getAndSet(null)?.let { (enter, release) ->
                    enter.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                task.run()
            }
        }

        val presenceAllowed = AtomicBoolean(true)
        val failNextWrite = AtomicBoolean(false)
        val onTypedGate = AtomicReference<Pair<CountDownLatch, CountDownLatch>?>(null)
        val onWriteGate = AtomicReference<Pair<CountDownLatch, CountDownLatch>?>(null)
        val received = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val drafts = ComposeDrafts()

        // Контроллер A создаётся заново при каждом возврате на панель A (как MainActivity.PaneTerminal с key(pane.identity))
        var activePane by mutableStateOf("A")
        fun newControllerA() = testController(
            presenceAllowed, received, typed, targetPane = pane, writer = barrierWriter, failNextWrite = failNextWrite,
            onTypedHook = {
                onTypedGate.getAndSet(null)?.let { (enter, release) ->
                    enter.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            },
            onWriteHook = {
                onWriteGate.getAndSet(null)?.let { (enter, release) ->
                    enter.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            },
        )
        var controllerA = newControllerA()
        var controllerB = testController(presenceAllowed, received, typed, targetPane = paneB)

        try {
            ComposePrefs.setSends(rule.activity, true)
            rule.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    key(activePane) {
                        val isA = activePane == "A"
                        TerminalScreen(
                            title = if (isA) "pane-A" else "pane-B",
                            controller = if (isA) controllerA else controllerB,
                            drafts = drafts,
                            draftPane = if (isA) pane.identity else paneB.identity,
                            draftSession = "session-split",
                        )
                    }
                }
            }
            waitFor("pane A Live") { controllerA.state.value == PaneController.Phase.Live && controllerA.presenceOk }
            rule.waitForIdle()

            // A) Держим onTyped ПОСЛЕ flush -> скрываем панель -> переключаемся на B и обратно на A до завершения ->
            // дубликат отправки заблокирован -> отпускаем onTyped -> поздний Written очищает A без Return
            val composeDesc = rule.activity.getString(R.string.key_compose)
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("draft-A")
            rule.waitForIdle()

            val typedEnter = CountDownLatch(1)
            val typedRelease = CountDownLatch(1)
            onTypedGate.set(typedEnter to typedRelease)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue("flush прошёл, onTyped остановлен до onComplete", typedEnter.await(5, TimeUnit.SECONDS))
            assertEquals("shell уже получил draft-A", listOf("draft-A"), received.toList())

            // Переключаемся на B (старый TerminalScreen A удалён и его rememberCoroutineScope отменён!)
            val firstControllerA = controllerA
            rule.runOnIdle { activePane = "B" }
            rule.waitForIdle()
            waitFor("pane B Live") { controllerB.state.value == PaneController.Phase.Live && controllerB.presenceOk }
            rule.waitForIdle()

            // Возвращаемся на A с новым контроллером ДО завершения старой записи
            controllerA = newControllerA()
            rule.runOnIdle { activePane = "A" }
            rule.waitForIdle()
            waitFor("reopened pane A Live") { controllerA.state.value == PaneController.Phase.Live && controllerA.presenceOk }
            rule.waitForIdle()

            // Открываем панель «Текст»: черновик A всё ещё PENDING, повторная отправка заблокирована!
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.waitForIdle()
            rule.onNodeWithTag("compose-field").assertTextEquals("draft-A")
            rule.onNodeWithTag("compose-send").assertIsNotEnabled()
            rule.onNodeWithTag("compose-hide").assertExists()

            // Отпускаем onTyped на старом потоке записи -> onComplete(Written) атомарно чистит общий ComposeDrafts
            typedRelease.countDown()
            assertTrue(firstControllerA.awaitWriterIdle())
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 150)
            rule.waitForIdle()

            assertNull("поздний Written очистил A из общего ComposeDrafts даже после dispose", drafts.draft(pane.identity))
            rule.onNodeWithTag("compose-panel").assertDoesNotExist()
            assertEquals("Return со старого экрана не ушёл", listOf("draft-A"), received.toList())

            // B) Переключение во время сетевого I/O -> сбой IOException -> возврат показывает UNCERTAIN
            received.clear(); typed.clear()
            ComposePrefs.setSends(rule.activity, false)
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("fail-while-away")
            rule.waitForIdle()

            val failEnter = CountDownLatch(1)
            val failRelease = CountDownLatch(1)
            onWriteGate.set(failEnter to failRelease)
            failNextWrite.set(true)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue("запись уже вошла в channel.write()", failEnter.await(5, TimeUnit.SECONDS))

            val failingControllerA = controllerA
            controllerB = testController(presenceAllowed, received, typed, targetPane = paneB)
            rule.runOnIdle { activePane = "B" }
            rule.waitForIdle()
            waitFor("pane B Live (case B)") { controllerB.state.value == PaneController.Phase.Live }
            failRelease.countDown()
            assertTrue(failingControllerA.awaitWriterIdle())

            controllerA = newControllerA()
            rule.runOnIdle { activePane = "A" }
            rule.waitForIdle()
            waitFor("pane A reopened after failure") { controllerA.state.value == PaneController.Phase.Live && controllerA.presenceOk }
            rule.waitForIdle()

            assertEquals(ComposeDrafts.Delivery.UNCERTAIN, drafts.draft(pane.identity)!!.delivery)
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.waitForIdle()
            val uncertainMsg = rule.activity.getString(R.string.compose_delivery_uncertain)
            rule.onNodeWithTag("compose-field").assertTextEquals("fail-while-away")
            rule.onNodeWithTag("compose-reason").assertTextEquals(uncertainMsg)

            // C) Сдвиг каретки / выделения прямо через compose-field сохраняет UNCERTAIN и ревизию
            val revBeforeSelect = drafts.draft(pane.identity)!!.revision
            @OptIn(ExperimentalTestApi::class)
            rule.onNodeWithTag("compose-field").performTextInputSelection(TextRange(0, 4))
            rule.waitForIdle()
            assertEquals(revBeforeSelect, drafts.draft(pane.identity)!!.revision)
            assertEquals(ComposeDrafts.Delivery.UNCERTAIN, drafts.draft(pane.identity)!!.delivery)
            rule.onNodeWithTag("compose-reason").assertTextEquals(uncertainMsg)

            // D) Переключение во время полётной записи -> Discarded -> разблокирует A и сохраняет UNCERTAIN
            val discEnter = CountDownLatch(1)
            val discRelease = CountDownLatch(1)
            gate.set(discEnter to discRelease)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(discEnter.await(5, TimeUnit.SECONDS))

            val discardingControllerA = controllerA
            controllerB = testController(presenceAllowed, received, typed, targetPane = paneB)
            rule.runOnIdle { activePane = "B" } // dispose вызывает discardingControllerA.close() -> на dequeue будет Discarded
            rule.waitForIdle()
            waitFor("pane B Live (case D)") { controllerB.state.value == PaneController.Phase.Live }
            discRelease.countDown()
            assertTrue(discardingControllerA.awaitWriterIdle())

            controllerA = newControllerA()
            rule.runOnIdle { activePane = "A" }
            rule.waitForIdle()
            waitFor("pane A reopened after discard") { controllerA.state.value == PaneController.Phase.Live && controllerA.presenceOk }
            rule.waitForIdle()

            assertEquals(ComposeDrafts.Delivery.UNCERTAIN, drafts.draft(pane.identity)!!.delivery)
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.waitForIdle()
            rule.onNodeWithTag("compose-send").assertIsEnabled()
            rule.onNodeWithTag("compose-reason").assertTextEquals(uncertainMsg)

            // E) Реальное завершение полётного A, отпущенное ПОСЛЕ появления нового черновика B в общем хранилище, не трогает B
            rule.onNodeWithTag("compose-field").performTextReplacement("stale-A")
            rule.waitForIdle()
            val staleTypedEnter = CountDownLatch(1)
            val staleTypedRelease = CountDownLatch(1)
            onTypedGate.set(staleTypedEnter to staleTypedRelease)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue("stale-A дошёл до onTyped", staleTypedEnter.await(5, TimeUnit.SECONDS))

            val staleControllerA = controllerA
            controllerB = testController(presenceAllowed, received, typed, targetPane = paneB)
            rule.runOnIdle { activePane = "B" }
            rule.waitForIdle()
            waitFor("pane B Live (case E)") { controllerB.state.value == PaneController.Phase.Live }
            // Пока завершение stale-A ещё не дошло до ComposeDrafts, в хранилище появляется новая ревизия edited-B
            drafts.keep(pane.identity, "session-split", "edited-B")
            staleTypedRelease.countDown()
            assertTrue(staleControllerA.awaitWriterIdle())

            controllerA = newControllerA()
            rule.runOnIdle { activePane = "A" }
            rule.waitForIdle()
            waitFor("pane A reopened with edited-B") { controllerA.state.value == PaneController.Phase.Live && controllerA.presenceOk }
            rule.waitForIdle()
            assertEquals("edited-B", drafts.text(pane.identity))
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.waitForIdle()
            rule.onNodeWithTag("compose-field").assertTextEquals("edited-B")
        } finally {
            backing.shutdownNow()
        }
    }

    @Test
    fun queuedReturnBehindRealVisiblePageOrAskIsDiscardedAtDequeueWhileHiddenPageStillSends() {
        val mac = FakeMac()
        val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
        fun sshConnect() = HostConnection.open(
            "127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone),
        )
        val stream = PresentStream(::sshConnect, "SESSION-1", pane.identity, backoffMs = { 50 })
        val backing = Executors.newSingleThreadExecutor { r -> Thread(r, "test-real-cover-writer").apply { isDaemon = true } }
        val gate = AtomicReference<Pair<CountDownLatch, CountDownLatch>?>(null)
        val barrierWriter = Executor { task ->
            backing.execute {
                gate.getAndSet(null)?.let { (enter, release) ->
                    enter.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                task.run()
            }
        }
        val presenceAllowed = AtomicBoolean(true)
        val received = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val drafts = ComposeDrafts()
        val c = testController(presenceAllowed, received, typed, writer = barrierWriter)
        var rev = 10
        fun sendFrame(kind: String, body: String) {
            mac.presentOut!!("""{"gen":7,"kind":"$kind","rev":${rev++},$body}""")
        }
        fun drainPresentBarrier(): List<String> {
            sendFrame("ping", """"ping":{}""")
            val frames = mutableListOf<String>()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            var acked = false
            while (System.nanoTime() < deadline) {
                val f = mac.presentReceived.poll(100, TimeUnit.MILLISECONDS) ?: continue
                frames += f
                if (f.contains("\"kind\":\"ack\"")) { acked = true; break }
            }
            assertTrue("PresentStream ack barrier timed out", acked)
            return frames
        }

        try {
            ComposePrefs.setSends(rule.activity, true)
            rule.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    TerminalScreen(
                        title = "dev",
                        controller = c,
                        stream = stream,
                        drafts = drafts,
                        draftPane = pane.identity,
                        draftSession = "SESSION-1",
                    )
                }
            }
            waitFor("Live, presenceOk and PresentStream LIVE") {
                c.state.value == PaneController.Phase.Live && c.presenceOk && stream.link.value == PresentStream.Link.LIVE
            }
            mac.awaitPresent { it.contains("\"kind\":\"lead.report\"") && it.contains(pane.identity) }
            drainPresentBarrier()
            rule.waitForIdle()
            val composeDesc = rule.activity.getString(R.string.key_compose)

            // 1. Очередь Return у барьера -> реальный ask.request -> отпускаем writer ПОКА ПЕРЕКРЫТО -> 0 CR и 0 submit
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("cmd-covered")
            rule.waitForIdle()
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            assertEquals(listOf("cmd-covered"), received.toList())
            drainPresentBarrier()

            val retEnter1 = CountDownLatch(1)
            val retRelease1 = CountDownLatch(1)
            gate.set(retEnter1 to retRelease1)
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            assertTrue("Return дошёл до барьера перед dequeue (case 1)", retEnter1.await(5, TimeUnit.SECONDS))

            sendFrame("ask.request", """"ask":{"id":"ASK-1","owner":7,"offer":1,"title":"Approve?","buttons":[{"id":"y","label":"Yes"}],"pane":"${pane.identity}"}""")
            waitFor("real ask visible") { stream.ask.value != null }
            rule.waitForIdle()

            // Пока висит реальный ask, кнопка «Текст» не открывает панель поверх него
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.waitForIdle()
            rule.onNodeWithTag("compose-panel").assertDoesNotExist()

            retRelease1.countDown()
            assertTrue(c.awaitWriterIdle())
            val frames1 = drainPresentBarrier()
            assertEquals("только исходная вставка, без CR", listOf("cmd-covered"), received.toList())
            assertTrue("не должно быть status.clear submit: $frames1", frames1.none { it.contains("\"reason\":\"submit\"") })

            sendFrame("ask.dismiss", """"ask":{"id":"ASK-1","owner":7,"offer":1}""")
            waitFor("ask dismissed") { stream.ask.value == null }
            rule.waitForIdle()

            // 2. Очередь Return у барьера -> реальная видимая страница -> закрываем страницу (cover->uncover) ->
            // отпускаем writer ПОСЛЕ снятия перекрытия -> 0 CR и 0 submit
            received.clear()
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("cmd-uncovered")
            rule.waitForIdle()
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            assertEquals(listOf("cmd-uncovered"), received.toList())
            drainPresentBarrier()

            val retEnter2 = CountDownLatch(1)
            val retRelease2 = CountDownLatch(1)
            gate.set(retEnter2 to retRelease2)
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            assertTrue("Return дошёл до барьера перед dequeue (case 2)", retEnter2.await(5, TimeUnit.SECONDS))

            val pageId = "6AC1F12D-6865-4A48-9E7D-51A055FFBBC1"
            sendFrame("page.request", """"page":{"page":"$pageId","offer":2,"token":"T1","identity":"example.com","javascript":false,"navigation":false,"pane":"${pane.identity}","source":{"url":{"_0":"https://example.com/"}}}""")
            waitFor("real visible page shown") { stream.pages.shown.value.any { !it.state.hidden } }
            rule.waitForIdle()

            sendFrame("page.close", """"page":{"page":"$pageId","reason":"closed"}""")
            waitFor("real page closed (uncovered)") { stream.pages.shown.value.isEmpty() }
            rule.waitForIdle()

            retRelease2.countDown()
            assertTrue(c.awaitWriterIdle())
            val frames2 = drainPresentBarrier()
            assertEquals("после cover->uncover только исходная вставка, без CR", listOf("cmd-uncovered"), received.toList())
            assertTrue("не должно быть status.clear submit: $frames2", frames2.none { it.contains("\"reason\":\"submit\"") })

            // 3. Main ПОЛНОСТЬЮ УДЕРЖАН через AskRequest + AskDismiss И отдельно через PageRequest + PageClose:
            // все негативные проверки идут ДО положительного теста скрытой страницы, чтобы дедупликация
            // status.clear("submit") в PresentStream не могла скрыть просочившийся CR!

            // 3a) AskRequest + AskDismiss при удержанном Main
            received.clear()
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("cmd-main-held-ask")
            rule.waitForIdle()
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            assertEquals(listOf("cmd-main-held-ask"), received.toList())
            drainPresentBarrier()

            val retEnter3a = CountDownLatch(1)
            val retRelease3a = CountDownLatch(1)
            gate.set(retEnter3a to retRelease3a)
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            assertTrue("Return у барьера перед Main-held ask cycle", retEnter3a.await(5, TimeUnit.SECONDS))

            val mainRan3a = AtomicBoolean(false)
            Handler(Looper.getMainLooper()).post { mainRan3a.set(true) }
            sendFrame("ask.request", """"ask":{"id":"ASK-FAST","owner":7,"offer":5,"title":"Fast?","buttons":[{"id":"y","label":"Yes"}],"pane":"${pane.identity}"}""")
            sendFrame("ask.dismiss", """"ask":{"id":"ASK-FAST","owner":7,"offer":5}""")
            drainPresentBarrier()
            assertFalse("Main не должен был запуститься до отпускания writer", mainRan3a.get())

            retRelease3a.countDown()
            assertTrue(c.awaitWriterIdle())
            val frames3a = drainPresentBarrier()
            assertFalse("Main оставался удержанным на протяжении всего writer drain", mainRan3a.get())
            assertEquals("только вставка без CR после Main-held AskRequest+AskDismiss", listOf("cmd-main-held-ask"), received.toList())
            assertTrue("0 status.clear submit: $frames3a", frames3a.none { it.contains("\"reason\":\"submit\"") })
            rule.waitForIdle()
            assertTrue("Main запустился после waitForIdle", mainRan3a.get())

            // 3b) PageRequest + PageClose при удержанном Main
            received.clear()
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("cmd-main-held-page")
            rule.waitForIdle()
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            assertEquals(listOf("cmd-main-held-page"), received.toList())
            drainPresentBarrier()

            val retEnter3b = CountDownLatch(1)
            val retRelease3b = CountDownLatch(1)
            gate.set(retEnter3b to retRelease3b)
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            assertTrue("Return у барьера перед Main-held page cycle", retEnter3b.await(5, TimeUnit.SECONDS))

            val mainRan3b = AtomicBoolean(false)
            Handler(Looper.getMainLooper()).post { mainRan3b.set(true) }
            val fastPageId = "8CC1F12D-6865-4A48-9E7D-51A055FFBBC3"
            sendFrame("page.request", """"page":{"page":"$fastPageId","offer":6,"token":"T3","identity":"example.com","javascript":false,"navigation":false,"pane":"${pane.identity}","source":{"url":{"_0":"https://example.com/"}}}""")
            sendFrame("page.close", """"page":{"page":"$fastPageId","reason":"closed"}""")
            drainPresentBarrier()
            assertFalse("Main не запускался до отпускания writer (page)", mainRan3b.get())

            retRelease3b.countDown()
            assertTrue(c.awaitWriterIdle())
            val frames3b = drainPresentBarrier()
            assertFalse("Main оставался удержанным на протяжении всего writer drain (page)", mainRan3b.get())
            assertEquals("только вставка без CR после Main-held PageRequest+PageClose", listOf("cmd-main-held-page"), received.toList())
            assertTrue("0 status.clear submit: $frames3b", frames3b.none { it.contains("\"reason\":\"submit\"") })
            rule.waitForIdle()
            assertTrue(mainRan3b.get())

            // 4. Переход в видимое состояние (opening transition) и кросс-продюсерная гонка show+close:
            // держим продюсера внутри критической секции сразу после публикации видимого состояния
            // (через onVisiblePublishedForTest) и даём writer дойти до своей проверки, а затем делаем show+close.
            received.clear()
            val crossPageId = "9DD1F12D-6865-4A48-9E7D-51A055FFBBC4"
            sendFrame("page.request", """"page":{"page":"$crossPageId","offer":7,"token":"T4","identity":"example.com","javascript":false,"navigation":false,"pane":"${pane.identity}","source":{"url":{"_0":"https://example.com/"}}}""")
            waitFor("cross-producer page shown") { stream.pages.shown.value.any { it.page.page == crossPageId } }
            rule.waitForIdle()
            sendFrame("page.command", """"page":{"page":"$crossPageId","seq":1,"action":"hide"}""")
            waitFor("cross-producer page hidden") {
                rule.waitForIdle()
                stream.pages.shown.value.isNotEmpty() && stream.pages.shown.value.all { it.state.hidden }
            }
            rule.waitForIdle()
            val epochBeforeShow = stream.coverage().epoch
            assertFalse(stream.coverage().covered)

            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("cmd-cross-producer")
            rule.waitForIdle()
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            assertEquals(listOf("cmd-cross-producer"), received.toList())
            drainPresentBarrier()

            val retEnter4 = CountDownLatch(1)
            val retRelease4 = CountDownLatch(1)
            gate.set(retEnter4 to retRelease4)
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            assertTrue("Return у барьера перед opening-transition show+close", retEnter4.await(5, TimeUnit.SECONDS))

            val mainRan4 = AtomicBoolean(false)
            Handler(Looper.getMainLooper()).post { mainRan4.set(true) }
            val publishEntered = CountDownLatch(1)
            val releasePublish = CountDownLatch(1)
            try {
                stream.onVisiblePublishedForTest = {
                    publishEntered.countDown()
                    releasePublish.await(5, TimeUnit.SECONDS)
                }
                val showThread = kotlin.concurrent.thread(isDaemon = true) {
                    stream.pages.report(crossPageId) { st -> st.copy(hidden = false) }
                }
                assertTrue("report(hidden=false) опубликовал видимую страницу", publishEntered.await(5, TimeUnit.SECONDS))
                // Страница уже видна в _shown, а продюсер ещё держит coverLock: пускаем writer к его guard
                // и одновременно шлём page.close с потока чтения!
                assertTrue("видимая страница уже опубликована", stream.pages.shown.value.any { !it.state.hidden })
                retRelease4.countDown()
                sendFrame("page.close", """"page":{"page":"$crossPageId","reason":"closed"}""")
                releasePublish.countDown()
                showThread.join(5_000)
                drainPresentBarrier()
            } finally {
                stream.onVisiblePublishedForTest = null
                releasePublish.countDown()
                retRelease4.countDown()
            }

            assertTrue("epoch вырос при публикации видимой страницы", stream.coverage().epoch > epochBeforeShow)
            assertFalse("Main оставался удержанным", mainRan4.get())
            assertTrue(c.awaitWriterIdle())
            val frames4 = drainPresentBarrier()
            assertEquals("только вставка без CR при opening-transition show+close", listOf("cmd-cross-producer"), received.toList())
            assertTrue("0 status.clear submit: $frames4", frames4.none { it.contains("\"reason\":\"submit\"") })
            rule.waitForIdle()

            // 4b. Opening transition для AskRequest: держим продюсера сразу после публикации _ask,
            // пускаем writer к его guard, затем отпускаем продюсера -> 0 CR и 0 submit.
            received.clear()
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("cmd-ask-opening")
            rule.waitForIdle()
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            assertEquals(listOf("cmd-ask-opening"), received.toList())
            drainPresentBarrier()

            val retEnter4b = CountDownLatch(1)
            val retRelease4b = CountDownLatch(1)
            gate.set(retEnter4b to retRelease4b)
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            assertTrue("Return у барьера перед AskRequest opening transition", retEnter4b.await(5, TimeUnit.SECONDS))

            val askPubEntered = CountDownLatch(1)
            val askPubRelease = CountDownLatch(1)
            try {
                stream.onVisiblePublishedForTest = {
                    askPubEntered.countDown()
                    askPubRelease.await(5, TimeUnit.SECONDS)
                }
                sendFrame("ask.request", """"ask":{"id":"ASK-OPEN","owner":7,"offer":9,"title":"Open?","buttons":[{"id":"y","label":"Yes"}],"pane":"${pane.identity}"}""")
                assertTrue("AskRequest опубликовал видимый ask", askPubEntered.await(5, TimeUnit.SECONDS))
                assertTrue("ask уже виден в StateFlow", stream.ask.value != null)
                retRelease4b.countDown()
                askPubRelease.countDown()
            } finally {
                stream.onVisiblePublishedForTest = null
                askPubRelease.countDown()
                retRelease4b.countDown()
            }
            assertTrue(c.awaitWriterIdle())
            val frames4b = drainPresentBarrier()
            assertEquals("только вставка без CR при AskRequest opening transition", listOf("cmd-ask-opening"), received.toList())
            assertTrue("0 status.clear submit: $frames4b", frames4b.none { it.contains("\"reason\":\"submit\"") })
            sendFrame("ask.dismiss", """"ask":{"id":"ASK-OPEN","owner":7,"offer":9}""")
            waitFor("ASK-OPEN dismissed") { stream.ask.value == null }
            rule.waitForIdle()

            // 5. Положительный сценарий (ПОСЛЕДНИМ!): скрытая страница (state.hidden == true) не мешает обычной отправке с Return
            received.clear()
            val hiddenPageId = "7BC1F12D-6865-4A48-9E7D-51A055FFBBC2"
            sendFrame("page.request", """"page":{"page":"$hiddenPageId","offer":8,"token":"T5","identity":"example.com","javascript":false,"navigation":false,"pane":"${pane.identity}","source":{"url":{"_0":"https://example.com/"}}}""")
            waitFor("hidden-test page shown") { stream.pages.shown.value.any { it.page.page == hiddenPageId } }
            rule.waitForIdle()
            sendFrame("page.command", """"page":{"page":"$hiddenPageId","seq":2,"action":"hide"}""")
            waitFor("page reported hidden") {
                rule.waitForIdle()
                stream.pages.shown.value.isNotEmpty() && stream.pages.shown.value.all { it.state.hidden }
            }
            rule.waitForIdle()
            drainPresentBarrier()

            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("cmd-hidden-page")
            rule.waitForIdle()
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            rule.waitForIdle()
            assertTrue(c.awaitWriterIdle())
            val frames5 = drainPresentBarrier()

            assertEquals("при скрытой странице уходят и вставка, и CR", listOf("cmd-hidden-page", "\r"), received.toList())
            assertTrue("при скрытой странице уходит status.clear submit: $frames5", frames5.any { it.contains("\"reason\":\"submit\"") })
        } finally {
            stream.close()
            backing.shutdownNow()
            mac.close()
        }
    }

    @Test
    fun staleUiCallbackFromFailedAttemptCannotOverwriteRetryPendingState() {
        val backing = Executors.newSingleThreadExecutor { r -> Thread(r, "test-single-settle-writer").apply { isDaemon = true } }
        val gate = AtomicReference<Pair<CountDownLatch, CountDownLatch>?>(null)
        val barrierWriter = Executor { task ->
            backing.execute {
                gate.getAndSet(null)?.let { (enter, release) ->
                    enter.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                task.run()
            }
        }
        val presenceAllowed = AtomicBoolean(true)
        val failNextWrite = AtomicBoolean(false)
        val received = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val drafts = ComposeDrafts()
        val c = testController(presenceAllowed, received, typed, writer = barrierWriter, failNextWrite = failNextWrite)

        try {
            ComposePrefs.setSends(rule.activity, false)
            rule.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    TerminalScreen(
                        title = "dev",
                        controller = c,
                        drafts = drafts,
                        draftPane = pane.identity,
                        draftSession = "session-1",
                    )
                }
            }
            waitFor("Live & presenceOk") { c.state.value == PaneController.Phase.Live && c.presenceOk }
            rule.waitForIdle()

            val composeDesc = rule.activity.getString(R.string.key_compose)
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("retry-once")
            rule.waitForIdle()

            // Держим попытку #1 на барьере writer до завершения performClick(), чтобы потом удержать Main
            // на всём интервале: сбой #1 на writer -> постановка UI-колбэка #1 -> захват #2 как PENDING.
            val attempt1Enter = CountDownLatch(1)
            val attempt1Release = CountDownLatch(1)
            gate.set(attempt1Enter to attempt1Release)
            failNextWrite.set(true)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue("попытка #1 дошла до барьера", attempt1Enter.await(5, TimeUnit.SECONDS))

            // Main теперь удержан самим тестовым потоком; ставим маркер, чтобы доказать, что Main не выполнялся
            val mainRan = AtomicBoolean(false)
            Handler(Looper.getMainLooper()).post { mainRan.set(true) }

            // Отпускаем попытку #1 -> сбой на writer фиксирует UNCERTAIN и ставит UI-колбэк #1 в очередь Main
            attempt1Release.countDown()
            assertTrue("попытка #1 завершилась сбоем на writer", c.awaitWriterIdle())
            assertFalse("UI-колбэк попытки #1 ещё ждёт в очереди Main", mainRan.get())
            assertEquals(ComposeDrafts.Delivery.UNCERTAIN, drafts.draft(pane.identity)!!.delivery)

            // Пока Main всё ещё удержан (до UI-колбэка #1!), попытка #2 атомарно захватывает ту же ревизию как PENDING
            val retryEnter = CountDownLatch(1)
            val retryRelease = CountDownLatch(1)
            gate.set(retryEnter to retryRelease)
            val claimed = drafts.beginPending(pane.identity)!!
            assertEquals(ComposeDrafts.Delivery.PENDING, drafts.draft(pane.identity)!!.delivery)
            c.writeUser("retry-once".toByteArray()) { outcome ->
                if (outcome is PaneController.WriteOutcome.Written) {
                    drafts.dropIfRevision(pane.identity, claimed.first)
                }
            }
            assertTrue("попытка #2 остановлена на барьере", retryEnter.await(5, TimeUnit.SECONDS))
            assertFalse("Main всё ещё не выполнялся до захвата попытки #2", mainRan.get())

            // Теперь отпускаем Main: задержанный UI-колбэк попытки #1 выполняется, ПОКА попытка #2 стоит на барьере!
            rule.waitForIdle()
            assertTrue("задержанный UI-колбэк попытки #1 действительно выполнился на Main", mainRan.get())
            assertEquals(ComposeDrafts.Delivery.PENDING, drafts.draft(pane.identity)!!.delivery)
            rule.onNodeWithTag("compose-send").assertIsNotEnabled()
            rule.onNodeWithTag("compose-hide").assertExists()

            // Отпускаем попытку #2 -> черновик очищается и панель закрывается
            retryRelease.countDown()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            assertNull(drafts.draft(pane.identity))
            rule.onNodeWithTag("compose-panel").assertDoesNotExist()
            assertEquals(listOf("retry-once"), received.toList())
        } finally {
            backing.shutdownNow()
        }
    }

    @Test
    fun explicitDismissAndVisibleCoverCancelFollowUpReturnWhileNormalSendDeliversReturn() {
        val backing = Executors.newSingleThreadExecutor { r -> Thread(r, "test-dismiss-writer").apply { isDaemon = true } }
        val gate = AtomicReference<Pair<CountDownLatch, CountDownLatch>?>(null)
        val barrierWriter = Executor { task ->
            backing.execute {
                gate.getAndSet(null)?.let { (enter, release) ->
                    enter.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                task.run()
            }
        }

        val presenceAllowed = AtomicBoolean(true)
        val received = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val drafts = ComposeDrafts()
        val c = testController(presenceAllowed, received, typed, writer = barrierWriter)
        var coveredOverlay by mutableStateOf(false)

        try {
            ComposePrefs.setSends(rule.activity, true)
            rule.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    TerminalScreen(
                        title = "dev",
                        controller = c,
                        drafts = drafts,
                        draftPane = pane.identity,
                        draftSession = "session-1",
                        coveredOverlay = coveredOverlay,
                    )
                }
            }
            waitFor("Live & presenceOk") { c.state.value == PaneController.Phase.Live && c.presenceOk }
            rule.waitForIdle()
            val composeDesc = rule.activity.getString(R.string.key_compose)

            // 1. Кнопка «Скрыть» во время стопора Send: закрывает панель с пояснением, Return НЕ уходит
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("hide-cmd")
            rule.waitForIdle()

            val enter1 = CountDownLatch(1)
            val release1 = CountDownLatch(1)
            gate.set(enter1 to release1)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(enter1.await(5, TimeUnit.SECONDS))
            rule.waitForIdle()

            rule.onNodeWithTag("compose-reason").assertTextEquals(rule.activity.getString(R.string.compose_sending_hide))
            rule.onNodeWithTag("compose-hide").performClick()
            rule.waitForIdle()
            rule.onNodeWithTag("compose-panel").assertDoesNotExist()

            release1.countDown()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 200)
            rule.waitForIdle()
            assertTrue(c.awaitWriterIdle())

            assertEquals("после «Скрыть» может дойти только вставка, без Return", listOf("hide-cmd"), received.toList())
            assertNull("доставленная вставка очистила черновик", drafts.draft(pane.identity))

            // 2. Системный Back во время стопора Send: отменяет Return
            received.clear()
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("back-cmd")
            rule.waitForIdle()

            val enter2 = CountDownLatch(1)
            val release2 = CountDownLatch(1)
            gate.set(enter2 to release2)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(enter2.await(5, TimeUnit.SECONDS))
            rule.waitForIdle()

            rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
            rule.waitForIdle()
            rule.onNodeWithTag("compose-panel").assertDoesNotExist()

            release2.countDown()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 200)
            rule.waitForIdle()
            assertTrue(c.awaitWriterIdle())

            assertEquals("после Back Return не уходит", listOf("back-cmd"), received.toList())

            // 3. Видимое перекрытие страницей/вопросом (cover -> uncover ДО завершения записи) отменяет Return
            received.clear()
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("cover-cmd")
            rule.waitForIdle()

            val enter3 = CountDownLatch(1)
            val release3 = CountDownLatch(1)
            gate.set(enter3 to release3)
            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(enter3.await(5, TimeUnit.SECONDS))
            rule.waitForIdle()

            rule.runOnIdle { coveredOverlay = true }
            rule.waitForIdle()
            rule.onNodeWithTag("compose-panel").assertDoesNotExist()
            // Перекрытие успело сняться ДО того, как writer дописал вставку
            rule.runOnIdle { coveredOverlay = false }
            rule.waitForIdle()

            release3.countDown()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 200)
            rule.waitForIdle()
            assertTrue(c.awaitWriterIdle())

            assertEquals("после cover->uncover Return не уходит", listOf("cover-cmd"), received.toList())

            // 4. Обычная успешная отправка без скрытия и перекрытия по-прежнему доставляет и вставку, и Return
            received.clear()
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("normal-cmd")
            rule.waitForIdle()

            rule.onNodeWithTag("compose-send").performClick()
            assertTrue(c.awaitWriterIdle())
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            rule.waitForIdle()
            assertTrue(c.awaitWriterIdle())

            assertEquals(listOf("normal-cmd", "\r"), received.toList())
            assertNull(drafts.draft(pane.identity))
        } finally {
            backing.shutdownNow()
        }
    }

    @Test
    fun sanitizedEmptyComposeInputInBracketedPasteModeSendsNothingAndKeepsDraft() {
        val presenceAllowed = AtomicBoolean(true)
        val received = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val drafts = ComposeDrafts()
        // Включаем DECSET 2004 (bracketed paste mode) прямо в баннере эмулятора
        val c = testController(presenceAllowed, received, typed, initialBanner = "\u001b[?2004hREADY\r\n")

        ComposePrefs.setSends(rule.activity, true)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalScreen(
                    title = "dev",
                    controller = c,
                    drafts = drafts,
                    draftPane = pane.identity,
                    draftSession = "session-1",
                )
            }
        }
        waitFor("Live & presenceOk") { c.state.value == PaneController.Phase.Live && c.presenceOk }
        waitFor("DEC 2004 active on emulator") {
            var ready = false
            rule.runOnIdle {
                val tv = rule.activity.window.decorView.findTerminalView()
                ready = tv?.mEmulator?.formatPaste("a") == "\u001b[200~a\u001b[201~"
            }
            ready
        }

        val composeDesc = rule.activity.getString(R.string.key_compose)
        rule.onNodeWithContentDescription(composeDesc).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("\u001b\u0085\u009b")
        rule.waitForIdle()
        assertEquals("\u001b\u0085\u009b", drafts.text(pane.identity))

        rule.onNodeWithTag("compose-send").performClick()
        rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 150)
        assertTrue(c.awaitWriterIdle())
        rule.waitForIdle()

        assertTrue("ESC/C1-only ввод в DEC 2004 не должен слать маркеры или Return", received.isEmpty())
        assertTrue("onTyped не должен сработать", typed.isEmpty())
        rule.onNodeWithTag("compose-panel").assertExists()
        assertEquals("\u001b\u0085\u009b", drafts.text(pane.identity))
    }
}
