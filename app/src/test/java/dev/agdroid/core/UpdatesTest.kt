package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    private fun release(tag: String, draft: Boolean = false, pre: Boolean = false, page: String = "https://github.com/airobot/agdroid/releases/tag/$tag") =
        """{"tag_name":"$tag","html_url":"$page","draft":$draft,"prerelease":$pre,"assets":[]}"""

    @Test fun parsesLatestReleaseAndSkipsDraftsPrereleasesAndOddTags() {
        assertEquals(Updates.Release("0.2.0", "https://github.com/airobot/agdroid/releases/tag/v0.2.0"), Updates.parse(release("v0.2.0")))
        assertNull(Updates.parse(release("v0.2.0", draft = true)))
        assertNull(Updates.parse(release("v0.2.0", pre = true)))
        assertNull(Updates.parse(release("nightly")))
        // страница релиза открывается в браузере: только github.com
        assertNull(Updates.parse(release("v0.2.0", page = "https://evil.example/x")))
        assertNull(Updates.parse("not json"))
    }

    @Test fun versionsCompareAsNumbers() {
        assertTrue(Updates.newer("0.1.10", "0.1.9"))
        assertTrue(Updates.newer("1.0", "0.9.9"))
        assertFalse(Updates.newer("0.1.0", "0.1.0"))
        assertFalse(Updates.newer("0.1", "0.1.0"))
        assertFalse(Updates.newer("0.0.9", "0.1.0-debug"))
    }

    @Test fun offerIsDailyAndRespectsLater() {
        assertTrue(Updates.due(true, last = 0, now = Updates.DAY_MS))
        assertFalse(Updates.due(true, last = 1000, now = 2000))
        assertFalse(Updates.due(false, last = 0, now = Updates.DAY_MS * 5))
        assertTrue(Updates.due(true, last = Updates.DAY_MS * 5, now = 1000))
        assertEquals("0.2.0", Updates.offer("0.2.0", "0.1.0", skipped = null))
        assertNull(Updates.offer("0.2.0", "0.1.0", skipped = "0.2.0"))
        assertEquals("0.3.0", Updates.offer("0.3.0", "0.1.0", skipped = "0.2.0"))
        assertNull(Updates.offer("0.1.0", "0.1.0", skipped = null))
        // «Позже» прячет до завтра, потом та же версия снова предлагается
        assertNull(Updates.offer("0.2.0", "0.1.0", null, laterUntil = 5000, now = 4000))
        assertEquals("0.2.0", Updates.offer("0.2.0", "0.1.0", null, laterUntil = 5000, now = 5000))
    }

    @Test fun releaseNotesComeFromTheChangelogSection() {
        val body = "First public build.\r\n\r\n### Added\r\n- Pairing by **QR code**, see [docs](https://x/y).\r\n* `page.files` support\r\n"
        val json = release("v0.2.0").replace("\"assets\"", "\"body\":${kotlinx.serialization.json.JsonPrimitive(body)},\"assets\"")
        val notes = Updates.notes(Updates.parse(json)!!.notes)
        assertEquals(listOf(
            Updates.Note(Updates.Kind.TEXT, "First public build."),
            Updates.Note(Updates.Kind.HEADING, "Added"),
            Updates.Note(Updates.Kind.ITEM, "Pairing by QR code, see docs."),
            Updates.Note(Updates.Kind.ITEM, "page.files support"),
        ), notes)
    }
}
