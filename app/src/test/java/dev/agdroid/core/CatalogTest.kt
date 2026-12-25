package dev.agdroid.core

import dev.agdroid.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class CatalogTest {
    private val fixture = File("../docs/protocol/fixtures/catalog-mac-live.ndjson").readLines()
    private val win = "7AD05211-9E89-434B-BA33-41F431BE096D"

    private fun feedFixture(): Pair<MacFeed, List<String>> {
        val feed = MacFeed()
        val sent = mutableListOf<String>()
        fixture.forEach { sent += feed.onLine(it).send }
        return feed to sent
    }

    private fun frame(inner: String) = """{"frame":$inner,"kind":"catalog.window","window":"$win"}"""

    @Test fun liveFixtureGivesSessions() {
        val (feed, sent) = feedFixture()
        assertEquals(listOf(MacFeed.Window(win, "window 1")), feed.windows)
        // после catalog.windows телефон просит окно обёрнутым hello с activity и pageRows
        assertTrue(sent.first().contains("\"kind\":\"catalog.window\"") && sent.first().contains("\"pageRows\":true"))
        val snap = feed.snapshot(win)!!
        assertEquals(2L, snap.rev) // снапшот rev 0 и две дельты session.changed
        val names = snap.workspaces.flatMap { it.sessions }.map { it.name }
        assertEquals(2, names.size)
        assertTrue(names.any { it.contains("Android client") })
    }

    @Test fun listPutsNamedWorkspacesAndSkipsEmpty() {
        val (feed, _) = feedFixture()
        val rows = SessionList.build(feed.windows.map { it to feed.snapshot(it.id)!! })
        val headers = rows.filterIsInstance<SessionRow.Header>().map { it.title }
        assertEquals(listOf("Releases", "Side projects"), headers)
        assertEquals(2, rows.filterIsInstance<SessionRow.Item>().size)
    }

    @Test fun pingsAreAnswered() {
        val feed = MacFeed()
        assertEquals(listOf("""{"kind":"ack"}"""), feed.onLine("""{"kind":"ping"}""").send)
        feedFixture().first.let { f ->
            val r = f.onLine(frame("""{"kind":"ping"}"""))
            assertEquals(1, r.send.size)
            assertTrue(r.send[0].contains("\"ack\"") && r.send[0].contains(win))
        }
    }

    @Test fun blockedAndQuestionGoToNeedsYou() {
        val (feed, _) = feedFixture()
        val s = feed.snapshot(win)!!.workspaces.flatMap { it.sessions }.first()
        val ws = feed.snapshot(win)!!.workspaces.first { it.sessions.any { x -> x.id == s.id } }
        val blocked = """{"epoch":"${feed.snapshot(win)!!.epoch}","kind":"session.changed","rev":3,"session":{"id":"${s.id}","name":"${s.name}","primary":"${s.primary}","lifecycle":"live","status":{"state":"blocked"}}}"""
        assertTrue(feed.onLine(frame(blocked)).changed)
        val rows = SessionList.build(feed.windows.map { it to feed.snapshot(it.id)!! })
        assertEquals(SessionRow.Header("", SessionRow.Kind.NEEDS_YOU), rows[0])
        assertEquals(s.id, (rows[1] as SessionRow.Item).session.id)
        // session.changed не трогает панели
        assertEquals(s.panes, feed.snapshot(win)!!.workspaces.first { it.id == ws.id }.sessions.first { it.id == s.id }.panes)
        assertEquals("blocked", SessionList.worst(listOf(feed.snapshot(win)!!))?.state)
    }

    @Test fun gapAndForeignEpochResubscribe() {
        val (feed, _) = feedFixture()
        val epoch = feed.snapshot(win)!!.epoch
        // дубль ревизии — без изменений
        assertFalse(feed.onLine(frame("""{"epoch":"$epoch","kind":"catalog.skip","rev":2}""")).changed)
        // skip сдвигает rev
        feed.onLine(frame("""{"epoch":"$epoch","kind":"catalog.skip","rev":3}"""))
        assertEquals(3L, feed.snapshot(win)!!.rev)
        // пропуск ревизии → новый запрос окна
        val gap = feed.onLine(frame("""{"epoch":"$epoch","kind":"catalog.skip","rev":9}"""))
        assertEquals(1, gap.send.size)
        assertTrue(gap.send[0].contains("\"hello\""))
        assertNull(feed.snapshot(win)) // курсор начат заново
    }

    @Test fun tailOfOldSubscriptionIsDropped() {
        val (feed, _) = feedFixture()
        val epoch = feed.snapshot(win)!!.epoch
        feed.onLine(frame("""{"epoch":"$epoch","kind":"catalog.skip","rev":9}""")) // → переподписка
        // старая дельта до нового hello игнорируется
        assertFalse(feed.onLine(frame("""{"epoch":"$epoch","kind":"session.removed","rev":10,"id":"x"}""")).changed)
        // новый hello + снапшот принимаются
        fixture.drop(2).take(2).forEach { feed.onLine(it) }
        assertNotNull(feed.snapshot(win))
    }

    @Test fun thirdUnreadableSnapshotRefusesWindow() {
        val feed = MacFeed()
        fixture.take(2).forEach { feed.onLine(it) }
        repeat(3) {
            feed.onLine(fixture[2])
            feed.onLine(frame("""{"kind":"snapshot","snapshot":{"broken":true}}"""))
        }
        assertEquals(UiText.of(R.string.window_unreadable), feed.refusals[win])
    }

    @Test fun chunkedSnapshotIsAssembled() {
        val snapJson = catalogJson.parseToJsonElement(fixture[3]).let {
            (it as kotlinx.serialization.json.JsonObject)["frame"]!!.let { f -> (f as kotlinx.serialization.json.JsonObject)["snapshot"]!!.toString() }
        }
        val bytes = snapJson.toByteArray()
        val half = bytes.size / 2
        val parts = listOf(bytes.copyOfRange(0, half), bytes.copyOfRange(half, bytes.size)).map { Base64.getEncoder().encodeToString(it) }
        val feed = MacFeed()
        fixture.take(3).forEach { feed.onLine(it) }
        parts.forEachIndexed { i, p -> feed.onLine(frame("""{"data":"$p","index":$i,"kind":"snapshot.chunk"}""")) }
        val epoch = "D4A423C1-6A8D-4BE6-A6C1-D7B0ED2698C8.activity"
        assertTrue(feed.onLine(frame("""{"chunks":2,"epoch":"$epoch","kind":"snapshot.commit","rev":0}""")).changed)
        assertEquals(13, feed.snapshot(win)!!.workspaces.size)
    }

    @Test fun deltasMoveAndOrderSessions() {
        val s = CatalogSnapshot("e", 0, workspaces = listOf(
            CatalogWorkspace("W1", "a", sessions = listOf(CatalogSession("S1", "one"), CatalogSession("S2", "two"))),
            CatalogWorkspace("W2", "b"),
        ))
        fun j(t: String) = catalogJson.parseToJsonElement(t) as kotlinx.serialization.json.JsonObject
        val moved = CatalogDiff.apply(s, j("""{"kind":"session.moved","id":"s1","workspace":"W2","index":0}"""))!!
        assertEquals(listOf("S2"), moved.workspaces[0].sessions.map { it.id })
        assertEquals(listOf("S1"), moved.workspaces[1].sessions.map { it.id })
        val ordered = CatalogDiff.apply(s, j("""{"kind":"session.order","workspace":"W1","ids":["S2"]}"""))!!
        assertEquals(listOf("S2", "S1"), ordered.workspaces[0].sessions.map { it.id })
        val wsOrder = CatalogDiff.apply(s, j("""{"kind":"workspace.order","ids":["W2","W1"]}"""))!!
        assertEquals(listOf("W2", "W1"), wsOrder.workspaces.map { it.id })
        val pane = CatalogDiff.apply(s, j("""{"kind":"pane.added","session":"S1","pane":{"identity":"P1","daemon":"agterm-1"}}"""))!!
        assertTrue(pane.workspaces[0].sessions[0].openable)
        val held = CatalogDiff.apply(pane, j("""{"kind":"pane.changed","session":"S1","pane":{"identity":"P1","daemon":"agterm-1","held":true}}"""))!!
        assertFalse(held.workspaces[0].sessions[0].openable)
        // ссылка на несуществующее — без изменений
        assertEquals(s, CatalogDiff.apply(s, j("""{"kind":"session.removed","id":"nope"}""")))
    }

    @Test fun aNewSessionLandsWhereTheMacPutItAndAChangeKeepsItsHalves() {
        // session.changed несёт поля сессии без панелей (agtermCore CatalogSessionFields): потерять их —
        // разделённая сессия теряла бы половины при каждой смене статуса
        val split = CatalogSession("S1", "one", axis = "vertical", panes = listOf(CatalogPane("P1", "agterm-1"), CatalogPane("P2", "agterm-2")))
        val s = CatalogSnapshot("e", 0, workspaces = listOf(CatalogWorkspace("W1", "a", sessions = listOf(split)), CatalogWorkspace("W2", "b")))
        fun j(t: String) = catalogJson.parseToJsonElement(t) as kotlinx.serialization.json.JsonObject
        val changed = CatalogDiff.apply(s, j("""{"kind":"session.changed","session":{"id":"S1","name":"one","axis":"vertical","status":{"state":"blocked"}}}"""))!!
        val one = changed.workspaces[0].sessions.single()
        assertEquals(listOf("P1", "P2"), one.panes.map { it.identity })
        assertTrue(one.needsYou)
        val added = CatalogDiff.apply(changed, j("""{"kind":"session.added","workspace":"W2","index":0,"session":{"id":"S2","name":"two"}}"""))!!
        assertEquals(listOf("S2"), added.workspaces[1].sessions.map { it.id })
        // повтор того же session.added не даёт двух строк
        val again = CatalogDiff.apply(added, j("""{"kind":"session.added","workspace":"W2","index":0,"session":{"id":"S2","name":"two"}}"""))!!
        assertEquals(1, again.workspaces.flatMap { it.sessions }.count { it.id == "S2" })
    }

    @Test fun companionGoesUnderParent() {
        val snap = CatalogSnapshot("e", 0, workspaces = listOf(CatalogWorkspace("W", "w", sessions = listOf(
            CatalogSession("C", "child", parent = "P"), CatalogSession("X", "other"), CatalogSession("P", "parent"),
        ))))
        val items = SessionList.build(listOf(MacFeed.Window("1", "w1") to snap)).filterIsInstance<SessionRow.Item>()
        assertEquals(listOf("X" to 0, "P" to 0, "C" to 1), items.map { it.session.id to it.indent })
    }

    // панель окна приходит снапшотом и меняется `panel.changed` в виде, который шлёт мак (`CatalogPanel`, #1372)
    @Test fun theWindowPanelArrivesAndChangesAsTheMacSendsIt() {
        val snap = catalogJson.decodeFromString(CatalogSnapshot.serializer(),
            """{"epoch":"e","rev":1,"workspaces":[],"panel":{"page":"6AC1F12D-6865-4A48-9E7D-51A055FFBBC1","title":"Deploys","height":220,"reload":0}}""")
        assertEquals(CatalogPanel("6AC1F12D-6865-4A48-9E7D-51A055FFBBC1", "Deploys", 220, 0), snap.panel)
        fun d(t: String) = catalogJson.decodeFromString(kotlinx.serialization.json.JsonObject.serializer(), t)
        val reloaded = CatalogDiff.apply(snap, d("""{"epoch":"e","rev":2,"kind":"panel.changed","panel":{"page":"6AC1F12D-6865-4A48-9E7D-51A055FFBBC1","title":"Deploys","height":220,"reload":1}}"""))!!
        assertEquals(1, reloaded.panel!!.reload)
        assertNull(CatalogDiff.apply(reloaded, d("""{"epoch":"e","rev":4,"kind":"panel.changed"}"""))!!.panel)
    }

    // строка info приходит в виде, который шлёт мак (`CatalogSessionFields.info` = `PresentationInfo`)
    @Test fun theInfoLineArrivesAsTheMacSendsIt() {
        val s = catalogJson.decodeFromString(CatalogSession.serializer(),
            """{"id":"S","name":"api","info":{"source":"^[ok](color: \"green\")","markdown":true,"hideAfter":0}}""")
        assertEquals(listOf(SessionInfo.Span("ok", color = "green")), SessionInfo.spans(s.info!!))
    }

    // усыплённая с вопросом не будит телефон и не стоит в «Ждут вас»; показанный маком эпизод будит; срок вышел — snooze нет
    @Test fun snoozeHoldsWaitingSessionsOutOfAlerts() {
        fun j(t: String) = catalogJson.decodeFromString(CatalogSession.serializer(), t)
        val pane = """"panes":[{"identity":"P","daemon":"agterm-1"}],"status":{"state":"blocked"}"""
        val snap = CatalogSnapshot("e", 0, workspaces = listOf(CatalogWorkspace("W", "w", sessions = listOf(
            j("""{"id":"HELD","name":"held",$pane,"snooze":{"until":2000,"mode":"never","showing":false}}"""),
            j("""{"id":"SHOWN","name":"shown",$pane,"snooze":{"until":2000,"mode":"while-blocked","showing":true}}"""),
            j("""{"id":"KID","name":"kid","parent":"HELD",$pane}"""),
            j("""{"id":"OVER","name":"over",$pane,"snooze":{"until":500,"mode":"never","showing":false}}"""),
        ))))
        val rows = SessionList.build(listOf(MacFeed.Window("1", "w1") to snap), now = 1000.0)
        val needs = rows.dropWhile { it !is SessionRow.Header || it.kind != SessionRow.Kind.NEEDS_YOU }.drop(1).takeWhile { it is SessionRow.Item }
        assertEquals(setOf("SHOWN", "OVER"), needs.map { (it as SessionRow.Item).session.id }.toSet())
        val snoozed = rows.dropWhile { it !is SessionRow.Header || it.kind != SessionRow.Kind.SNOOZED }.drop(1).map { (it as SessionRow.Item).session.id }
        assertEquals(setOf("HELD", "SHOWN", "KID"), snoozed.toSet())
        val alerts = AlertRules().update(rows.filterIsInstance<SessionRow.Item>(), away = true, nowMs = 0)
        assertEquals(setOf("SHOWN", "OVER"), alerts.map { it.sessionId }.toSet())
        assertEquals("blocked", SessionList.worst(listOf(snap), now = 1000.0)?.state)
    }

    @Test fun serverFeedReadsSingleCatalogAndDeltas() {
        val feed = ServerFeed()
        val hello = feed.hello()
        assertTrue(hello.contains("\"activity\":true") && hello.contains("\"pageRows\":true"))
        assertFalse(hello.contains("\"windows\""))
        assertEquals(listOf("""{"kind":"ack"}"""), feed.onLine("""{"kind":"ping"}""").send)

        val epoch = "E1.activity"
        assertFalse(feed.onLine("""{"hello":{"epoch":"$epoch","version":1,"versions":{"catalog":1,"checkedClose":true,"protocol":1,"server":"0.49.0","statusSince":true}},"kind":"hello"}""").restart)
        assertEquals(true, feed.versions?.checkedClose)
        val snap = """{"kind":"snapshot","snapshot":{"catalogID":"CAT-1","epoch":"$epoch","rev":0,"workspaces":[{"id":"W1","name":"Work","sessions":[{"id":"S1","name":"api","primary":"P1","lifecycle":"live","panes":[{"identity":"P1","daemon":"agterm-11111111111111111111111111111111"}]}]}]}}"""
        assertTrue(feed.onLine(snap).changed)
        assertEquals("CAT-1", feed.snapshot("")?.catalogID)

        val delta = """{"epoch":"$epoch","kind":"session.changed","rev":1,"session":{"id":"S1","name":"api","primary":"P1","lifecycle":"live","status":{"state":"blocked"}}}"""
        assertTrue(feed.onLine(delta).changed)
        val rows = SessionList.build(feed.windows.map { it to feed.snapshot(it.id)!! })
        assertEquals(SessionRow.Header("", SessionRow.Kind.NEEDS_YOU), rows[0])
        assertEquals("S1", (rows[1] as SessionRow.Item).session.id)
        assertTrue(rows.none { it is SessionRow.Header && it.kind == SessionRow.Kind.WINDOW })

        // пропуск ревизии → переподписка через restart (iOS CatalogFeed.swift)
        assertTrue(feed.onLine("""{"epoch":"$epoch","kind":"catalog.skip","rev":9}""").restart)
        // временный отказ сохраняет причину хоста, окончательный останавливает поток
        val retry = feed.onLine("""{"kind":"refused","final":false,"reason":"busy"}""")
        assertTrue(retry.restart)
        assertEquals(UiText.raw("busy"), retry.restartReason)
        val refused = feed.onLine("""{"kind":"refused","final":true,"reason":"nope"}""")
        assertEquals(UiText.raw("nope"), refused.hostRefused)
    }

    @Test fun serverFeedChecksHelloCompatibilityAndAssemblesChunkedSnapshot() {
        assertEquals(UiText.of(R.string.agterm_cannot), ServerFeed().onLine("""{"hello":{"epoch":"e","version":1},"kind":"hello"}""").hostRefused)
        assertEquals(UiText.of(R.string.mac_unknown_format),
            ServerFeed().onLine("""{"hello":{"epoch":"e","version":1,"versions":{"catalog":99,"protocol":1,"server":"1.0"}},"kind":"hello"}""").hostRefused)
        assertEquals(UiText.of(R.string.mac_unknown_format),
            ServerFeed().onLine("""{"hello":{"epoch":"e","version":1,"versions":{"catalog":1,"protocol":0,"server":"1.0"}},"kind":"hello"}""").hostRefused)

        val feed = ServerFeed()
        val epoch = "E2.activity"
        feed.onLine("""{"hello":{"epoch":"$epoch","version":1,"versions":{"catalog":1,"checkedClose":true,"protocol":1,"server":"0.49.0"}},"kind":"hello"}""")
        val snapBytes = """{"catalogID":"CAT-2","epoch":"$epoch","rev":0,"versions":{"catalog":1,"checkedClose":true,"protocol":1,"server":"0.49.0"},"workspaces":[{"id":"W1","name":"Work","sessions":[{"id":"S1","name":"api","primary":"P1","lifecycle":"live"}]}]}""".toByteArray()
        val half = snapBytes.size / 2
        val p0 = Base64.getEncoder().encodeToString(snapBytes.copyOfRange(0, half))
        val p1 = Base64.getEncoder().encodeToString(snapBytes.copyOfRange(half, snapBytes.size))
        assertFalse(feed.onLine("""{"data":"$p0","index":0,"kind":"snapshot.chunk"}""").changed)
        assertFalse(feed.onLine("""{"data":"$p1","index":1,"kind":"snapshot.chunk"}""").changed)
        assertTrue(feed.onLine("""{"chunks":2,"epoch":"$epoch","kind":"snapshot.commit","rev":0}""").changed)
        assertEquals("CAT-2", feed.snapshot("")?.catalogID)
        assertEquals(true, feed.snapshot("")?.versions?.checkedClose)
    }

    @Test fun versionProbeMatchesIosPrecedenceAndRetriesTransientFailures() {
        val probe = dev.agdroid.ssh.CatalogStream.Companion::probeVersion
        assertEquals(dev.agdroid.ssh.CatalogStream.VersionProbe.Server,
            probe(0, """{"ok":true,"result":{"versions":{"catalog":1},"macCatalog":{"windows":true}}}"""))
        assertTrue(probe(0, """{"ok":false,"error":"restarting","result":{"versions":{"catalog":1}}}""") is dev.agdroid.ssh.CatalogStream.VersionProbe.Retry)
        assertTrue(probe(1, """{"ok":true,"result":{"versions":{"catalog":1}}}""") is dev.agdroid.ssh.CatalogStream.VersionProbe.Retry)
        assertTrue(probe(null, """{"ok":true,"result":{"versions":{"catalog":1}}}""") is dev.agdroid.ssh.CatalogStream.VersionProbe.Retry)
        assertTrue(probe(0, """{"result":{"versions":{"catalog":1}}}""") is dev.agdroid.ssh.CatalogStream.VersionProbe.Retry)
        assertEquals(dev.agdroid.ssh.CatalogStream.VersionProbe.Refused(UiText.of(R.string.agterm_cannot)),
            probe(0, """{"ok":true,"result":{"versions":null}}"""))
        assertEquals(dev.agdroid.ssh.CatalogStream.VersionProbe.Mac,
            probe(0, """{"ok":true,"result":{"macCatalog":{"windows":true}}}"""))
        assertEquals(dev.agdroid.ssh.CatalogStream.VersionProbe.Refused(UiText.of(R.string.agterm_update)),
            probe(0, """{"ok":true,"result":{"macCatalog":{"windows":false}}}"""))
    }

    @Test fun serverActionsOmitWindowFlagWhenWindowIsEmpty() {
        assertEquals(listOf("session", "new", "--workspace", "W1"), SessionAction.New("W1").arguments(""))
        assertEquals(listOf("session", "rename", "--target", "S1"), SessionAction.renameArguments("S1", ""))
        assertEquals(listOf("session", "flag", "on", "--target", "S1"), SessionAction.flagArguments(CatalogSession("S1", "api", flagged = false), ""))
        assertEquals(listOf("session", "snooze", "--target", "S1", "--for=1h"), Snooze.snoozeArguments("S1", "", "1h", null))
        assertEquals(listOf("session", "unsnooze", "--target", "S1"), Snooze.unsnoozeArguments("S1", ""))
        // закрытие с проверкой всегда несёт catalogID в --window: agterm-server сверяет его со своим
        assertEquals(listOf("session", "close", "--target", "S1", "--window", "CAT-1", "--expect-companions=C1"),
            SessionAction.closeArguments("S1", "CAT-1", listOf("C1")))
    }
}
