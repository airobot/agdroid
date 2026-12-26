package dev.agdroid.ssh

import com.termux.terminal.RemotePty
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import dev.agdroid.core.CatalogEndpoint
import dev.agdroid.core.CatalogPane
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Продление `question presence` не должно рвать живой `zmx attach` (W13a), ввод и `status.clear`
 * ждут подтверждения аренды, очередь записи и отложенный Return не проносят ввод через потерю аренды,
 * запоздавший ответ ушедшего зрителя/соединения игнорируется, а сбой `grid()` до attach сбрасывает мёртвый линк.
 */
class PanePresenceTest {
    private val mac = FakeMac()
    private val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
    private val pane = CatalogPane(
        "11111111-1111-1111-1111-111111111111", "agterm-11111111111111111111111111111111",
        CatalogEndpoint("/Applications/agterm.app/Contents/MacOS/zmx", "/Users/me/zmx"),
    )
    private val controllers = CopyOnWriteArrayList<PaneController>()
    private var stream: PresentStream? = null

    @After
    fun tearDown() {
        stream?.close()
        controllers.forEach { it.close() }
        mac.close()
    }

    private fun connect() = HostConnection.open(
        "127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone),
    )

    private inner class Screen(val c: PaneController) : RemotePty.Sink {
        val text = StringBuffer()
        val grids = CopyOnWriteArrayList<String>()
        private val osc = Regex("\u001b]2;zmx-role;([^\u001b]*)\u001b\\\\")
        override fun onGrid(columns: Int, rows: Int) { grids += "${columns}x$rows" }
        override fun onBytes(data: ByteArray, count: Int) {
            val chunk = String(data, 0, count, Charsets.UTF_8)
            text.append(osc.replace(chunk) { c.onRoleReport(it.groupValues[1]); "" })
        }
        override fun onExit(code: Int) {}
    }

    private fun waitFor(seconds: Long = 5, what: String, cond: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (System.nanoTime() < end) {
            if (cond()) return
            Thread.sleep(15)
        }
        throw AssertionError("не дождались: $what")
    }

    private fun attachNonce(index: Int): String =
        Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(mac.attaches[index])!!.groupValues[1]

    private fun drainPresent(): List<String> {
        val list = mutableListOf<String>()
        while (true) {
            val next = mac.presentReceived.poll() ?: break
            list += next
        }
        return list
    }

    private fun isTypedStatusClear(frame: String): Boolean =
        frame.contains("\"kind\":\"status.clear\"") && !frame.contains("\"reason\":\"select\"")

