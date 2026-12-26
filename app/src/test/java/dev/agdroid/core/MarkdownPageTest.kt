package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownPageTest {
    @Test fun imagesInsideFolderOnlyInOrder() {
        val md = """
            ![a](img/a.png) text <img src="b.jpg"> ![again](img/a.png)
            ![up](../secret.png) ![abs](/etc/x.png) ![web](https://x/y.png) ![home](~/z.png)
            ![doc](other.md) ![sp](my%20pic.png "title")
        """.trimIndent()
        val refs = MarkdownPage.imageReferences(md, "/Users/u/proj")
        assertEquals(listOf("img/a.png" to "/Users/u/proj/img/a.png", "b.jpg" to "/Users/u/proj/b.jpg", "my pic.png" to "/Users/u/proj/my pic.png"),
            refs.map { it.reference to it.path })
    }

    @Test fun lexicalPathStaysInside() {
        assertEquals("/r/a/b.png", MarkdownPage.lexicalPath("a/./c/../b.png", "/r"))
        assertNull(MarkdownPage.lexicalPath("../x", "/r"))
        assertNull(MarkdownPage.lexicalPath(".", "/r"))
        assertNull(MarkdownPage.lexicalPath("data:image/png;base64,AA", "/r"))
        assertNull(MarkdownPage.lexicalPath("x", "relative"))
        assertEquals("/r/x", MarkdownPage.lexicalPath("/r/x", "/r"))
        assertEquals("/r", MarkdownPage.folderOf("/r/README.md"))
    }

    @Test fun htmlEscapesAuthoredTextAndOnlyNoncedScripts() {
        val html = MarkdownPage.html("# Hi <script>alert(1)</script> \"q\"", listOf("a.png" to "data:image/png;base64,AA"), "body{}", listOf("run()"), "N0", ":where(html){}")
        assertFalse(html.contains("<script>alert"))
        assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt; &quot;q&quot;"))
        assertTrue(html.contains("script-src 'nonce-N0'"))
        assertTrue(html.contains("<script nonce=\"N0\">run()</script>"))
        assertTrue(html.contains("data-images=\"{&quot;uris&quot;:[&quot;data:image/png;base64,AA&quot;],&quot;references&quot;:{&quot;a.png&quot;:0}}\""))
        assertTrue(html.contains("<style id=\"agterm-theme\">:where(html){}</style>"))
    }

    @Test fun themeCss() {
        val styled = PageTheme.css("#000000", "#ffffff", true, PageTheme.palette(true), styled = true)
        assertTrue(styled.startsWith(":where(html) { color-scheme: dark; color: #ffffff; --agterm-background: #000000;"))
        assertFalse(styled.contains("background-color:"))
        assertTrue(styled.contains("--agterm-color-15: #ffffff;"))
        val plain = PageTheme.css("#fff", "#000", false, PageTheme.palette(false), styled = false)
        assertFalse(plain.contains("color-scheme"))
        assertEquals(16, PageTheme.palette(false).size)
    }

    @Test fun linkedDocumentStaysInsideRootAndOnlyMarkdown() {
        val root = "/Users/u/proj"
        assertEquals("/Users/u/proj/docs/a.md", MarkdownPage.linkedDocument("/Users/u/proj/docs/a.md", root))
        assertEquals("/Users/u/proj/b.MARKDOWN", MarkdownPage.linkedDocument("/Users/u/proj/docs/../b.MARKDOWN", root))
        assertEquals(null, MarkdownPage.linkedDocument("/Users/u/proj/../secret.md", root)) // вне папки
        assertEquals(null, MarkdownPage.linkedDocument("/Users/u/proj/run.sh", root)) // не markdown
        assertEquals(null, MarkdownPage.linkedDocument("docs/a.md", root)) // только абсолютный
        assertEquals(null, MarkdownPage.linkedDocument("/etc/passwd.md", root))
    }

    @Test fun linksFlagReachesRenderer() {
        assertTrue(MarkdownPage.html("x", emptyList(), "", emptyList(), "n", "", links = true).contains("""data-links="local""""))
        assertFalse(MarkdownPage.html("x", emptyList(), "", emptyList(), "n", "").contains("data-links"))
        val p = PresentationPage.of(kotlinx.serialization.json.Json.parseToJsonElement(
            """{"page":"P","token":"T","identity":"README.md","source":{"markdown":{"path":"/Users/u/proj/README.md"}},"markdownLinks":{"path":"/Users/u/proj/README.md","root":"/Users/u/proj"}}""") as kotlinx.serialization.json.JsonObject)!!
        assertEquals(MarkdownLinks("/Users/u/proj/README.md", "/Users/u/proj"), p.markdownLinks)
    }
}
