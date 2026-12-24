package dev.agdroid.service

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Слежение возвращается после перезагрузки и обновления, только если его включали и есть хосты. */
@RunWith(AndroidJUnit4::class)
class BootReceiverTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val app get() = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())

    @Before fun clean() {
        c.getSharedPreferences("watch", Context.MODE_PRIVATE).edit().clear().commit()
        HostStore(c).all().forEach { HostStore(c).remove(it) }
        while (app.nextStartedService != null) Unit
    }

    private fun receive(action: String) = BootReceiver().onReceive(c, Intent(action))
    private fun enable() = c.getSharedPreferences("watch", Context.MODE_PRIVATE).edit().putBoolean("on", true).commit()
    private fun receive(action: String, drain: Boolean) { if (drain) while (app.nextStartedService != null) Unit; receive(action) }

    @Test fun startsAfterBootWhenEnabled() {
        enable(); HostStore(c).save(HOST)
        receive(Intent.ACTION_BOOT_COMPLETED, drain = true)
        assertEquals(WatchService::class.java.name, app.nextStartedService?.component?.className)
    }

    @Test fun startsAfterUpdate() {
        enable(); HostStore(c).save(HOST)
        receive(Intent.ACTION_MY_PACKAGE_REPLACED, drain = true)
        assertEquals(WatchService::class.java.name, app.nextStartedService?.component?.className)
    }

    @Test fun staysOffWhenDisabled() {
        HostStore(c).save(HOST)
        receive(Intent.ACTION_BOOT_COMPLETED, drain = true)
        assertNull(app.nextStartedService)
    }

    @Test fun staysOffWithoutHosts() {
        enable()
        receive(Intent.ACTION_BOOT_COMPLETED, drain = true)
        assertNull(app.nextStartedService)
    }

    @Test fun ignoresOtherBroadcasts() {
        enable(); HostStore(c).save(HOST)
        receive(Intent.ACTION_SCREEN_ON, drain = true)
        assertNull(app.nextStartedService)
    }

    companion object {
        val HOST = Host(name = "mac", address = "mac.example", port = 22, user = "u", hostKey = "SHA256:x", kind = "mac")
    }
}
