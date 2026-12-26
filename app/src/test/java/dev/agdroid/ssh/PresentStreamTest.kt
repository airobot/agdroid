package dev.agdroid.ssh

import dev.agdroid.core.AskForm
import dev.agdroid.core.Presentation
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Поток презентации против FakeMac: hello, ack, отчёт о лиде, вопросы и страницы панели (02, 04 §3). */
class PresentStreamTest {
    private val mac = FakeMac()
    private val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
    private val pane = "11111111-1111-1111-1111-111111111111"
    private val pageId = "6AC1F12D-6865-4A48-9E7D-51A055FFBBC1"
    private var stream: PresentStream? = null
    private var rev = 10

    @After fun tearDown() { stream?.close(); Thread.sleep(200); mac.close() }

    private fun connect() = HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone))

    private fun start(silenceMs: Long = 30_000): PresentStream =
        PresentStream(::connect, "SESSION-1", pane, silenceMs = silenceMs, backoffMs = { 50 }).also { stream = it; it.start() }

    private fun live(s: PresentStream) = runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.LIVE } } }

    /** Кадр мака со следующим rev. */
    private fun send(kind: String, body: String) { mac.presentOut!!("""{"gen":7,"kind":"$kind","rev":${rev++},$body}""") }

    private fun leading(): PresentStream {
        val s = start(); live(s)
        s.setLeading(true)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
        return s
    }

    @Test fun helloFirstThenAckAndLeadReports() {
        val s = start()
        val hello = mac.awaitPresent { true }
        assertTrue(hello, hello.contains("\"kind\":\"hello\"") && hello.contains("\"mode\":\"mirror\""))
        assertTrue(mac.commands.any { it.contains("zmx present '\\''SESSION-1'\\''") })
        live(s)
        mac.awaitPresent { it == """{"gen":7,"kind":"lead.report","rev":0,"lead":{"leaders":[]}}""" }
        send("ping", "\"ping\":{}")
        mac.awaitPresent { it == """{"gen":7,"kind":"ack","rev":0}""" }
        s.setLeading(true)
        mac.awaitPresent { it == """{"gen":7,"kind":"lead.report","rev":0,"lead":{"leaders":["$pane"]}}""" }
        s.setLeading(false)
        mac.awaitPresent { it.contains("lead.report") && it.contains("\"leaders\":[]") }
    }

    @Test fun oldMacWithoutAsksOnlyNeedsUpdateAndIsNotRetried() {
        mac.presentHello = """{"gen":7,"hello":{"kinds":["lead.report"],"mode":"mirror","version":1},"kind":"hello","rev":0}"""
        val s = start()
        runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.NEEDS_UPDATE } } }
        Thread.sleep(300)
        assertEquals(1, mac.presents.get())
    }

    @Test fun endedStopsForGood() {
        val s = start(); live(s)
        send("ended", "\"ended\":{}")
        runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.ENDED } } }
        mac.presentDrop!!()
        Thread.sleep(300)
        assertEquals(1, mac.presents.get())
    }

    @Test fun droppedStreamReconnectsAndReportsAgain() {
        val s = leading()
        mac.presentDrop!!()
        runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.CONNECTING } } }
        live(s)
        assertEquals(2, mac.presents.get())
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) } // новый hello — новый отчёт
    }

    /** На телефоне необработанное исключение фонового потока роняет приложение (E2E это поймал): тут их не должно быть. */
    @Test fun noBackgroundThreadDiesOnDropAndClose() {
        val died = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> died += e }
        try {
            val s = leading()
            mac.presentDrop!!()
            runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.CONNECTING } } }
            live(s)
            s.close()
            Thread.sleep(1500) // сторож просыпается раз в секунду
        } finally { Thread.setDefaultUncaughtExceptionHandler(old) }
        assertTrue(died.joinToString { it.toString() }, died.isEmpty())
    }

    @Test fun silentMacIsDroppedByWatchdog() {
        val s = start(silenceMs = 300); live(s)
        runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.CONNECTING } } }
        live(s)
        assertTrue(mac.presents.get() >= 2)
    }

    @Test fun askIsShownOnlyWhileLeadingAndAnswered() {
        val s = start(); live(s)
        send("ask.request", """"ask":{"id":"A","owner":7,"offer":2,"title":"Q?","buttons":[{"id":"y","label":"Yes"}],"pane":"$pane"}""")
        mac.awaitPresent { it == """{"gen":7,"kind":"ask.rejected","rev":0,"ask":{"id":"A","owner":7,"offer":2}}""" } // не ведём — отказ
        s.setLeading(true)
        send("ask.request", """"ask":{"id":"B","owner":7,"offer":3,"title":"Q?","buttons":[{"id":"y","label":"Yes"},{"id":"n","label":"No"}],"pane":"$pane"}""")
        val a = runBlocking { withTimeout(5000) { s.ask.first { it != null }!! } }
        s.answer(a, AskForm.Answer("n"))
        mac.awaitPresent { it == """{"gen":7,"kind":"ask.resolve","rev":0,"ask":{"button":"n","id":"B","offer":3,"owner":7}}""" }
        assertTrue(s.sent.value) // карточка ждёт, пока мак снимет вопрос
        s.answer(a, AskForm.Answer("y")) // второй ответ не уходит
        send("ask.dismiss", """"ask":{"id":"B","owner":7}""")
        runBlocking { withTimeout(5000) { s.ask.first { it == null } } }
        assertTrue(mac.presentReceived.none { it.contains("\"button\":\"y\"") })
    }

    @Test fun askForOtherPaneIsRejectedFormIsShown() {
        val s = leading()
        send("ask.request", """"ask":{"id":"C","owner":7,"title":"Q?","buttons":[{"id":"y"}],"pane":"22222222-2222-2222-2222-222222222222"}""")
        mac.awaitPresent { it.contains("ask.rejected") && it.contains("\"id\":\"C\"") }
        send("ask.request", """"ask":{"id":"D","owner":7,"title":"N?","buttons":[{"id":"ok"}],"input":{"mode":"line","value":""}}""")
        val a = runBlocking { withTimeout(5000) { s.ask.first { it != null }!! } }
        assertEquals("D", a.id); assertTrue(a.input != null)
    }

    @Test fun pendingBatchAppliesItsFramesOnCommit() {
        val s = leading()
        // пачка как у agterm-server: JSON-массив кадров с gen/rev 0, порезанный на base64-куски
        val frames = """[{"ask":{"buttons":[{"id":"y","label":"Yes"}],"id":"P","owner":7,"title":"Held?"},"gen":0,"kind":"ask.request","rev":0}]""".toByteArray()
        val mid = frames.size / 2
        val enc = java.util.Base64.getEncoder()
        send("pending.chunk", """"pending":{"data":"${enc.encodeToString(frames.copyOfRange(0, mid))}","index":0}""")
        Thread.sleep(200)
        assertEquals(null, s.ask.value) // до commit ничего не применяется
        send("pending.chunk", """"pending":{"data":"${enc.encodeToString(frames.copyOfRange(mid, frames.size))}","index":1}""")
        send("pending.commit", """"pending":{}""")
        val a = runBlocking { withTimeout(5000) { s.ask.first { it != null }!! } }
        assertEquals("P", a.id)
    }

    @Test fun answeredAskIsNotRefusedOnLeave() {
        val s = leading()
        send("ask.request", """"ask":{"id":"H","owner":7,"title":"Q?","buttons":[{"id":"y"}]}""")
        val a = runBlocking { withTimeout(5000) { s.ask.first { it != null }!! } }
        s.answer(a, AskForm.Answer("y"))
        mac.awaitPresent { it.contains("ask.resolve") }
        s.setLeading(false)
        mac.awaitPresent { it.contains("lead.report") && it.contains("\"leaders\":[]") }
        Thread.sleep(300)
        assertTrue(mac.presentReceived.none { it.contains("ask.rejected") })
    }

    @Test fun losingLeadWithdrawsReportBeforeRejectingAsk() {
        val s = leading()
        send("ask.request", """"ask":{"id":"E","owner":7,"title":"Q?","buttons":[{"id":"y"}]}""")
        runBlocking { withTimeout(5000) { s.ask.first { it != null } } }
        s.setLeading(false)
        val first = mac.awaitPresent { it.contains("lead.report") || it.contains("ask.rejected") }
        assertTrue(first, first.contains("lead.report")) // отзыв раньше отказа (02 §4)
        mac.awaitPresent { it.contains("ask.rejected") && it.contains("\"id\":\"E\"") }
    }

    @Test fun dismissRemovesAsk() {
        val s = leading()
        send("ask.request", """"ask":{"id":"F","owner":7,"offer":4,"title":"Q?","buttons":[{"id":"y"}]}""")
        runBlocking { withTimeout(5000) { s.ask.first { it != null } } }
        send("ask.dismiss", """"ask":{"id":"F","owner":7,"offer":4}""")
        runBlocking { withTimeout(5000) { s.ask.first { it == null } } }
    }

    private fun pageRequest(token: String, source: String, paneField: String = ",\"pane\":\"$pane\"") =
        send("page.request", """"page":{"page":"$pageId","offer":9,"token":"$token","identity":"r.md","javascript":false,"navigation":false,"browse":false,"persistent":false$paneField,"source":$source}""")

    @Test fun forwardedPageOpensPhonePortThroughSshAndClosesIt() {
        val s = leading()
        val dev = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) { runCatching { dev.accept().use { it.getOutputStream().write("HTTP/1.0 200 OK\r\n\r\nhi".toByteArray()) } } }
        pageRequest("FT", """{"forwarded":{"_0":"http://localhost:${dev.localPort}/"}}""")
        mac.awaitPresent { it.contains("page.state") && it.contains("\"offer\":9") }
        val f = s.pages.shown.value.single().forward!!
        assertEquals("http://localhost:${f.port}/", f.url)
        val body = java.net.Socket("127.0.0.1", f.port).use { it.soTimeout = 5000; it.getInputStream().readBytes().toString(Charsets.UTF_8) }
        assertTrue(body, body.endsWith("hi"))
        send("page.close", """"page":{"page":"$pageId","reason":"closed"}""")
        mac.awaitPresent { it.contains("page.closed") }
        assertTrue(runCatching { java.net.Socket("127.0.0.1", f.port).close() }.isFailure) // слушатель снят
        dev.close()
    }

    @Test fun aLinkToTheMacsLoopbackOpensThroughSshAndTheMacNeverHearsOfIt() {
        // a phone browser would look for localhost on the phone; a page the Mac never offered must not be reported to it
        val s = leading()
        val dev = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) { runCatching { dev.accept().use { it.getOutputStream().write("HTTP/1.0 200 OK\r\n\r\nhi".toByteArray()) } } }
        assertTrue(s.pages.openLink("http://localhost:${dev.localPort}/"))
        val link = s.pages.shown.value.single()
        val body = java.net.Socket("127.0.0.1", link.forward!!.port).use { it.soTimeout = 5000; it.getInputStream().readBytes().toString(Charsets.UTF_8) }
        assertTrue(body, body.endsWith("hi"))
        s.pages.report(link.page.page) { it.copy(hidden = true) }
        s.pages.closeByUser(link.page.page)
        // frames go out in order: whatever the link sent would come before the reply to this request
        pageRequest("AF", """{"url":{"_0":"https://example.com/"}}""")
        val before = mutableListOf<String>()
        mac.awaitPresent { before += it; it.contains("page.state") && it.contains("\"offer\":9") }
        assertTrue(before.toString(), before.none { it.contains(link.page.page) })
        dev.close()
    }

    @Test fun clickedLoopbackLinkSurvivesReconnectAndLeadRegainWithHiddenState() {
        val s = leading()
        val dev = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val accept = kotlin.concurrent.thread(isDaemon = true) {
            while (!dev.isClosed) {
                runCatching { dev.accept().use { it.getOutputStream().write("HTTP/1.0 200 OK\r\n\r\nhi".toByteArray()) } }
            }
        }
        try {
            val url = "http://user:secret@localhost:${dev.localPort}/app?token=123#frag"
            val expectedOrigin = "http://localhost:${dev.localPort}"
            assertTrue(s.pages.openLink(url))
            val first = s.pages.shown.value.single()
            assertEquals(PanePages.LINK, first.slot)
            assertEquals(expectedOrigin, first.page.identity)
            assertEquals(expectedOrigin, first.page.displayIdentity())
            assertEquals(false, first.state.hidden)

            // Hide the link, then drop the presentation stream: reconnect must restore it still hidden.
            s.pages.hideAll()
            assertEquals(true, s.pages.shown.value.single().state.hidden)
            assertNull(s.pages.covering)

            mac.presentDrop!!()
            runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.CONNECTING } } }
            runBlocking { withTimeout(5000) { s.pages.shown.first { it.isEmpty() } } }
            live(s)
            val afterReconnect = runBlocking { withTimeout(5000) { s.pages.shown.first { it.isNotEmpty() }.single() } }
            assertEquals(PanePages.LINK, afterReconnect.slot)
            assertEquals(expectedOrigin, afterReconnect.page.identity)
            assertEquals(true, afterReconnect.state.hidden)
            assertNull(s.pages.covering)
            val body = java.net.Socket("127.0.0.1", afterReconnect.forward!!.port).use {
                it.soTimeout = 5000; it.getInputStream().readBytes().toString(Charsets.UTF_8)
            }
            assertTrue(body, body.endsWith("hi"))

            // Unhide, lose lead, and regain lead: link returns visible.
            s.pages.setHidden(afterReconnect.page.page, false)
            assertEquals(afterReconnect.page.page, s.pages.covering?.page?.page)
            s.setLeading(false)
            runBlocking { withTimeout(5000) { s.pages.shown.first { it.isEmpty() } } }
            // Stream drop while not leading must NOT reopen the link before lead returns.
            mac.presentDrop!!()
            runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.CONNECTING } } }
            live(s)
            assertTrue(s.pages.shown.value.isEmpty())

            s.setLeading(true)
            val afterLead = runBlocking { withTimeout(5000) { s.pages.shown.first { it.isNotEmpty() }.single() } }
            assertEquals(PanePages.LINK, afterLead.slot)
            assertEquals(false, afterLead.state.hidden)

            // Explicit user close forgets the link so reconnect does not bring it back.
            s.pages.closeByUser(afterLead.page.page)
            runBlocking { withTimeout(5000) { s.pages.shown.first { it.isEmpty() } } }
            mac.presentDrop!!()
            runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.CONNECTING } } }
            live(s)
            assertTrue(s.pages.shown.value.isEmpty())

            // Session end also forgets an open link.
            assertTrue(s.pages.openLink(url))
            assertEquals(1, s.pages.shown.value.size)
            send("ended", "\"ended\":{}")
            runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.ENDED } } }
            runBlocking { withTimeout(5000) { s.pages.shown.first { it.isEmpty() } } }
            s.pages.reopenLink()
            assertTrue(s.pages.shown.value.isEmpty())

            // The Mac never hears of link pages.
            val linkIds = setOf(first.page.page, afterReconnect.page.page, afterLead.page.page)
            assertTrue(mac.presentReceived.none { msg -> linkIds.any { it in msg } })
        } finally {
            dev.close()
            accept.join(500)
        }
    }

    @Test fun reopenLinkRaceWithLeadLossStopsStaleForwardAndPublishesNothing() {
        val s = leading()
        val dev = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        try {
            val url = "http://localhost:${dev.localPort}/"
            assertTrue(s.pages.openLink(url))
            s.pages.takeDown()

            val enteredBind = java.util.concurrent.CountDownLatch(1)
            val releaseBind = java.util.concurrent.CountDownLatch(1)
            var stalePort = -1
            s.pages.startForward = { target, tunnel ->
                val fw = PhoneForward.start(target, tunnel)!!
                stalePort = fw.port
                enteredBind.countDown()
                assertTrue(releaseBind.await(5, java.util.concurrent.TimeUnit.SECONDS))
                fw
            }

            val worker = kotlin.concurrent.thread(isDaemon = true) { s.pages.reopenLink() }
            assertTrue(enteredBind.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // Lead is lost while reopenLink is mid-bind.
            s.setLeading(false)
            releaseBind.countDown()
            worker.join(5000)

            assertTrue(s.pages.shown.value.isEmpty())
            assertTrue("stale forward port $stalePort must be closed", runCatching { java.net.Socket("127.0.0.1", stalePort).close() }.isFailure)
        } finally {
            dev.close()
        }
    }

    @Test fun reopenLinkBindFailureSurfacesFailedLinkAndRetryRecovers() {
        val s = leading()
        val dev = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        try {
            val url = "http://localhost:${dev.localPort}/dev"
            assertTrue(s.pages.openLink(url))
            s.pages.hideAll()
            s.pages.takeDown()

            // Bind failure during reopen still mounts a failed LINK page so the user can see, close, or retry it.
            s.pages.startForward = { _, _ -> null }
            s.pages.reopenLink()
            val failed = s.pages.shown.value.single()
            assertEquals(PanePages.LINK, failed.slot)
            assertEquals("failed", failed.state.load)
            assertEquals(PanePages.NO_FORWARD, failed.state.error)
            assertEquals(true, failed.state.hidden)
            assertNull(failed.forward)

            // Retry recovers with a live forward and preserves hidden state.
            s.pages.startForward = PhoneForward::start
            assertTrue(s.pages.retryLink(failed.page.page))
            val recovered = s.pages.shown.value.single()
            assertEquals(PanePages.LINK, recovered.slot)
            assertEquals("loading", recovered.state.load)
            assertNull(recovered.state.error)
            assertEquals(true, recovered.state.hidden)
            assertTrue(recovered.forward != null)
        } finally {
            dev.close()
        }
    }

    @Test fun serializedStackMutationsNeverDropAcknowledgedHide() {
        val s = leading()
        val sessionPage = "6AC1F12D-6865-4A48-9E7D-51A055FFBBC1"
        val panePage = "7BD2E23E-7976-5B59-AF8E-62B166AACCD2"
        send("page.request", """"page":{"page":"$sessionPage","offer":1,"token":"T1","identity":"a.example","javascript":false,"navigation":false,"source":{"url":{"_0":"https://a.example/"}}}""")
        mac.awaitPresent { it.contains(sessionPage) && it.contains("page.state") }

        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        try {
            s.pages.startForward = { target, tunnel ->
                entered.countDown()
                assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                PhoneForward.start(target, tunnel)
            }
            val adder = kotlin.concurrent.thread(isDaemon = true) {
                s.pages.request(
                    Presentation.Frame.PageRequest(
                        gen = 7, rev = 99, pageId = panePage, offer = 2, pane = pane,
                        page = dev.agdroid.core.PresentationPage(panePage, "T2", "http://localhost:${server.localPort}", dev.agdroid.core.PageSource.Forwarded("http://localhost:${server.localPort}/")),
                    ),
                    leading = true,
                    pane = pane,
                )
            }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // UI hides the already-open session page while pane page is still binding its forward.
            s.pages.hideAll()
            mac.awaitPresent { it.contains(sessionPage) && it.contains("\"hidden\":true") }
            release.countDown()
            adder.join(5000)

            val byId = s.pages.shown.value.associateBy { it.page.page }
            assertEquals(true, byId.getValue(sessionPage).state.hidden)
            assertEquals(false, byId.getValue(panePage).state.hidden)
        } finally {
            server.close()
        }
    }

    @Test fun staleChannelLossDoesNotRemoveReplacementOfferWithSameUuid() {
        val s = leading()
        mac.pageTokens += "T1"
        mac.pageTokens += "T2"
        mac.pageFiles["/a.md"] = "text/markdown" to "# Fresh".toByteArray()

        val callbackEntered = java.util.concurrent.CountDownLatch(1)
        val releaseCallback = java.util.concurrent.CountDownLatch(1)
        val callbackFinished = java.util.concurrent.CountDownLatch(1)
        val intercepted = java.util.concurrent.atomic.AtomicBoolean(false)
        s.pages.onChannelClosed = { run ->
            if (intercepted.compareAndSet(false, true)) {
                callbackEntered.countDown()
                assertTrue(releaseCallback.await(5, java.util.concurrent.TimeUnit.SECONDS))
                try {
                    run()
                } finally {
                    callbackFinished.countDown()
                }
            } else {
                run()
            }
        }

        send("page.request", """"page":{"page":"$pageId","offer":1,"token":"T1","identity":"a.md","javascript":false,"navigation":false,"pane":"$pane","source":{"markdown":{"path":"/a.md"}}}""")
        mac.awaitPresent { it.contains("\"offer\":1") && it.contains("page.state") }
        runBlocking { withTimeout(5000) { s.pages.shown.first { it.firstOrNull()?.client != null } } }

        // Tear down offer 1: its async onClosed callback is now held right before lost(pageId, admissionA).
        s.pages.takeDown()
        assertTrue(callbackEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))

        // Admit replacement offer 2 reusing the same UUID and verify its channel is live.
        send("page.request", """"page":{"page":"$pageId","offer":2,"token":"T2","identity":"a.md","javascript":false,"navigation":false,"pane":"$pane","source":{"markdown":{"path":"/a.md"}}}""")
        mac.awaitPresent { it.contains("\"offer\":2") && it.contains("page.state") }
        runBlocking { withTimeout(5000) { s.pages.shown.first { it.firstOrNull()?.offer == 2 && it.firstOrNull()?.client != null } } }
        assertEquals("# Fresh", s.pages.fetch(pageId, "/a.md").body.toString(Charsets.UTF_8))

        // Release offer 1's held onClosed callback and wait for it to finish; offer 2 must survive and remain usable.
        releaseCallback.countDown()
        assertTrue(callbackFinished.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val current = s.pages.shown.value.single()
        assertEquals(2, current.offer)
        assertEquals("# Fresh", s.pages.fetch(pageId, "/a.md").body.toString(Charsets.UTF_8))
        assertTrue(mac.presentReceived.none { it.contains("channel-lost") && it.contains("\"offer\":2") })
    }

    @Test fun setLeadingDoesNotBlockWhileSshConnectIsInFlight() {
        val enteredConnect = java.util.concurrent.CountDownLatch(1)
        val releaseConnect = java.util.concurrent.CountDownLatch(1)
        val s = PresentStream(
            connect = {
                enteredConnect.countDown()
                assertTrue(releaseConnect.await(5, java.util.concurrent.TimeUnit.SECONDS))
                connect()
            },
            session = "SESSION-1",
            pane = pane,
            backoffMs = { 50 },
        ).also { stream = it; it.start() }

        assertTrue(enteredConnect.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val leadDone = java.util.concurrent.CountDownLatch(1)
        kotlin.concurrent.thread(isDaemon = true) {
            // Both no-op false and state-changing true must return immediately without waiting on connect().
            s.setLeading(false)
            s.setLeading(true)
            leadDone.countDown()
        }
        assertTrue("setLeading must not block on SSH connect()", leadDone.await(1, java.util.concurrent.TimeUnit.SECONDS))
        releaseConnect.countDown()
        live(s)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
    }

    @Test fun closingClickedLinkDoesNotRejectConcurrentlyBindingMacForwardedPage() {
        val s = leading()
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        try {
            val url = "http://localhost:${server.localPort}/"
            assertTrue(s.pages.openLink(url))
            val linkId = s.pages.shown.value.single().page.page

            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            s.pages.startForward = { target, tunnel ->
                entered.countDown()
                assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                PhoneForward.start(target, tunnel)
            }
            val worker = kotlin.concurrent.thread(isDaemon = true) {
                s.pages.request(
                    Presentation.Frame.PageRequest(
                        gen = 7, rev = 55, pageId = pageId, offer = 5, pane = pane,
                        page = dev.agdroid.core.PresentationPage(pageId, "FT", "http://localhost:${server.localPort}", dev.agdroid.core.PageSource.Forwarded(url)),
                    ),
                    leading = true,
                    pane = pane,
                )
            }
            assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // Closing the user's clicked link must bump linkEpoch only, NOT teardownEpoch for the Mac page.
            s.pages.closeByUser(linkId)
            release.countDown()
            worker.join(5000)

            assertEquals(listOf(pageId), s.pages.shown.value.map { it.page.page })
            mac.awaitPresent { it.contains(pageId) && it.contains("page.state") && it.contains("\"offer\":5") }
        } finally {
            server.close()
        }
    }

    @Test fun forwardedPageToAnotherHostIsRejected() {
        leading()
        pageRequest("FX", """{"forwarded":{"_0":"http://example.com:80/"}}""")
        mac.awaitPresent { it.contains("page.rejected") && it.contains("invalid url") }
    }

    @Test fun pageIsAcceptedServedCommandedAndClosed() {
        val s = leading()
        mac.pageTokens += "PT"
        mac.pageFiles["/n/r.md"] = "text/markdown" to "# Hi".toByteArray()
        pageRequest("PT", """{"markdown":{"path":"/n/r.md"}}""")
        val st = mac.awaitPresent { it.contains("page.state") }
        assertTrue(st, st.contains("\"load\":\"loading\"") && st.contains("\"offer\":9") && st.contains("\"appliedSeq\":0"))
        assertEquals("# Hi", s.pages.fetch(pageId, "/n/r.md").body.toString(Charsets.UTF_8))
        assertEquals(1, s.pages.shown.value.size)
        s.pages.report(pageId) { it.copy(load = "loaded", title = "Hi") }
        mac.awaitPresent { it.contains("page.state") && it.contains("\"load\":\"loaded\"") && it.contains("\"title\":\"Hi\"") }
        val cmd = runBlocking {
            val c = async(kotlinx.coroutines.Dispatchers.IO) { withTimeout(5000) { s.pages.commands.first() } }
            Thread.sleep(200); send("page.command", """"page":{"page":"$pageId","seq":3,"action":"hide"}""")
            c.await()
        }
        assertEquals(Presentation.PageCommand(pageId, 3, "hide"), cmd)
        s.pages.applied(pageId, 3)
        mac.awaitPresent { it.contains("page.state") && it.contains("\"appliedSeq\":3") }
        send("page.close", """"page":{"page":"$pageId","reason":"closed"}""")
        mac.awaitPresent { it == """{"gen":7,"kind":"page.closed","rev":0,"page":{"offer":9,"page":"$pageId","reason":"closed"}}""" }
        assertTrue(s.pages.shown.value.isEmpty())
    }

    @Test fun logPageReadsTailThroughChannelAndAnswersTextCommands() {
        val s = leading()
        mac.pageTokens += "LT"
        mac.pageLog = 100L to "tial\nb\nc\n".toByteArray()
        send("page.request", """"page":{"page":"$pageId","offer":9,"token":"LT","identity":"b.log","javascript":false,"navigation":false,"browse":false,"persistent":false,"pane":"$pane","source":{"text":{"path":"/tmp/b.log"}},"textLog":{"tail":500,"follow":true}}""")
        mac.awaitPresent { it.contains("page.state") }
        assertEquals(dev.agdroid.core.TextLog(500, true), s.pages.shown.value.single().page.textLog)
        val read = s.pages.tail(pageId, null)!!
        assertEquals(100L, read.offset); assertEquals("tial\nb\nc\n", read.bytes.toString(Charsets.UTF_8))
        assertNull(s.pages.tail(pageId, read.stamp)) // файл не менялся
        assertTrue(mac.pageRequests.toString(), mac.pageRequests.any { it.contains("\"stamp\":{\"size\":109}") })
        // ответ на текстовую команду уходит page.result с состоянием
        s.pages.result(pageId, 4, true, "wrapped", state = dev.agdroid.core.TextState(wrap = true))
        mac.awaitPresent { it == """{"gen":7,"kind":"page.result","rev":0,"page":{"offer":9,"ok":true,"page":"$pageId","seq":4,"state":{"revision":0,"wrap":true},"text":"wrapped"}}""" }
    }

    @Test fun textCommandForMissingPageIsAnsweredAtOnce() {
        leading()
        send("page.command", """"page":{"page":"$pageId","seq":6,"action":"search","query":"x"}""")
        mac.awaitPresent { it == """{"gen":7,"kind":"page.result","rev":0,"page":{"error":"page not shown","ok":false,"page":"$pageId","seq":6}}""" }
    }

    @Test fun pageRejectionsAndOneSlot() {
        val s = start(); live(s)
        pageRequest("PT", """{"markdown":{"path":"/n/r.md"}}""")
        mac.awaitPresent { it.contains("page.rejected") && it.contains("left this pane") } // не ведём
        s.setLeading(true)
        pageRequest("PT", """{"forwarded":{"port":5173}}""")
        mac.awaitPresent { it.contains("page.rejected") && it.contains("cannot show a forwarded page") }
        pageRequest("PT", """{"url":{"_0":"http://app.localhost:3000/"}}""")
        mac.awaitPresent { it.contains("page.rejected") && it.contains("localhost") }
        pageRequest("PT", """{"url":{"_0":"https://example.com/"}}""", paneField = ",\"pane\":\"22222222-2222-2222-2222-222222222222\"")
        mac.awaitPresent { it.contains("page.rejected") && it.contains("not shown") }
        pageRequest("PT", """{"url":{"_0":"https://example.com/"}}""")
        mac.awaitPresent { it.contains("page.state") }
        pageRequest("PT2", """{"url":{"_0":"https://example.org/"}}""")
        mac.awaitPresent { it.contains("page.rejected") && it.contains("already open") }
        assertEquals(1, s.pages.shown.value.size)
    }

    @Test fun lostChannelClosesPageWithChannelLost() {
        val s = leading()
        mac.pageTokens += "PT"
        pageRequest("PT", """{"pdf":{"path":"/s.pdf"}}""")
        mac.awaitPresent { it.contains("page.state") }
        runBlocking { withTimeout(5000) { s.pages.shown.first { it.firstOrNull()?.client != null } } }
        val until = System.currentTimeMillis() + 5000
        while (mac.pageServeDrop == null && System.currentTimeMillis() < until) Thread.sleep(20)
        mac.pageServeDrop!!()
        mac.awaitPresent { it.contains("page.closed") && it.contains("channel-lost") }
        assertTrue(s.pages.shown.value.isEmpty())
    }

    @Test fun usedTokenClosesPageAsChannelLost() {
        leading()
        pageRequest("NOPE", """{"text":{"path":"/l.log","line":3}}""")
        mac.awaitPresent { it.contains("page.state") }
        mac.awaitPresent { it.contains("page.closed") && it.contains("channel-lost") }
    }

    @Test fun userCloseAndLeavingPane() {
        val s = leading()
        pageRequest("PT", """{"url":{"_0":"https://example.com/"}}""")
        mac.awaitPresent { it.contains("page.state") }
        s.pages.closeByUser(pageId)
        mac.awaitPresent { it == """{"gen":7,"kind":"page.closed","rev":0,"page":{"offer":9,"page":"$pageId"}}""" }
        pageRequest("PT", """{"url":{"_0":"https://example.com/"}}""")
        mac.awaitPresent { it.contains("page.state") }
        s.setLeading(false)
        runBlocking { withTimeout(5000) { s.pages.shown.first { it.isEmpty() } } } // уход снимает молча
    }

    @Test fun closeWithdrawsLeadAndRejectsAsk() {
        val s = leading()
        send("ask.request", """"ask":{"id":"G","owner":7,"title":"Q?","buttons":[{"id":"y"}]}""")
        runBlocking { withTimeout(5000) { s.ask.first { it != null } } }
        s.close()
        mac.awaitPresent { it.contains("lead.report") && it.contains("\"leaders\":[]") }
        mac.awaitPresent { it.contains("ask.rejected") && it.contains("\"id\":\"G\"") }
    }

    /** HUD чужой панели не ложится на эту, а снятый маком (кадр без hud) не остаётся висеть над терминалом. */
    @Test fun hudOfThisPaneOrSessionShowsAndCloseTakesItDown() {
        val s = start(); live(s)
        fun hud(expect: (dev.agdroid.core.Hud?) -> Boolean) = runBlocking { withTimeout(5000) { s.hud.first(expect) } }
        // кадр в том виде, что прислал мак 0.48.0
        send("hud", """"hud":{"generation":1,"spec":{"backgroundColor":"#8b0000","detail":"d","frame":true,"markdown":false,"message":"M","position":"top-right","sticky":false}}""")
        assertEquals("M", hud { it != null }!!.spec.message)
        send("hud", """"hud":{"generation":2,"pane":"22222222-2222-2222-2222-222222222222","spec":{"message":"other"}}""")
        hud { it == null }
        send("hud", """"hud":{"generation":3,"pane":"$pane","spec":{"message":"mine"}}""")
        assertEquals("mine", hud { it != null }!!.spec.message)
        mac.presentOut!!("""{"gen":7,"kind":"hud","rev":${rev++}}""")
        hud { it == null }
    }

    /** Свой таймер снимает только свою панель: новая, пришедшая до его срабатывания, остаётся до своего срока. */
    @Test fun anOldHudsTimerDoesNotTakeDownANewerOne() {
        val s = start(); live(s)
        fun hud(expect: (dev.agdroid.core.Hud?) -> Boolean) = runBlocking { withTimeout(5000) { s.hud.first(expect) } }
        send("hud", """"hud":{"generation":1,"remaining":2,"spec":{"message":"build"}}""")
        val first = hud { it?.generation == 1 }!!
        send("hud", """"hud":{"generation":2,"remaining":30,"spec":{"message":"deploy"}}""")
        val second = hud { it?.generation == 2 }!!
        s.expireHud(first)
        assertEquals("deploy", s.hud.value?.spec?.message)
        s.expireHud(second)
        hud { it == null }
    }

    /** Метка «ждёт»/«готово» на маке гаснет от ввода с телефона: без status.clear мак о нём не знает. */
    @Test fun leadingAndTypingTellTheMacOncePerReasonUntilTheStatusChanges() {
        val s = leading()
        // сразу за lead.report: раньше него мак status.clear не примет
        assertEquals("""{"gen":7,"kind":"status.clear","rev":0,"status":{"reason":"select"}}""", mac.awaitPresent { true })
        fun reasons(): List<String> {
            Thread.sleep(300)
            return generateSequence { mac.presentReceived.poll() }.filter { "status.clear" in it }
                .map { Regex("\"reason\":\"(\\w+)\"").find(it)!!.groupValues[1] }.toList()
        }
        s.typed("a".toByteArray()); s.typed("b".toByteArray()); s.typed(byteArrayOf(0x0D))
        s.typed(byteArrayOf(0x03)); s.typed(byteArrayOf(0x03))
        assertEquals(listOf("key", "submit", "interrupt", "interrupt"), reasons())
        // новый статус от мака: ввод снова может его снять
        send("status", """"status":{"blink":false,"pane":"$pane","status":"blocked"}""")
        runBlocking { withTimeout(5000) { s.status.first { it?.status == "blocked" } } }
        s.typed("c".toByteArray())
        assertEquals(listOf("key"), reasons())
    }
}
