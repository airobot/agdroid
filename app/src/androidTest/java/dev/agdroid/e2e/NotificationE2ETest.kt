package dev.agdroid.e2e

import android.Manifest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import dev.agdroid.hosts.HostStore
import dev.agdroid.service.WatchService
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E2E уведомлений против настоящего мака: scripts/e2e.sh ставит тестовой сессии статус blocked,
 * служба (мак считается свободным — режим отладочной сборки) показывает уведомление, нажатие открывает сессию.
 * Выключатель уведомлений после теста возвращается как был: на эмуляторе они обычно выключены.
 */
@RunWith(AndroidJUnit4::class)
class NotificationE2ETest {
    @Test fun blockedSessionNotifiesAndOpens() {
        val args = InstrumentationRegistry.getArguments()
        val session = args.getString("blocked")
        assumeTrue("нужен -e blocked <имя сессии>", session != null)
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        val host = HostStore(ctx).all().firstOrNull()
        assumeTrue("телефон не сопряжён с маком", host != null)
        inst.uiAutomation.grantRuntimePermission(ctx.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val device = UiDevice.getInstance(inst)
        val wasOn = WatchService.enabled(ctx)
        try { notifyAndOpen(inst, device, host!!.name, session!!) } finally {
            // commit, а не apply: процесс теста завершится сразу после
            if (!wasOn) { ctx.getSharedPreferences("watch", 0).edit().putBoolean("on", false).commit(); WatchService.setEnabled(ctx, false) }
        }
    }

    private fun notifyAndOpen(inst: android.app.Instrumentation, device: UiDevice, mac: String, session: String) {
        val ctx = inst.targetContext
        device.pressHome()
        WatchService.setEnabled(ctx, false)
        Thread.sleep(500)
        ctx.getSharedPreferences("watch", 0).edit().putBoolean("on", true).commit()
        WatchService.start(ctx, assumeAway = true)
        device.openNotification()
        val title = "$mac: $session"
        val note = device.wait(Until.findObject(By.text(title)), 30_000)
        assertNotNull("нет уведомления «$title»", note)
        device.wait(Until.findObject(By.text("Ждёт вас")), 2_000)
        note.click()
        // открылся терминал этой сессии: её имя в шапке и полоса клавиш
        assertNotNull("сессия не открылась", device.wait(Until.findObject(By.text("Esc")), 20_000))
        assertNotNull(device.findObject(By.text(session)))
        device.pressBack()
        device.pressBack()
    }
}
