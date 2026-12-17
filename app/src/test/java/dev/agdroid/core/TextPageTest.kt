package dev.agdroid.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Хвост лога, состояние текста и кадры `page.text` (04 §3.3, §4.2) — как iOS `LogTail`, `PresentationTextState`. */
class TextPageTest {
    @Test fun tailFromStartKeepsAllLines() {
        val s = LogTail.snapshot("a\nb\nc\n".toByteArray(), 0, 10)!!
        assertEquals("a\nb\nc\n", s.text); assertEquals(3, s.lines); assertFalse(s.clipped); assertEquals(0, s.startOffset)
    }

    @Test fun tailFromMiddleDropsPartialFirstLineAndKeepsLastN() {
        val s = LogTail.snapshot("tial\nb\nc\nd".toByteArray(), 100, 2)!!
        assertEquals("c\nd", s.text); assertEquals(2, s.lines)
        assertEquals(100L + "tial\nb\n".length, s.startOffset)
    }

    @Test fun oneLongLineIsKeptClipped() {
        val s = LogTail.snapshot("abcdef".toByteArray(), 10, 5)!!
        assertEquals("abcdef", s.text); assertTrue(s.clipped)
    }

    @Test fun unfinishedCharacterWaitsAndBinaryIsNull() {
        val bytes = "ok\nя".toByteArray()
        val s = LogTail.snapshot(bytes.copyOf(bytes.size - 1), 0, 10)!!
        assertEquals("ok\n", s.text)
        assertNull(LogTail.snapshot(byteArrayOf(0x61, 0, 0x62, 0x0A), 0, 10))
        // дыра из NUL перед новым текстом после copytruncate — не бинарный файл
        assertEquals("new\n", LogTail.snapshot(byteArrayOf(0, 0, 0x6E, 0x65, 0x77, 0x0A), 0, 10)!!.text)
    }

    @Test fun stateJsonMatchesOrigin() {
        val st = TextState(following = true, log = LogReport(500), query = "error", revision = 1, matches = 3, current = 1)
        assertEquals("""{"current":1,"following":true,"log":{"clipped":false,"lines":500,"unreadable":false,"waiting":false},"matches":3,"query":"error","revision":1,"wrap":false}""",
            st.json().toString())
        assertEquals("""{"revision":0,"wrap":true}""", TextState(wrap = true).json().toString())
    }

    @Test fun resultAndStateFrames() {
        assertEquals("""{"gen":2,"kind":"page.result","rev":0,"page":{"offer":7,"ok":true,"page":"P","seq":4,"state":{"revision":0,"wrap":true},"text":"wrapped"}}""",
            Presentation.pageResult(2, "P", 7, 4, true, "wrapped", state = TextState(wrap = true)))
        assertEquals("""{"gen":2,"kind":"page.result","rev":0,"page":{"error":"page not shown","ok":false,"page":"P","seq":4}}""",
            Presentation.pageResult(2, "P", null, 4, false, error = "page not shown"))
        assertTrue(Presentation.pageState(2, Presentation.PageState("P", 7, text = TextState(wrap = true))).contains(""""text":{"revision":0,"wrap":true}"""))
    }

    @Test fun commandAndRequestParse() {
        val c = (Presentation.parse("""{"gen":2,"kind":"page.command","page":{"action":"search","page":"P","query":"error","seq":4},"rev":17}""") as Presentation.Frame.Command).command
        assertEquals("error", c.query); assertTrue(c.isText)
        val f = (Presentation.parse("""{"gen":2,"kind":"page.command","page":{"action":"follow","page":"P","seq":5,"toggle":"off"},"rev":18}""") as Presentation.Frame.Command).command
        assertEquals("off", f.toggle)
        assertTrue("page.text" in Presentation.PHONE_KINDS)
        val r = Presentation.parse("""{"gen":2,"kind":"page.request","page":{"browse":false,"follow":true,"identity":"build.log","javascript":false,"navigation":false,"offer":7,"page":"AAAAAAAA-0000-0000-0000-000000000001","persistent":false,"source":{"text":{"path":"/tmp/build.log"}},"textLog":{"follow":true,"tail":500},"token":"BBBBBBBB-0000-0000-0000-000000000002"},"rev":11}""") as Presentation.Frame.PageRequest
        assertEquals(TextLog(500, true), r.page!!.textLog)
    }

    @Test fun logFrames() {
        assertEquals("""{"id":5,"kind":"log.tail"}""", PageServeFrame.logTail(5, null))
        val stamp = JsonObject(mapOf("size" to JsonPrimitive(10)))
        assertEquals("""{"id":5,"kind":"log.tail","stamp":{"size":10}}""", PageServeFrame.logTail(5, stamp))
        assertEquals(PageServeFrame.LogHead(5, stamp, 42), PageServeFrame.parse("""{"id":5,"kind":"log.head","offset":42,"stamp":{"size":10}}"""))
        assertEquals(PageServeFrame.LogUnchanged(6), PageServeFrame.parse("""{"id":6,"kind":"log.unchanged"}"""))
    }

    @Test fun toggles() {
        assertTrue(TextPage.desired("on", true)); assertFalse(TextPage.desired("off", true)); assertFalse(TextPage.desired(null, true)); assertTrue(TextPage.desired("toggle", false))
    }

    @Test fun pendingBatchDropsOutOfOrderChunks() {
        val b = Presentation.PendingBatch()
        val enc = java.util.Base64.getEncoder()
        b.add(Presentation.Frame.PendingChunk(0, 0, 1, enc.encodeToString("[]".toByteArray())))
        assertEquals(null, b.commit())
        assertEquals(emptyList<Presentation.Frame>(), b.commit()) // после сброса — пустой commit
        b.add(Presentation.Frame.PendingChunk(0, 0, 0, enc.encodeToString("""[{"kind":"ping","gen":0,"rev":0}]""".toByteArray())))
        assertEquals(listOf<Presentation.Frame>(Presentation.Frame.Ping(0, 0)), b.commit())
    }

    @Test fun textSeedResumesSearchWrapAndFollowing() {
        val p = PresentationPage.of(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"page":"P","token":"T","identity":"b.log","source":{"text":{"path":"/tmp/b.log"}},"textLog":{"follow":true,"tail":500},
               "textSeed":{"following":false,"query":"err","revision":3,"wrap":true}}""").let { it as kotlinx.serialization.json.JsonObject })!!
        val st = p.textSeed!!.state(TextState(following = true, log = LogReport()))
        assertEquals(TextState(following = false, log = LogReport(), query = "err", revision = 3, wrap = true), st)
        // не лог: слежения нет; пустой запрос — без поиска
        assertEquals(TextState(wrap = false, revision = 1), TextSeed(true, "", false, 1).state(TextState()))
    }
}
