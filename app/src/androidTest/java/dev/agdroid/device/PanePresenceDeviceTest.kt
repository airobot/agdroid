package dev.agdroid.device

import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.view.TerminalView
import dev.agdroid.R
import dev.agdroid.core.CatalogEndpoint
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.ComposeDrafts
import dev.agdroid.core.ComposeSend
import dev.agdroid.ssh.HostConnection
import dev.agdroid.ssh.PaneChannel
import dev.agdroid.ssh.PaneController
import dev.agdroid.ssh.PaneLink
import dev.agdroid.ui.ComposePrefs
import dev.agdroid.ui.TerminalScreen
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Проверка реального [TerminalScreen] + [TerminalView] + [PaneController] на устройстве/эмуляторе:
 * сбой продления `question presence` не рвёт живой attach, вывод продолжает появляться на экране без повтора,
 * ввод, `ComposePanel` и `status.clear` блокируются до восстановления аренды, черновик переживает разрыв и
 * отправляется после восстановления, а свежая клавиша проходит ровно один раз.
 */
@RunWith(AndroidJUnit4::class)
class PanePresenceDeviceTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val pane = CatalogPane(
        "11111111-1111-1111-1111-111111111111",
        "agterm-11111111111111111111111111111111",
        CatalogEndpoint("/Applications/agterm.app/Contents/MacOS/zmx", "/Users/me/zmx"),
    )

    private var savedComposeSends = true

    @Before
    fun savePrefs() {
        savedComposeSends = ComposePrefs.sends(rule.activity)
    }

    @After
    fun restorePrefs() {
        ComposePrefs.setSends(rule.activity, savedComposeSends)
    }

    private inline fun withComposeSends(sends: Boolean, block: () -> Unit) {
        val prev = ComposePrefs.sends(rule.activity)
        ComposePrefs.setSends(rule.activity, sends)
        try {
            block()
        } finally {
            ComposePrefs.setSends(rule.activity, prev)
        }
    }

    private fun View.findTerminalView(): TerminalView? = this as? TerminalView
        ?: (this as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { g.getChildAt(it).findTerminalView() } }

    private fun terminalView(): TerminalView {
        var found: TerminalView? = null
        until("TerminalView mounted") {
            rule.runOnIdle { found = rule.activity.window.decorView.findTerminalView() }
            found != null
        }
        return found!!
    }

    private fun transcript(view: TerminalView): String {
        var text = ""
        rule.runOnIdle { text = view.mEmulator?.screen?.transcriptText.orEmpty() }
        return text
    }

    private fun until(what: String, timeoutMs: Long = 10_000, cond: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < end) {
            if (cond()) return
            Thread.sleep(20)
        }
        throw AssertionError("Timed out waiting for: $what")
    }

    private class ControllableTransport(
        private val onPresence: (paneId: String, viewer: String, close: Boolean) -> Boolean,
    ) {
        val linkOpens = AtomicInteger(0)
        val linkCloses = AtomicInteger(0)
        val attachCount = AtomicInteger(0)
        val attachNonces = CopyOnWriteArrayList<String>()
        val receivedChunks = CopyOnWriteArrayList<String>()
        val presenceViewers = CopyOnWriteArrayList<String>()
        @Volatile private var activeOutput: PipedOutputStream? = null

        fun openLink(): PaneLink {
            linkOpens.incrementAndGet()
            val closed = AtomicBoolean(false)
            return object : PaneLink {
                @Volatile private var channel: PaneChannel? = null

                override fun openAttach(command: String, pty: HostConnection.Pty): PaneChannel {
                    if (closed.get()) throw IOException("link closed")
                    val count = attachCount.incrementAndGet()
                    val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(command)!!.groupValues[1]
                    attachNonces += nonce
                    val outPipe = PipedOutputStream()
                    val inPipe = PipedInputStream(outPipe, 64 * 1024)
                    activeOutput = outPipe
                    outPipe.write("READY-BANNER\r\n\u001b]2;zmx-role;$nonce:leader:$count\u001b\\".toByteArray())
                    outPipe.flush()
                    val ch = object : PaneChannel {
                        override val stdout: InputStream get() = inPipe
                        override fun write(bytes: ByteArray) {
                            if (closed.get()) throw IOException("channel closed")
                            receivedChunks += String(bytes, Charsets.UTF_8)
                        }
                        override fun resize(columns: Int, rows: Int) {}
                        override fun awaitExit(timeoutMs: Long): Int? = null
                        override fun close() {
                            runCatching { outPipe.close() }
                            runCatching { inPipe.close() }
                        }
                    }
                    channel = ch
                    return ch
                }

                override fun questionPresence(paneId: String, viewer: String, close: Boolean): Boolean {
                    if (!close) presenceViewers += viewer
                    return onPresence(paneId, viewer, close)
                }

                override fun run(command: String, stdin: String?, timeoutMs: Long): HostConnection.Result =
                    HostConnection.Result(0, """{"ok":true,"result":{"remote":{"sessions":[]}}}""", "")

                override fun close() {
                    if (closed.compareAndSet(false, true)) {
                        linkCloses.incrementAndGet()
                        runCatching { channel?.close() }
                    }
                }
            }
        }

        fun pushOutput(text: String) {
            val out = activeOutput ?: throw AssertionError("No active attach output stream")
            synchronized(out) {
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
    }

    @Test
    fun failedPresenceRenewalKeepsLiveTerminalOpenBlocksInputThenRecovers() {
        val allowPresence = AtomicBoolean(true)
        val failByException = AtomicBoolean(false)
        val transport = ControllableTransport { _, _, close ->
            if (close) true
            else if (failByException.get()) throw IOException("transient presence channel failure")
            else allowPresence.get()
        }
        val statusClearReasons = CopyOnWriteArrayList<String>()
        val drafts = ComposeDrafts()
        val controller = PaneController.withLink(
            openLink = transport::openLink,
            pane = pane,
            agent = false,
            redrawDelayMs = 100,
            presenceEveryMs = 150,
            backoffMs = { 100 },
        )
        controller.onTyped = { bytes ->
            statusClearReasons += when {
                bytes.size == 1 && bytes[0] == 0x03.toByte() -> "interrupt"
                bytes.size == 1 && bytes[0] == 0x0D.toByte() -> "submit"
                else -> "key"
            }
        }

        // Verify starting with Insert (false) survives scoped Send mutation and is restored after teardown
        ComposePrefs.setSends(rule.activity, false)
        withComposeSends(true) {
            rule.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    TerminalScreen(
                        title = "dev-shell",
                        controller = controller,
                        drafts = drafts,
                        draftPane = pane.identity,
                        draftSession = "device-session",
                    )
                }
            }

            val view = terminalView()
            until("Live and presenceOk") { controller.state.value == PaneController.Phase.Live && controller.presenceOk }
            until("READY-BANNER rendered in TerminalView") { transcript(view).contains("READY-BANNER") }

            assertEquals(1, transport.linkOpens.get())
            assertEquals(0, transport.linkCloses.get())
            assertEquals(1, transport.attachCount.get())
            val initialNonce = transport.attachNonces.single()

            // 1. Fail presence renewal by exception — attach must stay open
            allowPresence.set(false)
            failByException.set(true)
            until("presenceOk drops to false") { !controller.presenceOk }

            // 2. Live PTY output continues to render on TerminalView without reconnect or replay
            transport.pushOutput("ALIVE-DURING-GAP\r\n")
            until("ALIVE-DURING-GAP rendered") { transcript(view).contains("ALIVE-DURING-GAP") }

            val duringGapTranscript = transcript(view)
            assertEquals(PaneController.Phase.Live, controller.state.value)
            assertEquals(1, transport.attachCount.get())
            assertEquals(listOf(initialNonce), transport.attachNonces.toList())
            assertEquals(0, transport.linkCloses.get())
            assertEquals("READY-BANNER must not replay", 1, Regex("READY-BANNER").findAll(duringGapTranscript).count())

            // 3. Typing via KeyBar and TerminalView InputConnection is ignored; ComposePanel keeps ONE draft through the gap
            rule.onNodeWithText("Esc").performClick()
            rule.runOnIdle {
                val ic = view.onCreateInputConnection(EditorInfo())
                assertNotNull(ic)
                ic!!.commitText("x", 1)
            }
            val composeDesc = rule.activity.getString(R.string.key_compose)
            rule.onNodeWithContentDescription(composeDesc).performClick()
            rule.onNodeWithTag("compose-field").performTextInput("run-after-recovery")
            rule.waitForIdle()
            rule.onNodeWithTag("compose-reason").assertExists()
            rule.onNodeWithTag("compose-send").assertIsNotEnabled()
            assertEquals("run-after-recovery", drafts.text(pane.identity))
            assertTrue("writer drained during gap", controller.awaitWriterIdle())

            assertTrue("Zero bytes must be sent during unacknowledged presence", transport.receivedChunks.isEmpty())
            assertTrue("Zero status.clear events during unacknowledged presence", statusClearReasons.isEmpty())

            // 4. Presence recovers: the same kept draft is now enabled and submitted via Send
            failByException.set(false)
            allowPresence.set(true)
            until("presenceOk recovers to true") { controller.presenceOk }
            rule.waitForIdle()

            transport.pushOutput("AFTER-RECOVERY\r\n")
            until("AFTER-RECOVERY rendered") { transcript(view).contains("AFTER-RECOVERY") }

            rule.onNodeWithTag("compose-field").assertTextEquals("run-after-recovery")
            rule.onNodeWithTag("compose-send").assertIsEnabled()
            rule.onNodeWithTag("compose-send").performClick()

            // Wait for paste flush, let main scope arm the 300ms Return timer, then advance mainClock past GAP_MS
            assertTrue("writer drained after paste", controller.awaitWriterIdle())
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(ComposeSend.GAP_MS + 100)
            rule.waitForIdle()
            assertTrue("writer drained after Send", controller.awaitWriterIdle())
            until("draft paste and Return delivered (got=${transport.receivedChunks})") { transport.receivedChunks.size == 2 }

            rule.onNodeWithTag("compose-panel").assertDoesNotExist()
            assertNull("draft cleared after accepted Send", drafts.text(pane.identity))
            assertEquals(listOf("run-after-recovery", "\r"), transport.receivedChunks.toList())
            assertEquals(listOf("key", "submit"), statusClearReasons.toList())

            // 5. Send exactly one fresh keystroke through real TerminalView InputConnection
            rule.runOnIdle {
                val ic = view.onCreateInputConnection(EditorInfo())
                assertNotNull(ic)
                ic!!.commitText("k", 1)
            }
            until("single keystroke 'k' delivered") { transport.receivedChunks.size == 3 }
            assertTrue("writer drained after keystroke", controller.awaitWriterIdle())

            assertEquals(listOf("run-after-recovery", "\r", "k"), transport.receivedChunks.toList())
            assertEquals(listOf("key", "submit", "key"), statusClearReasons.toList())
            assertEquals(PaneController.Phase.Live, controller.state.value)
            assertEquals(1, transport.attachCount.get())
            assertEquals(listOf(initialNonce), transport.attachNonces.toList())
            assertEquals(0, transport.linkCloses.get())
            assertEquals("READY-BANNER must still appear only once", 1, Regex("READY-BANNER").findAll(transcript(view)).count())
        }
        assertFalse("Insert preference must be restored after test mutation", ComposePrefs.sends(rule.activity))
    }

    @Test
    fun delayedRenewalFromRetiredViewerDoesNotReopenPresenceOrInput() {
        val renewalEntered = CountDownLatch(1)
        val allowDelayedReply = CountDownLatch(1)
        val closePresenceSeen = CountDownLatch(1)
        val calls = AtomicInteger(0)

        val transport = ControllableTransport { _, _, close ->
            if (close) {
                closePresenceSeen.countDown()
                true
            } else if (calls.incrementAndGet() == 2) {
                renewalEntered.countDown()
                allowDelayedReply.await(5, TimeUnit.SECONDS)
                true
            } else {
                true
            }
        }

        val statusClears = CopyOnWriteArrayList<String>()
        val controller = PaneController.withLink(
            openLink = transport::openLink,
            pane = pane,
            agent = false,
            redrawDelayMs = 100,
            presenceEveryMs = 120,
            backoffMs = { 100 },
        )
        controller.onTyped = { statusClears += String(it, Charsets.UTF_8) }

        var mounted by mutableStateOf(true)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                if (mounted) TerminalScreen(title = "dev-shell", controller = controller)
            }
        }

        until("Live and presenceOk") { controller.state.value == PaneController.Phase.Live && controller.presenceOk }
        assertTrue("Second presence renewal should enter", renewalEntered.await(5, TimeUnit.SECONDS))

        // Unmount TerminalScreen -> DisposableEffect calls controller.close(), retiring this viewer
        rule.runOnIdle { mounted = false }
        rule.waitForIdle()
        assertFalse("presenceOk immediately false after close", controller.presenceOk)
        assertTrue("--close presence reached transport", closePresenceSeen.await(5, TimeUnit.SECONDS))

        // Release delayed positive renewal and join this controller's pane-presence thread (proves commit ran)
        allowDelayedReply.countDown()
        assertTrue("pane-presence thread should exit after processing delayed reply", controller.awaitPresenceStopped())

        assertFalse("Delayed renewal from retired viewer must stay ignored", controller.presenceOk)
        assertNull("writeUser rejected after close", controller.writeUser("z".toByteArray()))
        assertTrue("writer drained after retirement", controller.awaitWriterIdle())
        assertTrue("Zero bytes sent after retirement", transport.receivedChunks.isEmpty())
        assertTrue("Zero status.clear after retirement", statusClears.isEmpty())
    }
}
