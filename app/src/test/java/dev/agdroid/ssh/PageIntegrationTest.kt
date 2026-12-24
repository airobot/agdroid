package dev.agdroid.ssh

import dev.agdroid.R
import dev.agdroid.core.PageSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Page-строка против FakeMac: page-attach, канал файлов, обрыв и отказы (docs/protocol/04 §2, §4). */
class PageIntegrationTest {
    private val mac = FakeMac()
    private val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
    private var link: PageLink? = null

    @After fun tearDown() { link?.close(); Thread.sleep(100); mac.close() }

    private fun connect() = HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone))

    private fun reply(token: String, source: String) =
        """{"ok":true,"result":{"companionPage":{"browse":false,"identity":"x","javascript":true,"navigation":true,"page":"P-1","persistent":false,"source":$source,"token":"$token"}}}"""

    private fun start(): PageLink = PageLink(::connect, "SESSION-1", retryBaseMs = 50).also { link = it; it.start() }

    private fun live(l: PageLink) = runBlocking { withTimeout(5000) { l.state.first { it is PageLink.Phase.Live } as PageLink.Phase.Live } }

    @Test fun fileSessionServesFilesInChunks() {
        mac.pageTokens += "T1"
        mac.pageAttachReply = reply("T1", """{"file":{"path":"/p/index.html","grantRoot":"/p"}}""")
        val big = ByteArray(200_000) { (it % 251).toByte() }
        mac.pageFiles["/p/index.html"] = "text/html" to "<h1>Hi</h1>".toByteArray()
        mac.pageFiles["/p/big.bin"] = "application/octet-stream" to big
        val l = start()
        assertEquals(PageSource.File("/p/index.html", "/p"), live(l).page.source)
        assertTrue(mac.pageAttaches.single().contains("page-attach --accept-files --target '\\''SESSION-1'\\'' --json"))
        val r = l.fetch("/p/index.html")
        assertEquals("text/html", r.mimeType); assertEquals("<h1>Hi</h1>", r.body.toString(Charsets.UTF_8))
        assertArrayEquals(big, l.fetch("/p/big.bin").body) // 4 куска по ≤64 KiB
        try { l.fetch("/p/../etc/passwd"); fail() } catch (e: PageServeClient.Failed) { assertEquals("file is outside the page's folder", e.message) }
    }

    // кнопка страницы доходит до мака как написана (умолчания ставит мак), отказ мака — её ошибкой;
    // запросы, ждущие человека на маке, не держат загрузку файлов страницы
    @Test fun pageRequestsReachTheMacAsWrittenAndWaitingOnesDoNotHoldFiles() {
        mac.pageTokens += "T1"
        mac.pageAttachReply = reply("T1", """{"file":{"path":"/p/i.html"}}""")
        mac.pageFiles["/p/i.html"] = "text/html" to "ok".toByteArray()
        val hold = java.util.concurrent.CountDownLatch(1)
        mac.pageBridge = { r -> when {
            r.contains("ask.open") -> { hold.await(10, java.util.concurrent.TimeUnit.SECONDS); """{"ok":true}""" }
            r.contains("close.checked") -> "!session.close.checked is unavailable from a remote page"
            else -> """{"ok":true,"result":{"id":"S","later":1}}"""
        } }
        val l = start()
        live(l)
        val notify = """{"cmd":"session.notify","args":{"text":"привет \"мак\""}}"""
        assertEquals("""{"ok":true,"result":{"id":"S","later":1}}""", l.bridge(notify))
        assertEquals(notify, mac.pageRequests.map { kotlinx.serialization.json.Json.parseToJsonElement(it) as kotlinx.serialization.json.JsonObject }
            .single { (it["kind"] as kotlinx.serialization.json.JsonPrimitive).content == "bridge" }["request"]!!.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        try { l.bridge("""{"cmd":"session.close.checked"}"""); fail() } catch (e: PageServeClient.Failed) { assertEquals("session.close.checked is unavailable from a remote page", e.message) }
        val asks = (1..PageServeClient.MAX_IN_FLIGHT).map { kotlin.concurrent.thread { runCatching { l.bridge("""{"cmd":"ask.open"}""") } } }
        val until = System.currentTimeMillis() + 5000
        while (mac.pageRequests.count { it.contains("ask.open") } < asks.size && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals("ok", l.fetch("/p/i.html", timeoutMs = 3000).body.toString(Charsets.UTF_8))
        hold.countDown()
        asks.forEach { it.join(5000) }
    }

    // панель окна захватывается под id окна; мак отдал другую страницу (панель сменилась) — не показываем чужую
    @Test fun aPanelIsClaimedForItsWindowAndAReplacedOneIsRefused() {
        mac.pageTokens += "T1"
        mac.pageAttachReply = reply("T1", """{"file":{"path":"/p/panel.html"}}""")
        val l = PageLink(::connect, "WIN-1", retryBaseMs = 50, claim = dev.agdroid.core.PageAttach.panelArgs("WIN-1"), expectPage = "P-1")
            .also { link = it; it.start() }
        live(l)
        assertTrue(mac.pageAttaches.single().contains("sidebar panel attach --window '\\''WIN-1'\\'' --json"))
        l.close()
        val other = PageLink(::connect, "WIN-1", retryBaseMs = 50, claim = dev.agdroid.core.PageAttach.panelArgs("WIN-1"), expectPage = "P-2")
            .also { link = it; it.start() }
        val f = runBlocking { withTimeout(5000) { other.state.first { it is PageLink.Phase.Failed } as PageLink.Phase.Failed } }
        assertEquals(dev.agdroid.core.PageAttach.PANEL_CHANGED, f.reason.args.single())
    }

    @Test fun manyParallelFetchesAllArrive() {
        mac.pageTokens += "T1"
        mac.pageAttachReply = reply("T1", """{"file":{"path":"/p/i.html"}}""")
        (1..20).forEach { mac.pageFiles["/p/$it.css"] = "text/css" to "f$it".toByteArray() }
        val l = start(); live(l)
        val results = (1..20).map { n -> Thread { assertEquals("f$n", l.fetch("/p/$n.css").body.toString(Charsets.UTF_8)) }.also { it.start() } }
        results.forEach { it.join(5000) }
        assertEquals(20, mac.pageRequests.size)
    }

    @Test fun urlPageNeedsNoChannel() {
        mac.pageAttachReply = reply("T1", """{"url":{"_0":"https://example.com/"}}""")
        val l = start()
        assertEquals(PageSource.Url("https://example.com/"), live(l).page.source)
        Thread.sleep(200)
        assertTrue(mac.commands.none { it.contains("page-serve") })
    }

    @Test fun lostChannelReattachesWithNewTokenAndKeepsPage() {
        mac.pageTokens += "T1"
        mac.pageAttachReply = reply("T1", """{"file":{"path":"/p/i.html"}}""")
        mac.pageFiles["/p/i.html"] = "text/html" to "ok".toByteArray()
        val l = start(); live(l)
        mac.pageTokens += "T2"
        mac.pageAttachReply = reply("T2", """{"file":{"path":"/p/i.html"}}""")
        // Live наступает, как только канал открыт у телефона; ручку обрыва фальшивый мак ставит в своём потоке чуть позже
        val until = System.currentTimeMillis() + 5000
        while (mac.pageServeDrop == null && System.currentTimeMillis() < until) Thread.sleep(10)
        mac.pageServeDrop!!.invoke()
        runBlocking { withTimeout(5000) { l.state.first { it is PageLink.Phase.Reconnecting && it.page != null } } }
        assertEquals("ok", l.fetch("/p/i.html").body.toString(Charsets.UTF_8)) // ждёт новый канал
        assertEquals(2, mac.pageAttaches.size)
    }

    @Test fun refusalEndsWithMacReason() {
        mac.pageAttachReply = """{"ok":false,"error":"a text or document page cannot be shown on another Mac"}"""
        val l = start()
        val f = runBlocking { withTimeout(5000) { l.state.first { it is PageLink.Phase.Failed } as PageLink.Phase.Failed } }
        assertEquals("a text or document page cannot be shown on another Mac", f.reason.toString())
    }

    @Test fun loopbackRefusalIsExplained() {
        mac.pageAttachReply = """{"ok":false,"error":"a page on this Mac's loopback cannot be shown on another Mac"}"""
        val f = runBlocking { withTimeout(5000) { start().state.first { it is PageLink.Phase.Failed } as PageLink.Phase.Failed } }
        assertEquals(R.string.page_loopback, f.reason.id)
    }

    @Test fun silentMacRetriesThenOpens() {
        mac.pageAttachReply = "" // мак молчит: повтор
        val l = start()
        runBlocking { withTimeout(5000) { l.state.first { it is PageLink.Phase.Reconnecting } } }
        mac.pageAttachReply = reply("T1", """{"url":{"_0":"https://example.com/"}}""")
        live(l)
        assertTrue(mac.pageAttaches.size >= 2)
    }

    @Test fun claimedTokenIsRefusedSoChannelRetries() {
        mac.pageAttachReply = reply("USED", """{"file":{"path":"/p/i.html"}}""") // токена у мака нет
        val l = start()
        runBlocking { withTimeout(5000) { l.state.first { it is PageLink.Phase.Reconnecting && it.page != null } } }
    }

    // мак не ответил: телефон отменяет запрос, чтобы мак не держал файл, и место запроса освобождается для следующих
    @Test fun anUnansweredFileRequestIsCancelledAndFreesItsSlot() {
        mac.pageTokens += "T1"
        mac.pageAttachReply = reply("T1", """{"file":{"path":"/p/i.html"}}""")
        mac.pageFiles["/p/i.html"] = "text/html" to "ok".toByteArray()
        mac.pageSilent += "/p/slow.bin"
        val l = start()
        live(l)
        repeat(PageServeClient.MAX_IN_FLIGHT + 1) {
            try { l.fetch("/p/slow.bin", timeoutMs = 100); fail() } catch (e: PageServeClient.Failed) { assertEquals("timeout", e.message) }
        }
        assertEquals("ok", l.fetch("/p/i.html", timeoutMs = 3000).body.toString(Charsets.UTF_8))
        val asked = mac.pageRequests.filter { it.contains("slow.bin") }.map { Regex("\"id\":(\\d+)").find(it)!!.groupValues[1] }
        val until = System.currentTimeMillis() + 3000
        while (mac.pageRequests.count { it.contains("\"cancel\"") } < asked.size && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(asked.toSet(), mac.pageRequests.filter { it.contains("\"cancel\"") }.map { Regex("\"id\":(\\d+)").find(it)!!.groupValues[1] }.toSet())
    }
}
