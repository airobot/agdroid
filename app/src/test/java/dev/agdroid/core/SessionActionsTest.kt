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
}
