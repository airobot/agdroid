package dev.agdroid.core

import dev.agdroid.core.Presentation.Frame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Кадры потока презентации (docs/protocol/02 §1–2, 04 §3). */
class PresentationTest {
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun helloDeclaresEveryRequiredPageKindAndNoUnsupportedOnes() {
        val h = obj(Presentation.hello())
        assertEquals("hello", h["kind"]!!.jsonPrimitive.content)
        assertEquals("0", h["gen"].toString()); assertEquals("0", h["rev"].toString())
        val body = h["hello"]!!.jsonObject
        assertEquals("mirror", body["mode"]!!.jsonPrimitive.content)
        assertEquals("android", body["device"]!!.jsonPrimitive.content)
        val kinds = body["kinds"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertTrue(kinds.containsAll(Presentation.PAGE_KINDS))
        assertTrue("asks.only" in kinds && "lead.report" in kinds)
        // то, что телефон не показывает, не объявляем: мак оставит такие страницы и формы у себя
        assertTrue("ask.form" in kinds && "ask.other" in kinds)
        assertTrue("page.text" in kinds)
        // без него мак не передаёт уже открытые вопросы и страницы (takesHeldAsk, ZmxLead.swift:340)
        assertTrue("pending.snapshot" in kinds)
        assertTrue("page.links" in kinds && "page.forward" in kinds)
        assertTrue("page.files" in kinds && "page.expand" in kinds && "page.accept" in kinds)
    }

    @Test fun phoneFramesCarryHostGenAndRevZero() {
        val r = obj(Presentation.leadReport(7, listOf("P1")))
        assertEquals("7", r["gen"].toString()); assertEquals("0", r["rev"].toString())
        assertEquals("[\"P1\"]", r["lead"]!!.jsonObject["leaders"].toString())
        assertEquals("[]", obj(Presentation.leadReport(7, emptyList()))["lead"]!!.jsonObject["leaders"].toString())
        assertEquals("""{"gen":7,"kind":"ack","rev":0}""", Presentation.ack(7))
    }

    @Test fun resolveEncodesFormAnswers() {
        val ask = Presentation.Ask("A1B2", 2, 5, "DB?", null, listOf(Presentation.Button("next", "Next")), "next", "agent", null, null, null)
        assertEquals("""{"gen":2,"kind":"ask.resolve","rev":0,"ask":{"button":"next","id":"A1B2","offer":5,"owner":2,"selected":["0"]}}""",
            Presentation.askResolve(2, ask, AskForm.Answer("next", selected = listOf("0"))))
        assertEquals("""{"gen":2,"kind":"ask.resolve","rev":0,"ask":{"button":"next","id":"A1B2","offer":5,"owner":2,"selected":[],"text":"MySQL"}}""",
            Presentation.askResolve(2, ask, AskForm.Answer("next", text = "MySQL", selected = emptyList())))
        // escape: без кнопки (02 §2.7)
        assertEquals("""{"gen":2,"kind":"ask.resolve","rev":0,"ask":{"id":"A1B2","offer":5,"owner":2}}""", Presentation.askResolve(2, ask, AskForm.Answer(null)))
    }

    @Test fun pageStateTrimsLongFieldsAndKeepsOffer() {
        val s = obj(Presentation.pageState(3, Presentation.PageState("PG", 5, "loaded", title = "t".repeat(2000), address = "a".repeat(9000), appliedSeq = 4)))
        val p = s["page"]!!.jsonObject
        assertEquals(1024, p["title"]!!.jsonPrimitive.content.length)
        assertEquals(8192, p["address"]!!.jsonPrimitive.content.length)
        assertEquals("5", p["offer"].toString()); assertEquals("4", p["appliedSeq"].toString())
        assertEquals("loaded", p["load"]!!.jsonPrimitive.content)
        assertNull(obj(Presentation.pageClosed(3, "PG", null))["page"]!!.jsonObject["offer"])
        assertEquals("channel-lost", obj(Presentation.pageClosed(3, "PG", 1, "channel-lost"))["page"]!!.jsonObject["reason"]!!.jsonPrimitive.content)
    }

    @Test fun parsesHostFrames() {
        val req = Presentation.parse("""{"gen":2,"kind":"page.request","rev":5,"page":{"page":"6AC1F12D-6865-4A48-9E7D-51A055FFBBC1","offer":3,"pane":"11111111-1111-1111-1111-111111111111","token":"T","identity":"chart.png","source":{"image":{"path":"/a/chart.png","width":600,"height":240}}}}""") as Frame.PageRequest
        assertEquals(3, req.offer); assertEquals("11111111-1111-1111-1111-111111111111", req.pane)
        assertEquals(PageSource.Image("/a/chart.png", 600, 240), req.page!!.source)
        val noToken = Presentation.parse("""{"gen":2,"kind":"page.request","rev":6,"page":{"page":"X","source":{"pdf":{"path":"/a.pdf"}}}}""") as Frame.PageRequest
        assertNull(noToken.page) // отклоним, а не порвём поток
        assertEquals(Presentation.PageCommand("X", 5, "files", file = "src/a.kt"), (Presentation.parse("""{"gen":2,"kind":"page.command","rev":7,"page":{"page":"X","seq":5,"action":"files","file":"src/a.kt"}}""") as Frame.Command).command)
        assertEquals(Presentation.PageCommand("X", 4, "hide"), (Presentation.parse("""{"gen":2,"kind":"page.command","rev":7,"page":{"page":"X","seq":4,"action":"hide"}}""") as Frame.Command).command)
        val ask = (Presentation.parse("""{"gen":2,"kind":"ask.request","rev":8,"ask":{"id":"A","owner":2,"offer":5,"title":"Q?","buttons":[{"id":"y","label":"Yes"},{"id":"n"}],"defaultID":"y","destructiveID":"n","remaining":30}}""") as Frame.AskRequest).ask
        assertEquals(listOf(Presentation.Button("y", "Yes"), Presentation.Button("n", "n")), ask.buttons)
        assertEquals(30.0, ask.remaining!!, 0.0); assertNull(ask.input); assertNull(ask.choices)
        val input = (Presentation.parse("""{"gen":2,"kind":"ask.request","rev":9,"ask":{"id":"B","owner":2,"title":"N?","buttons":[],"input":{"mode":"multiline","value":"v","placeholder":"p"}}}""") as Frame.AskRequest).ask.input
        assertEquals(AskForm.Input(true, "v", "p"), input)
        val choices = (Presentation.parse("""{"gen":2,"kind":"ask.request","rev":10,"ask":{"id":"C","owner":2,"title":"DB?","buttons":[{"id":"next"}],"choices":{"checked":["1"],"choices":[{"id":"0","label":"Postgres","subtitle":"Relational"},{"id":"1","label":"SQLite"}],"multiple":true,"other":"Other"}}}""") as Frame.AskRequest).ask.choices
        assertEquals(AskForm.Choices(listOf(AskForm.Choice("0", "Postgres", "Relational"), AskForm.Choice("1", "SQLite", null)), true, listOf("1"), "Other"), choices)
        assertTrue(Presentation.parse("""{"gen":2,"kind":"layout","rev":10}""") is Frame.Other)
        assertNull(Presentation.parse("not json")); assertNull(Presentation.parse("""{"gen":1}"""))
    }

    @Test fun textAndDocumentAndPdfSources() {
        assertEquals(PageSource.Text("/l.log", 40), PageSource.of(obj("""{"text":{"path":"/l.log","line":40}}""")))
        assertEquals(PageSource.Document("/d.html"), PageSource.of(obj("""{"document":{"path":"/d.html"}}""")))
        assertEquals(PageSource.Pdf("/s.pdf"), PageSource.of(obj("""{"pdf":{"path":"/s.pdf"}}""")))
        assertEquals(PageSource.Other("forwarded"), PageSource.of(obj("""{"forwarded":{"port":5173}}""")))
    }

    @Test fun gateTakesGenFromHelloAndOnlyGrowingRev() {
        val g = Presentation.Gate()
        assertFalse(g.accept(Frame.Ping(7, 1))) // до hello — ничего
        assertTrue(g.accept(Frame.Hello(7, 0, emptyList())))
        assertTrue(g.accept(Frame.Other(7, 1, "snapshot")))
        assertFalse(g.accept(Frame.Ping(7, 1))) // повтор rev
        assertFalse(g.accept(Frame.Ping(6, 5))) // чужой gen
        assertTrue(g.accept(Frame.Ping(7, 3)))
        assertFalse(g.accept(Frame.Hello(8, 4, emptyList()))) // второй hello в том же соединении не меняет gen
    }

    // объявленный «appearance» обязывает разбирать тему мака: кадр как его кодирует agtermCore (sortedKeys), пустая тема
    // в снимке (мак тему не делит) — это «рисуем свою», а не тема без цветов
    @Test fun macLookFramesDecode() {
        val f = Presentation.parse("""{"appearance":{"background":"#282c34","cursor":"cell-foreground","cursorBlink":false,"cursorStyle":"bar","foreground":"#abb2bf","palette":["#000000","#e06c75"]},"gen":3,"kind":"appearance","rev":9}""") as Frame.LookChanged
        assertEquals(HostLook("#abb2bf", "#282c34", "cell-foreground", listOf("#000000", "#e06c75"), "bar", false), f.look)
        val empty = Presentation.parse("""{"gen":3,"kind":"snapshot","rev":1,"snapshot":{"appearance":{"palette":[]}}}""") as Frame.Snapshot
        assertNull(empty.look)
        val withdrawn = Presentation.parse("""{"appearance":{"palette":[]},"gen":3,"kind":"appearance","rev":10}""") as Frame.LookChanged
        assertNull(withdrawn.look)
    }

    @Test fun hudFrameDecodesAlignLeadingAndDefaultsFalseWhenOmitted() {
        val aligned = Presentation.parse(
            """{"gen":3,"kind":"hud","rev":4,"hud":{"generation":2,"remaining":5.5,"spec":{"alignLeading":true,"frame":false,"markdown":true,"message":"Step 1","sizePercent":50,"spinner":"braille","sticky":true}}}""",
        ) as Frame.HudShown
        val hud = aligned.hud!!
        assertTrue(hud.spec.alignLeading)
        assertTrue(hud.spec.markdown)
        assertTrue(hud.spec.sticky)
        assertFalse(hud.spec.frame)
        assertEquals(50, hud.spec.sizePercent)
        assertEquals(HudSpinner.BRAILLE, hud.spec.spinner)
        assertEquals(5.5, hud.remaining!!, 0.0)

        val plain = Presentation.parse(
            """{"gen":3,"kind":"snapshot","rev":5,"snapshot":{"hud":{"generation":3,"spec":{"message":"Working"}}}}""",
        ) as Frame.Snapshot
        assertFalse(plain.hud!!.spec.alignLeading)
        assertTrue(plain.hud!!.spec.frame)
        assertFalse(plain.hud!!.spec.markdown)
    }
}
