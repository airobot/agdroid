package dev.agdroid.ssh

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.BindException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Проброс dev-сервера через настоящий ssh (FakeMac на MINA): соединение телефона → direct-tcpip → сервер «мака». */
class PhoneForwardTest {
    private val phone by lazy { ecKeyPair() }
    private var mac: FakeMac? = null
    private var dev: ServerSocket? = null
    private var conn: HostConnection? = null

    private fun openMac(): Pair<ServerSocket, HostConnection> {
        val m = FakeMac().also { it.allowed += ecOpenSsh(phone); mac = it }
        val d = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { dev = it }
        // «dev-сервер»: отвечает строкой заглавными и закрывает
        thread(isDaemon = true) {
            while (true) {
                val s = try { d.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { s.use { val line = it.getInputStream().bufferedReader().readLine(); it.getOutputStream().write((line.uppercase() + "\n").toByteArray()) } }
            }
        }
        val c = HostConnection.open("127.0.0.1", m.port, "me", HostCheck.Pinned(m.hostKeyLine), HostConnection.Auth.Key(phone)).also { conn = it }
        return d to c
    }

    @After fun tearDown() { runCatching { conn?.close() }; runCatching { dev?.close() }; runCatching { mac?.close() } }

    private fun roundTrip(host: String, port: Int, text: String): String = Socket().use { s ->
        s.soTimeout = 5000
        s.connect(InetSocketAddress(InetAddress.getByName(host), port), 2000)
        s.getOutputStream().write("$text\n".toByteArray()); s.getOutputStream().flush()
        s.getInputStream().bufferedReader().readLine()
    }

    /** Локальный эхо-туннель без ssh: возвращает строку заглавными и закрывает выход. */
    private fun echoTunnel(): PhoneForward.Tunnel {
        val upIn = PipedInputStream(16 * 1024)
        val upOut = PipedOutputStream(upIn)
        val downIn = PipedInputStream(16 * 1024)
        val downOut = PipedOutputStream(downIn)
        thread(isDaemon = true) {
            runCatching {
                val line = upIn.bufferedReader().readLine() ?: return@runCatching
                downOut.write((line.uppercase() + "\n").toByteArray())
                downOut.flush()
            }
            runCatching { downOut.close() }
        }
        return object : PhoneForward.Tunnel {
            override val input = downIn
            override val output = upOut
            override fun close() {
                runCatching { upOut.close() }; runCatching { upIn.close() }
                runCatching { downOut.close() }; runCatching { downIn.close() }
            }
        }
    }

    @Test fun eachConnectionGoesThroughItsOwnChannel() {
        val (d, c) = openMac()
        val f = PhoneForward.start("http://localhost:${d.localPort}/app") { h, p -> c.tunnel(h, p) }!!
        try {
            assertTrue(f.port != d.localPort)
            assertEquals("http://localhost:${f.port}/app", f.url)
            assertEquals("PING", roundTrip("127.0.0.1", f.port, "ping"))
            assertEquals("PONG", roundTrip("127.0.0.1", f.port, "pong")) // второе соединение — новый канал
        } finally { f.stop() }
        // после stop порт телефона закрыт
        assertTrue(runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", f.port), 2000) } }.isFailure)
    }

    @Test fun nonLoopbackIsNotForwarded() {
        assertNull(PhoneForward.start("http://example.com:5173/") { _, _ -> echoTunnel() })
    }

    @Test fun explicitIpv6BindsOnlyIpv6Loopback() {
        val targets = CopyOnWriteArrayList<Pair<String, Int>>()
        val bound = mutableListOf<Pair<String, ServerSocket>>()
        val f = PhoneForward.start("http://[::1]:8080/app", { h, p -> targets += h to p; echoTunnel() }, { host, port ->
            PhoneForward.bindLoopback(host, port).also { bound += host to it }
        })
        assertNotNull(f)
        f!!
        try {
            assertEquals(listOf("::1"), bound.map { it.first })
            assertTrue(bound.single().second.inetAddress is Inet6Address)
            assertTrue(bound.single().second.inetAddress.isLoopbackAddress)
            assertEquals("http://[::1]:${f.port}/app", f.url)
            assertEquals("PING", roundTrip("::1", f.port, "ping"))
            assertEquals(listOf("::1" to 8080), targets.toList())
        } finally { f.stop() }
        assertTrue(bound.single().second.isClosed)
    }

    @Test fun explicitIpv4BindsOnlyIpv4Loopback() {
        val targets = CopyOnWriteArrayList<Pair<String, Int>>()
        val bound = mutableListOf<Pair<String, ServerSocket>>()
        val f = PhoneForward.start("http://127.0.0.1:8080/app", { h, p -> targets += h to p; echoTunnel() }, { host, port ->
            PhoneForward.bindLoopback(host, port).also { bound += host to it }
        })!!
        try {
            assertEquals(listOf("127.0.0.1"), bound.map { it.first })
            assertTrue(bound.single().second.inetAddress is Inet4Address)
            assertTrue(bound.single().second.inetAddress.isLoopbackAddress)
            assertEquals("http://127.0.0.1:${f.port}/app", f.url)
            assertEquals("PING", roundTrip("127.0.0.1", f.port, "ping"))
            assertEquals(listOf("127.0.0.1" to 8080), targets.toList())
        } finally { f.stop() }
        assertTrue(bound.single().second.isClosed)
    }

    @Test fun localhostBindsBothIpv4AndIpv6() {
        val targets = CopyOnWriteArrayList<Pair<String, Int>>()
        val bound = mutableListOf<Pair<String, ServerSocket>>()
        val f = PhoneForward.start("http://localhost:8080/app", { h, p -> targets += h to p; echoTunnel() }, { host, port ->
            PhoneForward.bindLoopback(host, port).also { bound += host to it }
        })!!
        try {
            assertEquals(listOf("127.0.0.1", "::1"), bound.map { it.first })
            assertTrue(bound[0].second.inetAddress is Inet4Address)
            assertTrue(bound[1].second.inetAddress is Inet6Address)
            assertEquals(bound[0].second.localPort, bound[1].second.localPort)
            assertEquals("http://localhost:${f.port}/app", f.url)
            assertEquals("V4", roundTrip("127.0.0.1", f.port, "v4"))
            assertEquals("V6", roundTrip("::1", f.port, "v6"))
            assertEquals(listOf("localhost" to 8080, "localhost" to 8080), targets.toList())
        } finally { f.stop() }
        assertTrue(bound.all { it.second.isClosed })
    }

    @Test fun explicitIpv6FailsWhenIpv6CannotBindInsteadOfFallingBackToIpv4() {
        val attempted = mutableListOf<Pair<String, Int>>()
        val f = PhoneForward.start("http://[::1]:8080/app", { _, _ -> echoTunnel() }, { host, port ->
            attempted += host to port
            if (host == "::1") throw SocketException("Protocol family unavailable")
            PhoneForward.bindLoopback(host, port)
        }, ipv6Unavailable = { true })
        assertNull("explicit ::1 must fail if ::1 cannot bind", f)
        assertEquals(listOf("::1" to 0), attempted)
    }

    @Test fun localhostToleratesIpv6UnavailableOnSecondBindOnly() {
        val attempted = mutableListOf<Pair<String, Int>>()
        val f = PhoneForward.start("http://localhost:8080/app", { _, _ -> echoTunnel() }, { host, port ->
            attempted += host to port
            if (host == "::1") throw SocketException("Address family not supported")
            PhoneForward.bindLoopback(host, port)
        }, ipv6Unavailable = { true })!!
        try {
            assertEquals(listOf("127.0.0.1" to 0, "::1" to f.port), attempted)
            assertEquals("PING", roundTrip("127.0.0.1", f.port, "ping"))
        } finally { f.stop() }

        val firstFailed = mutableListOf<Pair<String, Int>>()
        assertNull(PhoneForward.start("http://localhost:8080/app", { _, _ -> echoTunnel() }, { host, port ->
            firstFailed += host to port
            throw SocketException("Address already in use")
        }, ipv6Unavailable = { true }))
        assertEquals(listOf("127.0.0.1" to 0), firstFailed)
    }

    @Test fun localhostFailsAndClosesFirstSocketOnSecondBindPortCollision() {
        val attempted = mutableListOf<Pair<String, Int>>()
        lateinit var firstSocket: ServerSocket
        val f = PhoneForward.start("http://localhost:8080/app", { _, _ -> echoTunnel() }, { host, port ->
            attempted += host to port
            if (host == "::1") throw BindException("Address already in use")
            PhoneForward.bindLoopback(host, port).also { firstSocket = it }
        })
        assertNull("port collision on ::1 must not silently leave v4-only localhost", f)
        assertEquals(listOf("127.0.0.1" to 0, "::1" to firstSocket.localPort), attempted)
        assertTrue("first socket must be closed when second bind fails", firstSocket.isClosed)
    }
}
