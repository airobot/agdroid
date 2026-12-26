package dev.agdroid.device

import android.system.ErrnoException
import android.system.OsConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.ssh.PhoneForward
import dev.agdroid.ui.PageControl
import dev.agdroid.ui.PageWeb
import dev.agdroid.ui.WebLoad
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.BindException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Проброс dev-сервера на настоящем IPv6 loopback устройства (`::1`):
 * - реальный `ServerSocket` на `::1` принимает подключения и проксирует их в туннель;
 * - классификация errno Android отличает отсутствие IPv6 (`EADDRNOTAVAIL`/`EAFNOSUPPORT`) от занятого порта (`EADDRINUSE`);
 * - настоящий `PageWeb` (WebView + `network_security_config.xml`) загружает `http://[::1]:<port>` без ошибки cleartext.
 */
@RunWith(AndroidJUnit4::class)
class PhoneForwardDeviceTest {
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

    private fun httpTunnel(path: String, html: String, requests: MutableList<String>): PhoneForward.Tunnel {
        val upIn = PipedInputStream(16 * 1024)
        val upOut = PipedOutputStream(upIn)
        val downIn = PipedInputStream(16 * 1024)
        val downOut = PipedOutputStream(downIn)
        thread(isDaemon = true) {
            runCatching {
                val reader = upIn.bufferedReader()
                val requestLine = reader.readLine() ?: return@runCatching
                while (true) {
                    val header = reader.readLine() ?: break
                    if (header.isEmpty()) break
                }
                val reqPath = requestLine.split(" ").getOrNull(1).orEmpty()
                requests += reqPath
                if (reqPath == path) {
                    val body = html.toByteArray(Charsets.UTF_8)
                    val head = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                    downOut.write(head.toByteArray(Charsets.US_ASCII))
                    downOut.write(body)
                } else {
                    downOut.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                }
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

    @Test fun ipv6ForwardAcceptsAndForwardsTrafficOnLoopback() {
        val targets = CopyOnWriteArrayList<Pair<String, Int>>()
        val forward = PhoneForward.start("http://[::1]:8080/app") { host, port ->
            targets += host to port
            echoTunnel()
        }
        assertNotNull("PhoneForward must bind IPv6 loopback ::1 on Android", forward)
        forward!!
        try {
            assertEquals("http://[::1]:${forward.port}/app", forward.url)
            val reply = Socket().use { socket ->
                socket.soTimeout = 5000
                socket.connect(InetSocketAddress(InetAddress.getByName("::1"), forward.port), 2000)
                socket.getOutputStream().write("hello-v6\n".toByteArray())
                socket.getOutputStream().flush()
                socket.getInputStream().bufferedReader().readLine()
            }
            assertEquals("HELLO-V6", reply)
            assertEquals(listOf("::1" to 8080), targets.toList())
        } finally {
            forward.stop()
        }
    }

    @Test fun androidErrnoClassificationMatchesIpv6UnavailableOnly() {
        val addrNotAvail = BindException("Cannot assign requested address").apply { initCause(ErrnoException("bind", OsConstants.EADDRNOTAVAIL)) }
        val afNoSupport = SocketException("Address family not supported").apply { initCause(ErrnoException("socket", OsConstants.EAFNOSUPPORT)) }
        val addrInUse = BindException("Address already in use").apply { initCause(ErrnoException("bind", OsConstants.EADDRINUSE)) }
        assertTrue(PhoneForward.isIpv6Unavailable(addrNotAvail))
        assertTrue(PhoneForward.isIpv6Unavailable(afNoSupport))
        assertFalse(PhoneForward.isIpv6Unavailable(addrInUse))
    }

    @Test fun pageWebLoadsForwardedIpv6PageOverCleartextLoopback() {
        val path = "/v6-check?ok=1"
        val originUrl = "http://[::1]:8080$path"
        val marker = "v6-marker-${System.nanoTime()}"
        val html = """<!doctype html><html><head><title>v6-title</title></head><body><p id="mark">$marker</p></body></html>"""
        val targets = CopyOnWriteArrayList<Pair<String, Int>>()
        val requests = CopyOnWriteArrayList<String>()
        val forward = PhoneForward.start(originUrl) { host, port ->
            targets += host to port
            httpTunnel(path, html, requests)
        }
        assertNotNull("PhoneForward must bind IPv6 loopback ::1 on Android", forward)
        forward!!

        val loaded = AtomicReference<Pair<WebLoad, String?>?>(null)
        val failed = AtomicReference<String?>(null)
        val control = PageControl()
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            val page = PresentationPage("v6-device-test", "", "v6", PageSource.Url(forward.url), javascript = true)
            scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        PageWeb(
                            page = page,
                            fetch = { error("forwarded page must not call page-serve fetch") },
                            modifier = Modifier.fillMaxSize(),
                            showNavigation = false,
                            control = control,
                            onLoad = { l, raw ->
                                // маку — исходный адрес, а не порт телефона (как в PaneOverlay.kt:109)
                                val mapped = raw?.let { forward.page.origin(it, forward.port) }
                                if (l.load == "loaded") loaded.set(l to mapped)
                                if (l.load == "failed") failed.set("${l.error} ($raw)")
                            },
                        )
                    }
                }
            }

            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (loaded.get() == null && failed.get() == null && System.nanoTime() < deadline) {
                Thread.sleep(50)
            }
            assertNull("PageWeb failed to load ${forward.url}: ${failed.get()}", failed.get())
            val (webLoad, mappedAddress) = requireNotNull(loaded.get()) { "PageWeb did not finish loading ${forward.url}" }
            assertEquals("v6-title", webLoad.title)
            assertEquals(originUrl, mappedAddress)
            assertTrue("expected tunnel target ::1:8080, got $targets", targets.isNotEmpty() && targets.all { it == ("::1" to 8080) })
            assertTrue("expected HTTP request $path, got $requests", requests.contains(path))

            val dom = LinkedBlockingQueue<String>()
            scenario.onActivity {
                val web = requireNotNull(control.web) { "PageWeb did not attach WebView to PageControl" }
                web.evaluateJavascript("document.getElementById('mark')?.textContent") { raw ->
                    dom += raw ?: ""
                }
            }
            val rawDom = requireNotNull(dom.poll(5, TimeUnit.SECONDS)) { "Timed out reading WebView DOM" }
            val rendered = (Json.parseToJsonElement(rawDom) as JsonPrimitive).content
            assertEquals(marker, rendered)
        } finally {
            scenario.close()
            forward.stop()
        }
    }
}
