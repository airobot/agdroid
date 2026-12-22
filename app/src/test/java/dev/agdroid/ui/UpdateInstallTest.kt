package dev.agdroid.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInstaller
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.R
import dev.agdroid.core.Updates
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** Обновление из приложения не должно молча застрять: на каждом шаге пользователь видит, что дальше. */
@RunWith(AndroidJUnit4::class)
class UpdateInstallTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val release = Updates.Release("9.9.9", "https://github.com/airobot/agdroid/releases/tag/v9.9.9",
        apk = Updates.ASSETS + "v9.9.9/agdroid-9.9.9.apk", sha256 = Updates.ASSETS + "v9.9.9/agdroid-9.9.9.apk.sha256")

    @After fun reset() = UpdateInstall.onResult(app, Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS))

    @Test fun withoutThePermissionItAsksForItBeforeDownloading() {
        // кнопка «Установить» и возврат из настроек — из окна приложения (UpdateCheck, MainActivity.onResume)
        val screen = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        shadowOf(app.packageManager).setCanRequestPackageInstalls(false)
        UpdateInstall.install(screen, release)
        assertEquals(UpdateInstall.State.NeedsPermission(release), UpdateInstall.state.value)
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(screen).nextStartedActivity.action)
        // вернулся из настроек без разрешения: ждём снова, а не начинаем скачивать
        UpdateInstall.resume(screen)
        assertEquals(UpdateInstall.State.Idle, UpdateInstall.state.value)
    }

    @Test fun theSystemsQuestionIsShownAndAnotherKeyIsNamed() {
        // установщик просит подтверждения: не показать его — обновление висит без конца
        val confirm = Intent("android.content.pm.action.CONFIRM_INSTALL")
        UpdateInstall.onResult(app, Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
            .putExtra(Intent.EXTRA_INTENT, confirm))
        val started = shadowOf(app).nextStartedActivity
        assertEquals(confirm.action, started.action)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        // стоит сборка с другим ключом: система откажет, пользователь должен узнать почему
        UpdateInstall.onResult(app, Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_CONFLICT))
        assertEquals(R.string.update_other_key, (UpdateInstall.state.value as UpdateInstall.State.Failed).reason.id)
    }
}
