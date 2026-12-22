package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionActionsTest {
    @Test fun anOlderMacIsToldApartFromOneThatDidNotAnswer() {
        // старый agtermctl не знает флага: выход 64 без вывода
        assertEquals(ActionReply.TooOld, ActionReply.parse(64, ""))
        // старое приложение не знает команды
        assertEquals(ActionReply.TooOld, ActionReply.parse(0, """{"ok":false,"error":"invalid request: unknown command session.close.checked"}"""))
        // старый мак без отложенных сессий: «обновите agterm», а не сырая ошибка (iOS SessionAction.reply)
        assertEquals(ActionReply.TooOld, ActionReply.parse(0, """{"ok":false,"error":"invalid request: unknown command session.snooze"}"""))
        assertEquals(ActionReply.TooOld, ActionReply.parse(0, """{"ok":false,"error":"invalid request: unknown command session.unsnooze"}"""))
        // мак не ответил: сессия могла создаться, повторять нельзя
        assertEquals(ActionReply.Unanswered, ActionReply.parse(255, ""))
        assertEquals("ABC", (ActionReply.parse(0, """{"ok":true,"result":{"id":"ABC"}}""") as ActionReply.Ok).id)
    }

    @Test fun userTextNeverBecomesAnOption() {
        // имя папки с «-» — значение флага одним словом, имя сессии — операнд после --
        val create = SessionAction.command(SessionAction.NewWorkspace("-x").arguments("W"))
        assertTrue(create, create.contains("'--workspace-name=-x'"))
        val rename = SessionAction.command(SessionAction.renameArguments("S", "W"), listOf("--help"))
        assertTrue(rename, rename.endsWith("'--json' '--' '--help'"))
        // пустое имя — отдельным словом: `--cwd=` ArgumentParser счёл бы пропущенным значением
        assertEquals(listOf("--cwd", ""), SessionAction.optionArgument("--cwd", ""))
    }

    @Test fun closeExpectsExactlyTheCompanionsTheUserWasShown() {
        // мак закроет компаньонов вместе с сессией: ждём ровно тех, что под ней в каталоге, — иначе он откажет
        val snapshot = CatalogSnapshot("e", 1, "CAT", listOf(
            CatalogWorkspace("W1", "a", sessions = listOf(CatalogSession("P", "parent"), CatalogSession("C1", "one", parent = "p"))),
            CatalogWorkspace("W2", "b", sessions = listOf(CatalogSession("C2", "two", parent = "P"), CatalogSession("X", "other", parent = "Q"))),
        ))
        val companions = SessionAction.companions(snapshot, "P").map { it.id }
        assertEquals(listOf("C1", "C2"), companions)
        assertEquals(listOf("session", "close", "--target", "P", "--window", "CAT", "--expect-companions=C1,C2"),
            SessionAction.closeArguments("P", "CAT", companions))
        // без компаньонов — пустое значение отдельным словом: мак проверит, что их нет
        assertEquals(listOf("--expect-companions", ""), SessionAction.closeArguments("X", "CAT", emptyList()).takeLast(2))
    }

    @Test fun theFlagItemTurnsOffAFlagAndOnOtherwise() {
        // мак ставит и снимает флаг словами on/off (agtermctl session flag): перепутать — значит не снять флаг никогда
        assertEquals(listOf("session", "flag", "off", "--target", "S", "--window", "W"),
            SessionAction.flagArguments(CatalogSession("S", "s", flagged = true), "W"))
        assertEquals("on", SessionAction.flagArguments(CatalogSession("S", "s", flagged = false), null)[2])
    }

    @Test fun aCustomCommandAndAnOriginalGoToTheHalfOnScreen() {
        // в разделённой сессии своя команда мака и оригинал картинки — для той половины, что видна, а не для первой
        assertEquals(listOf("--pane-id", "P2"), SessionAction.runArguments("S", "W", "P2").takeLast(2))
        assertTrue(SessionAction.imageArguments("S", "W", "split", "/Users/me/a.png").containsAll(listOf("--pane", "split")))
        // имена команд — из ответа `keymap list` (result.keymap.commands[].name, iOS HostSessions.commands)
        val reply = ActionReply.parse(0, """{"ok":true,"result":{"keymap":{"path":"/Users/me/k.toml","commands":[{"name":"deploy"},{"name":"tests"}],"actions":[],"menu":[],"diagnostics":[]}}}""")
        assertEquals(listOf("deploy", "tests"), ActionReply.commandNames((reply as ActionReply.Ok).result))
    }

    @Test fun snoozeSpeaksTheMacsWords() {
        // agtermctl session snooze --help: --for 1h…1w, --wake never|while-blocked|on-blocked
        assertEquals(listOf("1h", "4h", "8h", "1d", "2d", "1w"), Snooze.PRESETS)
        assertEquals(listOf("never", "while-blocked", "on-blocked"), SnoozeWake.entries.map { it.wire })
        val args = Snooze.snoozeArguments("S", "W", "4h", SnoozeWake.ON_BLOCKED)
        assertTrue(args.toString(), args.containsAll(listOf("--for=4h", "--wake=on-blocked")))
        assertEquals(listOf("session", "unsnooze", "--target", "S", "--window", "W"), Snooze.unsnoozeArguments("S", "W"))
    }
}
