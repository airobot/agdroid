package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZmxLeadTest {
    private val pane = CatalogPane(
        "11111111-1111-1111-1111-111111111111", "agterm-11111111111111111111111111111111",
        CatalogEndpoint("/Applications/agterm.app/Contents/MacOS/zmx", "/Users/me/Library/Application Support/agterm/zmx-1a2b3c"),
    )

    @Test fun claimCommandMatchesSpec() {
        // эталон из docs/protocol/01 §3.2
        assertEquals(
            "'/usr/bin/env' 'ZMX_SESSION=' 'ZMX_SESSION_PREFIX=' 'ZMX_NO_DETACH_KEY=1' 'ZMX_DIR=/Users/me/Library/Application Support/agterm/zmx-1a2b3c' 'ZMX_MANAGED=0123456789abcdef0123456789abcdef' 'ZMX_MANAGED_CLAIM=1' '/Applications/agterm.app/Contents/MacOS/zmx' 'attach' 'agterm-11111111111111111111111111111111' '/bin/sh' '-c' 'printf '\\''%s\\n'\\'' '\\''agterm: remote session is gone'\\''; exit 1'",
            ZmxLead.attachCommand(pane, "0123456789abcdef0123456789abcdef", claim = true, reclaim = null),
        )
    }

    @Test fun reclaimCommandMatchesSpec() {
        assertEquals(
            "'/usr/bin/env' 'ZMX_SESSION=' 'ZMX_SESSION_PREFIX=' 'ZMX_NO_DETACH_KEY=1' 'ZMX_DIR=/Users/me/Library/Application Support/agterm/zmx-1a2b3c' 'ZMX_MANAGED=fedcba9876543210fedcba9876543210' 'ZMX_MANAGED_RECLAIM=0123456789abcdef0123456789abcdef' '/Applications/agterm.app/Contents/MacOS/zmx' 'attach' 'agterm-11111111111111111111111111111111' '/bin/sh' '-c' 'printf '\\''%s\\n'\\'' '\\''agterm: remote session is gone'\\''; exit 1'",
            ZmxLead.attachCommand(pane, "fedcba9876543210fedcba9876543210", claim = true, reclaim = "0123456789abcdef0123456789abcdef"),
        )
    }

    @Test fun rejectsSuspiciousInput() {
        fun bad(block: () -> Unit) = try { block(); false } catch (e: IllegalArgumentException) { true }
        assertTrue(bad { ZmxLead.attachCommand(pane.copy(daemon = "bash"), ZmxLead.newNonce(), true, null) })
        assertTrue(bad { ZmxLead.attachCommand(pane.copy(endpoint = pane.endpoint!!.copy(executable = "/x\n/y")), ZmxLead.newNonce(), true, null) })
        assertTrue(bad { ZmxLead.attachCommand(pane, "bad nonce", true, null) })
        assertTrue(ZmxLead.newNonce().matches(Regex("[0-9a-f]{32}")))
    }

    @Test fun parsesReports() {
        assertEquals(ZmxLead.Report("abc", ZmxLead.Role.LEADER, 3), ZmxLead.parse("abc:leader:3"))
        assertEquals(ZmxLead.Role.FOLLOWER, ZmxLead.parse("abc:follower:0")!!.role)
        assertNull(ZmxLead.parse("abc:boss:1"))
        assertNull(ZmxLead.parse(":leader:1"))
        assertNull(ZmxLead.parse("abc:leader"))
        assertNull(ZmxLead.parse("abc:leader:-1"))
        assertNull(ZmxLead.parse("abc:leader:99999999999"))
    }

    @Test fun trackerFiltersForeignAndStale() {
        val t = LeadTracker("me")
        assertNull(t.accept(ZmxLead.Report("other", ZmxLead.Role.LEADER, 5)))
        assertEquals(ZmxLead.Role.LEADER, t.accept(ZmxLead.Report("me", ZmxLead.Role.LEADER, 2)))
        assertNull(t.accept(ZmxLead.Report("me", ZmxLead.Role.LEADER, 2))) // без изменений
        assertNull(t.accept(ZmxLead.Report("me", ZmxLead.Role.FOLLOWER, 1))) // старее
        assertEquals(ZmxLead.Role.FOLLOWER, t.accept(ZmxLead.Report("me", ZmxLead.Role.FOLLOWER, 3)))
        assertEquals(ZmxLead.Role.LEADER, t.accept(ZmxLead.Report("me", ZmxLead.Role.LEADER, 4)))
        assertEquals(ZmxLead.Role.LEADER, t.accept(ZmxLead.Report("me", ZmxLead.Role.LEADER, 6))) // вернули с большей generation
    }

    @Test fun reclaimAfterDrop() {
        val t = LeadTracker("mine")
        assertEquals("mine", t.reclaimAfterDrop(claimed = true, cameWith = null))
        assertEquals("old", t.reclaimAfterDrop(claimed = false, cameWith = "old"))
        t.accept(ZmxLead.Report("mine", ZmxLead.Role.LEADER, 1))
        assertEquals("mine", t.reclaimAfterDrop(claimed = false, cameWith = "old"))
        t.accept(ZmxLead.Report("mine", ZmxLead.Role.FOLLOWER, 2))
        assertNull(t.reclaimAfterDrop(claimed = true, cameWith = null))
        assertTrue(t.wasLeader)
    }

    @Test fun attachPanePrefersStatusPane() {
        val other = pane.copy(identity = "22222222-2222-2222-2222-222222222222")
        val s = CatalogSession("S", "s", panes = listOf(pane, other), status = CatalogStatus("blocked", pane = other.identity.lowercase()))
        assertEquals(other, s.attachPane())
        assertEquals(pane, s.copy(status = null).attachPane())
        assertNull(s.copy(panes = listOf(pane.copy(held = true))).attachPane())
        assertFalse(CatalogSession("S", "s").hasAgent)
    }

    @Test fun agentInForegroundFromTree() {
        val tree = """{"result":{"remote":{"sessions":[{"panes":[{"daemon":"agterm-a","foreground":["claude","--resume","x"]},{"daemon":"agterm-b","foreground":["-zsh"]},{"daemon":"agterm-c","foreground":["/opt/homebrew/bin/codex"]}]}]}}}"""
        assertTrue(ZmxLead.agentInForeground(tree, "agterm-a"))
        assertFalse(ZmxLead.agentInForeground(tree, "agterm-b"))
        assertTrue(ZmxLead.agentInForeground(tree, "agterm-c"))
        assertFalse(ZmxLead.agentInForeground(tree, "agterm-zzz"))
        assertFalse(ZmxLead.agentInForeground("not json", "agterm-a"))
    }

    // заголовок `zmx screen` приходит с хоста: огромная сетка не должна дойти до эмулятора
    @Test fun screenHeaderGivesTheGridWithinBounds() {
        assertEquals(142 to 56, ZmxLead.screenGrid("78 142 56 2 9 0\nprompt"))
        assertEquals(null, ZmxLead.screenGrid("78 1001 56 2 9 0"))
        assertEquals(null, ZmxLead.screenGrid("78 1000 500 2 9 0"))
        assertEquals(null, ZmxLead.screenGrid("78 142 56 2 9"))
        assertEquals(null, ZmxLead.screenGrid("78 -1 56 2 9 0"))
    }
}
