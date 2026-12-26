package dev.agdroid.ui

import android.content.Context
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.R
import dev.agdroid.core.CatalogEndpoint
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.MarkdownLinks
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.ssh.FakeMac
import dev.agdroid.ssh.HostCheck
import dev.agdroid.ssh.HostConnection
import dev.agdroid.ssh.PaneController
import dev.agdroid.ssh.PresentStream
import dev.agdroid.ssh.ecKeyPair
import dev.agdroid.ssh.ecOpenSsh
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** Stacked overlay visibility, dynamic identity, popups/focus, pushState/title, and terminal input guard. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en")
class PaneOverlayVisibilityTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val mac = FakeMac()
    private val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
    private val pane = "11111111-1111-1111-1111-111111111111"
    private val sessionPageId = "6AC1F12D-6865-4A48-9E7D-51A055FFBBC1"
    private val panePageId = "7BD2E23E-7976-5B59-AF8E-62B166AACCD2"
    private var stream: PresentStream? = null
    private var controller: PaneController? = null
    private var rev = 10

    @After fun tearDown() {
        controller?.close()
        stream?.close()
        stream?.let { s -> runBlocking { runCatching { withTimeout(2000) { s.pages.shown.first { it.isEmpty() } } } } }
        mac.close()
    }

    private fun send(kind: String, body: String) {
        mac.presentOut!!("""{"gen":7,"kind":"$kind","rev":${rev++},$body}""")
    }

    private fun connect() = HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone))

    private fun startStream(): PresentStream = PresentStream(::connect, "S", pane, backoffMs = { 50 }).also { s ->
        stream = s
        s.start()
        runBlocking { withTimeout(5000) { s.link.first { it == PresentStream.Link.LIVE } } }
        s.setLeading(true)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
    }

    private fun openPage(
        id: String,
        identity: String,
        source: String = """{"url":{"_0":"https://example.com/"}}""",
        paneField: String = "",
        nav: Boolean = true,
        browse: Boolean = false,
        token: String = "T",
        extra: String = "",
    ) = send(
        "page.request",
        """"page":{"page":"$id","offer":9,"token":"$token","identity":"$identity","javascript":false,"navigation":$nav,"browse":$browse$paneField$extra,"source":$source}""",
    )

    private fun waitTag(tag: String) =
        rule.waitUntil(5000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun waitGone(tag: String) =
        rule.waitUntil(5000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }

    private fun webViews(v: View): List<WebView> = (v as? WebView)?.let { listOf(it) }
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { webViews(g.getChildAt(it)) } } ?: emptyList()

    private fun fakeNavRequest(url: String) = object : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame() = true
        override fun isRedirect() = false
        override fun hasGesture() = true
        override fun getMethod() = "GET"
        override fun getRequestHeaders(): MutableMap<String, String> = mutableMapOf()
    }

    @Test fun dualStackedOverlaysHideAllReportsBothClearsCoveredAndExposesZeroHiddenSemantics() {
        val s = startStream()
        var covered = false
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                val shown by s.pages.shown.collectAsState()
                covered = shown.any { !it.state.hidden }
                Box(Modifier.fillMaxSize()) { PaneOverlay(s.pages) }
            }
        }

        openPage(sessionPageId, identity = "session.example", source = """{"url":{"_0":"https://session.example/"}}""")
        openPage(panePageId, identity = "http://pane.example", source = """{"url":{"_0":"http://pane.example/"}}""", paneField = ""","pane":"$pane"""")
        rule.waitUntil(5000) { s.pages.shown.value.size == 2 }
        rule.waitForIdle()

        assertTrue(covered)
        assertEquals(panePageId, s.pages.covering?.page?.page)
        rule.onAllNodes(hasTestTag("pane-page")).assertCountEquals(1)
        rule.onAllNodes(hasTestTag("page-bar")).assertCountEquals(1)
        rule.onAllNodes(hasTestTag("page-close")).assertCountEquals(1)
        rule.onAllNodes(hasTestTag("page-hide")).assertCountEquals(1)
        rule.onNodeWithTag("page-identity").assertTextEquals("http://pane.example")
        rule.onAllNodes(hasText("session.example")).assertCountEquals(0)

        // One tap on Terminal hides BOTH stacked pages and reports both hides to the Mac.
        rule.onNodeWithTag("page-hide").performClick()
        waitTag("page-show")
        rule.waitForIdle()

        assertFalse(covered)
        assertNull(s.pages.covering)
        assertTrue(s.pages.shown.value.all { it.state.hidden })
        mac.awaitPresent { it.contains(sessionPageId) && it.contains("\"hidden\":true") }
        mac.awaitPresent { it.contains(panePageId) && it.contains("\"hidden\":true") }

        rule.onAllNodes(hasTestTag("pane-page")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("page-bar")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("page-close")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("page-hide")).assertCountEquals(0)
        rule.onAllNodes(hasTestTag("page-identity")).assertCountEquals(0)

        // Show-page menu restores the selected hidden page individually.
        rule.onNodeWithTag("page-show").performClick()
        rule.onNodeWithTag("page-show:session").performClick()
        waitGone("page-show")
        rule.waitForIdle()

        assertTrue(covered)
        assertEquals(sessionPageId, s.pages.covering?.page?.page)
        rule.onAllNodes(hasTestTag("pane-page")).assertCountEquals(1)
        rule.onNodeWithTag("page-identity").assertTextEquals("session.example")
        rule.onAllNodes(hasText("http://pane.example")).assertCountEquals(0)
    }

    @Test fun dynamicIdentityFollowsBrowseNavigationAndLinkedMarkdown() {
        // Pure unit checks for origin/basename rules matching HtmlOverlay.swift:444-460.
        val browsing = PresentationPage("1", "", "a.example", PageSource.Url("https://user:pw@a.example:443/p?q=1#f"), browse = true)
        assertEquals("a.example", browsing.displayIdentity())
        assertEquals("http://b.example:8080", browsing.displayIdentity("http://u:p@b.example:8080/login?x=1"))
        assertEquals("about:blank", browsing.displayIdentity("about:blank"))
        assertEquals("a.example", browsing.displayIdentity("https://a.example/back"))

        val confined = PresentationPage("2", "", "a.example", PageSource.Url("https://user:pw@a.example/p?q=1"), browse = false)
        assertEquals("a.example", confined.displayIdentity())
        assertEquals("a.example", confined.displayIdentity("https://a.example/other"))
        // Never claim the initial trusted origin over a different committed origin (e.g. server redirect).
        assertEquals("http://other.example", confined.displayIdentity("http://other.example/evil"))

        // Unparseable HTTP(S) URLs fall back safely without leaking credentials, path, query or fragment.
        assertEquals("bad host:8443", browsing.displayIdentity("https://user:secret@bad host:8443/secret?token=1#frag"))
        assertEquals("http://bad host", browsing.displayIdentity("http://user:pw@bad host/path?k=v"))
        assertEquals("about:blank", browsing.displayIdentity("about:blank"))

        // Literal ? and # in decoded local filenames are preserved.
        assertEquals("c#?.md", PresentationPage("4", "", "c#?.md", PageSource.Markdown("/docs/c#?.md")).displayIdentity())

        val linkedMd = PresentationPage(
            "3", "", "index.md", PageSource.Markdown("/docs/index.md"),
            markdownLinks = MarkdownLinks("/docs/index.md", "/docs"),
        )
        assertEquals("index.md", linkedMd.displayIdentity())
        assertEquals("api.md", linkedMd.displayIdentity("/docs/api.md"))
        assertEquals("index.md", linkedMd.displayIdentity("/docs/index.md"))

        // Live UI check: browsing A -> HTTP B -> Back updates PageBar, show-page chip, and hidden menu; linked Markdown updates basename.
        val s = startStream()
        mac.pageTokens += "MD"
        mac.pageFiles["/docs/index.md"] = "text/markdown" to "# Home".toByteArray()
        mac.pageFiles["/docs/api.md"] = "text/markdown" to "# API".toByteArray()
        var root: View? = null
        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) { Box(Modifier.fillMaxSize()) { PaneOverlay(s.pages) } }
        }

        openPage(
            sessionPageId,
            identity = "index.md",
            source = """{"markdown":{"path":"/docs/index.md"}}""",
            nav = true,
            token = "MD",
            extra = ""","markdownLinks":{"path":"/docs/index.md","root":"/docs"}""",
        )
        openPage(
            panePageId,
            identity = "a.example",
            source = """{"url":{"_0":"https://a.example/start"}}""",
            paneField = ""","pane":"$pane"""",
            nav = true,
            browse = true,
        )
        rule.waitUntil(5000) { s.pages.shown.value.size == 2 }
        rule.waitForIdle()

        val views = webViews(root!!.rootView)
        val mdWeb = views[0]
        val urlWeb = views[1]

        // Linked Markdown navigates from /docs/index.md to /docs/api.md.
        val mdOrigin = dev.agdroid.core.PageOrigin.host(sessionPageId)
        rule.runOnIdle {
            shadowOf(mdWeb).webViewClient.onPageFinished(mdWeb, "https://$mdOrigin/docs/api.md")
        }

        // Browsing URL navigates A (HTTPS) -> B (HTTP with non-default port + query + credentials) -> Back to A.
        rule.onNodeWithTag("page-identity").assertTextEquals("a.example")
        rule.runOnIdle {
            shadowOf(urlWeb).webViewClient.onPageFinished(urlWeb, "http://user:pass@b.example:8080/login?next=1")
        }
        rule.waitForIdle()
        rule.onNodeWithTag("page-identity").assertTextEquals("http://b.example:8080")

        // Hiding both pages shows the current origin in the chip and both dynamic identities in the menu.
        rule.onNodeWithTag("page-hide").performClick()
        waitTag("page-show")
        rule.onNodeWithText("http://b.example:8080").assertExists()
        rule.onNodeWithTag("page-show").performClick()
        rule.onNodeWithTag("page-show:session").assertExists()
        rule.onNodeWithText(ctx.getString(R.string.page_slot_session, "api.md")).assertExists()
        rule.onNodeWithText(ctx.getString(R.string.page_slot_pane, "http://b.example:8080")).assertExists()

        // Re-show pane page and navigate Back to A.
        rule.onNodeWithTag("page-show:$pane").performClick()
        waitGone("page-show")
        rule.runOnIdle {
            shadowOf(urlWeb).webViewClient.onPageFinished(urlWeb, "https://a.example/start")
        }
        rule.waitForIdle()
        rule.onNodeWithTag("page-identity").assertTextEquals("a.example")
    }

    @Test fun hiddenAndCoveredOverlaysDismissPopupsMenusAndClearWebFocus() {
        val s = startStream()
        var askShown by mutableStateOf(false)
        var toolsActive by mutableStateOf(true)
        var root: View? = null
        val diffBody = "diff --git a/src/one.kt b/src/one.kt\n--- a/src/one.kt\n+++ b/src/one.kt\n@@ -1 +1 @@\n-a\n+b\n" +
            "diff --git a/docs/two.md b/docs/two.md\n--- a/docs/two.md\n+++ b/docs/two.md\n@@ -1 +1 @@\n-c\n+d\n"
        val diffController = TextController(log = false, follow = false, path = "/tmp/x.patch").also {
            it.ready.complete(Unit)
            runBlocking { it.show(diffBody) }
        }

        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxSize()) {
                        PaneOverlay(s.pages, askShown = askShown)
                    }
                    val diffState by diffController.state.collectAsState()
                    TextTools(diffController, diffState, searchOpen = false, onSearch = {}, onOpenSearch = {}, active = toolsActive)
                }
            }
        }

        // 1. External-browser AlertDialog + native WebView focus on confined URL page.
        openPage(sessionPageId, identity = "a.example", source = """{"url":{"_0":"https://a.example/"}}""", browse = false)
        waitTag("pane-page")
        val urlWeb = webViews(root!!.rootView).single()
        rule.runOnIdle {
            urlWeb.isFocusable = true
            urlWeb.isFocusableInTouchMode = true
            urlWeb.requestFocus()
            assertTrue(shadowOf(urlWeb).webViewClient.shouldOverrideUrlLoading(urlWeb, fakeNavRequest("https://outside.example/")))
        }
        rule.waitForIdle()
        rule.onNodeWithText(ctx.getString(R.string.page_open_browser)).assertExists()

        // Stacking a pane page over it dismisses the external-browser dialog and clears lower WebView focus.
        openPage(panePageId, identity = "b.example", source = """{"url":{"_0":"https://b.example/"}}""", paneField = ""","pane":"$pane"""")
        rule.waitUntil(5000) { s.pages.shown.value.size == 2 }
        rule.waitForIdle()
        rule.onAllNodes(hasText(ctx.getString(R.string.page_open_browser))).assertCountEquals(0)
        assertFalse(urlWeb.hasFocus())

        // Inactive lower page ignores new external-browser prompts while covered.
        rule.runOnIdle {
            shadowOf(urlWeb).webViewClient.shouldOverrideUrlLoading(urlWeb, fakeNavRequest("https://ignored.example/"))
        }
        rule.waitForIdle()
        rule.onAllNodes(hasText(ctx.getString(R.string.page_open_browser))).assertCountEquals(0)

        // 2. Open diff DropdownMenu in TextTools, then deactivate -> dropdown dismisses immediately.
        rule.onNodeWithTag("text-files").performClick()
        rule.onNodeWithText("2. docs/two.md").assertExists()
        toolsActive = false
        rule.waitForIdle()
        rule.onAllNodes(hasText("2. docs/two.md")).assertCountEquals(0)

        // 3. Hide all and open the show-page picker; Ask arriving dismisses the picker immediately.
        rule.onNodeWithTag("page-hide").performClick()
        waitTag("page-show")
        rule.onNodeWithTag("page-show").performClick()
        rule.onNodeWithTag("page-show:session").assertExists()
        askShown = true
        rule.waitForIdle()
        rule.onAllNodes(hasTestTag("page-show:session")).assertCountEquals(0)
    }

    @Test fun pushStateAndDynamicTitleUpdatePageBarWithoutNewLoadedState() {
        val s = startStream()
        var root: View? = null
        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) { Box(Modifier.fillMaxSize()) { PaneOverlay(s.pages) } }
        }

        openPage(
            panePageId,
            identity = "docs.example",
            source = """{"url":{"_0":"https://docs.example/step1"}}""",
            paneField = ""","pane":"$pane"""",
            nav = true,
            browse = true,
        )
        waitTag("pane-page")
        val web = webViews(root!!.rootView).single()

        // Initial load completes with title "Step 1" and canGoBack=false.
        rule.runOnIdle {
            shadowOf(web).setCanGoBack(false)
            shadowOf(web).webViewClient.onPageFinished(web, "https://docs.example/step1")
        }
        s.pages.report(panePageId) { applyWebLoad(it, WebLoad("loaded", title = "Step 1"), "https://docs.example/step1") }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(ctx.getString(R.string.page_back)).assertIsNotEnabled()
        rule.onNodeWithTag("page-title").assertTextEquals("Step 1")

        // Drain Mac frames before testing same-document pushState and dynamic document.title update.
        mac.presentReceived.clear()
        rule.runOnIdle {
            shadowOf(web).setCanGoBack(true)
            shadowOf(web).webViewClient.doUpdateVisitedHistory(web, "https://docs.example/step2", false)
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription(ctx.getString(R.string.page_back)).assertIsEnabled()
        assertEquals("https://docs.example/step2", s.pages.shown.value.single().state.address)

        // Dynamic document.title change updates PageBar without emitting a spurious new load state.
        rule.runOnIdle {
            shadowOf(web).webChromeClient.onReceivedTitle(web, "Step 2")
        }
        rule.waitForIdle()
        rule.onNodeWithTag("page-identity").assertTextEquals("docs.example")
        rule.onNodeWithTag("page-title").assertTextEquals("Step 2")

        // Verify load stayed "loaded" without resetting through "loading".
        mac.awaitPresent { it.contains("\"title\":\"Step 2\"") && it.contains("\"canGoBack\":true") }
        assertTrue(mac.presentReceived.none { it.contains("\"load\":\"loading\"") })
    }

    @Test fun coveredLowerOverlayIsNonInteractiveAndAskDisablesTopOverlay() {
        val s = startStream()
        var askShown by mutableStateOf(false)
        var left = 0
        var root: View? = null
        var dispatcher: OnBackPressedDispatcher? = null

        rule.setContent {
            root = LocalView.current
            dispatcher = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            BackHandler { left++ }
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.fillMaxSize()) { PaneOverlay(s.pages, askShown = askShown) }
            }
        }

        openPage(sessionPageId, identity = "lower.example", source = """{"url":{"_0":"https://lower.example/"}}""")
        openPage(panePageId, identity = "upper.example", source = """{"url":{"_0":"https://upper.example/"}}""", paneField = ""","pane":"$pane"""")
        rule.waitUntil(5000) { s.pages.shown.value.size == 2 }
        rule.waitForIdle()

        val views = webViews(root!!.rootView)
        assertEquals(2, views.size)
        val lowerWeb = views[0]
        val upperWeb = views[1]
        rule.runOnIdle {
            shadowOf(lowerWeb).setCanGoBack(true)
            shadowOf(lowerWeb).webViewClient.doUpdateVisitedHistory(lowerWeb, "https://lower.example/2", false)
        }
        rule.runOnIdle { dispatcher!!.onBackPressed() }
        assertEquals(0, shadowOf(lowerWeb).goBackInvocations)
        assertEquals(1, left)

        rule.runOnIdle {
            shadowOf(upperWeb).setCanGoBack(true)
            shadowOf(upperWeb).webViewClient.doUpdateVisitedHistory(upperWeb, "https://upper.example/2", false)
        }
        rule.runOnIdle { dispatcher!!.onBackPressed() }
        assertEquals(1, shadowOf(upperWeb).goBackInvocations)

        askShown = true
        rule.waitForIdle()
        rule.onNodeWithTag("page-close").assertIsNotEnabled()
        rule.onNodeWithTag("page-hide").assertIsNotEnabled()
        rule.runOnIdle { dispatcher!!.onBackPressed() }
        assertEquals(1, shadowOf(upperWeb).goBackInvocations)
        assertEquals(2, left)
    }

    @Test fun identityFirstPageBarKeepsVerifiedOriginAndClearsStaleTitle() {
        // Chromium WebView fabricates scheme-stripped URLs as fallback titles on titleless pages: filter them out.
        assertNull(cleanWebTitle("127.0.0.1:45678/empty", "http://127.0.0.1:45678/empty", "p.agterm-page.invalid", false, "http://127.0.0.1:45678/empty"))
        assertNull(cleanWebTitle("example.com", "https://example.com/", "p.agterm-page.invalid", false, "https://example.com/"))
        assertEquals("Bank Login", cleanWebTitle("Bank Login", "http://127.0.0.1:45678/", "p.agterm-page.invalid", false, "http://127.0.0.1:45678/"))

        val s = startStream()
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Box(Modifier.fillMaxSize()) { PaneOverlay(s.pages) } }
        }
        openPage(panePageId, identity = "https://docs.example", source = """{"url":{"_0":"https://docs.example/"}}""", paneField = ""","pane":"$pane"""")
        waitTag("pane-page")

        rule.onNodeWithTag("page-identity").assertTextEquals("docs.example")
        rule.onAllNodes(hasTestTag("page-title")).assertCountEquals(0)

        s.pages.report(panePageId) { applyWebLoad(it, WebLoad("loaded", title = "Bank Login"), "https://docs.example/a") }
        rule.waitForIdle()
        rule.onNodeWithTag("page-identity").assertTextEquals("docs.example")
        rule.onNodeWithTag("page-title").assertTextEquals("Bank Login")

        s.pages.report(panePageId) { applyWebLoad(it, WebLoad("loaded", title = null), "https://docs.example/b") }
        rule.waitForIdle()
        rule.onNodeWithTag("page-identity").assertTextEquals("docs.example")
        rule.onAllNodes(hasTestTag("page-title")).assertCountEquals(0)
    }

    @Test fun navigationFalseHidesBarButtonsWhileErrorRetryStaysClickable() {
        val s = startStream()
        mac.pageTokens += "MD"
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Box(Modifier.fillMaxSize()) { PaneOverlay(s.pages) } }
        }

        openPage(
            panePageId,
            identity = "notes.md",
            source = """{"markdown":{"path":"/tmp/notes.md"}}""",
            paneField = ""","pane":"$pane"""",
            nav = false,
            token = "MD",
        )
        waitTag("page-error")

        rule.onAllNodes(hasContentDescription(ctx.getString(R.string.page_back))).assertCountEquals(0)
        rule.onAllNodes(hasContentDescription(ctx.getString(R.string.page_forward))).assertCountEquals(0)
        rule.onAllNodes(hasContentDescription(ctx.getString(R.string.page_reload))).assertCountEquals(0)

        mac.pageFiles["/tmp/notes.md"] = "text/markdown" to "# Recovered".toByteArray()
        rule.onNodeWithText(ctx.getString(R.string.page_reload)).performClick()
        waitGone("page-error")
    }

    @Test fun textPageErrorRetryStaysClickableWhenNavigationIsFalse() {
        val s = startStream()
        mac.pageTokens += "TX"
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) { Box(Modifier.fillMaxSize()) { PaneOverlay(s.pages) } }
        }

        openPage(
            panePageId,
            identity = "out.txt",
            source = """{"text":{"path":"/tmp/out.txt"}}""",
            paneField = ""","pane":"$pane"""",
            nav = false,
            token = "TX",
        )
        waitTag("page-error")
        rule.onAllNodes(hasContentDescription(ctx.getString(R.string.page_reload))).assertCountEquals(0)

        mac.pageFiles["/tmp/out.txt"] = "text/plain" to "recovered text".toByteArray()
        rule.onNodeWithText(ctx.getString(R.string.page_reload)).performClick()
        waitGone("page-error")
        rule.waitUntil(5000) { mac.pageRequests.count { it.contains("/tmp/out.txt") } >= 2 }
    }

    @Test
    @Config(qualifiers = "en", sdk = [35])
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun terminalScreenBlocksUserInputWhileCoveredAndPreservesVtReplies() {
        val catalogPane = CatalogPane(pane, "agterm-11111111111111111111111111111111", CatalogEndpoint("/z", "/Users/me/zmx"))
        val ctrl = PaneController(::connect, catalogPane, agent = false, redrawDelayMs = 50, backoffMs = { 50 })
        val s = PresentStream(::connect, "S", pane, backoffMs = { 50 })
        controller = ctrl
        stream = s

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalScreen("term", ctrl, stream = s)
            }
        }

        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline &&
            !(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        ) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        assertTrue(
            "expected Live terminal: state=${ctrl.state.value} presence=${ctrl.presenceOk} link=${s.link.value} attaches=${mac.attaches.size} presences=${mac.presences.size}",
            ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE,
        )
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
        mac.attachInput.clear()

        // 1. Visible page overlay covers terminal: user writes and KeyBar are blocked, VT protocol replies still pass.
        openPage(panePageId, identity = "a.example", source = """{"url":{"_0":"https://a.example/"}}""", paneField = ""","pane":"$pane"""")
        waitTag("pane-page")
        rule.waitForIdle()

        assertTrue(ctrl.inputCovered)
        rule.onAllNodes(hasContentDescription(ctx.getString(R.string.key_enter))).assertCountEquals(0)
        ctrl.write("\r".toByteArray(), 0, 1)
        assertNull(mac.attachInput.poll(250, TimeUnit.MILLISECONDS))

        // VT DSR cursor position query still receives its emulator reply while covered.
        mac.attachOut!!("\u001b[6n")
        val reply = StringBuilder()
        val end = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < end && !reply.endsWith("R")) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            mac.attachInput.poll(50, TimeUnit.MILLISECONDS)?.let { reply.append(it.toChar()) }
            rule.waitForIdle()
        }
        assertTrue("expected VT CPR reply while covered, got '$reply'", reply.startsWith("\u001b[") && reply.endsWith("R"))

        // 2. hideAll() uncovers terminal and restores KeyBar + typing.
        rule.onNodeWithTag("page-hide").performClick()
        waitTag("page-show")
        rule.waitForIdle()
        assertFalse(ctrl.inputCovered)
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_enter)).performClick()
        assertEquals('\r'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))

        // 3. Re-showing the page blocks terminal input again.
        rule.onNodeWithTag("page-show").performClick()
        waitGone("page-show")
        rule.waitForIdle()
        assertTrue(ctrl.inputCovered)
        ctrl.write("\r".toByteArray(), 0, 1)
        assertNull(mac.attachInput.poll(250, TimeUnit.MILLISECONDS))

        // 4. Hiding page and showing Ask blocks terminal input; dismissing Ask restores it.
        rule.onNodeWithTag("page-hide").performClick()
        waitTag("page-show")
        send("ask.request", """"ask":{"id":"Q1","owner":7,"title":"Confirm?","buttons":[{"id":"ok","label":"OK"}],"pane":"$pane"}""")
        waitTag("ask")
        rule.waitForIdle()
        assertTrue(ctrl.inputCovered)
        ctrl.write("\r".toByteArray(), 0, 1)
        assertNull(mac.attachInput.poll(250, TimeUnit.MILLISECONDS))

        send("ask.dismiss", """"ask":{"id":"Q1","owner":7}""")
        waitGone("ask")
        rule.waitForIdle()
        assertFalse(ctrl.inputCovered)
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_enter)).performClick()
        assertEquals('\r'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))

        // 5. Delayed Return from ComposeSend is cancelled if a page covers the terminal before GAP_MS elapses.
        ComposePrefs.setSends(ctx, true)
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("hi")
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("compose-send").performClick()
        rule.mainClock.advanceTimeByFrame()
        // Consume the pasted "hi" bytes, flush mainHandler so scheduleEnter() arms the 300ms timer, then cover.
        assertEquals('h'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))
        assertEquals('i'.code, mac.attachInput.poll(3, TimeUnit.SECONDS))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        s.pages.setHidden(panePageId, false)
        rule.mainClock.advanceTimeBy(500)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertNull("delayed Return must be dropped when terminal becomes covered", mac.attachInput.poll(250, TimeUnit.MILLISECONDS))

        // 6. Queued user Return behind a busy writer is dropped if coverage transitions before dequeue, while VT replies still drain.
        s.pages.setHidden(panePageId, true)
        rule.waitForIdle()
        assertFalse(ctrl.inputCovered)
        val typed = java.util.concurrent.CopyOnWriteArrayList<String>()
        ctrl.onTyped = { typed += String(it, Charsets.UTF_8) }
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        ctrl.enqueueWriterBarrier {
            entered.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        ctrl.write("\r".toByteArray(), 0, 1)
        // Coverage toggles while Return sits in the writer queue: coverGen invalidates the queued write even if uncovered again.
        ctrl.inputCovered = true
        ctrl.inputCovered = false
        val vtReply = "\u001b[1;1R"
        ctrl.writeReply(vtReply.toByteArray(), 0, vtReply.length)
        release.countDown()
        val drained = StringBuilder()
        val vtEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < vtEnd && drained.length < vtReply.length) {
            mac.attachInput.poll(100, TimeUnit.MILLISECONDS)?.let { drained.append(it.toChar()) }
        }
        assertEquals(vtReply, drained.toString())
        assertTrue("discarded user write must not fire onTyped: $typed", typed.isEmpty())
    }

    @Test
    @Config(qualifiers = "en", sdk = [35])
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun discardedComposeSendAndInsertPreserveDraftAndKeepBracketedPasteAtomic() {
        val catalogPane = CatalogPane(pane, "agterm-11111111111111111111111111111111", CatalogEndpoint("/z", "/Users/me/zmx"))
        val ctrl = PaneController(::connect, catalogPane, agent = false, redrawDelayMs = 50, backoffMs = { 50 })
        val s = PresentStream(::connect, "S", pane, backoffMs = { 50 })
        val drafts = dev.agdroid.core.ComposeDrafts()
        controller = ctrl
        stream = s

        var recomposeTick by mutableStateOf(0)
        ComposePrefs.setSends(ctx, true)
        rule.setContent {
            recomposeTick // read so toggling ComposePrefs.setSends recomposes TerminalScreen without disposing ctrl/stream
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalScreen("term", ctrl, stream = s, drafts = drafts, draftPane = pane, draftSession = "S")
            }
        }

        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline &&
            !(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        ) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        assertTrue(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
        mac.attachInput.clear()

        // Enable DECSET 2004 bracketed paste mode and synchronize with a DSR reply so we know emulator processed it.
        mac.attachOut!!("\u001b[?2004h\u001b[6n")
        val dsr = StringBuilder()
        val bpEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < bpEnd && !dsr.endsWith("R")) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            mac.attachInput.poll(50, TimeUnit.MILLISECONDS)?.let { dsr.append(it.toChar()) }
            rule.waitForIdle()
        }
        assertTrue("expected DSR after DECSET 2004, got '$dsr'", dsr.endsWith("R"))
        mac.attachInput.clear()

        fun verifyDiscardedSubmit(draftText: String) {
            // Hold writer, submit from Compose, cover terminal, release + drain with VT reply.
            val entered = java.util.concurrent.CountDownLatch(1)
            val release = java.util.concurrent.CountDownLatch(1)
            ctrl.enqueueWriterBarrier {
                entered.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))

            rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
            if (drafts.text(pane).isNullOrEmpty()) {
                rule.onNodeWithTag("compose-field").performTextInput(draftText)
            }
            rule.onNodeWithTag("compose-send").performClick()
            rule.waitForIdle()

            // Cover terminal before the queued bracketed paste dequeues.
            openPage(panePageId, identity = "a.example", source = """{"url":{"_0":"https://a.example/"}}""", paneField = ""","pane":"$pane"""")
            waitTag("pane-page")
            rule.waitForIdle()
            assertTrue(ctrl.inputCovered)

            val vtReply = "\u001b[1;1R"
            ctrl.writeReply(vtReply.toByteArray(), 0, vtReply.length)
            release.countDown()

            val drained = StringBuilder()
            val vtEnd = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < vtEnd && drained.length < vtReply.length) {
                mac.attachInput.poll(100, TimeUnit.MILLISECONDS)?.let { drained.append(it.toChar()) }
            }
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.waitForIdle()

            // 0 user bytes (no split \033[200~ opener, no body, no Return), only VT reply drained.
            assertEquals(vtReply, drained.toString())
            assertNull(mac.attachInput.poll(350, TimeUnit.MILLISECONDS))
            // Draft is preserved and recoverable after closing the page.
            assertEquals(draftText, drafts.text(pane))
            rule.onNodeWithTag("page-close").performClick()
            waitGone("pane-page")
            rule.waitForIdle()
        }

        // 1. Discarded Send preserves draft and emits 0 bytes / 0 delayed Return.
        verifyDiscardedSubmit("deploy")

        // 2. Discarded Insert (composeSends = false) also preserves draft and emits 0 bytes.
        ComposePrefs.setSends(ctx, false)
        recomposeTick++
        rule.waitForIdle()
        verifyDiscardedSubmit("deploy")

        // 3. When uncovered, submitting in bracketed paste mode writes ONE complete framed payload \033[200~deploy\033[201~:
        // flip ctrl.inputCovered = true on the FIRST accepted write so 3 separate writes would drop body & closer.
        val writtenChunks = java.util.concurrent.CopyOnWriteArrayList<String>()
        val typedDone = java.util.concurrent.CountDownLatch(1)
        ctrl.onTyped = { bytes ->
            writtenChunks += String(bytes, Charsets.UTF_8)
            ctrl.inputCovered = true
            typedDone.countDown()
        }
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        rule.onNodeWithTag("compose-field").assertTextEquals("deploy")
        rule.onNodeWithTag("compose-send").performClick()
        val expectedFrame = "\u001b[200~deploy\u001b[201~"
        val received = StringBuilder()
        val frameEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < frameEnd && received.length < expectedFrame.length) {
            mac.attachInput.poll(100, TimeUnit.MILLISECONDS)?.let { received.append(it.toChar()) }
        }
        val writerDrained = java.util.concurrent.CountDownLatch(1)
        ctrl.enqueueWriterBarrier { writerDrained.countDown() }
        assertTrue(typedDone.await(5, TimeUnit.SECONDS))
        assertTrue(writerDrained.await(5, TimeUnit.SECONDS))
        assertEquals(expectedFrame, received.toString())
        assertEquals(listOf(expectedFrame), writtenChunks.toList())
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.waitForIdle()
        assertTrue(drafts.text(pane).isNullOrEmpty())
        ComposePrefs.setSends(ctx, true)
    }

    @Test
    @Config(qualifiers = "en", sdk = [35])
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun composeSendLockPreventsSecondPasteSharingPendingReturn() {
        val catalogPane = CatalogPane(pane, "agterm-11111111111111111111111111111111", CatalogEndpoint("/z", "/Users/me/zmx"))
        val ctrl = PaneController(::connect, catalogPane, agent = false, redrawDelayMs = 50, backoffMs = { 50 })
        val s = PresentStream(::connect, "S", pane, backoffMs = { 50 })
        val drafts = dev.agdroid.core.ComposeDrafts()
        controller = ctrl
        stream = s
        ComposePrefs.setSends(ctx, true)

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalScreen("term", ctrl, stream = s, drafts = drafts, draftPane = pane, draftSession = "S")
            }
        }

        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline &&
            !(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        ) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        assertTrue(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
        mac.attachInput.clear()

        fun readExact(expected: String) {
            val got = StringBuilder()
            val end = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < end && got.length < expected.length) {
                mac.attachInput.poll(100, TimeUnit.MILLISECONDS)?.let { got.append(it.toChar()) }
            }
            assertEquals(expected, got.toString())
        }

        fun pumpFrame() {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.mainClock.advanceTimeByFrame()
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }

        // Freeze Compose clock so A's 300ms Return timer stays pending after A's paste is acknowledged.
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("first")
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("compose-send").performClick()
        pumpFrame()
        readExact("first")
        val ackEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < ackEnd && !drafts.text(pane).isNullOrEmpty()) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        pumpFrame()
        assertTrue(drafts.text(pane).isNullOrEmpty())

        // Reopen Compose before GAP_MS and type B: Send stays locked while A's Return is pending.
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        pumpFrame()
        rule.onNodeWithTag("compose-field").assert(
            androidx.compose.ui.test.SemanticsMatcher.expectValue(
                androidx.compose.ui.semantics.SemanticsProperties.EditableText,
                androidx.compose.ui.text.AnnotatedString(""),
            )
        )
        rule.onNodeWithTag("compose-field").performTextInput("second")
        pumpFrame()
        rule.onNodeWithTag("compose-send").assertIsNotEnabled()
        assertNull("B must not be written while A's Return is pending", mac.attachInput.poll(150, TimeUnit.MILLISECONDS))

        // Advance past GAP_MS: A's Return fires alone, Send unlocks, and B remains intact for a separate submission.
        rule.mainClock.advanceTimeBy(400)
        pumpFrame()
        readExact("\r")
        pumpFrame()
        assertEquals("second", drafts.text(pane))
        rule.onNodeWithTag("compose-send").assertIsEnabled().performClick()
        pumpFrame()
        readExact("second")
        val ackBEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < ackBEnd && !drafts.text(pane).isNullOrEmpty()) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        pumpFrame()
        rule.mainClock.advanceTimeBy(400)
        pumpFrame()
        readExact("\r")
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertTrue(drafts.text(pane).isNullOrEmpty())
    }

    @Test
    @Config(qualifiers = "en", sdk = [35])
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun lateWriteCompletionAfterCoverUncoverDoesNotRearmReturn() {
        val catalogPane = CatalogPane(pane, "agterm-11111111111111111111111111111111", CatalogEndpoint("/z", "/Users/me/zmx"))
        val ctrl = PaneController(::connect, catalogPane, agent = false, redrawDelayMs = 50, backoffMs = { 50 })
        val s = PresentStream(::connect, "S", pane, backoffMs = { 50 })
        val drafts = dev.agdroid.core.ComposeDrafts()
        controller = ctrl
        stream = s
        ComposePrefs.setSends(ctx, true)

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalScreen("term", ctrl, stream = s, drafts = drafts, draftPane = pane, draftSession = "S")
            }
        }

        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline &&
            !(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        ) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        assertTrue(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
        mac.attachInput.clear()

        // Hold onTyped AFTER flush so writeWithResult's completion runs after a cover -> uncover transition.
        val typedEntered = java.util.concurrent.CountDownLatch(1)
        val releaseTyped = java.util.concurrent.CountDownLatch(1)
        val intercepted = java.util.concurrent.atomic.AtomicBoolean(false)
        ctrl.onTyped = {
            if (intercepted.compareAndSet(false, true)) {
                typedEntered.countDown()
                assertTrue(releaseTyped.await(5, TimeUnit.SECONDS))
            }
        }

        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("alpha")
        rule.onNodeWithTag("compose-send").performClick()
        assertTrue(typedEntered.await(5, TimeUnit.SECONDS))

        // Paste bytes already flushed to the Mac; verify editor stays closed while pastePending is true.
        val pasted = StringBuilder()
        val pEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < pEnd && pasted.length < 5) {
            mac.attachInput.poll(100, TimeUnit.MILLISECONDS)?.let { pasted.append(it.toChar()) }
        }
        assertEquals("alpha", pasted.toString())
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        rule.onAllNodes(hasTestTag("compose-panel")).assertCountEquals(0)

        // Cover then uncover while write completion is still held (no Return timer exists yet).
        openPage(panePageId, identity = "a.example", source = """{"url":{"_0":"https://a.example/"}}""", paneField = ""","pane":"$pane"""")
        waitTag("pane-page")
        rule.waitForIdle()
        assertTrue(ctrl.inputCovered)
        rule.onNodeWithTag("page-close").performClick()
        waitGone("pane-page")
        rule.waitForIdle()
        assertFalse(ctrl.inputCovered)

        // Release late completion, advance past GAP_MS, and drain writer with a VT reply: expect NO Return.
        releaseTyped.countDown()
        val settleEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < settleEnd && !drafts.text(pane).isNullOrEmpty()) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        assertTrue("delivered paste must clear its draft", drafts.text(pane).isNullOrEmpty())
        rule.mainClock.advanceTimeBy(500)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.waitForIdle()

        val vtReply = "\u001b[1;1R"
        ctrl.writeReply(vtReply.toByteArray(), 0, vtReply.length)
        val drained = StringBuilder()
        val vtEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < vtEnd && drained.length < vtReply.length) {
            mac.attachInput.poll(100, TimeUnit.MILLISECONDS)?.let { drained.append(it.toChar()) }
        }
        assertEquals("expected only VT reply and no stale Return", vtReply, drained.toString())
        assertNull(mac.attachInput.poll(200, TimeUnit.MILLISECONDS))

        // Compose is unlocked after settlement and can reopen cleanly.
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        rule.onNodeWithTag("compose-panel").assertExists()
    }

    @Test fun sharedDraftRevisionProtectsNewerDraftAcrossPaneRecreation() {
        val drafts = dev.agdroid.core.ComposeDrafts()
        val oldState = ComposeState(drafts = drafts, pane = pane, session = "S")
        oldState.text = "old draft"
        val submittedRevision = oldState.currentRevision()

        // Case 1: Recreated ComposeState copies the draft before oldState's ack and makes NO edits.
        val uneditedRecreated = ComposeState(drafts = drafts, pane = pane, session = "S")
        assertEquals("old draft", uneditedRecreated.text)
        oldState.clearSubmitted("old draft", submittedRevision)
        assertNull(drafts.text(pane))
        uneditedRecreated.syncWithDrafts()
        assertEquals("", uneditedRecreated.text)

        // Case 2: Recreated ComposeState edits the draft before oldState's late ack arrives.
        val oldState2 = ComposeState(drafts = drafts, pane = pane, session = "S")
        oldState2.text = "old draft"
        val submittedRevision2 = oldState2.currentRevision()
        val recreatedState = ComposeState(drafts = drafts, pane = pane, session = "S")
        assertEquals("old draft", recreatedState.text)
        recreatedState.text = "newer draft"

        // Late acknowledgement from oldState2 must NOT erase the newer shared draft.
        oldState2.clearSubmitted("old draft", submittedRevision2)
        assertEquals("newer draft", drafts.text(pane))
        recreatedState.syncWithDrafts()
        assertEquals("newer draft", recreatedState.text)

        // Even if the user retyped the exact same string in the new state, revision differs so it stays protected.
        recreatedState.text = "old draft"
        oldState2.clearSubmitted("old draft", submittedRevision2)
        assertEquals("old draft", drafts.text(pane))
        recreatedState.syncWithDrafts()
        assertEquals("old draft", recreatedState.text)
    }

    @Test
    @Config(qualifiers = "en", sdk = [35])
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun higherGenerationLeaderRegainInvalidatesPendingReturnAndUnlocksSend() {
        val catalogPane = CatalogPane(pane, "agterm-11111111111111111111111111111111", CatalogEndpoint("/z", "/Users/me/zmx"))
        val ctrl = PaneController(::connect, catalogPane, agent = false, redrawDelayMs = 50, backoffMs = { 50 })
        val s = PresentStream(::connect, "S", pane, backoffMs = { 50 })
        val drafts = dev.agdroid.core.ComposeDrafts()
        controller = ctrl
        stream = s
        ComposePrefs.setSends(ctx, true)

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalScreen("term", ctrl, stream = s, drafts = drafts, draftPane = pane, draftSession = "S")
            }
        }

        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline &&
            !(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        ) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        assertTrue(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
        mac.attachInput.clear()
        val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(mac.attaches.last())!!.groupValues[1]

        fun readExact(expected: String) {
            val got = StringBuilder()
            val end = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < end && got.length < expected.length) {
                mac.attachInput.poll(100, TimeUnit.MILLISECONDS)?.let { got.append(it.toChar()) }
            }
            assertEquals(expected, got.toString())
        }

        fun pumpFrame() {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.mainClock.advanceTimeByFrame()
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }

        // Identical duplicate LEADER report must NOT bump sessionEpoch.
        val epochBefore = ctrl.sessionEpoch.value
        ctrl.onRoleReport("$nonce:leader:1")
        assertEquals(epochBefore, ctrl.sessionEpoch.value)

        // Freeze Compose clock, submit A, and wait for paste delivery + draft clear so Return is pending.
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("first")
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("compose-send").performClick()
        pumpFrame()
        readExact("first")
        val ackEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < ackEnd && !drafts.text(pane).isNullOrEmpty()) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue(drafts.text(pane).isNullOrEmpty())

        // Inject a higher-generation LEADER report for the same nonce (same attach, Phase stays Live).
        // Drain only the Android looper while waiting so Compose virtual time cannot consume GAP_MS.
        mac.attachOut?.invoke("\u001b]2;zmx-role;$nonce:leader:2\u001b\\")
        val epochEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < epochEnd && ctrl.sessionEpoch.value == epochBefore) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue("higher-gen LEADER must advance sessionEpoch", ctrl.sessionEpoch.value > epochBefore)
        assertEquals(PaneController.Phase.Live, ctrl.state.value)

        // Advance past GAP_MS deliberately and drain writer with a VT reply: expect NO Return.
        rule.mainClock.advanceTimeBy(400)
        pumpFrame()
        val vtReply = "\u001b[1;1R"
        ctrl.writeReply(vtReply.toByteArray(), 0, vtReply.length)
        readExact(vtReply)
        assertNull("stale Return must not cross higher-gen LEADER regain", mac.attachInput.poll(150, TimeUnit.MILLISECONDS))

        // Send lock is released and a fresh submission succeeds with its own Return.
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        pumpFrame()
        rule.onNodeWithTag("compose-field").performTextInput("fresh")
        pumpFrame()
        rule.onNodeWithTag("compose-send").assertIsEnabled().performClick()
        pumpFrame()
        readExact("fresh")
        val ackFresh = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < ackFresh && !drafts.text(pane).isNullOrEmpty()) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        pumpFrame()
        rule.mainClock.advanceTimeBy(400)
        pumpFrame()
        readExact("\r")
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertTrue(drafts.text(pane).isNullOrEmpty())
    }

    @Test
    @Config(qualifiers = "en", sdk = [35])
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun lateEpochRecompositionDoesNotCancelFreshReturnArmedInNewEpoch() {
        val catalogPane = CatalogPane(pane, "agterm-11111111111111111111111111111111", CatalogEndpoint("/z", "/Users/me/zmx"))
        val ctrl = PaneController(::connect, catalogPane, agent = false, redrawDelayMs = 50, backoffMs = { 50 })
        val s = PresentStream(::connect, "S", pane, backoffMs = { 50 })
        val drafts = dev.agdroid.core.ComposeDrafts()
        controller = ctrl
        stream = s
        ComposePrefs.setSends(ctx, true)

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalScreen("term", ctrl, stream = s, drafts = drafts, draftPane = pane, draftSession = "S")
            }
        }

        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline &&
            !(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        ) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            rule.waitForIdle()
            Thread.sleep(20)
        }
        assertTrue(ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk && s.link.value == PresentStream.Link.LIVE)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
        mac.attachInput.clear()
        val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(mac.attaches.last())!!.groupValues[1]

        fun readExact(expected: String) {
            val got = StringBuilder()
            val end = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < end && got.length < expected.length) {
                mac.attachInput.poll(100, TimeUnit.MILLISECONDS)?.let { got.append(it.toChar()) }
            }
            assertEquals(expected, got.toString())
        }

        // Prepare draft with Compose open, then freeze Compose frames so UI has not observed leader N+1 yet.
        rule.onNodeWithContentDescription(ctx.getString(R.string.key_compose)).performClick()
        rule.onNodeWithTag("compose-field").performTextInput("next-term")
        rule.waitForIdle()
        val epochBefore = ctrl.sessionEpoch.value
        rule.mainClock.autoAdvance = false

        // Controller accepts leader N+1 while Compose frames stay frozen (no recomposition yet).
        mac.attachOut?.invoke("\u001b]2;zmx-role;$nonce:leader:2\u001b\\")
        val epochEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < epochEnd && ctrl.sessionEpoch.value == epochBefore) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue(ctrl.sessionEpoch.value > epochBefore)

        // Submit and process the N+1 acknowledgement BEFORE the first Compose recomposition runs LaunchedEffect.
        rule.onNodeWithTag("compose-send").performClick()
        readExact("next-term")
        val ackEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < ackEnd && !drafts.text(pane).isNullOrEmpty()) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        assertTrue(drafts.text(pane).isNullOrEmpty())

        // Now run the deferred Compose frame (observing sessionEpoch N+1) and advance past GAP_MS: expect one Return.
        rule.mainClock.advanceTimeByFrame()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        rule.mainClock.advanceTimeBy(400)
        rule.mainClock.advanceTimeByFrame()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        readExact("\r")
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
    }

    @Test fun eofRetiresActiveSessionBeforeExitWaitWithoutInvalidatingReplacementAttach() {
        val catalogPane = CatalogPane(pane, "agterm-11111111111111111111111111111111", CatalogEndpoint("/z", "/Users/me/zmx"))
        val ctrl = PaneController(::connect, catalogPane, agent = false, redrawDelayMs = 50, backoffMs = { 50 })
        controller = ctrl
        val roleRe = Regex("\u001b\\]2;zmx-role;([^\u001b]+)\u001b\\\\")
        val sink = object : com.termux.terminal.RemotePty.Sink {
            override fun onBytes(data: ByteArray, length: Int) {
                roleRe.findAll(String(data, 0, length, Charsets.UTF_8)).forEach { ctrl.onRoleReport(it.groupValues[1]) }
            }
            override fun onExit(code: Int) {}
        }
        ctrl.start(80, 24, sink)

        fun awaitLiveAttach(expectedCount: Int) {
            val end = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < end &&
                !(mac.attaches.size >= expectedCount && ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk)
            ) {
                Thread.sleep(20)
            }
            assertTrue(mac.attaches.size >= expectedCount && ctrl.state.value == PaneController.Phase.Live && ctrl.presenceOk)
        }

        awaitLiveAttach(1)
        mac.attachInput.clear()

        // Hold attach 1's EOF cleanup right before retireSession(s1) while takeBack() brings up attach 2.
        val oldExitEntered = java.util.concurrent.CountDownLatch(1)
        val releaseOldExit = java.util.concurrent.CountDownLatch(1)
        val oldRetired = java.util.concurrent.CountDownLatch(1)
        val secondRetired = java.util.concurrent.CountDownLatch(1)
        ctrl.onBeforeRetireSession = { serial ->
            if (serial == 1) {
                oldExitEntered.countDown()
                assertTrue(releaseOldExit.await(5, TimeUnit.SECONDS))
            }
        }
        ctrl.onAfterRetireSession = { serial ->
            if (serial == 1) oldRetired.countDown()
            if (serial > 1) secondRetired.countDown()
        }

        val epoch1 = ctrl.sessionEpoch.value
        ctrl.takeBack()
        assertTrue(oldExitEntered.await(5, TimeUnit.SECONDS))
        val replaceEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < replaceEnd &&
            !(mac.attaches.size >= 2 && ctrl.state.value == PaneController.Phase.Live && ctrl.sessionEpoch.value > epoch1)
        ) {
            Thread.sleep(20)
        }
        assertTrue(mac.attaches.size >= 2 && ctrl.state.value == PaneController.Phase.Live && ctrl.sessionEpoch.value > epoch1)
        mac.attachInput.clear()

        // Arm a write token on attach 2, then let old attach 1 run its late EOF retireSession(s1).
        val res2 = java.util.concurrent.atomic.AtomicReference<PaneController.WriteResult>()
        val got2 = java.util.concurrent.CountDownLatch(1)
        ctrl.writeWithResult("hi".toByteArray()) { res2.set(it); got2.countDown() }
        assertTrue(got2.await(5, TimeUnit.SECONDS))
        val token2 = requireNotNull(res2.get().followUp)
        val hiBuf = StringBuilder()
        val hiEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < hiEnd && hiBuf.length < 2) {
            mac.attachInput.poll(100, TimeUnit.MILLISECONDS)?.let { hiBuf.append(it.toChar()) }
        }
        assertEquals("hi", hiBuf.toString())

        releaseOldExit.countDown()
        assertTrue(oldRetired.await(5, TimeUnit.SECONDS))

        // Late cleanup of attach 1 must NOT invalidate attach 2's pending Return.
        assertTrue(ctrl.canFollowUp(token2))
        ctrl.writeFollowUp("\r".toByteArray(), token2)
        assertEquals('\r'.code, mac.attachInput.poll(5, TimeUnit.SECONDS))

        // Now send stdout EOF on active attach 2 WITHOUT exit status (so EXIT_STATUS waits up to 1s):
        // retireSession(s2) must immediately invalidate token2 BEFORE the wait finishes.
        val res3 = java.util.concurrent.atomic.AtomicReference<PaneController.WriteResult>()
        val got3 = java.util.concurrent.CountDownLatch(1)
        ctrl.writeWithResult("ok".toByteArray()) { res3.set(it); got3.countDown() }
        assertTrue(got3.await(5, TimeUnit.SECONDS))
        val token3 = requireNotNull(res3.get().followUp)
        val okBuf = StringBuilder()
        val okEnd = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < okEnd && okBuf.length < 2) {
            mac.attachInput.poll(100, TimeUnit.MILLISECONDS)?.let { okBuf.append(it.toChar()) }
        }
        assertEquals("ok", okBuf.toString())

        mac.attachEof?.invoke()
        assertTrue(secondRetired.await(500, TimeUnit.MILLISECONDS))
        assertFalse("active attach must retire before EXIT_STATUS wait", ctrl.canFollowUp(token3))
        ctrl.writeFollowUp("\r".toByteArray(), token3)
        val drained = java.util.concurrent.CountDownLatch(1)
        ctrl.enqueueWriterBarrier { drained.countDown() }
        assertTrue(drained.await(5, TimeUnit.SECONDS))
        assertNull("retired attach must not receive follow-up Return", mac.attachInput.poll(150, TimeUnit.MILLISECONDS))
    }

    @Test fun confinedPageBlocksSameHostDifferentPortAndSuppressesJsDialogs() {
        val s = startStream()
        var root: View? = null
        rule.setContent {
            root = LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) { Box(Modifier.fillMaxSize()) { PaneOverlay(s.pages) } }
        }

        send(
            "page.request",
            """"page":{"page":"$panePageId","offer":9,"token":"T","identity":"http://127.0.0.1:4000","javascript":true,"navigation":true,"browse":false,"pane":"$pane","source":{"url":{"_0":"http://127.0.0.1:4000/a"}}}""",
        )
        waitTag("pane-page")
        val web = webViews(root!!.rootView).single()

        // Same scheme + host + effective port is allowed in-place.
        rule.runOnIdle {
            assertFalse(shadowOf(web).webViewClient.shouldOverrideUrlLoading(web, fakeNavRequest("http://127.0.0.1:4000/b")))
        }
        // Same host with different port is refused and triggers external-browser prompt.
        rule.runOnIdle {
            assertTrue(shadowOf(web).webViewClient.shouldOverrideUrlLoading(web, fakeNavRequest("http://127.0.0.1:4001/evil")))
        }
        rule.waitForIdle()
        rule.onNodeWithText(ctx.getString(R.string.page_open_browser)).assertExists()
        rule.onNodeWithText(ctx.getString(android.R.string.cancel)).performClick()
        rule.waitForIdle()

        // Same host with different scheme is also refused.
        rule.runOnIdle {
            assertTrue(shadowOf(web).webViewClient.shouldOverrideUrlLoading(web, fakeNavRequest("https://127.0.0.1:4000/tls")))
        }
        rule.waitForIdle()
        rule.onNodeWithText(ctx.getString(R.string.page_open_browser)).assertExists()

        // Native JS dialogs are suppressed (handled = true) without presenting modal windows.
        val chrome = shadowOf(web).webChromeClient
        assertTrue(chrome.onJsAlert(web, "http://127.0.0.1:4000/a", "hi", null))
        assertTrue(chrome.onJsConfirm(web, "http://127.0.0.1:4000/a", "ok?", null))
        assertTrue(chrome.onJsPrompt(web, "http://127.0.0.1:4000/a", "name?", "", null))
        assertTrue(chrome.onJsBeforeUnload(web, "http://127.0.0.1:4000/a", "leave?", null))
    }

    @Test fun failedLinkShowsLocalizedErrorAndToolbarReloadRetries() {
        val s = startStream()
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        try {
            val url = "http://localhost:${server.localPort}/dev"
            assertTrue(s.pages.openLink(url))
            s.pages.takeDown()
            s.pages.startForward = { _, _ -> null }
            s.pages.reopenLink()

            rule.setContent {
                MaterialTheme(colorScheme = darkColorScheme()) { Box(Modifier.fillMaxSize()) { PaneOverlay(s.pages) } }
            }
            waitTag("page-error")
            rule.onNodeWithText(ctx.getString(R.string.link_no_forward)).assertExists()

            // Clicking PageBar's Reload icon button invokes retryLink and recovers.
            s.pages.startForward = dev.agdroid.ssh.PhoneForward::start
            rule.onNodeWithContentDescription(ctx.getString(R.string.page_reload)).performClick()
            waitGone("page-error")
            assertTrue(s.pages.shown.value.single().forward != null)
        } finally {
            server.close()
        }
    }
}
