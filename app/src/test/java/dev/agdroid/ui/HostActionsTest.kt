package dev.agdroid.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.R
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import dev.agdroid.ssh.DeviceKey
import dev.agdroid.ssh.FakeMac
import dev.agdroid.ssh.HostLogin
import dev.agdroid.ssh.PresenceNeeded
import dev.agdroid.ssh.ecKeyPair
import dev.agdroid.ssh.ecOpenSsh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    /** Не [FakeMac.awaitPresent]: он держит главный поток, а кадр появится только от работы экрана. */
    private fun waitForFrame(mac: FakeMac, vararg parts: String) =
        rule.waitUntil(10_000) { rule.waitForIdle(); mac.presentReceived.any { l -> parts.all(l::contains) } }
    private fun waitForGone(tag: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }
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

    /** Приложение открыто на списке хоста, отпечаток уже отклонили; дальше на вопрос отвечают «да». */
    private fun declined(block: (AtomicInteger) -> Unit) {
        Welcome.done(ctx)
        FakeMac().use { mac -> loggedInTo(mac) {
            val login = HostLogin.auth
            val ready = AtomicBoolean(false)
            HostLogin.auth = { if (!ready.get() || !DeviceKey.gate.await()) throw PresenceNeeded(); login(it) }
            HostStore(ctx).save(Host("Mac Studio", "127.0.0.1", mac.port, "me", mac.hostKeyLine, "mac", presence = true))
            ActivityScenario.launch(MainActivity::class.java).use {
                waitForText(R.string.retry)
                val asked = AtomicInteger()
                DeviceKey.gate.quiet()
                DeviceKey.gate.asker = { done -> asked.incrementAndGet(); done(true); true }
                ready.set(true)
                try { block(asked) } finally { DeviceKey.gate.asker = null; DeviceKey.gate.reset() }
            }
        } }
    }
    private fun waitForText(text: Int) = rule.waitUntil(10_000) { rule.onAllNodes(hasText(ctx.getString(text))).fetchSemanticsNodes().isNotEmpty() }

    // отклонили отпечаток — и до ухода из приложения подключиться было нельзя: кнопка есть, а ничего не делает
    @Test fun retryAfterADeclinedFingerprintAsksAgain() = declined { asked ->
        rule.onNodeWithText(ctx.getString(R.string.retry)).performClick()
        waitForTag("session:$id")
        assertEquals(1, asked.get())
    }

    @Test fun aTapOnAHostAfterADeclinedFingerprintAsksAgain() = declined { asked ->
        rule.onNodeWithContentDescription(ctx.getString(R.string.back)).performClick()
        waitForTag("host:Mac Studio")
        rule.onNodeWithTag("host:Mac Studio").performClick()
        waitForTag("session:$id")
        assertEquals(1, asked.get())
    }

    // экран пересоздан при открытом окне: ответа не будет, а подключения ждали бы его три минуты и новое окно не открывали
    @Test fun aScreenRecreatedUnderThePromptLetsTheNextOneAsk() {
        Welcome.done(ctx)
        try { ActivityScenario.launch(MainActivity::class.java).use { app ->
            DeviceKey.gate.reset()
            val dial = kotlin.concurrent.thread { DeviceKey.gate.await() }
            rule.waitUntil(5_000) { rule.waitForIdle(); DeviceKey.gate.asking }
            rule.waitForIdle()
            app.recreate()
            dial.join(5_000)
            assertEquals(false, dial.isAlive)
            DeviceKey.gate.asker = { done -> done(true); true }
            assertTrue(DeviceKey.gate.await())
        } } finally { DeviceKey.gate.asker = null; DeviceKey.gate.reset() }
    }

    // PIN на Android 10 — отдельный экран: возврат с него после отказа не должен снова открывать его, и так по кругу
    @Test fun onlyAReturnToTheAppForgetsADeclinedFingerprint() {
        Welcome.done(ctx)
        fun asks(): Boolean { DeviceKey.gate.asker = { done -> done(true); true }; return DeviceKey.gate.await() }
        try { ActivityScenario.launch(MainActivity::class.java).use { app ->
            DeviceKey.gate.quiet()
            app.moveToState(Lifecycle.State.STARTED); app.moveToState(Lifecycle.State.RESUMED)
            assertEquals(false, asks())
            app.moveToState(Lifecycle.State.CREATED); app.moveToState(Lifecycle.State.RESUMED)
            assertTrue(asks())
        } } finally { DeviceKey.gate.asker = null; DeviceKey.gate.reset() }
    }

    private fun half(n: Int) = """{"identity":"P$n","daemon":"agterm-${"$n".repeat(32)}","endpoint":{"executable":"/zmx","socketDirectory":"/tmp"}}"""

    // терминал показывал сессию такой, какой она была при нажатии: старое имя и половины, которых уже нет
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun anOpenTerminalFollowsTheSessionAndNeverTakesTheOtherHalfItself() = onMac { mac, _ ->
        mac.delta("session.added", """"workspace":"$workspace","index":9,"session":{"id":"D","name":"before","lifecycle":"live","primary":"P1","axis":"vertical","panes":[${half(1)}]}""")
        waitForTag("session:D")
        rule.onNodeWithTag("session:D").performClick()
        waitForFrame(mac, "lead.report", "P1")
        mac.delta("session.changed", """"session":{"id":"D","name":"after","lifecycle":"live","primary":"P1","axis":"vertical","panes":[]}""")
        waitFor("after")
        mac.delta("pane.added", """"session":"D","pane":${half(2)}""")
        waitForTag("pane-switch:1")
        mac.delta("pane.removed", """"session":"D","identity":"P1"""")
        waitForGone("pane-switch:1")
        rule.waitForIdle()
        assertEquals(1, mac.attaches.size)
        rule.onNodeWithTag("pane-switch:0").performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); mac.attaches.any { it.contains("2".repeat(32)) } }
    }

    // чужая команда или чужая сессия здесь — действие на маке, которого не просили
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aCustomCommandRunsOnceInTheOpenSessionAndItsRefusalIsShown() = onMac { mac, _ ->
        mac.sessionReply = { if (it.startsWith("keymap list")) """{"ok":true,"result":{"keymap":{"commands":[{"name":"build"},{"name":"--deploy all"}]}}}""" else """{"ok":false,"error":"no such command"}""" }
        rule.onNodeWithTag("session:$id").performClick()
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag("terminal-more") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("terminal-more").performClick()
        rule.onNodeWithTag("custom-commands-open").performClick()
        waitFor("--deploy all")
        rule.onNodeWithText("--deploy all").performClick()
        waitFor("no such command")
        assertEquals(listOf("keymap list --json", "keymap run --target $id --window $window --json -- --deploy all"), mac.sessionCommands.toList())
    }

    // без ответа на экране отказ выглядел бы как неработающий пункт
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun filesAsksForTheFolderOfThePaneAndSaysWhyItDidNotOpen() = onMac { mac, _ ->
        mac.presentHello = mac.presentHello.replace("\"page.content\"", "\"page.content\",\"page.folder\"")
        rule.onNodeWithTag("session:$id").performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); mac.presentReceived.any { "lead.report" in it && "\"leaders\":[]" !in it } }
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("terminal-more") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        val leader = Regex("\"leaders\":\\[\"([^\"]+)").find(mac.presentReceived.last { "lead.report" in it })!!.groupValues[1]
        rule.onNodeWithTag("terminal-more").performClick()
        rule.onNodeWithTag("files-open").performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); mac.presentReceived.any { "\"folder.open\"" in it && "{\"pane\":\"$leader\"}" in it } }
        mac.presentOut!!("""{"gen":7,"kind":"link.refused","link":{"reason":"folderTooBroad"},"rev":10}""")
        waitFor(ctx.getString(R.string.files_too_broad))
    }

    // ответ на напечатанное внизу: из истории его не увидеть, а «не ушло» и «ушло» выглядели бы одинаково
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aKeyAndTheTextFieldReturnFromTheHistoryAndReachThePane() = onMac { mac, _ ->
        rule.onNodeWithTag("session:$id").performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("terminal-more") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        val views = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).map { it.window.decorView }
        fun find(v: android.view.View): com.termux.view.TerminalView? = v as? com.termux.view.TerminalView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val view = views.firstNotNullOf(::find)
        fun history() = rule.runOnUiThread {
            if (view.mEmulator.screen.activeTranscriptRows == 0) "line\r\n".repeat(300).toByteArray().let { view.mEmulator.append(it, it.size) }
            view.topRow = -20
        }
        fun arrives(text: String) { val got = StringBuilder(); rule.waitUntil(10_000) { rule.waitForIdle(); while (true) got.append((mac.attachInput.poll() ?: break).toChar()); text in got } }
        history()
        rule.onNodeWithText("Esc").performClick()
        arrives("\u001b")
        assertEquals(0, view.topRow)
        history()
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        waitForTag("compose-field")
        rule.onNodeWithTag("compose-field").performTextReplacement("hello")
        rule.onNodeWithTag("compose-send").performClick()
        arrives("hello")
        assertEquals(0, view.topRow)
    }

    // команда ушла бы в терминал, которого под страницей не видно
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun customCommandsAreAwayWhileAPageCoversTheTerminal() = onMac { mac, _ ->
        rule.onNodeWithTag("session:$id").performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("terminal-more") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(10_000) { rule.waitForIdle(); mac.presentReceived.any { "lead.report" in it && "\"leaders\":[]" !in it } }
        mac.presentOut!!("""{"gen":7,"kind":"page.request","rev":10,"page":{"page":"11111111-1111-1111-1111-111111111111","offer":9,"token":"T","identity":"x","javascript":false,"navigation":false,"browse":false,"persistent":false,"source":{"url":{"_0":"https://example.com/"}}}}""")
        waitForTag("page-web")
        rule.onNodeWithTag("terminal-more").assertDoesNotExist()
    }

    // клавиатура держала связь с терминалом и под страницей: набранное уходило в строку, которой не видно
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun typingUnderAPageDoesNotReachTheTerminalAndReturnsToItAfter() = onMac { mac, _ ->
        rule.onNodeWithTag("session:$id").performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("terminal-more") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(10_000) { rule.waitForIdle(); mac.presentReceived.any { "lead.report" in it && "\"leaders\":[]" !in it } }
        val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first()
        fun find(v: android.view.View): com.termux.view.TerminalView? = v as? com.termux.view.TerminalView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val view = find(activity.window.decorView)!!
        val keyboard = rule.runOnUiThread<android.view.inputmethod.InputConnection> { view.onCreateInputConnection(android.view.inputmethod.EditorInfo()) }
        fun key(code: Int) = rule.runOnUiThread { for (a in 0..1) activity.dispatchKeyEvent(android.view.KeyEvent(a, code)) }
        val typed = StringBuilder()
        fun arrives(text: String) = rule.waitUntil(10_000) { rule.waitForIdle(); while (true) typed.append((mac.attachInput.poll() ?: break).toChar()); text in typed }

        mac.presentOut!!("""{"gen":7,"kind":"page.request","rev":10,"page":{"page":"11111111-1111-1111-1111-111111111111","offer":9,"token":"T","identity":"x","javascript":false,"navigation":false,"browse":false,"persistent":false,"source":{"url":{"_0":"https://example.com/"}}}}""")
        waitForTag("page-web")
        rule.waitForIdle()
        rule.runOnUiThread { keyboard.commitText("rm", 1) }

        mac.presentOut!!("""{"gen":7,"kind":"page.close","rev":11,"page":{"page":"11111111-1111-1111-1111-111111111111","offer":9}}""")
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("page-web")).fetchSemanticsNodes().isEmpty() }
        key(android.view.KeyEvent.KEYCODE_A)
        arrives("a")
        assertEquals("a", typed.toString())
    }

    // перенос строки в надиктованном или вставленном клавиатурой тексте запускал всё, что стояло до него
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun keyboardTextOfSeveralLinesNeverPressesEnterAndASlideOnSpaceSendsArrows() = onMac { mac, _ ->
        rule.onNodeWithTag("session:$id").performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("terminal-more") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(10_000) { rule.waitForIdle(); mac.presentReceived.any { "lead.report" in it && "\"leaders\":[]" !in it } }
        val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).first()
        fun find(v: android.view.View): com.termux.view.TerminalView? = v as? com.termux.view.TerminalView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        val view = find(activity.window.decorView)!!
        val info = android.view.inputmethod.EditorInfo()
        val keyboard = rule.runOnUiThread<android.view.inputmethod.InputConnection> { view.onCreateInputConnection(info) }
        fun sends(expected: String, act: () -> Unit) {
            rule.runOnUiThread { act() }
            val typed = StringBuilder()
            rule.waitUntil(10_000) { rule.waitForIdle(); while (true) typed.append((mac.attachInput.poll() ?: break).toChar()); typed.length >= expected.length }
            assertEquals(expected, typed.toString())
        }
        sends("rm a b") { keyboard.setComposingText("rm a\nb", 1); keyboard.commitText("rm a\nb\n", 1) }
        sends("\r") { keyboard.commitText("\n", 1) }
        val at = info.initialSelStart + "rm a\nb\n".length + 1
        sends("\u001b[D\u001b[D\u001b[C") { for (to in listOf(at - 1, at - 2, at - 1)) keyboard.setSelection(to, to) }
        rule.runOnUiThread { view.mEmulator.append("\u001b[?2004h".toByteArray(), 8) }
        sends("\u001b[200~a\rb\u001b[201~") { keyboard.commitText("a\nb", 1) }
    }

    // путь, напечатанный после того как терминал закрыли, ушёл бы в строку, которую человек не видит
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aPastedImageIsCopiedAndItsPathTypedUnlessTheTerminalWasCoveredMeanwhile() = onMac { mac, _ ->
        rule.onNodeWithTag("session:$id").performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("terminal-more") and androidx.compose.ui.test.isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(10_000) { rule.waitForIdle(); mac.presentReceived.any { "lead.report" in it && "\"leaders\":[]" !in it } }
        val image = ByteArray(300_000) { (it * 31).toByte() } // больше окна канала, и не текст
        val uri = android.net.Uri.parse("content://test/shot")
        val clipboard = ctx.getSystemService(android.content.ClipboardManager::class.java)
        fun copy(vararg items: android.content.ClipData.Item) {
            org.robolectric.Shadows.shadowOf(ctx.contentResolver).registerInputStream(uri, image.inputStream())
            clipboard.setPrimaryClip(android.content.ClipData("x", arrayOf("image/png"), items[0]).apply { items.drop(1).forEach(::addItem) })
        }
        val typed = StringBuilder()
        fun arrives(text: String) { rule.waitUntil(10_000) { rule.waitForIdle(); while (true) typed.append((mac.attachInput.poll() ?: break).toChar()); typed.length >= text.length }; assertEquals(text, typed.toString()) }
        fun paste() = rule.onNodeWithContentDescription(ctx.getString(R.string.key_paste)).performClick()

        mac.pasteReply = { """{"paths":["/tmp/my shot.png"]}""" }
        copy(android.content.ClipData.Item(uri))
        paste()
        arrives("/tmp/my\\ shot.png")
        val sent = mac.pastes.single()
        assertTrue("the image was changed on its way", sent.copyOfRange(sent.size - image.size, sent.size).contentEquals(image))

        val held = java.util.concurrent.CountDownLatch(1)
        mac.pasteReply = { held.await(10, java.util.concurrent.TimeUnit.SECONDS); """{"paths":["/tmp/late.png"]}""" }
        copy(android.content.ClipData.Item(uri))
        paste()
        rule.waitUntil(10_000) { rule.waitForIdle(); mac.pastes.size == 2 }
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(androidx.compose.ui.test.hasText(ctx.getString(R.string.paste_interrupted))).fetchSemanticsNodes().isNotEmpty() }
        held.countDown()
        rule.onNodeWithText(ctx.getString(R.string.ok)).performClick()
        rule.onNodeWithTag("compose-cancel").performClick()

        copy(android.content.ClipData.Item(uri), android.content.ClipData.Item("words"))
        paste()
        arrives("/tmp/my\\ shot.pngwords")
        assertEquals(2, mac.pastes.size)
    }

    // открытая в терминале клавиатура оставалась поверх списка сессий
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun leavingATerminalClosesItsKeyboard() = onMac { _, _ ->
        rule.onNodeWithTag("session:$id").performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); rule.onAllNodes(hasTestTag("terminal-more")).fetchSemanticsNodes().isNotEmpty() }
        val keyboard = org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java))
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_keyboard)).performClick()
        rule.waitUntil(10_000) { rule.waitForIdle(); keyboard.isSoftInputVisible }
        rule.onNodeWithContentDescription(ctx.getString(R.string.back)).performClick()
        waitForTag("session:$id")
        assertTrue("the keyboard is still over the list", !keyboard.isSoftInputVisible)
    }

    // карточка вопроса закрывает переключатель половин: без своего из неё не уйти в другую, не ответив
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aQuestionInASplitLetsGoToTheOtherHalfUnanswered() = onMac { mac, _ ->
        fun half(n: Int) = """{"identity":"P$n","daemon":"agterm-${"$n".repeat(32)}","endpoint":{"executable":"/zmx","socketDirectory":"/tmp"}}"""
        mac.delta("session.added", """"workspace":"$workspace","index":9,"session":{"id":"D","name":"split","lifecycle":"live","primary":"P1","axis":"vertical","panes":[${half(1)},${half(2)}]}""")
        waitForTag("session:D")
        rule.onNodeWithTag("session:D").performClick()
        waitForFrame(mac, "lead.report", "P1")
        mac.presentOut!!("""{"gen":7,"kind":"ask.request","rev":10,"ask":{"id":"A","owner":7,"title":"Deploy?","buttons":[{"id":"y","label":"Yes"}]}}""")
        waitForTag("ask")
        rule.onNode(hasTestTag("pane-switch:1") and androidx.compose.ui.test.hasAnyAncestor(hasTestTag("ask"))).performClick()
        waitForFrame(mac, "ask.rejected", "\"A\"")
        rule.waitUntil(10_000) { rule.waitForIdle(); mac.attaches.any { it.contains("2".repeat(32)) } }
        waitForGone("ask")
    }

    @Test fun aSnoozeGoesToTheSessionWithTheChosenTime() = onMac { mac, _ ->
        menu(id, RowAction.SNOOZE)
        waitForTag("snooze:1h")
        rule.onNodeWithTag("snooze:1h").performClick()
        rule.waitUntil(10_000) { mac.sessionCommands.isNotEmpty() }
        assertEquals(listOf("session snooze --target $id --window $window --for=1h --json"), mac.sessionCommands.toList())
    }

    // срок держит родитель: режим пробуждения меняют у него, а не у компаньона, чью строку держали
    @Test fun aCompanionsWakeModeIsChangedOnItsSnoozedParent() = onMac { mac, _ ->
        mac.add("P", "parent", ""","snooze":{"until":${System.currentTimeMillis() / 1000 + 3600},"mode":"never","showing":false}""")
        mac.add("T", "tests", ""","parent":"P"""")
        waitForTag("sessions-snoozed")
        rule.onNodeWithTag("sessions-snoozed").performClick()
        menu("T", RowAction.WAKE_MODE)
        waitForTag("wake:ON_BLOCKED")
        rule.onNodeWithTag("wake:ON_BLOCKED").performClick()
        rule.waitUntil(10_000) { mac.sessionCommands.isNotEmpty() }
        assertEquals(listOf("session snooze --target P --window $window --wake=on-blocked --json"), mac.sessionCommands.toList())
    }
}
