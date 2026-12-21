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

    @Test fun onlyThisRepositorysApkWithItsChecksumIsInstallable() {
        fun asset(name: String, url: String) = """{"name":"$name","browser_download_url":"$url"}"""
        val base = "https://github.com/airobot/agdroid/releases/download/v0.4.0/"
        fun parse(vararg assets: String) = Updates.parse(release("v0.4.0").replace("\"assets\":[]", "\"assets\":[${assets.joinToString(",")}]"))!!
        val ok = parse(asset("agdroid-0.4.0.apk", base + "agdroid-0.4.0.apk"), asset("agdroid-0.4.0.apk.sha256", base + "agdroid-0.4.0.apk.sha256"))
        assertEquals(base + "agdroid-0.4.0.apk", ok.apk)
        // файл с чужого адреса не ставится, даже если имя совпадает
        assertNull(parse(asset("agdroid-0.4.0.apk", "https://evil.example/agdroid-0.4.0.apk"), asset("agdroid-0.4.0.apk.sha256", base + "agdroid-0.4.0.apk.sha256")).apk)
        // без суммы сверять нечего: только страница релиза
        assertNull(parse(asset("agdroid-0.4.0.apk", base + "agdroid-0.4.0.apk")).apk)
    }

    @Test fun apkMustMatchTheReleaseChecksum() {
        val hex = "e89e714d2909cb7e53168851c6534ab30f09d2c64e16604bc4070286b88ebfec"
        assertTrue(Updates.digestMatches("$hex  agdroid-0.2.0.apk\n", hex.uppercase()))
        assertFalse(Updates.digestMatches("$hex  agdroid-0.2.0.apk\n", hex.replaceFirst('e', 'f')))
        // пустой или испорченный файл суммы не совпадает ни с чем
        assertFalse(Updates.digestMatches("", ""))
        assertFalse(Updates.digestMatches("<html>", "<html>"))
    }

    @Test fun whatsNewFollowsTheAppLanguage() {
        // формат, который собирает release.yml: английский раздел, затем русский в <details lang="ru">
        val body = "### Added\n- New thing.\n\n<details lang=\"ru\"><summary>По-русски</summary>\n\n### Добавлено\n- Новое.\n\n</details>\n"
        assertEquals(listOf("Добавлено", "Новое."), Updates.notes(Updates.localized(body, "ru")).map { it.text })
        // английскому русский блок не показывается разметкой
        assertEquals(listOf("Added", "New thing."), Updates.notes(Updates.localized(body, "en")).map { it.text })
        // старые релизы без русского раздела — английский текст
        assertEquals(listOf("Added", "New thing."), Updates.notes(Updates.localized("### Added\n- New thing.\n", "ru")).map { it.text })
    }

    @Test fun historyShowsOnlyReleasedVersionsEachWithItsOwnText() {
        val md = "# Changelog\n\nIntro for writers.\n\n## [Unreleased]\n\n### Added\n- Not out yet.\n\n" +
            "## [0.5.0] - 2026-12-21\n\n**Pair again.**\n\n### Added\n- Snooze.\n\n## [0.4.3] - 2026-12-20\n\n### Added\n- Swipe typing.\n"
        val h = Updates.history(md)
        assertEquals(listOf("0.5.0" to "2026-12-21", "0.4.3" to "2026-12-20"), h.map { it.version to it.date })
        assertEquals(listOf("Pair again.", "Added", "Snooze."), Updates.notes(h[0].notes).map { it.text })
        assertEquals(listOf("Added", "Swipe typing."), Updates.notes(h[1].notes).map { it.text })
    }
}
