package dev.agdroid.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WelcomeTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    // приветствие видит только новая установка и один раз; обновившийся с хостами его не видит и потом
    @Test fun onlyAFreshInstallIsWelcomedAndOnlyOnce() {
        assertTrue(Welcome.due(ctx, hasHosts = false))
        Welcome.done(ctx)
        assertFalse(Welcome.due(ctx, hasHosts = false))
    }

    @Test fun anUpdateWithHostsIsNeverWelcomed() {
        assertFalse(Welcome.due(ctx, hasHosts = true))
        assertFalse(Welcome.due(ctx, hasHosts = false))
    }
}
