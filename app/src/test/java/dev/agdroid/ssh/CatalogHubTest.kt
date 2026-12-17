package dev.agdroid.ssh

import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

/** Экран сессий и служба на одном маке: один поток, и он живёт, пока его держит хоть кто-то. */
class CatalogHubTest {
    private val down: () -> HostConnection = { throw java.io.IOException("offline") }

    @Test fun screenAndServiceShareOneStreamUntilBothLetGo() {
        val hub = CatalogHub()
        val service = hub.acquire("mac", down)
        val screen = hub.acquire("mac", down)
        assertSame(service, screen)
        hub.release("mac", screen) // ушли с экрана: служба держит тот же поток
        assertSame(service, hub.acquire("mac", down).also { hub.release("mac", it) })
        hub.release("mac", service)
        val next = hub.acquire("mac", down)
        assertNotSame(service, next) // отпустили все — следующий берёт новый поток
        hub.release("mac", next)
    }

    @Test fun repairedHostGetsItsOwnStream() {
        val hub = CatalogHub()
        val old = hub.acquire("me@mac:22#old", down)
        val new = hub.acquire("me@mac:22#new", down)
        assertNotSame(old, new)
        hub.release("me@mac:22#old", old); hub.release("me@mac:22#new", new)
    }
}
