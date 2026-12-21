package dev.agdroid.ui

import android.app.KeyguardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Замок на настоящем MainActivity: с ним маки и сессии не видны и не нажимаются, пока не подтвердишь, что это ты. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AppLockTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val mac = "Mac Studio"

    @Before fun lockOn() {
        shadowOf(ctx.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        AppLock.setEnabled(ctx, true)
        Welcome.done(ctx)
        HostStore(ctx).save(Host(mac, "mac.example.ts.net", 22, "me", "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleKeyOnly", "mac", presence = true))
    }

    @After fun reset() { AppLock.locked.value = false }

    @Test fun aLaunchHidesTheMacsUntilUnlocked() {
        ActivityScenario.launch(MainActivity::class.java).use {
            rule.onNodeWithTag("app-lock").assertIsDisplayed()
            // под замком дерево приложения пустое: ни прочитать, ни нажать мак
            rule.onNodeWithText(mac).assertDoesNotExist()
            AppLock.locked.value = false
            rule.onNodeWithText(mac).assertIsDisplayed()
        }
    }

    // поворот и смена языка пересоздают экран; снятый так замок открыл бы сессии без отпечатка
    @Test fun recreatingTheScreenKeepsItLocked() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            rule.onNodeWithTag("app-lock").assertIsDisplayed()
            s.recreate()
            rule.onNodeWithTag("app-lock").assertIsDisplayed()
            rule.onNodeWithText(mac).assertDoesNotExist()
        }
    }

    // отпечаток прошёл, а экран пересоздан: замок не встаёт снова, пока не уйдёшь из приложения
    @Test fun anUnlockedScreenRecreatedStaysOpen() {
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            AppLock.locked.value = false
            s.recreate()
            rule.onNodeWithText(mac).assertIsDisplayed()
            rule.onNodeWithTag("app-lock").assertDoesNotExist()
        }
    }
}
