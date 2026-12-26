package dev.agdroid.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PagesTest {
    // ответ мака из docs/protocol/04 §2.2 [проверено]
    private val ok = """{"ok":true,"result":{"companionPage":{"browse":true,"chromeless":false,"follow":false,"identity":"https://example.com/","javascript":true,"navigation":true,"page":"AAAAAAAA-0000-0000-0000-000000000001","persistent":false,"source":{"url":{"_0":"https://example.com/"}},"token":"BBBBBBBB-0000-0000-0000-000000000002"},"id":"CCCCCCCC-0000-0000-0000-000000000003"}}"""

    private fun src(json: String) = PageSource.of(Json.parseToJsonElement(json).jsonObject)

    @Test fun attachArgsCarryAcceptFilesAndQuotedTarget() {
        assertEquals("session overlay page-attach --accept-files --target 'S-1' --json", PageAttach.args("S-1"))
    }

    @Test fun attachOkGivesPageWithToken() {
        val r = PageAttach.parse(0, "noise\n$ok\n") as PageAttach.Result.Ok
        assertEquals("AAAAAAAA-0000-0000-0000-000000000001", r.page.page)
        assertEquals("BBBBBBBB-0000-0000-0000-000000000002", r.page.token)
        assertEquals(PageSource.Url("https://example.com/"), r.page.source)
        assertTrue(r.page.javascript && r.page.navigation && r.page.browse)
        assertFalse(r.page.persistent)
    }

    @Test fun attachRefusalsAndSilence() {
        val loop = PageAttach.parse(1, """{"ok":false,"error":"a page on this Mac's loopback cannot be shown on another Mac"}""")
        assertEquals(true, (loop as PageAttach.Result.Refused).loopback)
        val other = PageAttach.parse(1, """{"ok":false,"error":"not a page session"}""") as PageAttach.Result.Refused
        assertEquals("not a page session", other.reason); assertFalse(other.loopback)
        assertEquals(PageAttach.Result.NoAnswer, PageAttach.parse(null, ""))
        assertEquals(PageAttach.Result.NoAnswer, PageAttach.parse(-1, """{"ok":false,"error":"x"}"""))
        assertEquals(PageAttach.Result.NoAnswer, PageAttach.parse(0, "not json"))
        assertTrue(PageAttach.parse(0, """{"ok":true,"result":{}}""") is PageAttach.Result.Refused)
    }

    @Test fun sourcesOfAllEightKinds() {
        assertEquals(PageSource.File("/a/i.html", "/a"), src("""{"file":{"path":"/a/i.html","grantRoot":"/a"}}"""))
        assertEquals(PageSource.File("/a/i.html", null), src("""{"file":{"path":"/a/i.html"}}"""))
        assertEquals(PageSource.Markdown("/a/R.md"), src("""{"markdown":{"path":"/a/R.md"}}"""))
        assertEquals(PageSource.Image("/x", null, null), src("""{"image":{"path":"/x"}}"""))
        assertEquals(PageSource.Text("/x", null), src("""{"text":{"path":"/x"}}"""))
        assertEquals(PageSource.Document("/x"), src("""{"document":{"path":"/x"}}"""))
        assertEquals(PageSource.Pdf("/x"), src("""{"pdf":{"path":"/x"}}"""))
        for (k in listOf("forwarded", "future")) assertEquals(PageSource.Other(k), src("""{"$k":{"path":"/x"}}"""))
        assertEquals(PageSource.Other("pdf"), src("""{"pdf":{}}""")) // без пути — не умеем
        assertEquals(PageSource.Other("url"), src("""{"url":{}}"""))
        assertEquals(PageSource.Other("?"), PageSource.of(null))
        assertFalse(PageSource.Url("https://x").usesChannel)
        assertTrue(PageSource.File("/x", null).usesChannel && PageSource.Markdown("/x").usesChannel)
    }

    @Test fun pageWithoutTokenIsRejected() {
        assertNull(PresentationPage.of(Json.parseToJsonElement("""{"page":"P","source":{"url":{"_0":"x"}}}""").jsonObject))
    }

    @Test fun serveFramesRoundTrip() {
        assertEquals("""{"id":1,"kind":"resource","path":"/a b/i.html"}""", PageServeFrame.resource(1, "/a b/i.html"))
        assertEquals("""{"id":3,"kind":"cancel"}""", PageServeFrame.cancel(3))
        assertEquals(PageServeFrame.Head(1, "text/html"), PageServeFrame.parse("""{"id":1,"kind":"head","mimeType":"text/html"}"""))
        val chunk = PageServeFrame.parse("""{"data":"PCFkb2N0eXBlIGh0bWw+PGgxPkhpPC9oMT4=","id":1,"kind":"chunk"}""") as PageServeFrame.Chunk
        assertEquals("<!doctype html><h1>Hi</h1>", chunk.data.toString(Charsets.UTF_8))
        assertEquals(PageServeFrame.End(1), PageServeFrame.parse("""{"id":1,"kind":"end"}"""))
        assertEquals(PageServeFrame.Failure(9, "too many requests in flight"), PageServeFrame.parse("""{"error":"too many requests in flight","id":9,"kind":"failure"}"""))
        assertEquals(PageServeFrame.Reply(6, """{"ok":true}"""), PageServeFrame.parse("""{"id":6,"kind":"reply","response":"{\"ok\":true}"}"""))
        assertNull(PageServeFrame.parse("garbage"))
        assertNull(PageServeFrame.parse("""{"kind":"end"}"""))
        assertNull(PageServeFrame.parse("""{"id":1,"kind":"chunk","data":"!!!"}"""))
    }

    @Test fun serveFramesRejectOversizeChunkAndOversizeLine() {
        val okChunk = java.util.Base64.getEncoder().encodeToString(ByteArray(PageServeFrame.MAX_CHUNK_BYTES))
        val parsed = PageServeFrame.parse("""{"id":1,"kind":"chunk","data":"$okChunk"}""") as PageServeFrame.Chunk
        assertEquals(PageServeFrame.MAX_CHUNK_BYTES, parsed.data.size)

        val tooBigChunk = java.util.Base64.getEncoder().encodeToString(ByteArray(PageServeFrame.MAX_CHUNK_BYTES + 1))
        assertNull(PageServeFrame.parse("""{"id":1,"kind":"chunk","data":"$tooBigChunk"}"""))

        val tooLongLine = """{"id":1,"kind":"failure","error":"${"x".repeat(PageServeFrame.MAX_LINE)}"}"""
        assertNull(PageServeFrame.parse(tooLongLine))
    }

    @Test fun originIsPerPageAndEncodesPath() {
        assertEquals("aaaa-1.agterm-page.invalid", PageOrigin.host("AAAA-1"))
        assertEquals("https://aaaa-1.agterm-page.invalid/Users/u/my%20dir/i.html", PageOrigin.url("AAAA-1", "/Users/u/my dir/i.html"))
    }
}
