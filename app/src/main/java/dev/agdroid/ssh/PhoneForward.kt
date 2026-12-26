package dev.agdroid.ssh

import android.system.ErrnoException
import android.system.OsConstants
import dev.agdroid.core.ForwardedPage
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import kotlin.concurrent.thread

/**
 * Проброс dev-сервера мака на телефон (04 §6, `iOS/Pages/PhoneForward.swift`): слушатель на свободном порту loopback
 * телефона, на каждое соединение — свой ssh-канал `direct-tcpip` к адресу страницы на маке. Закрытие страницы — [stop].
 */
class PhoneForward private constructor(val page: ForwardedPage, private val listeners: List<ServerSocket>, private val tunnel: (String, Int) -> Tunnel) : Closeable {
    /** Канал до мака: поток в обе стороны. */
    interface Tunnel : Closeable { val input: InputStream; val output: OutputStream }

    val port: Int get() = listeners.first().localPort
    /** URL для WebView. */
    val url: String get() = page.local(port)
    private val open = Collections.synchronizedSet(mutableSetOf<Closeable>())
    @Volatile private var stopped = false
    private val acceptors = mutableListOf<Thread>()

    private fun accept(server: ServerSocket) = thread(name = "forward-accept", isDaemon = true) {
        while (!stopped) {
            val socket = try { server.accept() } catch (_: Exception) { break }
            thread(name = "forward-conn", isDaemon = true) { serve(socket) }
        }
    }

    private fun serve(socket: Socket) {
        open += socket
        val t = try { tunnel(page.host, page.port) } catch (_: Exception) { runCatching { socket.close() }; open -= socket; return }
        open += t
        // закрытие одной стороны сначала закрывает запись на другой, чтобы хвост ответа дошёл (04 §6 п.4)
        val up = thread(name = "forward-up", isDaemon = true) {
            runCatching { socket.getInputStream().copyTo(t.output, 16 * 1024) }
            runCatching { t.output.close() }
        }
        runCatching { t.input.copyTo(socket.getOutputStream(), 16 * 1024); socket.getOutputStream().flush() }
        runCatching { socket.shutdownOutput() }
        up.join(30_000)
        runCatching { t.close() }; runCatching { socket.close() }
        open -= t; open -= socket
    }

    override fun close() = stop()

    fun stop() {
        stopped = true
        listeners.forEach { runCatching { it.close() } }
        // на Linux порт перестаёт принимать, только когда поток в accept() выйдет, а не на close()
        acceptors.forEach { it.join(1_000) }
        synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
        open.clear()
    }

    companion object {
        // хост страницы решает, где слушает телефон (`ios/App/Pages/PhoneForward.swift`, `binds`)
        private fun binds(host: String): List<String>? = when (host) {
            "127.0.0.1" -> listOf("127.0.0.1")
            "::1" -> listOf("::1")
            "localhost" -> listOf("127.0.0.1", "::1")
            else -> null
        }

        internal fun bindLoopback(host: String, port: Int): ServerSocket {
            val socket = ServerSocket()
            try {
                if (port == 0) socket.reuseAddress = false
                socket.bind(InetSocketAddress(InetAddress.getByName(host), port), 50)
                return socket
            } catch (e: Throwable) {
                runCatching { socket.close() }
                throw e
            }
        }

        // как в `PhoneForward.swift` (`start`): на втором bind для `localhost` терпим только отсутствие IPv6, но не EADDRINUSE
        internal fun isIpv6Unavailable(e: IOException): Boolean {
            var cur: Throwable? = e
            while (cur != null) {
                if (cur is ErrnoException) {
                    return cur.errno == OsConstants.EADDRNOTAVAIL || cur.errno == OsConstants.EAFNOSUPPORT
                }
                cur = cur.cause
            }
            return false
        }

        /** null — не loopback-адрес или порт телефона не открылся. Слушатель только на loopback телефона. */
        fun start(url: String, tunnel: (String, Int) -> Tunnel): PhoneForward? =
            start(url, tunnel, ::bindLoopback, ::isIpv6Unavailable)

        internal fun start(
            url: String,
            tunnel: (String, Int) -> Tunnel,
            bind: (host: String, port: Int) -> ServerSocket,
            ipv6Unavailable: (IOException) -> Boolean = ::isIpv6Unavailable,
        ): PhoneForward? {
            val page = ForwardedPage.of(url) ?: return null
            val hosts = binds(page.host) ?: return null
            val listeners = mutableListOf<ServerSocket>()
            var port = 0
            for ((index, host) in hosts.withIndex()) {
                val socket = try {
                    bind(host, port)
                } catch (e: IOException) {
                    // телефон без IPv6 loopback всё равно доходит до `localhost` по 127.0.0.1
                    if (index > 0 && ipv6Unavailable(e)) continue
                    listeners.forEach { runCatching { it.close() } }
                    return null
                } catch (e: Throwable) {
                    listeners.forEach { runCatching { it.close() } }
                    throw e
                }
                if (port == 0) port = socket.localPort
                listeners += socket
            }
            return PhoneForward(page, listeners, tunnel).also { f -> f.listeners.forEach { f.acceptors += f.accept(it) } }
        }
    }
}
