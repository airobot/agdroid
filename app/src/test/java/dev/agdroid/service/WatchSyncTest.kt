package dev.agdroid.service

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.hosts.HostStore
import dev.agdroid.service.BootReceiverTest.Companion.HOST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf

/**
 * Служба читает маки только при запуске: без этого после сопряжения новый мак молчал до перезапуска приложения,
 * а забытый присылал уведомления дальше.
 */
@RunWith(AndroidJUnit4::class)
class WatchSyncTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val app get() = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
    private fun drain() { while (app.nextStartedService != null) Unit; while (app.nextStoppedService != null) Unit }

    @Before fun clean() {
        c.getSharedPreferences("watch", Context.MODE_PRIVATE).edit().clear().commit()
        HostStore(c).all().forEach { HostStore(c).remove(it) }
        drain()
    }

    private fun enable() = c.getSharedPreferences("watch", Context.MODE_PRIVATE).edit().putBoolean("on", true).commit()

    @Test fun pairingWakesTheWatcherAndForgettingTheLastMacStopsIt() {
        enable()
        HostStore(c).save(HOST)
        assertEquals(WatchService::class.java.name, app.nextStartedService?.component?.className)
        HostStore(c).remove(HOST)
        assertEquals(WatchService::class.java.name, app.nextStoppedService?.component?.className)
    }

    @Test fun nothingStartsWhileWatchingIsOff() {
        HostStore(c).save(HOST)
        assertNull(app.nextStartedService)
    }

    // тот же адрес с новым ключом (сопряжение заново) или именем: старое слежение держало бы прежний ключ и имя
    @Test fun aMacPairedAgainIsWatchedWithItsNewKey() {
        enable()
        HostStore(c).save(HOST)
        val service = Robolectric.buildService(WatchService::class.java).create().startCommand(0, 1)
        try {
            assertEquals(setOf(HOST), service.get().watched)
            val again = HOST.copy(hostKey = "SHA256:y")
            HostStore(c).save(again)
            service.startCommand(0, 2)
            assertEquals(setOf(again), service.get().watched)
        } finally { service.destroy() }
    }
}
