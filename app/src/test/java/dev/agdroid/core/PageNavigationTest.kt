package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageNavigationTest {
    private fun urlPage(
        url: String = "http://127.0.0.1:8080/app",
        browse: Boolean = false,
        chromeless: Boolean = false,
    ) = PresentationPage("P1", "T", url, PageSource.Url(url), javascript = true, browse = browse, chromeless = chromeless)

    @Test fun htmlOriginNormalizesCaseAndDefaultPorts() {
        assertEquals(HtmlOrigin("http", "example.com", 80), HtmlOrigin.parse("HTTP://EXAMPLE.COM/path?q=hello world"))
        assertEquals(HtmlOrigin("http", "example.com", 80), HtmlOrigin.parse("http://example.com:80/other"))
        assertEquals(HtmlOrigin("https", "example.com", 443), HtmlOrigin.parse("https://Example.Com:443/"))
        assertEquals(HtmlOrigin("https", "example.com", 8443), HtmlOrigin.parse("https://example.com:8443/"))
        assertEquals(HtmlOrigin("http", "::1", 5173), HtmlOrigin.parse("http://[::1]:5173/"))
        assertEquals("http://example.com", HtmlOrigin("http", "example.com", 80).display)
        assertEquals("https://[::1]:8443", HtmlOrigin("https", "::1", 8443).display)

        assertNull(HtmlOrigin.parse("javascript:alert(1)"))
        assertNull(HtmlOrigin.parse("file:///etc/passwd"))
        assertNull(HtmlOrigin.parse("data:text/html,hi"))
        assertNull(HtmlOrigin.parse("intent://scan/#Intent;end"))
        assertNull(HtmlOrigin.parse("http://example.com:70000/"))
        assertNull(HtmlOrigin.parse("http:///no-host"))
    }

    @Test fun nonBrowseUrlPinsSchemeHostAndPort() {
        val page = urlPage("http://127.0.0.1:8080/start")
        // same origin (including explicit default port normalization)
        assertEquals(
            PageNavigationDecision.ALLOW,
            PageNavigationPolicy.decide(PageNavigationAction("http://127.0.0.1:8080/next", PageNavigationTarget.MAIN_FRAME, false), page),
        )
        // changed port: script cancelled, user gesture prompts external
        assertEquals(
            PageNavigationDecision.CANCEL,
            PageNavigationPolicy.decide(PageNavigationAction("http://127.0.0.1:9090/", PageNavigationTarget.MAIN_FRAME, false), page),
        )
        assertEquals(
            PageNavigationDecision.OPEN_EXTERNAL,
            PageNavigationPolicy.decide(PageNavigationAction("http://127.0.0.1:9090/", PageNavigationTarget.MAIN_FRAME, true), page),
        )
        // changed scheme (http -> https on same host): blocked
        assertEquals(
            PageNavigationDecision.CANCEL,
            PageNavigationPolicy.decide(PageNavigationAction("https://127.0.0.1:8080/", PageNavigationTarget.MAIN_FRAME, false), page),
        )
        assertEquals(
            PageNavigationDecision.OPEN_EXTERNAL,
            PageNavigationPolicy.decide(PageNavigationAction("https://127.0.0.1:8080/", PageNavigationTarget.MAIN_FRAME, true), page),
        )
        // explicit default port matches omitted default port
        val httpsPage = urlPage("https://example.com/a")
        assertEquals(
            PageNavigationDecision.ALLOW,
            PageNavigationPolicy.decide(PageNavigationAction("HTTPS://EXAMPLE.COM:443/b", PageNavigationTarget.MAIN_FRAME, false), httpsPage),
        )
    }

    @Test fun browseModeAllowsCrossOriginWebTopLevelOnly() {
        val page = urlPage("https://a.example/", browse = true)
        assertEquals(
            PageNavigationDecision.ALLOW,
            PageNavigationPolicy.decide(PageNavigationAction("https://b.example/x", PageNavigationTarget.MAIN_FRAME, false), page),
        )
        assertEquals(
            PageNavigationDecision.CANCEL,
            PageNavigationPolicy.decide(PageNavigationAction("file:///etc/passwd", PageNavigationTarget.MAIN_FRAME, true), page),
        )
        // new window still requires user activation and hands off externally
        assertEquals(
            PageNavigationDecision.OPEN_EXTERNAL,
            PageNavigationPolicy.decide(PageNavigationAction("https://b.example/x", PageNavigationTarget.NEW_WINDOW, true), page),
        )
        assertEquals(
            PageNavigationDecision.CANCEL,
            PageNavigationPolicy.decide(PageNavigationAction("https://b.example/x", PageNavigationTarget.NEW_WINDOW, false), page),
        )
    }

    @Test fun subframePolicyRespectsChromeless() {
        val normal = urlPage("http://127.0.0.1:8080/", chromeless = false)
        val chromeless = urlPage("http://127.0.0.1:8080/", chromeless = true)

        assertEquals(
            PageNavigationDecision.ALLOW,
            PageNavigationPolicy.decide(PageNavigationAction("https://embed.example/frame", PageNavigationTarget.SUBFRAME, false), normal),
        )
        assertEquals(
            PageNavigationDecision.CANCEL,
            PageNavigationPolicy.decide(PageNavigationAction("https://embed.example/frame", PageNavigationTarget.SUBFRAME, false), chromeless),
        )
        assertEquals(
            PageNavigationDecision.OPEN_EXTERNAL,
            PageNavigationPolicy.decide(PageNavigationAction("https://embed.example/frame", PageNavigationTarget.SUBFRAME, true), chromeless),
        )
    }

    @Test fun forwardedPagePinsToForwardedOrigin() {
        val page = PresentationPage("P1", "T", "http://127.0.0.1:5173/", PageSource.Forwarded("http://127.0.0.1:5173/"))
        assertEquals(
            PageNavigationDecision.ALLOW,
            PageNavigationPolicy.decide(PageNavigationAction("http://127.0.0.1:5173/api", PageNavigationTarget.MAIN_FRAME, false), page),
        )
        assertEquals(
            PageNavigationDecision.CANCEL,
            PageNavigationPolicy.decide(PageNavigationAction("http://127.0.0.1:5174/", PageNavigationTarget.MAIN_FRAME, false), page),
        )
    }

    @Test fun fileDocumentImageTextAndMarkdownPolicies() {
        val ownUrl = PageOrigin.url("P1", "/dir/index.html")
        val ownHttp = "http://" + PageOrigin.host("P1") + "/dir/index.html"
        val ownBadPort = "https://" + PageOrigin.host("P1") + ":8443/dir/index.html"

        val filePage = PresentationPage("P1", "T", "index.html", PageSource.File("/dir/index.html", "/dir"))
        assertEquals(PageNavigationDecision.ALLOW, PageNavigationPolicy.decide(PageNavigationAction(ownUrl, PageNavigationTarget.MAIN_FRAME, false), filePage))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction(ownHttp, PageNavigationTarget.MAIN_FRAME, true), filePage))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction(ownBadPort, PageNavigationTarget.MAIN_FRAME, true), filePage))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction("https://ext.example/", PageNavigationTarget.MAIN_FRAME, false), filePage))
        assertEquals(PageNavigationDecision.OPEN_EXTERNAL, PageNavigationPolicy.decide(PageNavigationAction("https://ext.example/", PageNavigationTarget.MAIN_FRAME, true), filePage))
        // never hand synthetic origin (own or another page's) to external browser
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction(ownUrl, PageNavigationTarget.NEW_WINDOW, true), filePage))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction(PageOrigin.url("OTHER", "/x.html"), PageNavigationTarget.MAIN_FRAME, true), filePage))

        val docPage = PresentationPage("P1", "T", "clicked.html", PageSource.Document("/dir/clicked.html"))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction(ownUrl, PageNavigationTarget.MAIN_FRAME, true), docPage))
        assertEquals(PageNavigationDecision.OPEN_EXTERNAL, PageNavigationPolicy.decide(PageNavigationAction("https://ext.example/", PageNavigationTarget.MAIN_FRAME, true), docPage))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction("https://ext.example/", PageNavigationTarget.MAIN_FRAME, false), docPage))

        val imgPage = PresentationPage("P1", "T", "pic.png", PageSource.Image("/dir/pic.png", 100, 100))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction("https://ext.example/", PageNavigationTarget.MAIN_FRAME, true), imgPage))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction("about:blank", PageNavigationTarget.MAIN_FRAME, false), imgPage))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction("https://ext.example/", PageNavigationTarget.NEW_WINDOW, true), imgPage))

        val textPage = PresentationPage("P1", "T", "log.txt", PageSource.Text("/dir/log.txt", null))
        assertEquals(PageNavigationDecision.ALLOW, PageNavigationPolicy.decide(PageNavigationAction("about:blank", PageNavigationTarget.MAIN_FRAME, false), textPage))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction("https://ext.example/", PageNavigationTarget.MAIN_FRAME, true), textPage))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction("about:blank", PageNavigationTarget.SUBFRAME, false), textPage))

        val mdLinked = PresentationPage("P1", "T", "README.md", PageSource.Markdown("/dir/README.md"), markdownLinks = MarkdownLinks("/dir/README.md", "/dir"))
        assertEquals(PageNavigationDecision.ALLOW, PageNavigationPolicy.decide(PageNavigationAction(PageOrigin.url("P1", "/dir/other.md"), PageNavigationTarget.MAIN_FRAME, true), mdLinked))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction(PageOrigin.url("P1", "/etc/secret.md"), PageNavigationTarget.MAIN_FRAME, true), mdLinked))
        assertEquals(PageNavigationDecision.CANCEL, PageNavigationPolicy.decide(PageNavigationAction(PageOrigin.url("P1", "/dir/other.md"), PageNavigationTarget.SUBFRAME, true), mdLinked))
    }

    @Test fun externalPromptGateSilencesOnCancelUntilTouchAndDropsConcurrentOrBackground() {
        val gate = ExternalPromptGate()
        assertTrue(gate.request("https://a.example/"))
        assertEquals("https://a.example/", gate.pending)
        // concurrent prompt dropped while one is open
        assertFalse(gate.request("https://b.example/"))
        assertEquals("https://a.example/", gate.pending)

        // declining silences further prompts
        assertNull(gate.answer(false))
        assertTrue(gate.silenced)
        assertNull(gate.pending)
        assertFalse(gate.request("https://c.example/"))

        // physical touch clears silence
        gate.onTouch()
        assertFalse(gate.silenced)
        assertTrue(gate.request("https://c.example/"))
        assertEquals("https://c.example/", gate.answer(true))
        assertFalse(gate.silenced)

        // off-screen drops pending and rejects background prompts
        assertTrue(gate.request("https://d.example/"))
        gate.setOnScreen(false)
        assertNull(gate.pending)
        assertFalse(gate.request("https://e.example/"))
        gate.setOnScreen(true)
        assertTrue(gate.request("https://e.example/"))
    }

    @Test fun pageThemeResolvesBackgroundLuminanceAndFallback() {
        // light custom background overrides dark app theme
        val light = PageTheme.resolve("#f5f5f5", "#1c1c1e", "#f2f2f7", defaultDark = true)
        assertEquals(PageTheme.Resolved("#f5f5f5", "#1c1c1e", dark = false), light)

        // dark custom background overrides light app theme
        val dark = PageTheme.resolve("#102030", "#f2f2f7", "#1c1c1e", defaultDark = false)
        assertEquals(PageTheme.Resolved("#102030", "#f2f2f7", dark = true), dark)

        // luminance midpoint check (0.299*r + 0.587*g + 0.114*b < 0.5)
        assertTrue(PageTheme.isDark("#7f7f7f"))
        assertFalse(PageTheme.isDark("#808080"))

        // invalid / malicious values fall back to app defaults
        assertEquals(
            PageTheme.Resolved("#1c1c1e", "#f2f2f7", dark = true),
            PageTheme.resolve("red; body{display:none}", "#1c1c1e", "#f2f2f7", defaultDark = true),
        )
        assertEquals(
            PageTheme.Resolved("#f2f2f7", "#1c1c1e", dark = false),
            PageTheme.resolve("#fff", "#f2f2f7", "#1c1c1e", defaultDark = false),
        )
        assertEquals(
            PageTheme.Resolved("#1c1c1e", "#f2f2f7", dark = true),
            PageTheme.resolve(null, "#1c1c1e", "#f2f2f7", defaultDark = true),
        )
    }

    @Test fun pageThemeCssOmitsHtmlBackgroundAndScriptScopesToMainFrame() {
        val css = PageTheme.css("#102030", "#f2f2f7", dark = true, palette = PageTheme.palette(true), styled = true)
        assertFalse(css.contains("background-color:"))
        assertTrue(css.contains("color-scheme: dark;"))
        assertTrue(css.contains("--agterm-background: #102030;"))
        val script = PageTheme.script(css)
        assertTrue(script.contains("window !== window.top"))
        assertTrue(script.contains("MutationObserver"))
    }

    @Test fun interceptedRequestsConfineRestrictedSubframesAndCrossOriginPosts() {
        val normalUrl = urlPage("http://127.0.0.1:8080/", chromeless = false)
        val chromelessUrl = urlPage("http://127.0.0.1:8080/", chromeless = true)
        val filePage = PresentationPage("P1", "T", "index.html", PageSource.File("/dir/index.html", "/dir"), javascript = true)
        val docPage = PresentationPage("P1", "T", "doc.html", PageSource.Document("/dir/doc.html"))

        // Cross-origin main-frame (e.g. POST) blocked on non-browse URL & File
        assertTrue(PageNavigationPolicy.shouldBlockIntercepted("http://127.0.0.1:9090/post", true, emptyMap(), normalUrl))
        assertFalse(PageNavigationPolicy.shouldBlockIntercepted("http://127.0.0.1:8080/post", true, emptyMap(), normalUrl))
        assertTrue(PageNavigationPolicy.shouldBlockIntercepted("https://evil.example/post", true, emptyMap(), filePage))

        // Ordinary non-chromeless URL allows cross-origin iframe embeds (even without Fetch Metadata)
        assertFalse(PageNavigationPolicy.shouldBlockIntercepted("https://embed.example/x", false, mapOf("Sec-Fetch-Dest" to "iframe"), normalUrl))
        assertFalse(PageNavigationPolicy.shouldBlockIntercepted("http://192.168.1.5/x", false, emptyMap(), normalUrl))

        // Chromeless URL blocks cross-origin iframe/frame regardless of header casing or missing metadata, while keeping classified subresources
        assertTrue(PageNavigationPolicy.shouldBlockIntercepted("http://127.0.0.1:9090/f", false, mapOf("sec-fetch-dest" to "iframe"), chromelessUrl))
        assertTrue(PageNavigationPolicy.shouldBlockIntercepted("http://127.0.0.1:9090/f", false, mapOf("Sec-Fetch-Dest" to "FRAME"), chromelessUrl))
        assertTrue(PageNavigationPolicy.shouldBlockIntercepted("http://192.168.1.5/f", false, emptyMap(), chromelessUrl))
        assertFalse(PageNavigationPolicy.shouldBlockIntercepted("http://127.0.0.1:9090/a.png", false, mapOf("Sec-Fetch-Dest" to "image"), chromelessUrl))

        // File blocks cross-origin frames and missing-metadata HTML loads while keeping classified image subresources
        assertTrue(PageNavigationPolicy.shouldBlockIntercepted("https://evil.example/f", false, mapOf("sec-fetch-dest" to "frame"), filePage))
        assertTrue(PageNavigationPolicy.shouldBlockIntercepted("http://192.168.1.5/f", false, mapOf("Accept" to "text/html,*/*"), filePage))
        assertFalse(PageNavigationPolicy.shouldBlockIntercepted("https://cdn.example/a.png", false, mapOf("Sec-Fetch-Dest" to "image"), filePage))

        // Document blocks all network requests
        assertTrue(PageNavigationPolicy.shouldBlockIntercepted("https://cdn.example/a.png", false, mapOf("Sec-Fetch-Dest" to "image"), docPage))
    }

    @Test fun configKeyPreservesTokenOnlyRejoinAndRebuildsOnSecurityChanges() {
        val base = PageWebConfigKey(
            page = "P1",
            source = PageSource.File("/a.html", "/"),
            javascript = false,
            persistent = false,
            chromeless = false,
            browse = false,
            markdownLinks = null,
            refusesText = false,
            bridged = true,
            ownSession = false,
        )
        // identical config (e.g. token-only rejoin) produces equal key
        assertEquals(base, base.copy())
        // any security-relevant change alters the key
        assertFalse(base == base.copy(page = "P2"))
        assertFalse(base == base.copy(source = PageSource.Url("https://example.com/")))
        assertFalse(base == base.copy(javascript = true))
        assertFalse(base == base.copy(persistent = true))
        assertFalse(base == base.copy(chromeless = true))
        assertFalse(base == base.copy(browse = true))
        assertFalse(base == base.copy(refusesText = true))
        assertFalse(base == base.copy(bridged = false))
        assertFalse(base == base.copy(ownSession = true))
    }
}
