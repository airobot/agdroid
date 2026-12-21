package dev.agdroid.service

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.AlertRules
import dev.agdroid.hosts.Host
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric

/** Уведомления о сессиях, что ждут ответа: на экране блокировки без текста, и не висят после ответа. */
@RunWith(AndroidJUnit4::class)
class WatchNotificationsTest {
    private val c = ApplicationProvider.getApplicationContext<Context>()
    private val nm = c.getSystemService(NotificationManager::class.java)
    private val service = Robolectric.buildService(WatchService::class.java).create().get().also { WatchService.channels(c) }
    private fun host(name: String, address: String) = Host(name, address, 22, "me", "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleKeyOnly", "mac", presence = true)
    private val studio = host("Studio", "studio.example.ts.net")
    private val air = host("Air", "air.example.ts.net")
    private fun alert(id: String, title: String? = null) = AlertRules.Alert(id, "secret-project", "W", if (title != null) "Q-$id" else null, title)
    private fun shown() = nm.activeNotifications.filter { it.notification.channelId == WatchService.CH_WAITING }
        .map { it.tag to it.notification.extras.getString(WatchService.EXTRA_SESSION) }.toSet()

    // вопрос Claude и имя сессии могут быть рабочей тайной: на экране блокировки их не должно быть видно
    @Test fun theLockScreenShowsNeitherSessionNorQuestion() {
        service.notify(studio, alert("A", "Deploy to prod-db-7?"))
        val n = nm.activeNotifications.single { it.notification.channelId == WatchService.CH_WAITING }.notification
        assertEquals(Notification.VISIBILITY_PRIVATE, n.visibility)
        val public = n.publicVersion.extras.run { "${getCharSequence(Notification.EXTRA_TITLE)} ${getCharSequence(Notification.EXTRA_TEXT)}" }
        assertFalse(public, public.contains("prod-db-7") || public.contains("secret-project") || public.contains("Studio"))
    }

    // ответ дан на маке или с другого телефона: уведомление об этом больше не зовёт, а другие остаются
    @Test fun anAnsweredSessionIsTakenDownOnlyOnItsOwnMac() {
        service.notify(studio, alert("A"))
        service.notify(studio, alert("B", "Allow rm?"))
        service.notify(air, alert("A"))
        service.settle(studio, waiting = setOf("B"))
        val studioKey = "me@studio.example.ts.net:22"
        val airKey = "me@air.example.ts.net:22"
        assertEquals(setOf(studioKey to "B", airKey to "A"), shown())
    }
}
