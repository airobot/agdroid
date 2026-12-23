package dev.agdroid.ui

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.R
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Путь до первого мака на настоящем MainActivity: новый пользователь не застревает, а мак не забывается одним нажатием. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HostsJourneyTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val store = HostStore(ctx)
    private fun text(id: Int) = rule.onNodeWithText(ctx.getString(id), useUnmergedTree = true)

    @Test fun aFirstLaunchLeadsToAddingAHostAndBack() {
        ActivityScenario.launch(MainActivity::class.java).use {
            rule.onNodeWithTag("welcome-done").performClick()
            text(R.string.hosts_empty).assertIsDisplayed()
            text(R.string.hosts_add).performClick()
            // код не того вида не начинает сопряжение и не заводит хост: экран говорит, что не так
            rule.onNode(hasSetTextAction() and androidx.compose.ui.test.hasText(ctx.getString(R.string.add_code_field))).performTextInput("https://example.com")
            rule.onNodeWithTag("add-by-text").performClick()
            rule.waitForIdle()
            assertTrue(store.all().isEmpty())
            rule.onNodeWithTag("add-scan").assertIsDisplayed()
            rule.onNodeWithContentDescription(ctx.getString(R.string.back)).performClick()
            text(R.string.hosts_empty).assertIsDisplayed()
        }
    }

    @Test fun forgettingAMacAsksFirstAndCancelKeepsIt() {
        Welcome.done(ctx)
        // порт, где никто не слушает: строка и список сессий просто не подключатся
        val mac = Host("Mac Studio", "127.0.0.1", 1, "me", "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleKeyOnly", "mac", presence = true)
        store.save(mac)
        ActivityScenario.launch(MainActivity::class.java).use {
            // единственный мак открывается сам, без касания строки в списке
            fun forget() {
                rule.onNodeWithContentDescription(ctx.getString(R.string.more)).performClick()
                text(R.string.forget).performClick()
            }
            forget()
            text(R.string.cancel).performClick()
            assertEquals(listOf(mac.name), store.all().map { it.name })
            forget()
            text(R.string.forget).performClick() // кнопка окна подтверждения: меню уже закрыто
            rule.waitForIdle()
            assertTrue(store.all().isEmpty())
            text(R.string.hosts_empty).assertIsDisplayed()
        }
    }
}
