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

    @Test fun languageAndGrammarMappingMatchAgterm() {
        assertEquals("kotlin", TextPage.language("/src/App.kt"))
        assertEquals("kotlin", TextPage.grammar("/src/App.kts"))
        assertEquals("swift", TextPage.grammar("/a/View.SWIFT"))
        assertEquals("typescript", TextPage.grammar("/web/App.tsx"))
        assertEquals("ini", TextPage.grammar("/etc/app.toml"))
        assertEquals("bash", TextPage.grammar("/home/me/.zshrc"))
        assertEquals("makefile", TextPage.grammar("/proj/Makefile"))
        assertEquals("ini", TextPage.grammar("/home/me/.gitconfig"))
        assertEquals("jsonl", TextPage.language("/tmp/events.ndjson"))
        assertEquals("json", TextPage.grammar("/tmp/events.ndjson"))
        assertEquals("csv", TextPage.language("/tmp/data.csv"))
        assertNull(TextPage.grammar("/tmp/data.csv"))
        assertNull(TextPage.grammar("/tmp/data.tsv"))
        assertEquals("diff", TextPage.grammar("/tmp/fix.patch"))
        // dotfile without basename match has no extension
        assertNull(TextPage.language("/tmp/.kt"))
        assertNull(TextPage.language("/tmp/build.log"))
        assertNull(TextPage.language("/tmp/Dockerfile"))
    }

    @Test fun highlightCutoffUsesUtf8ByteCountAt256KiB() {
        val exact = "a".repeat(TextPage.MAX_HIGHLIGHT_BYTES)
        assertTrue(TextPage.shouldHighlight(exact))
        assertFalse(TextPage.shouldHighlight(exact + "a"))
        // 2-byte UTF-8 chars: fewer chars than 256 KiB, but over 256 KiB in UTF-8 bytes
        val cyrillic = "я".repeat(TextPage.MAX_HIGHLIGHT_BYTES / 2 + 1)
        assertEquals(cyrillic.toByteArray(Charsets.UTF_8).size, TextPage.utf8Bytes(cyrillic))
        assertFalse(TextPage.shouldHighlight(cyrillic))
        val emoji = "🚀".repeat(10)
        assertEquals(emoji.toByteArray(Charsets.UTF_8).size, TextPage.utf8Bytes(emoji))
    }

    @Test fun staticValidateRejectsNulAndInvalidUtf8() {
        assertEquals("", TextPage.validate(ByteArray(0)))
        assertEquals("привет\n🚀", TextPage.validate("привет\n🚀".toByteArray(Charsets.UTF_8)))
        assertNull(TextPage.validate(byteArrayOf(0x61, 0x00, 0x62)))
        assertNull(TextPage.validate(byteArrayOf(0x80.toByte())))
        assertNull(TextPage.validate(byteArrayOf(0xD0.toByte()))) // truncated 2-byte sequence
        assertNull(TextPage.validate(byteArrayOf(0x61, 0xFF.toByte(), 0x62)))
    }

    @Test fun ansiSgrParsingStrippingAndInertHtmlEscaping() {
        val raw = "\u001B[1;31mRED\u001B[22;38;5;196;48;2;10;20;30mHOT\u001B[2;3;4mDIM\u001B[0mPLAIN"
        val parsed = AnsiText.parse(raw)
        assertEquals("REDHOTDIMPLAIN", parsed.plain)
        assertTrue(parsed.styled)
        val runs = parsed.runs!!
        assertEquals(4, runs.size)
        assertEquals(AnsiText.Style(fg = "var(--agterm-color-1, #cd0000)", bold = true), runs[0].style)
        assertEquals(AnsiText.Style(fg = "rgb(255, 0, 0)", bg = "rgb(10, 20, 30)"), runs[1].style)
        assertEquals(AnsiText.Style(fg = "rgb(255, 0, 0)", bg = "rgb(10, 20, 30)", dim = true, italic = true, underline = true), runs[2].style)
        assertEquals(AnsiText.Style(), runs[3].style)

        // colon subparams (with colorspace id) and grayscale 256-color
        val colon = AnsiText.parse("\u001B[38:2:0:12:34:56;48:5:232;4:3mX\u001B[24;39;49mY")
        assertEquals("XY", colon.plain)
        assertEquals(AnsiText.Style(fg = "rgb(12, 34, 56)", bg = "rgb(8, 8, 8)", underline = true), colon.runs!![0].style)
        assertEquals(AnsiText.Style(), colon.runs[1].style)

        // non-SGR escapes stripped cleanly without leaking ESC or corrupting style
        val control = "\u001B]0;win title\u0007\u001B[>4;1m\u001B(B\u001BPtmux;\u001B\u001B[31m\u001B\\ok\u001B[2K\u001B[31"
        val stripped = AnsiText.parse(control)
        assertEquals("ok", stripped.plain)
        assertFalse(stripped.styled)
        assertEquals("ok", AnsiText.stripEscapes(control))

        // HTML-like source inside ANSI stays strictly inert
        val hostile = AnsiText.parse("\u001B[31m<script>alert(1)</script><img src=x onerror=1>&\u001B[0m")
        val html = AnsiText.toHtml(hostile.runs!!)
        assertFalse(html.contains("<script"))
        assertFalse(html.contains("<img"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;&lt;img src=x onerror=1&gt;&amp;"))
        assertTrue(html.startsWith("<span style=\"color:var(--agterm-color-1, #cd0000)\">"))
    }

    @Test fun lineMapMapsOriginalFileLinesForExpandedJsonlAndMultilineCsv() {
        val jsonlStarts = listOf(0, 4, 5, 8)
        assertEquals(3, LineMap.slotCount(jsonlStarts, 8))
        assertEquals(0..3, LineMap.shownRange(jsonlStarts, 1, 8))
        assertEquals(4..4, LineMap.shownRange(jsonlStarts, 2, 8))
        assertEquals(5..7, LineMap.shownRange(jsonlStarts, 3, 8))
        assertNull(LineMap.shownRange(jsonlStarts, 4, 8))
        assertEquals(0, LineMap.fileLine(jsonlStarts, 0))
        assertEquals(0, LineMap.fileLine(jsonlStarts, 3))
        assertEquals(1, LineMap.fileLine(jsonlStarts, 4))
        assertEquals(2, LineMap.fileLine(jsonlStarts, 7))

        // CSV record spanning original lines 1 & 2 merged onto shown row 0; line 3 on row 1
        val csvStarts = listOf(0, 0, 1, 2)
        assertEquals(3, LineMap.slotCount(csvStarts, 2))
        assertEquals(0..0, LineMap.shownRange(csvStarts, 1, 2))
        assertEquals(0..0, LineMap.shownRange(csvStarts, 2, 2))
        assertEquals(1..1, LineMap.shownRange(csvStarts, 3, 2))
        assertEquals(0, LineMap.fileLine(csvStarts, 0))
        assertEquals(2, LineMap.fileLine(csvStarts, 1))
    }

    private fun stamp(device: Long = 1, inode: Long = 10, size: Long = 100) = JsonObject(mapOf(
        "device" to JsonPrimitive(device), "inode" to JsonPrimitive(inode), "size" to JsonPrimitive(size),
        "modifiedSeconds" to JsonPrimitive(size), "modifiedNanoseconds" to JsonPrimitive(0),
    ))

    @Test fun logTrackerPreservesStampAndDropsStaleReadsOnPauseOrHide() {
        val tracker = LogTracker()
        val s1 = stamp(size = 12)
        val t1 = tracker.beginRead(initial = true)
        assertNull(t1.stamp)
        val o1 = tracker.applyRead(t1, s1, 0, "one\ntwo\n".toByteArray(), 100, initial = true)!!
        assertEquals(s1, tracker.stamp)
        assertEquals(2, o1.report.lines)

        // Start a follow read, then pause/hide before it completes
        val tStale = tracker.beginRead()
        assertEquals(s1, tStale.stamp)
        tracker.invalidateInFlight()

        // Late read finishing after pause cannot advance stamp or overwrite snapshot
        val sLate = stamp(size = 99)
        assertNull(tracker.applyRead(tStale, sLate, 0, "stale\n".toByteArray(), 100))
        assertNull(tracker.applyFailure(tStale))
        assertEquals(s1, tracker.stamp)
        assertEquals("one\ntwo\n", tracker.displayed!!.snapshot.text)

        // Resume sends the preserved stamp, and unchanged keeps it intact
        val tResume = tracker.beginRead()
        assertEquals(s1, tResume.stamp)
        val oUnchanged = tracker.applyRead(tResume, null, 0, null, 100)!!
        assertNull(oUnchanged.text)
        assertEquals(s1, tracker.stamp)
    }

    @Test fun logTrackerShiftTracksAppendDropsCutsAndRotation() {
        val s1 = stamp(inode = 10, size = 18)
        val snap1 = LogTail.Snapshot("aa\nbb\ncc\n", 3, false, 0)

        // Pure append without dropping from front
        val s2 = stamp(inode = 10, size = 24)
        val snap2 = LogTail.Snapshot("aa\nbb\ncc\ndd\n", 4, false, 0)
        assertEquals(LogTracker.Shift(0, false, false), LogTracker.shift(snap1, s1, snap2, s2))

        // Append dropping 2 lines cleanly on LF boundary
        val snap3 = LogTail.Snapshot("cc\ndd\nee\n", 3, false, 6)
        assertEquals(LogTracker.Shift(2, false, false), LogTracker.shift(snap1, s1, snap3, s2))

        // Append cutting into middle of line 2 ("bb\n" starts at byte 3, cut at byte 4)
        val snapCut = LogTail.Snapshot("b\ncc\ndd\n", 3, true, 4)
        assertEquals(LogTracker.Shift(1, true, false), LogTracker.shift(snap1, s1, snapCut, s2))

        // CRLF and lone CR each count as one line break
        val crSnap = LogTail.Snapshot("a\r\nb\rc\n", 3, false, 0)
        val crAfter = LogTail.Snapshot("c\nd\n", 2, false, 5)
        assertEquals(LogTracker.Shift(2, false, false), LogTracker.shift(crSnap, s1, crAfter, s2))

        // Rotation (inode changed) and copytruncate (size shrunk) report replaced
        assertEquals(LogTracker.Shift(replaced = true), LogTracker.shift(snap1, s1, snap2, stamp(inode = 11, size = 24)))
        assertEquals(LogTracker.Shift(replaced = true), LogTracker.shift(snap1, s1, LogTail.Snapshot("x\n", 1, false, 0), stamp(inode = 10, size = 2)))
    }

    @Test fun ansiParseIsLinearOn100kRepeatedResets() {
        val input = "x\u001B[0m\n".repeat(100_000)
        val t0 = System.nanoTime()
        val parsed = AnsiText.parse(input)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        assertFalse(parsed.styled)
        assertEquals(200_000, parsed.plain.length)
        assertEquals(1, parsed.runs!!.size)
        assertTrue("ANSI parse took ${elapsedMs}ms (expected linear time < 1000ms)", elapsedMs < 1_000)
    }

    @Test fun logTrackerDoesNotCommitStampIfCancelledBetweenStageAndCommit() {
        val tracker = LogTracker()
        val s1 = stamp(size = 8)
        val t1 = tracker.beginRead(initial = true)
        val st1 = tracker.stageRead(t1, s1, 0, "one\ntwo\n".toByteArray(), 100, initial = true)!!
        assertEquals(2, tracker.commitRead(st1)!!.lines)
        assertEquals(s1, tracker.stamp)

        // Tail delivers s2 and stages it, then pause/hide cancels before render finishes
        val s2 = stamp(size = 14)
        val t2 = tracker.beginRead()
        val st2 = tracker.stageRead(t2, s2, 0, "one\ntwo\nthree\n".toByteArray(), 100)!!
        assertEquals(s1, tracker.stamp) // staging alone never advances stamp

        tracker.invalidateInFlight()
        assertNull(tracker.commitRead(st2))
        assertEquals(s1, tracker.stamp)
        assertEquals("one\ntwo\n", tracker.displayed!!.snapshot.text)

        // Resume still sends s1, so the Mac will not answer unchanged for s2
        val tResume = tracker.beginRead()
        assertEquals(s1, tResume.stamp)
    }

    @Test fun rawLineBytesCountsExactUtf8BytesForCrlfAnsiAndUnterminatedLines() {
        assertEquals(listOf(4, 9, 10), LogTracker.rawLineBytes("ok\r\nerr one\r\nerr tail\r\n"))
        assertEquals(listOf(12, 7), LogTracker.rawLineBytes("\u001B[31mok\u001B[0m\nerr one"))
        assertEquals(listOf(2, 2, 2), LogTracker.rawLineBytes("a\rb\rc\n"))
        assertEquals(emptyList<Int>(), LogTracker.rawLineBytes(""))
    }
}
