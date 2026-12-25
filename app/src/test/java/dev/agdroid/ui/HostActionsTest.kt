package dev.agdroid.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.R
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import dev.agdroid.ssh.FakeMac
import dev.agdroid.ssh.ecKeyPair
import dev.agdroid.ssh.ecOpenSsh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Действия над сессиями мака от нажатия до команды: касаются той сессии, на которую нажали, уходят один раз,
 * а отказ и молчание мака видны.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class HostActionsTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    private val window = "7AD05211-9E89-434B-BA33-41F431BE096D"
    private val workspace = "00FFDFF6-DE4B-46C0-BCB6-61A10760CDFA"
    private val id = "38B510D1-2C4F-4686-8AA0-72052852E8B9"
    private var rev = 2

    private fun FakeMac.delta(kind: String, fields: String) =
        catalogOut!!("""{"frame":{"epoch":"D4A423C1-6A8D-4BE6-A6C1-D7B0ED2698C8.activity","kind":"$kind","rev":${++rev},$fields},"kind":"catalog.window","window":"$window"}""")
    private fun FakeMac.add(session: String, name: String, extra: String = "") = delta("session.added",
        """"workspace":"$workspace","index":9,"session":{"id":"$session","name":"$name","lifecycle":"live","primary":"P-$session"$extra,"panes":[{"identity":"P-$session","daemon":"agterm-22222222222222222222222222222222","endpoint":{"executable":"/zmx","socketDirectory":"/tmp"}}]}""")

    private fun onMac(prepare: (FakeMac) -> Unit = {}, block: (FakeMac, Host) -> Unit) = withMac(rule, ctx, { mac, host ->
        ActivityScenario.launch(MainActivity::class.java).use { waitForTag("session:$id"); block(mac, host) }
    }, prepare)

    private fun waitForTag(tag: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    private fun waitFor(text: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun menu(session: String, action: RowAction) {
        waitForTag("session:$session")
        rule.onNodeWithTag("session:$session").performSemanticsAction(SemanticsActions.OnLongClick)
        waitForTag("row-action:$action")
        rule.onNodeWithTag("row-action:$action").performClick()
    }

    // пока окно спрашивало, на маке появился компаньон: мак отказывает, и второе «да» — уже про обе сессии
    @Test fun aCloseAsksAgainWhenAnotherSessionWouldGoToo() = onMac({ it.checkedClose = true }) { mac, _ ->
        mac.sessionReply = { if (it.endsWith("--expect-companions=T --json")) """{"ok":true}""" else """{"ok":false,"error":"companions changed"}""" }
        menu(id, RowAction.CLOSE)
        mac.add("T", "tests", ""","parent":"$id"""")
        waitForTag("session:T")
        rule.onNodeWithTag("close-do").performClick()
        waitFor(ctx.getString(R.string.session_close_companions, "tests"))
        assertEquals(listOf("session close --target $id --window $window --expect-companions  --json"), mac.sessionCommands.toList())
        rule.onNodeWithTag("close-do").performClick()
        rule.waitUntil(10_000) { mac.sessionCommands.size == 2 }
        assertEquals("session close --target $id --window $window --expect-companions=T --json", mac.sessionCommands.last())
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("working")).fetchSemanticsNodes().isEmpty() }
        rule.onNodeWithTag("close-do").assertDoesNotExist()
        rule.onNodeWithTag("outcome-ok").assertDoesNotExist()
    }

    // связь пропала после отправки: мак мог успеть, поэтому телефон не повторяет, а говорит об этом
    @Test fun anActionWithoutAnAnswerIsNotSentAgain() = onMac { mac, _ ->
        mac.sessionReply = { null }
        menu(id, RowAction.RENAME)
        rule.onNodeWithTag("rename-field").performTextReplacement("--release")
        rule.onNodeWithTag("rename-do").performClick()
        waitForTag("outcome-ok")
        assertEquals(listOf("session rename --target $id --window $window --json -- --release"), mac.sessionCommands.toList())
        rule.onNodeWithTag("outcome-ok").performClick()
        rule.onNodeWithTag("session:$id").assertIsDisplayed()
    }

    // шрифт терминала имеет ширину только с настоящей графикой
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun theNewSessionOpensWhenTheMacListsIt() = onMac { mac, _ ->
        mac.sessionReply = { """{"ok":true,"result":{"id":"n1"}}""" }
        menu(id, RowAction.COMPANION)
        rule.waitUntil(10_000) { mac.sessionCommands.size == 1 }
        assertEquals("session new --parent $id --window $window --no-select --json", mac.sessionCommands.single())
        mac.add("OTHER", "other") // чужая сессия, созданная тогда же, не открывается вместо своей
        mac.add("N1", "new one", ""","parent":"$id"""")
        waitForTag("terminal")
        rule.onNodeWithText("new one", substring = true).assertIsDisplayed()
    }

    // усыплённую сначала будим; пока будили, она закончилась — говорим это, а не открываем пустой терминал
    @Test fun aSnoozedSessionIsWokenBeforeItOpens() = onMac { mac, host ->
        val until = System.currentTimeMillis() / 1000 + 3600
        mac.add("S", "sleeper", ""","snooze":{"until":$until,"mode":"never","showing":false}""")
        waitForTag("sessions-snoozed")
        rule.onNodeWithTag("sessions-snoozed").performClick()
        waitForTag("session:S")
        mac.sessionReply = {
            mac.delta("session.changed", """"session":{"id":"S","name":"sleeper","lifecycle":"ended","primary":""}""")
            """{"ok":true}"""
        }
        rule.onNodeWithTag("session:S").performClick()
        waitFor(ctx.getString(R.string.session_ended_on, "sleeper", host.name))
        assertEquals(listOf("session unsnooze --target S --window $window --json"), mac.sessionCommands.toList())
        rule.onNodeWithTag("terminal").assertDoesNotExist()
    }

    @Test fun anAnswerGoesOnceToThePaneThatAsked() = onMac { mac, _ ->
        mac.add("Q", "asker", ""","question":{"pane":"P-Q","ask":{"id":"a1","title":"Deploy now?","buttons":[{"id":"y","label":"Ship it"},{"id":"n","label":"Wait"}]}}""")
        mac.answerReply = "garbage" // ответ не разобрать: принят ли, неизвестно
        waitForTag("session:Q")
        rule.onAllNodesWithTag("session:Q")[0].performClick() // сессия с вопросом стоит ещё и в «Ждут вас»
        waitFor("Ship it")
        rule.onNodeWithText("Ship it").performClick()
        waitFor(ctx.getString(R.string.answer_unknown, ctx.getString(R.string.mac_bad_answer)))
        assertEquals(1, mac.answers.size)
        assertTrue(mac.answers.single(), mac.answers.single().contains("\"a1\"") && mac.answers.single().contains("\"y\""))
        assertTrue(mac.commands.last { it.contains("question answer") }.contains("P-Q"))
    }

    private fun withoutSessions(prepare: (FakeMac) -> Unit, block: () -> Unit) {
        Welcome.done(ctx)
        FakeMac().use { mac -> loggedInTo(mac) {
            prepare(mac)
            HostStore(ctx).save(Host("Mac Studio", "127.0.0.1", mac.port, "me", mac.hostKeyLine, "mac", presence = true))
            ActivityScenario.launch(MainActivity::class.java).use {
                waitForTag("sessions-new")
                block()
            }
        } }
    }

    // мак не отдал окно: его сессии живы, список не говорит «сессий нет», а «Новая сессия» не грузится без конца
    @Test fun aWindowTheMacRefusesSaysWhy() = withoutSessions({ it.windowRefusal = "window is busy" }) {
        waitForTag("window-refused")
        rule.onNodeWithTag("window-refused").assertTextEquals("window is busy")
        rule.onNodeWithText(ctx.getString(R.string.sessions_none)).assertDoesNotExist()
        rule.onNodeWithTag("sessions-new").performClick()
        waitForTag("new-session-unavailable")
        rule.onNode(hasText("window is busy") and hasAnyAncestor(hasTestTag("new-session"))).assertExists()
        rule.onNodeWithText(ctx.getString(R.string.new_session_loading)).assertDoesNotExist()
    }

    @Test fun aMacWithoutWindowsDoesNotLoadForever() = withoutSessions({ it.windowsReply = """{"kind":"catalog.windows","windows":[]}""" }) {
        rule.onNodeWithTag("sessions-new").performClick()
        waitForTag("new-session-unavailable")
        rule.onNodeWithText(ctx.getString(R.string.new_session_loading)).assertDoesNotExist()
    }

    // по адресу ответил сервер с другим ключом: ключ телефона ему не предъявляем, обойти нельзя, удаление спрашивает
    @Test fun aHostWithAnotherKeyCanOnlyBeRemoved() {
        Welcome.done(ctx)
        val store = HostStore(ctx)
        FakeMac().use { mac -> loggedInTo(mac) {
            store.save(Host("Mac Studio", "127.0.0.1", mac.port, "me", ecOpenSsh(ecKeyPair()), "mac", presence = true))
            ActivityScenario.launch(MainActivity::class.java).use {
                waitForTag("key-mismatch")
                rule.onNodeWithTag("mismatch-presented").assertIsDisplayed()
                waitFor(mac.hostFingerprint)
                rule.onNodeWithTag("sessions").assertDoesNotExist()
                assertEquals(0, mac.authAttempts.get())
                rule.onNodeWithTag("mismatch-remove").performClick()
                rule.onNodeWithText(ctx.getString(R.string.cancel)).performClick()
                assertEquals(1, store.all().size)
                rule.onNodeWithTag("mismatch-remove").performClick()
                rule.onAllNodes(hasText(ctx.getString(R.string.forget)))[1].performClick()
                rule.waitForIdle()
                assertTrue(store.all().isEmpty())
            }
        } }
    }
}