    @Test
    fun transientProbeAndPresenceFailureKeepLiveAttachBlockInputAndRecover() {
        val present = PresentStream(::connect, "22222222-2222-2222-2222-222222222222", pane.identity, backoffMs = { 100 })
        stream = present
        present.start()
        waitFor(what = "PresentStream LIVE") { present.link.value == PresentStream.Link.LIVE }

        val controller = PaneController(::connect, pane, agent = false, redrawDelayMs = 100, presenceEveryMs = 120, backoffMs = { 100 })
        controllers += controller
        controller.onTyped = present::typed
        val screen = Screen(controller)
        controller.start(50, 26, screen)

        waitFor(what = "Live & presenceOk") { controller.state.value == PaneController.Phase.Live && controller.presenceOk }
        present.setLeading(true)
        // Независимый кадр select уходит при захвате лидерства — отделяем его от typed status.clear
        mac.awaitPresent { it.contains("\"kind\":\"status.clear\"") && it.contains("\"reason\":\"select\"") }
        val initialFrames = drainPresent()
        assertTrue("до ввода не должно быть typed status.clear", initialFrames.none(::isTypedStatusClear))

        assertEquals(1, mac.attaches.size)
        val firstNonce = attachNonce(0)
        assertEquals("hello", screen.text.toString())

        // Сбой пробы version --json + пустой ответ question presence (handler возвращает null — проверяем и FakeMac)
        mac.failVersionExec = true
        mac.presenceHandler = { cmd -> if (cmd.contains("--close")) """{"ok":true}""" else null }
        waitFor(what = "presenceOk == false") { !controller.presenceOk }

        // Живой канал продолжает доставлять вывод без повтора (hello по-прежнему один раз)
        mac.attachOut!!("|during-gap")
        waitFor(what = "output during unacknowledged gap") { screen.text.toString().contains("|during-gap") }
        assertEquals(PaneController.Phase.Live, controller.state.value)
        assertEquals(1, mac.attaches.size)
        assertEquals(firstNonce, attachNonce(0))
        assertEquals("hello|during-gap", screen.text.toString())

        // Ввод и typed status.clear во время неподтверждённой аренды блокируются полностью
        controller.write("a".toByteArray(), 0, 1)
        controller.write("\r".toByteArray(), 0, 1)
        controller.write(byteArrayOf(0x03), 0, 1)
        assertTrue("writer idle", controller.awaitWriterIdle())
        assertNull("ввод не должен уходить при presenceOk == false", mac.attachInput.poll())
        // Проталкиваем асинхронную очередь PresentStream.writer барьером ping -> ack до снятия запрета
        mac.presentOut!!("""{"gen":7,"kind":"ping","rev":2}""")
        val gapFrames = mutableListOf<String>()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        var sawAck = false
        while (System.nanoTime() < deadline) {
            val frame = mac.presentReceived.poll(100, TimeUnit.MILLISECONDS) ?: continue
            gapFrames += frame
            if (frame.contains("\"kind\":\"ack\"")) { sawAck = true; break }
        }
        assertTrue("PresentStream должен ответить ack на ping-барьер", sawAck)
        assertTrue("typed status.clear не должен уходить при presenceOk == false: $gapFrames", gapFrames.none(::isTypedStatusClear))

        // Восстановление продления: тот же attach, и ровно один символ + typed status.clear("key")
        mac.presenceHandler = { """{"ok":true}""" }
        waitFor(what = "presenceOk == true again") { controller.presenceOk }
        mac.attachOut!!("|after-recovery")
        waitFor(what = "output after recovery") { screen.text.toString().contains("|after-recovery") }

        controller.write("z".toByteArray(), 0, 1)
        assertTrue("writer idle after recovery key", controller.awaitWriterIdle())
        assertEquals('z'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))
        assertNull("ровно одна клавиша после восстановления", mac.attachInput.poll())
        val keyClear = mac.awaitPresent { isTypedStatusClear(it) }
        assertTrue("ожидался reason=key: $keyClear", keyClear.contains("\"reason\":\"key\""))
        assertTrue("остальных typed status.clear нет", drainPresent().none(::isTypedStatusClear))

