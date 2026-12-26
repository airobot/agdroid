package dev.agdroid.ssh

import com.termux.terminal.RemotePty
import dev.agdroid.core.CatalogEndpoint
import dev.agdroid.core.CatalogPane
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** Терминал панели против настоящего sshd с подставным zmx attach (docs/protocol/01 §3). */
class PaneIntegrationTest {
    private val mac = FakeMac()
    private val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
    private val pane = CatalogPane(
        "11111111-1111-1111-1111-111111111111", "agterm-11111111111111111111111111111111",
        CatalogEndpoint("/Applications/agterm.app/Contents/MacOS/zmx", "/Users/me/zmx"),
    )
    private var controller: PaneController? = null

    @After fun tearDown() { controller?.close(); Thread.sleep(200); mac.close() }

    /** Вместо эмулятора: копит вывод и, как эмулятор, вынимает отчёты о роли из OSC 2. */
    private inner class Screen(val c: PaneController) : RemotePty.Sink {
        val text = StringBuffer()
        val exits = CopyOnWriteArrayList<Int>()
        val grids = CopyOnWriteArrayList<String>()
        override fun onGrid(columns: Int, rows: Int) { grids += "${columns}x$rows" }
        private val osc = Regex("\u001b]2;zmx-role;([^\u001b]*)\u001b\\\\")
        override fun onBytes(data: ByteArray, count: Int) {
            val chunk = String(data, 0, count, Charsets.UTF_8)
            text.append(osc.replace(chunk) { c.onRoleReport(it.groupValues[1]); "" })
        }
        override fun onExit(code: Int) { exits += code }
    }

