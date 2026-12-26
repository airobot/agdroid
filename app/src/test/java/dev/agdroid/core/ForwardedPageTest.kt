package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ForwardedPageTest {
    @Test fun loopbackHostsAndDefaultPorts() {
        ForwardedPage.of("http://localhost:5173/app")!!.let { assertEquals("localhost", it.host); assertEquals(5173, it.port) }
        assertEquals("localhost", ForwardedPage.of("http://web.localhost:3000/")!!.host)
        assertEquals(80, ForwardedPage.of("http://127.0.0.1/")!!.port)
        assertEquals(443, ForwardedPage.of("https://localhost/")!!.port)
        assertEquals("::1", ForwardedPage.of("http://[::1]:8080/")!!.host)
        assertNull(ForwardedPage.of("http://example.com:5173/")) // не loopback — не пробрасываем
        assertNull(ForwardedPage.of("file:///etc/passwd"))
    }

    @Test fun onlyThePortChangesAndComesBack() {
        val f = ForwardedPage.of("http://localhost:5173/app?x=1#top")!!
        assertEquals("http://localhost:49152/app?x=1#top", f.local(49152)) // хост тот же: cookies и CORS совпадают
        assertEquals("http://localhost:5173/next", f.origin("http://localhost:49152/next", 49152))
        assertEquals("https://example.com/", f.origin("https://example.com/", 49152)) // чужой адрес не трогаем

        val v6 = ForwardedPage.of("http://[::1]:8080/app?x=1#top")!!
        assertEquals("http://[::1]:49152/app?x=1#top", v6.local(49152))
        assertEquals("http://[::1]:8080/next", v6.origin("http://[::1]:49152/next", 49152))

        val v6Default = ForwardedPage.of("http://[::1]/app")!!
        assertEquals("http://[::1]:49152/app", v6Default.local(49152))
        assertEquals("http://[::1]/next", v6Default.origin("http://[::1]:49152/next", 49152))
    }
}