        assertEquals(PaneController.Phase.Live, controller.state.value)
        assertEquals(1, mac.attaches.size)
        assertEquals(firstNonce, attachNonce(0))
        assertEquals("hello|during-gap|after-recovery", screen.text.toString())
    }

    @Test
    fun delayedPresenceRenewalFromRetiredViewerIsIgnored() {
        val renewalEntered = CountDownLatch(1)
        val allowDelayedReply = CountDownLatch(1)
        val closePresenceSeen = CountDownLatch(1)
        val calls = AtomicInteger(0)

        mac.presenceHandler = { cmd ->
            if (cmd.contains("--close")) {
                closePresenceSeen.countDown()
                """{"ok":true}"""
            } else {
                if (calls.incrementAndGet() == 2) {
                    renewalEntered.countDown()
                    allowDelayedReply.await(5, TimeUnit.SECONDS)
                }
                """{"ok":true}"""
            }
        }

        val controller = PaneController(::connect, pane, agent = false, redrawDelayMs = 100, presenceEveryMs = 100, backoffMs = { 100 })
        controllers += controller
        controller.start(50, 26, Screen(controller))

        waitFor(what = "Live & presenceOk") { controller.state.value == PaneController.Phase.Live && controller.presenceOk }
        assertTrue("второе продление должно начаться", renewalEntered.await(5, TimeUnit.SECONDS))

        // Закрываем контроллер (выводим зрителя из строя), пока второе продление ещё в полёте
        controller.close()
        assertFalse("после close() presenceOk сразу false", controller.presenceOk)
        assertTrue("снятие аренды --close дошло до мака", closePresenceSeen.await(5, TimeUnit.SECONDS))

        // Завершаем запоздавший ответ ok:true от старого зрителя и ждём выхода потока pane-presence
        allowDelayedReply.countDown()
        assertTrue("поток pane-presence должен завершиться после обработки ответа", controller.awaitPresenceStopped())

        assertFalse("запоздавший ответ закрытого зрителя не должен вернуть presenceOk", controller.presenceOk)
        assertNull("writeUser после close отклонён", controller.writeUser("q".toByteArray()))
        assertTrue("writer idle", controller.awaitWriterIdle())
        assertNull("ввод в закрытый контроллер не уходит", mac.attachInput.poll())
    }

    @Test
    fun delayedPresenceRenewalFromDroppedConnectionCannotFlipNewAttach() {
        val staleRenewalEntered = CountDownLatch(1)
        val allowStaleReply = CountDownLatch(1)
        val linkBOpened = CountDownLatch(1)
        val linkBPresenceEntered = CountDownLatch(1)
        val allowLinkBReply = CountDownLatch(1)
        val linkCount = AtomicInteger(0)
        val receivedBytes = CopyOnWriteArrayList<Byte>()
        val typedCallbacks = AtomicInteger(0)

        val controller = PaneController.withLink(
            openLink = {
                val id = linkCount.incrementAndGet()
                val outPipe = PipedOutputStream()
                val inPipe = PipedInputStream(outPipe)
                val calls = AtomicInteger(0)
                object : PaneLink {
                    override fun openAttach(command: String, pty: HostConnection.Pty): PaneChannel {
                        val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(command)!!.groupValues[1]
                        outPipe.write("hello-$id\u001b]2;zmx-role;$nonce:leader:$id\u001b\\".toByteArray())
                        outPipe.flush()
                        if (id == 2) linkBOpened.countDown()
                        return object : PaneChannel {
                            override val stdout: InputStream get() = inPipe
                            override fun write(bytes: ByteArray) { bytes.forEach { receivedBytes += it } }
                            override fun resize(columns: Int, rows: Int) {}
                            override fun awaitExit(timeoutMs: Long): Int? = null
                            override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                        }
                    }

                    override fun questionPresence(paneId: String, viewer: String, close: Boolean): Boolean {
                        if (close) return true
                        return if (id == 1) {
                            when (calls.incrementAndGet()) {
                                1 -> true
                                else -> {
                                    staleRenewalEntered.countDown()
                                    // Обрываем первый attach, пока продление по link A в полёте
                                    runCatching { outPipe.close() }
                                    allowStaleReply.await(5, TimeUnit.SECONDS)
                                    true
                                }
                            }
                        } else {
                            // Держим первый ответ link B: сам вход сюда после освобождения A доказывает,
                            // что поток pane-presence уже обработал запоздавший ответ true от link A.
                            linkBPresenceEntered.countDown()
                            allowLinkBReply.await(5, TimeUnit.SECONDS)
                            true
                        }
                    }

                    override fun run(command: String, stdin: String?, timeoutMs: Long) =
                        HostConnection.Result(0, "", "")

                    override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                }
            },
            pane = pane,
            agent = false,
            redrawDelayMs = 50,
            presenceEveryMs = 100,
            backoffMs = { 50 },
        )
        controllers += controller
        controller.onTyped = { typedCallbacks.incrementAndGet() }
        controller.start(50, 26, Screen(controller))

        assertTrue("продление на link A началось", staleRenewalEntered.await(5, TimeUnit.SECONDS))
        assertTrue("link B переоткрыл attach", linkBOpened.await(5, TimeUnit.SECONDS))
        waitFor(what = "Live на link B") { controller.state.value == PaneController.Phase.Live && linkCount.get() == 2 }
        assertFalse("до ответа link B аренда не подтверждена", controller.presenceOk)

        // Отпускаем запоздавший ответ true от link A и ждём, пока тот же поток pane-presence войдёт в link B
        allowStaleReply.countDown()
        assertTrue("поток pane-presence обработал A и вошёл в B", linkBPresenceEntered.await(5, TimeUnit.SECONDS))

        // Пока ответ B удерживается: если бы страж был сломан, presenceOk здесь уже стал бы true
        assertFalse("запоздавший ответ link A не должен включить presenceOk", controller.presenceOk)
        assertNull("ввод заблокирован до подтверждения link B", controller.writeUser("x".toByteArray()))
        assertTrue("writer idle", controller.awaitWriterIdle())
        assertTrue("ввод всё ещё заблокирован", receivedBytes.isEmpty())
        assertEquals(0, typedCallbacks.get())

        // Теперь разрешаем link B подтвердить аренду и проверяем, что ввод ожил
        allowLinkBReply.countDown()
        waitFor(what = "presenceOk после ответа link B") { controller.presenceOk }
        controller.write("k".toByteArray(), 0, 1)
        assertTrue("writer idle after k", controller.awaitWriterIdle())
        assertEquals(listOf('k'.code.toByte()), receivedBytes.toList())
        assertEquals(1, typedCallbacks.get())
    }

    @Test
    fun keepHostSizeRetiresDeadPreAttachLinkAndRetriesOnceWithOriginalClaim() {
        val linkOpens = AtomicInteger(0)
        val linkAClosed = AtomicBoolean(false)
        val linkBPresenceEntered = CountDownLatch(1)
        val allowLinkBPresence = CountDownLatch(1)
        val attachCommands = CopyOnWriteArrayList<String>()
        val attachSizes = CopyOnWriteArrayList<String>()
        val receivedBytes = CopyOnWriteArrayList<Byte>()

        val controller = PaneController.withLink(
            openLink = {
                val id = linkOpens.incrementAndGet()
                val outPipe = PipedOutputStream()
                val inPipe = PipedInputStream(outPipe)
                object : PaneLink {
                    override fun openAttach(command: String, pty: HostConnection.Pty): PaneChannel {
                        attachCommands += command
                        attachSizes += "${pty.cols}x${pty.rows}"
                        val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(command)!!.groupValues[1]
                        outPipe.write("ok\u001b]2;zmx-role;$nonce:leader:$id\u001b\\".toByteArray())
                        outPipe.flush()
                        return object : PaneChannel {
                            override val stdout: InputStream get() = inPipe
                            override fun write(bytes: ByteArray) { bytes.forEach { receivedBytes += it } }
                            override fun resize(columns: Int, rows: Int) {}
                            override fun awaitExit(timeoutMs: Long): Int? = null
                            override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                        }
                    }

                    override fun questionPresence(paneId: String, viewer: String, close: Boolean): Boolean {
                        if (close) return true
                        return if (id == 1) {
                            true
                        } else {
                            linkBPresenceEntered.countDown()
                            allowLinkBPresence.await(5, TimeUnit.SECONDS)
                            true
                        }
                    }

                    override fun run(command: String, stdin: String?, timeoutMs: Long): HostConnection.Result {
                        if (id == 1) throw IOException("link A died during screen query")
                        return HostConnection.Result(0, "78 142 56 2 9 0\nprompt", "")
                    }

                    override fun close() {
                        if (id == 1) linkAClosed.set(true)
                        runCatching { outPipe.close() }
                        runCatching { inPipe.close() }
                    }
                }
            },
            pane = pane,
            agent = false,
            redrawDelayMs = 50,
            presenceEveryMs = 100,
            backoffMs = { 50 },
            keepHostSize = { true },
        )
        controllers += controller
        val screen = Screen(controller)
        controller.start(50, 26, screen)

        waitFor(what = "SizeUnread after link A screen failure") { controller.state.value == PaneController.Phase.SizeUnread }
        assertTrue("упавший до-attach link A должен быть закрыт", linkAClosed.get())
        assertFalse("аренда сброшена вместе с link A", controller.presenceOk)
        assertTrue("attach ещё не открывался", attachCommands.isEmpty())

        // «Повторить» открывает link B ровно один раз с размером хоста и исходным claim
        controller.retrySize()
        waitFor(what = "Live on link B") { controller.state.value == PaneController.Phase.Live }
        assertTrue("link B начал продление аренды", linkBPresenceEntered.await(5, TimeUnit.SECONDS))
        assertEquals("link B открыт ровно один раз после link A", 2, linkOpens.get())
        assertEquals(1, attachCommands.size)
        assertTrue("сохранён исходный ZMX_MANAGED_CLAIM=1", attachCommands[0].contains("'ZMX_MANAGED_CLAIM=1'"))
        assertEquals(listOf("142x56"), attachSizes.toList())
        assertEquals(listOf("142x56"), screen.grids.toList())

        // Пока link B не подтвердил аренду, ввод заблокирован
        assertFalse(controller.presenceOk)
        assertNull(controller.writeUser("a".toByteArray()))
        assertTrue(controller.awaitWriterIdle())
        assertTrue(receivedBytes.isEmpty())

        // После подтверждения link B ввод проходит
        allowLinkBPresence.countDown()
        waitFor(what = "presenceOk on link B") { controller.presenceOk }
        controller.write("b".toByteArray(), 0, 1)
        assertTrue(controller.awaitWriterIdle())
        assertEquals(listOf('b'.code.toByte()), receivedBytes.toList())
    }

    @Test
    fun keepHostSizeKeepsHealthyLinkOnMalformedScreenReply() {
        val linkOpens = AtomicInteger(0)
        val linkCloses = AtomicInteger(0)
        val screenCalls = AtomicInteger(0)

        val controller = PaneController.withLink(
            openLink = {
                linkOpens.incrementAndGet()
                val outPipe = PipedOutputStream()
                val inPipe = PipedInputStream(outPipe)
                object : PaneLink {
                    override fun openAttach(command: String, pty: HostConnection.Pty): PaneChannel {
                        val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(command)!!.groupValues[1]
                        outPipe.write("ok\u001b]2;zmx-role;$nonce:leader:1\u001b\\".toByteArray())
                        outPipe.flush()
                        return object : PaneChannel {
                            override val stdout: InputStream get() = inPipe
                            override fun write(bytes: ByteArray) {}
                            override fun resize(columns: Int, rows: Int) {}
                            override fun awaitExit(timeoutMs: Long): Int? = null
                            override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                        }
                    }

                    override fun questionPresence(paneId: String, viewer: String, close: Boolean) = true

                    override fun run(command: String, stdin: String?, timeoutMs: Long): HostConnection.Result =
                        if (screenCalls.incrementAndGet() == 1) HostConnection.Result(1, "not-a-grid", "")
                        else HostConnection.Result(0, "78 120 40 2 9 0\nprompt", "")

                    override fun close() {
                        linkCloses.incrementAndGet()
                        runCatching { outPipe.close() }
                        runCatching { inPipe.close() }
                    }
                }
            },
            pane = pane,
            agent = false,
            redrawDelayMs = 50,
            presenceEveryMs = 10_000,
            keepHostSize = { true },
        )
        controllers += controller
        controller.start(50, 26, Screen(controller))

        waitFor(what = "SizeUnread on malformed size") { controller.state.value == PaneController.Phase.SizeUnread }
        assertEquals("здоровый линк не закрывается из-за плохого ответа screen", 0, linkCloses.get())
        assertTrue("аренда на здоровом линке сохранилась", controller.presenceOk)

        controller.retrySize()
        waitFor(what = "Live on same healthy link") { controller.state.value == PaneController.Phase.Live }
        assertEquals("повтор использовал тот же линк", 1, linkOpens.get())
        assertEquals(0, linkCloses.get())
    }

    @Test
    fun queuedWriteCannotCrossPresenceLossOrLossThenRecovery() {
        val backing = Executors.newSingleThreadExecutor { r -> Thread(r, "test-pane-writer").apply { isDaemon = true } }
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

        val presenceOkFlag = AtomicBoolean(true)
        val receivedBytes = CopyOnWriteArrayList<Byte>()
        val typedEvents = CopyOnWriteArrayList<String>()

        val controller = PaneController.withLink(
            openLink = {
                val outPipe = PipedOutputStream()
                val inPipe = PipedInputStream(outPipe)
                object : PaneLink {
                    override fun openAttach(command: String, pty: HostConnection.Pty): PaneChannel {
                        val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(command)!!.groupValues[1]
                        outPipe.write("ready\u001b]2;zmx-role;$nonce:leader:1\u001b\\".toByteArray())
                        outPipe.flush()
                        return object : PaneChannel {
                            override val stdout: InputStream get() = inPipe
                            override fun write(bytes: ByteArray) { bytes.forEach { receivedBytes += it } }
                            override fun resize(columns: Int, rows: Int) {}
                            override fun awaitExit(timeoutMs: Long): Int? = null
                            override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                        }
                    }

                    override fun questionPresence(paneId: String, viewer: String, close: Boolean): Boolean =
                        if (close) true else presenceOkFlag.get()

                    override fun run(command: String, stdin: String?, timeoutMs: Long) =
                        HostConnection.Result(0, "", "")

                    override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                }
            },
            pane = pane,
            agent = false,
            redrawDelayMs = 50,
            presenceEveryMs = 50,
            writer = barrierWriter,
        )
        controllers += controller
        controller.onTyped = { typedEvents += String(it, Charsets.UTF_8) }
        controller.start(50, 26, Screen(controller))
        waitFor(what = "Live & presenceOk") { controller.state.value == PaneController.Phase.Live && controller.presenceOk }

        try {
            // Случай 1: ввод поставлен в очередь, затем presence падает ДО выемки из очереди (loss alone)
            val enter1 = CountDownLatch(1)
            val release1 = CountDownLatch(1)
            gate.set(enter1 to release1)
            controller.write(byteArrayOf(0x1b), 0, 1) // Esc
            assertTrue("запись дошла до барьера перед dequeue", enter1.await(5, TimeUnit.SECONDS))

            presenceOkFlag.set(false)
            waitFor(what = "presenceOk == false") { !controller.presenceOk }

            release1.countDown()
            assertTrue("writer idle after case 1", controller.awaitWriterIdle())
            assertTrue("Esc из очереди не должен уйти при потере presence", receivedBytes.isEmpty())
            assertTrue("onTyped не должен сработать для отброшенной записи", typedEvents.isEmpty())

            // Случай 2: ввод поставлен в очередь, затем presence падает И восстанавливается ДО выемки (loss -> recovery)
            presenceOkFlag.set(true)
            waitFor(what = "presenceOk recovered") { controller.presenceOk }

            val enter2 = CountDownLatch(1)
            val release2 = CountDownLatch(1)
            gate.set(enter2 to release2)
            controller.write(byteArrayOf(0x1b), 0, 1) // устаревший Esc из старого поколения ввода
            assertTrue("запись 2 дошла до барьера перед dequeue", enter2.await(5, TimeUnit.SECONDS))

            presenceOkFlag.set(false)
            waitFor(what = "presenceOk dropped (case 2)") { !controller.presenceOk }
            presenceOkFlag.set(true)
            waitFor(what = "presenceOk recovered before dequeue (case 2)") { controller.presenceOk }

            release2.countDown()
            assertTrue("writer idle after case 2", controller.awaitWriterIdle())
            assertTrue("устаревший Esc не должен уйти даже после восстановления presence", receivedBytes.isEmpty())
            assertTrue("onTyped не должен сработать для устаревшего Esc", typedEvents.isEmpty())

            // Свежая клавиша после восстановления уходит ровно один раз
            controller.write("k".toByteArray(), 0, 1)
            assertTrue("writer idle after fresh key", controller.awaitWriterIdle())
            assertEquals(listOf('k'.code.toByte()), receivedBytes.toList())
            assertEquals(listOf("k"), typedEvents.toList())
        } finally {
            backing.shutdownNow()
        }
    }

    @Test
    fun bracketedPasteWritesSingleAtomicPayload() {
        val writes = CopyOnWriteArrayList<String>()
        val output = object : TerminalOutput() {
            override fun write(data: ByteArray, offset: Int, count: Int) {
                writes += String(data, offset, count, Charsets.UTF_8)
            }
            override fun titleChanged(oldTitle: String?, newTitle: String?) {}
            override fun onCopyTextToClipboard(text: String?) {}
            override fun onPasteTextFromClipboard() {}
            override fun onBell() {}
            override fun onColorsChanged() {}
        }
        val client = object : TerminalSessionClient {
            override fun onTextChanged(changedSession: TerminalSession) {}
            override fun onTitleChanged(changedSession: TerminalSession) {}
            override fun onSessionFinished(finishedSession: TerminalSession) {}
            override fun onCopyTextToClipboard(session: TerminalSession, text: String) {}
            override fun onPasteTextFromClipboard(session: TerminalSession) {}
            override fun onBell(session: TerminalSession) {}
            override fun onColorsChanged(session: TerminalSession) {}
            override fun onTerminalCursorStateChange(state: Boolean) {}
            override fun getTerminalCursorStyle(): Int? = null
            override fun logError(tag: String, message: String) {}
            override fun logWarn(tag: String, message: String) {}
            override fun logInfo(tag: String, message: String) {}
            override fun logDebug(tag: String, message: String) {}
            override fun logVerbose(tag: String, message: String) {}
            override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) {}
            override fun logStackTrace(tag: String, e: Exception) {}
        }
        val emulator = TerminalEmulator(output, 80, 24, 10, 20, 100, client)
        // Включаем DECSET 2004 (bracketed paste mode)
        val enable = "\u001b[?2004h".toByteArray()
        emulator.append(enable, enable.size)

        emulator.paste("hello\u001b\nworld")
        assertEquals("bracketed paste должен уходить одной атомарной записью", listOf("\u001b[200~hello\rworld\u001b[201~"), writes.toList())

        // Ввод, опустевший после удаления ESC/C1, не должен оборачиваться в маркеры DEC 2004
        writes.clear()
        assertEquals("", emulator.formatPaste("\u001b\u0085\u009b"))
        emulator.paste("\u001b\u0085\u009b")
        assertTrue("пустой после очистки paste не должен ничего писать", writes.isEmpty())
    }

    @Test
    fun higherGenerationLeaderRegainInvalidatesQueuedAndDelayedInputWhileDuplicateReportDoesNot() {
        val backing = Executors.newSingleThreadExecutor { r -> Thread(r, "test-regain-writer").apply { isDaemon = true } }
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

        val received = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val attachNonceRef = AtomicReference<String>()

        val controller = PaneController.withLink(
            openLink = {
                val outPipe = PipedOutputStream()
                val inPipe = PipedInputStream(outPipe)
                object : PaneLink {
                    override fun openAttach(command: String, pty: HostConnection.Pty): PaneChannel {
                        val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(command)!!.groupValues[1]
                        attachNonceRef.set(nonce)
                        outPipe.write("ready\u001b]2;zmx-role;$nonce:leader:1\u001b\\".toByteArray())
                        outPipe.flush()
                        return object : PaneChannel {
                            override val stdout: InputStream get() = inPipe
                            override fun write(bytes: ByteArray) { received += String(bytes, Charsets.UTF_8) }
                            override fun resize(columns: Int, rows: Int) {}
                            override fun awaitExit(timeoutMs: Long): Int? = null
                            override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                        }
                    }
                    override fun questionPresence(paneId: String, viewer: String, close: Boolean) = true
                    override fun run(command: String, stdin: String?, timeoutMs: Long) = HostConnection.Result(0, "", "")
                    override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                }
            },
            pane = pane,
            agent = false,
            redrawDelayMs = 50,
            presenceEveryMs = 10_000,
            writer = barrierWriter,
        )
        controllers += controller
        controller.onTyped = { typed += String(it, Charsets.UTF_8) }
        controller.start(50, 26, Screen(controller))
        waitFor(what = "Live & presenceOk") { controller.state.value == PaneController.Phase.Live && controller.presenceOk }
        val nonce = attachNonceRef.get()

        try {
            // 1. Повторный отчёт той же generation (дубль) не ломает уже выданный токен
            val tokenBeforeDup = controller.writeUser("a".toByteArray())!!
            assertTrue(controller.awaitWriterIdle())
            controller.onRoleReport("$nonce:leader:1")
            assertTrue("дубль отчёта сохраняет токен", controller.writeUser("\r".toByteArray(), expected = tokenBeforeDup) != null)
            assertTrue(controller.awaitWriterIdle())
            assertEquals(listOf("a", "\r"), received.toList())
            received.clear(); typed.clear()

            // 2. Возврат лидерства с большей generation (LEADER -> LEADER, gen 2) аннулирует очередь и токен Return
            val outcomes = CopyOnWriteArrayList<PaneController.WriteOutcome>()
            val enter = CountDownLatch(1)
            val release = CountDownLatch(1)
            gate.set(enter to release)
            val staleToken = controller.writeUser(byteArrayOf(0x1b)) { outcomes += it }!!
            assertTrue("Esc дошёл до барьера перед dequeue", enter.await(5, TimeUnit.SECONDS))

            controller.onRoleReport("$nonce:leader:2")
            assertEquals(PaneController.Phase.Live, controller.state.value)

            // Отложенный Return со старым токеном отклоняется сразу
            assertNull("Return со старым токеном после regain отклонён", controller.writeUser("\r".toByteArray(), expected = staleToken))

            // Отпускаем Esc из очереди — должен быть отброшен на dequeue
            release.countDown()
            assertTrue(controller.awaitWriterIdle())
            assertEquals(listOf(PaneController.WriteOutcome.Discarded), outcomes.toList())
            assertTrue("устаревшие байты не ушли после regain", received.isEmpty())
            assertTrue("onTyped не сработал", typed.isEmpty())

            // Свежая клавиша после regain проходит
            controller.write("k".toByteArray(), 0, 1)
            assertTrue(controller.awaitWriterIdle())
            assertEquals(listOf("k"), received.toList())
            assertEquals(listOf("k"), typed.toList())
        } finally {
            backing.shutdownNow()
        }
    }

    @Test
    fun eofRetiresSessionBeforeAwaitExitFinishes() {
        val backing = Executors.newSingleThreadExecutor { r -> Thread(r, "test-eof-writer").apply { isDaemon = true } }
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

        val awaitExitEntered = CountDownLatch(1)
        val releaseAwaitExit = CountDownLatch(1)
        val received = CopyOnWriteArrayList<String>()
        val typed = CopyOnWriteArrayList<String>()
        val outPipeRef = AtomicReference<PipedOutputStream>()

        val controller = PaneController.withLink(
            openLink = {
                val outPipe = PipedOutputStream()
                val inPipe = PipedInputStream(outPipe)
                outPipeRef.set(outPipe)
                object : PaneLink {
                    override fun openAttach(command: String, pty: HostConnection.Pty): PaneChannel {
                        val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(command)!!.groupValues[1]
                        outPipe.write("ready\u001b]2;zmx-role;$nonce:leader:1\u001b\\".toByteArray())
                        outPipe.flush()
                        return object : PaneChannel {
                            override val stdout: InputStream get() = inPipe
                            override fun write(bytes: ByteArray) { received += String(bytes, Charsets.UTF_8) }
                            override fun resize(columns: Int, rows: Int) {}
                            override fun awaitExit(timeoutMs: Long): Int? {
                                awaitExitEntered.countDown()
                                releaseAwaitExit.await(5, TimeUnit.SECONDS)
                                return 0
                            }
                            override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                        }
                    }
                    override fun questionPresence(paneId: String, viewer: String, close: Boolean) = true
                    override fun run(command: String, stdin: String?, timeoutMs: Long) = HostConnection.Result(0, "", "")
                    override fun close() { runCatching { outPipe.close() }; runCatching { inPipe.close() } }
                }
            },
            pane = pane,
            agent = false,
            redrawDelayMs = 50,
            presenceEveryMs = 10_000,
            writer = barrierWriter,
        )
        controllers += controller
        controller.onTyped = { typed += String(it, Charsets.UTF_8) }
        controller.start(50, 26, Screen(controller))
        waitFor(what = "Live & presenceOk") { controller.state.value == PaneController.Phase.Live && controller.presenceOk }

        try {
            val outcomes = CopyOnWriteArrayList<PaneController.WriteOutcome>()
            val enter = CountDownLatch(1)
            val release = CountDownLatch(1)
            gate.set(enter to release)
            val staleToken = controller.writeUser(byteArrayOf(0x1b)) { outcomes += it }!!
            assertTrue("Esc у барьера перед EOF", enter.await(5, TimeUnit.SECONDS))

            // Закрываем stdout (EOF) и держим awaitExit(1000)
            outPipeRef.get().close()
            assertTrue("attach вошёл в awaitExit после EOF", awaitExitEntered.await(5, TimeUnit.SECONDS))

            // Пока awaitExit ещё висит: и отложенный Return, и новая запись, и Esc из очереди должны быть отброшены
            assertNull("Return со старым токеном после EOF отклонён", controller.writeUser("\r".toByteArray(), expected = staleToken))
            assertNull("новая запись во время awaitExit отклонена", controller.writeUser("n".toByteArray()))

            release.countDown()
            assertTrue(controller.awaitWriterIdle())
            assertEquals(listOf(PaneController.WriteOutcome.Discarded), outcomes.toList())
            assertTrue("ни байта не ушло после EOF", received.isEmpty())
            assertTrue("onTyped не сработал после EOF", typed.isEmpty())

            releaseAwaitExit.countDown()
            waitFor(what = "Gone after awaitExit") { controller.state.value is PaneController.Phase.Gone }
        } finally {
            releaseAwaitExit.countDown()
            backing.shutdownNow()
        }
    }
}
