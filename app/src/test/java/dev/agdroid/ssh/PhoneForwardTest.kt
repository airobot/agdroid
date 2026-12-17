package dev.agdroid.ssh

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Проброс dev-сервера через настоящий ssh (FakeMac на MINA): соединение телефона → direct-tcpip → сервер «мака». */
class PhoneForwardTest {
    private val mac = FakeMac()
    private val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
    private val dev = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val conn by lazy { HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }

    init {
        // «dev-сервер»: отвечает строкой заглавными и закрывает
        thread(isDaemon = true) {
            while (true) {
                val s = try { dev.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { s.use { val line = it.getInputStream().bufferedReader().readLine(); it.getOutputStream().write((line.uppercase() + "\n").toByteArray()) } }
            }
        }
    }

    @After fun tearDown() { runCatching { conn.close() }; dev.close(); mac.close() }

    private fun roundTrip(port: Int, text: String): String = Socket("127.0.0.1", port).use { s ->
        s.soTimeout = 5000
        s.getOutputStream().write("$text\n".toByteArray()); s.getOutputStream().flush()
        s.getInputStream().bufferedReader().readLine()
    }

    @Test fun eachConnectionGoesThroughItsOwnChannel() {
        val f = PhoneForward.start("http://localhost:${dev.localPort}/app") { h, p -> conn.tunnel(h, p) }!!
        try {
            assertTrue(f.port != dev.localPort)
            assertEquals("http://localhost:${f.port}/app", f.url)
            assertEquals("PING", roundTrip(f.port, "ping"))
            assertEquals("PONG", roundTrip(f.port, "pong")) // второе соединение — новый канал
        } finally { f.stop() }
        // после stop порт телефона закрыт
        assertTrue(runCatching { Socket("127.0.0.1", f.port).close() }.isFailure)
    }

    @Test fun nonLoopbackIsNotForwarded() {
        assertNull(PhoneForward.start("http://example.com:${dev.localPort}/") { h, p -> conn.tunnel(h, p) })
    }
}