    private fun open(agent: Boolean = true, deadline: Long = 10_000, keepHostSize: Boolean = false): Pair<PaneController, Screen> {
        val c = PaneController(
            { HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) },
            pane, agent, openDeadlineMs = deadline, redrawDelayMs = 100, backoffMs = { 100 }, keepHostSize = { keepHostSize },
        )
        controller = c
        val screen = Screen(c)
        c.start(50, 26, screen)
        return c to screen
    }

    private fun waitFor(seconds: Long = 5, what: String, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) { if (cond()) return; Thread.sleep(30) }
        throw AssertionError("не дождались: $what")
    }

    @Test fun claimsLeadAndTypes() {
        val (c, screen) = open()
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
        assertTrue(mac.attaches[0].contains("'ZMX_MANAGED_CLAIM=1'"))
        assertEquals("50x26", mac.attachSizes[0])
        // отчёт о роли не попал на экран
        assertEquals("hello", screen.text.toString())
        // агенту после захвата уходит Ctrl+L
        assertEquals(0x0c, mac.attachInput.poll(3, TimeUnit.SECONDS))
        c.write("ls".toByteArray(), 0, 2)
        assertEquals('l'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))
        assertEquals('s'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))
        c.resize(60, 30)
        waitFor(what = "window-change") { mac.attachSizes.contains("60x30") }
    }

    @Test fun followerCannotType() {
        mac.attachRole = "follower"
        val (c, _) = open(agent = false)
        waitFor(what = "TakenBack") { c.state.value == PaneController.Phase.TakenBack }
        c.write("x".toByteArray(), 0, 1)
        assertEquals(null, mac.attachInput.poll(500, TimeUnit.MILLISECONDS))
        // «Забрать» — новый attach с захватом
        mac.attachRole = "leader"
        c.takeBack()
        waitFor(what = "второй attach") { mac.attaches.size == 2 }
        assertTrue(mac.attaches[1].contains("'ZMX_MANAGED_CLAIM=1'"))
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
    }

    @Test fun dropReconnectsWithReclaim() {
        val (c, _) = open(agent = false)
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
        val firstNonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(mac.attaches[0])!!.groupValues[1]
        mac.attachDrop!!()
        try { waitFor(what = "переподключение") { mac.attaches.size == 2 } } catch (e: AssertionError) { throw AssertionError("state=${c.state.value} attaches=${mac.attaches.size}") }
        // без claim, но с возвратом лидерства своим прошлым nonce
        assertFalse(mac.attaches[1].contains("ZMX_MANAGED_CLAIM"))
        assertTrue(mac.attaches[1].contains("'ZMX_MANAGED_RECLAIM=$firstNonce'"))
        waitFor(what = "Live снова") { c.state.value == PaneController.Phase.Live }
    }

    @Test fun exitMeansGone() {
        val (c, screen) = open(agent = false)
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
        mac.attachExit!!(0)
        waitFor(what = "Gone") { c.state.value is PaneController.Phase.Gone }
        waitFor(what = "конец для эмулятора") { screen.exits.isNotEmpty() }
        assertEquals(1, mac.attaches.size)
    }

    @Test fun noRoleReportFailsByDeadline() {
        mac.attachRole = "nonsense"
        val (c, _) = open(agent = false, deadline = 500)
        waitFor(what = "Failed") { c.state.value is PaneController.Phase.Failed }
    }

    @Test fun closingRedrawsAgentOnMac() {
        val (c, _) = open(agent = true)
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
        c.close()
        waitFor(what = "Ctrl+L маку") { mac.typed.contains("\u000c") }
        assertTrue(mac.commands.single { it.contains("' 'type' '") }.contains("'ZMX_DIR=/Users/me/zmx'"))
        // аренду снимаем после перерисовки, до закрытия соединения
        waitFor(what = "снятие аренды") { mac.presences.any { it.contains("--close") } }
        assertTrue(mac.commands.indexOfFirst { it.contains("' 'type' '") } < mac.commands.indexOfFirst { it.contains("--close") })
    }

    @Test fun claudeStartedLaterStillGetsRedraw() {
        // в каталоге при открытии агента не было, а на маке уже claude
        mac.foreground = "claude"
        val (c, _) = open(agent = false)
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
        assertEquals(0x0c, mac.attachInput.poll(3, TimeUnit.SECONDS))
        c.close()
        waitFor(what = "Ctrl+L маку") { mac.typed.contains("\u000c") }
    }

    @Test fun plainShellGetsNoCtrlL() {
        val (c, _) = open(agent = false)
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
        assertEquals(null, mac.attachInput.poll(1, TimeUnit.SECONDS))
        c.close()
        Thread.sleep(2500)
        assertTrue(mac.typed.isEmpty())
    }

    @Test fun presenceComesBeforeAttachAndIsClosedOnLeave() {
        val (c, _) = open(agent = false)
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
        val order = mac.commands.map { if (it.contains("question presence")) "presence" else if (it.contains("' 'attach' '")) "attach" else "" }.filter { it.isNotEmpty() }
        assertEquals(listOf("presence", "attach"), order.take(2))
        assertTrue(mac.presences[0].contains("--pane-id '\\''11111111-1111-1111-1111-111111111111'\\''"))
        val viewer = Regex("--viewer '\\\\''([0-9a-f-]+)").find(mac.presences[0])!!.groupValues[1]
        c.close()
        waitFor(what = "снятие аренды") { mac.presences.any { it.contains("--close") } }
        assertTrue("тот же viewer при снятии", mac.presences.last().contains(viewer))
    }

    @Test fun presenceIsRenewed() {
        val c = PaneController(
            { HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) },
            pane, false, redrawDelayMs = 100, presenceEveryMs = 300, backoffMs = { 100 },
        )
        controller = c
        c.start(50, 26, Screen(c))
        waitFor(what = "три продления") { mac.presences.size >= 3 }
    }

    private fun drainWriter(c: PaneController) {
        val done = java.util.concurrent.CountDownLatch(1)
        c.submitWriterBarrier { done.countDown() }
        assertTrue("writer did not drain", done.await(3, TimeUnit.SECONDS))
    }

    @Test fun inputWaitsForPresence() {
        // мак отказал в аренде: терминал виден, но ввод не уходит
        mac.presenceReply = """{"ok":false,"error":"no such pane"}"""
        val (c, _) = open(agent = false)
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
        assertFalse(c.presenceOk)
        assertFalse(c.presence.value)
        assertFalse(c.writeAccepted("x".toByteArray(), 0, 1))
        assertEquals(null, mac.attachInput.poll(500, TimeUnit.MILLISECONDS))
        // мак согласился — ввод пошёл
        mac.presenceReply = """{"ok":true}"""
        waitFor(what = "аренда") { c.presence.value }
        val typedEvents = CopyOnWriteArrayList<String>()
        c.onTyped = { typedEvents += String(it) }
        c.covered = true
        assertFalse(c.writeAccepted("z".toByteArray(), 0, 1))
        // VT-ответ эмулятора (DSR) проходит даже под страницей и не помечается как набранный пользователем
        c.writeReply("\u001b[0n".toByteArray(), 0, 4)
        val reply = (1..4).map { mac.attachInput.poll(3, TimeUnit.SECONDS)!!.toChar() }.joinToString("")
        assertEquals("\u001b[0n", reply)
        drainWriter(c)
        assertTrue("protocol reply must not be reported as typed", typedEvents.isEmpty())
        c.covered = false
        val genBefore = c.inputGeneration.value
        assertTrue(c.writeAccepted("y".toByteArray(), 0, 1))
        assertEquals('y'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))
        drainWriter(c)
        assertEquals(listOf("y"), typedEvents.toList())
        // повторный leader с большей generation zmx (без промежуточного follower) сдвигает поколение ввода
        val nonce = mac.attachNonce!!
        mac.attachWrite!!("\u001b]2;zmx-role;$nonce:leader:99\u001b\\".toByteArray())
        waitFor(what = "higher-gen leader") { c.inputGeneration.value > genBefore }
        assertEquals(PaneController.Phase.Live, c.state.value)
        assertFalse(c.writeIfGeneration(genBefore, "\r".toByteArray()))
        assertTrue(c.writeIfGeneration(c.inputGeneration.value, "!".toByteArray()))
        assertEquals('!'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))
    }

    @Test fun supersededAttachCleanupDoesNotCancelReplacementPendingReturn() {
        val (c, _) = open(agent = false)
        waitFor(what = "attach A live") { c.state.value == PaneController.Phase.Live && c.presence.value }
        val sessionA = c.currentSessionForTest!!

        // заменяем attach A на attach B
        c.takeBack()
        waitFor(what = "attach B live") {
            mac.attaches.size >= 2 && c.state.value == PaneController.Phase.Live &&
                c.currentSessionForTest != null && c.currentSessionForTest !== sessionA
        }
        val sessionB = c.currentSessionForTest!!
        val genB = c.inputGeneration.value
        assertTrue(c.sessionReady.value)

        val timers = mutableListOf<() -> Unit>()
        val send = dev.agdroid.core.ComposeSend(
            paste = { text, onDone ->
                val ok = c.writeAccepted(text.toByteArray(), 0, text.length) { r ->
                    onDone(
                        when (r) {
                            RemotePty.WriteResult.WRITTEN -> dev.agdroid.core.WriteOutcome.WRITTEN
                            RemotePty.WriteResult.DISCARDED -> dev.agdroid.core.WriteOutcome.DISCARDED
                            RemotePty.WriteResult.FAILED -> dev.agdroid.core.WriteOutcome.FAILED
                        },
                    )
                }
                if (ok) dev.agdroid.core.PasteOutcome.SENT else dev.agdroid.core.PasteOutcome.CLOSED
            },
            enter = { gen -> c.writeIfGeneration(gen, "\r".toByteArray()) },
            later = { _, action -> timers += action; ({}) },
            canSend = { c.state.value == PaneController.Phase.Live && c.presence.value && c.sessionReady.value && !c.covered },
            generation = { c.inputGeneration.value },
        )

        assertEquals(dev.agdroid.core.PasteOutcome.SENT, send.send("ok"))
        assertEquals('o'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))
        assertEquals('k'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))
        drainWriter(c)
        assertEquals(1, timers.size)

        // запоздавшее завершение вытесненного attach A не сдвигает поколение attach B и не сбрасывает его сессию
        c.releaseSession(sessionA)
        assertEquals(genB, c.inputGeneration.value)
        assertTrue(c.currentSessionForTest === sessionB)
        assertTrue(c.sessionReady.value)

        timers.single().invoke()
        assertEquals('\r'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))

        // а EOF активного attach B немедленно сбрасывает sessionReady и сдвигает поколение
        c.releaseSession(sessionB)
        assertEquals(null, c.currentSessionForTest)
        assertFalse(c.sessionReady.value)
        assertTrue(c.inputGeneration.value > genB)
    }

    @Test fun queuedReturnIsDiscardedWhenInvalidatedBeforeWriterDequeuesIt() {
        val (c, _) = open(agent = false)
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live && c.presence.value }
        val typedEvents = CopyOnWriteArrayList<String>()
        c.onTyped = { typedEvents += String(it) }

        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        c.submitWriterBarrier {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        assertTrue(entered.await(3, TimeUnit.SECONDS))

        // ставим Enter в занятую очередь writer при валидном поколении
        val staleGen = c.inputGeneration.value
        val results = CopyOnWriteArrayList<RemotePty.WriteResult>()
        assertTrue(c.writeIfGeneration(staleGen, "\r".toByteArray(), callback = { results += it }))

        // пока writer стоит на барьере, смена лидерства (Live -> Live большей generation) делает запись устаревшей
        val nonce = mac.attachNonce!!
        mac.attachWrite!!("\u001b]2;zmx-role;$nonce:leader:77\u001b\\".toByteArray())
        waitFor(what = "higher-gen leader") { c.inputGeneration.value > staleGen }

        // отпускаем барьер и ждём дренажа writer: ни '\r', ни onTyped не ушли, callback получил DISCARDED
        release.countDown()
        drainWriter(c)
        assertEquals(null, mac.attachInput.poll(200, TimeUnit.MILLISECONDS))
        assertTrue("discarded queued write must not invoke onTyped", typedEvents.isEmpty())
        assertEquals(listOf(RemotePty.WriteResult.DISCARDED), results.toList())

        // свежая отправка в новом поколении проходит, вызывает onTyped и callback WRITTEN
        assertTrue(c.writeIfGeneration(c.inputGeneration.value, "go\r".toByteArray(), callback = { results += it }))
        val got = (1..3).map { mac.attachInput.poll(3, TimeUnit.SECONDS)!!.toChar() }.joinToString("")
        assertEquals("go\r", got)
        drainWriter(c)
        assertEquals(listOf("go\r"), typedEvents.toList())
        assertEquals(listOf(RemotePty.WriteResult.DISCARDED, RemotePty.WriteResult.WRITTEN), results.toList())
    }

    @Test fun failedLocalWriteReportsFailedAndSuppressesOnTyped() {
        val (c, _) = open(agent = false)
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live && c.presence.value }
        val typedEvents = CopyOnWriteArrayList<String>()
        c.onTyped = { typedEvents += String(it) }

        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        c.submitWriterBarrier {
            entered.countDown()
            release.await(5, TimeUnit.SECONDS)
        }
        assertTrue(entered.await(3, TimeUnit.SECONDS))

        val results = CopyOnWriteArrayList<RemotePty.WriteResult>()
        val s = c.currentSessionForTest!!
        assertTrue(c.writeAccepted("fail".toByteArray(), 0, 4) { results += it })
        // закрываем stdin сессии до того, как writer дойдёт до write/flush (не меняя generation)
        runCatching { s.stdin.close() }
        release.countDown()
        drainWriter(c)
        assertEquals(listOf(RemotePty.WriteResult.FAILED), results.toList())
        assertTrue("failed write must not invoke onTyped", typedEvents.isEmpty())
    }

    // «Сохранять текущий размер»: attach в размере панели на маке, и размер телефона маку не уходит — иначе панель
    // на маке сжалась бы под телефон, ради чего настройка и есть
    @Test fun keptHostSizeAttachesAtTheMacSizeAndHoldsBackPhoneResizes() {
        val (c, screen) = open(keepHostSize = true)
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
        assertEquals("142x56", mac.attachSizes[0])
        assertEquals(listOf("142x56"), screen.grids.toList())
        c.resize(50, 26)
        c.write("x".toByteArray(), 0, 1) // после resize в той же очереди: дошёл ввод — дошёл бы и resize
        while (mac.attachInput.poll(3, TimeUnit.SECONDS).let { it != null && it != 'x'.code }) {}
        assertEquals(listOf("142x56"), mac.attachSizes.toList())
    }

    @Test fun unreadHostSizeWaitsThenOpensAtPhoneSize() {
        mac.screenReply = null
        val (c, screen) = open(keepHostSize = true)
        waitFor(what = "SizeUnread") { c.state.value == PaneController.Phase.SizeUnread }
        assertTrue("без attach, пока не выбрали", mac.attaches.isEmpty())
        c.openAtPhoneSize()
        waitFor(what = "Live") { c.state.value == PaneController.Phase.Live }
        assertEquals("50x26", mac.attachSizes[0])
        assertTrue(mac.attaches[0].contains("'ZMX_MANAGED_CLAIM=1'"))
        assertTrue(screen.grids.isEmpty())
    }
}
