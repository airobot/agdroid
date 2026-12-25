package dev.agdroid.ui

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.agdroid.R
import dev.agdroid.core.SessionRow
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import dev.agdroid.service.WatchService
import dev.agdroid.ssh.CatalogHub
import dev.agdroid.ssh.FakeMac
import dev.agdroid.ssh.HostCheck
import dev.agdroid.ssh.HostConnection
import dev.agdroid.ssh.ecKeyPair
import dev.agdroid.ssh.ecOpenSsh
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

    @Test fun anEmptyNameGivesTheHostItsAutomaticOneBack() {
        Welcome.done(ctx)
        store.save(Host("Mac Studio", "127.0.0.1", 1, "me", "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleKeyOnly", "mac", presence = true))
        ActivityScenario.launch(MainActivity::class.java).use {
            rule.onNodeWithContentDescription(ctx.getString(R.string.more)).performClick()
            text(R.string.host_rename).performClick()
            rule.onNodeWithTag("host-name-field").performTextClearance()
            rule.onNodeWithTag("host-name-save").performClick()
            rule.waitForIdle()
            assertEquals(listOf("127.0.0.1"), store.all().map { it.name })
        }
    }

    /** Мак [FakeMac] с настоящим потоком каталога: Keystore в JVM нет, поэтому поток экрана заранее открыт ключом теста. */
    private fun withMac(block: (FakeMac, Host) -> Unit) {
        Welcome.done(ctx)
        val phone = ecKeyPair()
        FakeMac().use { mac ->
            mac.allowed += ecOpenSsh(phone)
            val host = Host("Mac Studio", "127.0.0.1", mac.port, "me", mac.hostKeyLine, "mac", presence = true)
            store.save(host)
            val stream = CatalogHub.shared.acquire(host.streamKey) {
                HostConnection.open(host.address, host.port, host.user, HostCheck.Pinned(host.hostKey), HostConnection.Auth.Key(phone))
            }
            try {
                rule.waitUntil(10_000) { stream.state.value.fresh && stream.state.value.rows.any { it is SessionRow.Item } }
                block(mac, host)
            } finally { CatalogHub.shared.release(host.streamKey, stream) }
        }
    }

    private fun waitFor(text: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun aTapOnAnEndedSessionSaysWhyItDidNotOpen() = withMac { mac, host ->
        val id = "38B510D1-2C4F-4686-8AA0-72052852E8B9"
        val window = "7AD05211-9E89-434B-BA33-41F431BE096D"
        val changed = """{"frame":{"epoch":"D4A423C1-6A8D-4BE6-A6C1-D7B0ED2698C8.activity","kind":"session.changed","rev":3,"session":{"id":"$id","lifecycle":"ended","name":"build","primary":"","shown":false}},"kind":"catalog.window","window":"$window"}"""
        ActivityScenario.launch(MainActivity::class.java).use {
            mac.catalogOut!!(changed)
            waitFor(ctx.getString(R.string.status_ended))
            rule.onNodeWithTag("session:$id").performClick()
            waitFor(ctx.getString(R.string.session_ended_on, "build", host.name))
            rule.onNodeWithTag("outcome-ok").performClick()
            rule.onNodeWithTag("session:$id").assertIsDisplayed()
        }
    }

    @Test fun aNotificationOfASessionThatIsGoneSaysSo() = withMac { _, host ->
        val tap = Intent(ctx, MainActivity::class.java)
            .putExtra(WatchService.EXTRA_HOST, "${host.user}@${host.address}:${host.port}").putExtra(WatchService.EXTRA_SESSION, "NOT-THERE")
        ActivityScenario.launch<MainActivity>(tap).use { waitFor(ctx.getString(R.string.session_not_listed)) }
    }

    // ответ одного мака не остаётся над другим, открытым из уведомления: его приняли бы за ответ второго
    @Test fun anAnswerOfOneHostIsNotShownOverAnother() = withMac { _, host ->
        val other = host.copy(name = "Mac mini", port = 1)
        store.save(other)
        fun tap(h: Host) = Intent(ctx, MainActivity::class.java)
            .putExtra(WatchService.EXTRA_HOST, "${h.user}@${h.address}:${h.port}").putExtra(WatchService.EXTRA_SESSION, "NOT-THERE")
        ActivityScenario.launch<MainActivity>(tap(host)).use { scenario ->
            waitFor(ctx.getString(R.string.session_not_listed))
            scenario.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, tap(other)) }
            waitFor(other.name)
            rule.onNodeWithTag("outcome-ok").assertDoesNotExist()
        }
    }
}
