package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiffPageTest {
    private val patch = """
        diff --git a/src/one.kt b/src/one.kt
        index 1..2 100644
        --- a/src/one.kt
        +++ b/src/one.kt
        @@ -1,3 +1,4 @@
         keep
        -old
        +new
         keep
        +--- not a header
        diff --git a/docs/two.md b/docs/two.md
        --- a/docs/two.md
        +++ b/docs/two.md
        @@ -1 +1,2 @@
         a
        +b
        \ No newline at end of file
    """.trimIndent()

    @Test fun kindsAndBlocksFollowHunkCounts() {
        val lines = patch.split('\n')
        val k = DiffPage.kinds(lines)
        assertEquals('h', k[0]); assertEquals(' ', k[5]); assertEquals('-', k[6]); assertEquals('+', k[7])
        // строка «+--- …» внутри ханка — изменение, а не заголовок
        assertEquals('+', k[9])
        // ханк уже закрыт счётчиками: маркер после него — как у iOS, не строка ханка
        assertEquals('h', k[16])
        val b = DiffPage.blocks(k).map { it.toList() }
        assertEquals(listOf(listOf(6, 7), listOf(9, 9), listOf(15, 15)), b)
    }

    @Test fun sectionsListFilesWithoutPrefixes() {
        assertEquals(listOf(DiffPage.Section("src/one.kt", 0), DiffPage.Section("docs/two.md", 10)), DiffPage.sections(patch))
    }

    @Test fun sectionsOfPlainUnifiedDiffAndQuotedPaths() {
        val plain = "--- a.txt\t2026-12-17\n+++ b.txt\t2026-12-17\n@@ -1 +1 @@\n-x\n+y\n"
        assertEquals(listOf(DiffPage.Section("b.txt", 0)), DiffPage.sections(plain))
        val quoted = "diff --git \"a/\\320\\264.txt\" \"b/\\320\\264.txt\"\n"
        assertEquals("д.txt", DiffPage.sections(quoted).single().path)
        val deleted = "--- gone.txt\n+++ /dev/null\n@@ -1 +0,0 @@\n-x\n"
        assertEquals("gone.txt", DiffPage.sections(deleted).single().path)
    }

    @Test fun jsonLinesLayOutObjectsKeepingTokens() {
        val f = JsonLines.format("{\"b\":1,\"a\":[1,2],\"e\":{}}\nplain\n[]\n", 1 shl 20)
        assertEquals("{\n  \"b\": 1,\n  \"a\": [\n    1,\n    2\n  ],\n  \"e\": {}\n}\nplain\n[]\n", f.text)
        assertEquals(listOf(0, 8, 9, 10), f.starts)
    }

    @Test fun jsonLinesLeaveBrokenOrOverBudgetLinesAsWritten() {
        assertEquals("{\"a\":1,}\n", JsonLines.format("{\"a\":1,}\n", 1 shl 20).text)
        assertEquals("{\"a\":\"}\"\n", JsonLines.format("{\"a\":\"}\"\n", 1 shl 20).text)
        assertEquals("{\"a\":1}", JsonLines.format("{\"a\":1}", 7).text)
        // строка со скобкой внутри строки JSON остаётся целой
        assertTrue(JsonLines.format("{\"k\":\"[x]\"}", 100).text.contains("\"[x]\""))
    }

    @Test fun pathKinds() {
        assertTrue(TextPage.isDiff("/tmp/x.PATCH")); assertTrue(TextPage.isJsonLines("/a/b.ndjson"))
        assertFalse(TextPage.isDiff("/tmp/diff")); assertFalse(TextPage.isJsonLines("/a/b.json"))
    }

    @Test fun stateCarriesExpandChangesAndFiles() {
        val j = TextState(expand = true, changes = TextState.Changes(3, 2), files = TextState.Files(2, 1, "a.kt")).json().toString()
        assertEquals("""{"changes":{"count":3,"current":2},"expand":true,"files":{"count":2,"current":1,"path":"a.kt"},"revision":0,"wrap":false}""", j)
        assertFalse(TextState(expand = false).json().containsKey("expand"))
        val seed = TextSeed.of(kotlinx.serialization.json.Json.parseToJsonElement("""{"expand":true,"wrap":false,"revision":1}""") as kotlinx.serialization.json.JsonObject)
        assertEquals(true, seed.state(TextState(expand = false)).expand)
        assertEquals(null, seed.state(TextState()).expand)
    }

    @Test fun diffLanguagesMapsPathsStripsEscapesAndDetectsHunks() {
        val colored = "\u001B[1m--- a/app.kt\t2026-12-25\u001B[0m\n+++ \"b/sub/view.swift\"\n@@ -1 +1 @@\n-val a = 1\n+let a = 1\n"
        val langs = DiffPage.languages(colored)
        assertEquals("kotlin", langs["a/app.kt"])
        assertEquals("swift", langs["\"b/sub/view.swift\""])
        assertTrue(DiffPage.hasHunk(DiffPage.kinds(AnsiText.stripEscapes(colored).split('\n'))))
        assertFalse(DiffPage.hasHunk(DiffPage.kinds(listOf(" file.kt | 2 +-", " 1 file changed"))))
    }
}
