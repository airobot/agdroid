package dev.agdroid.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.ssh.FakeMac
import dev.agdroid.ssh.HostCheck
import dev.agdroid.ssh.HostConnection
import dev.agdroid.ssh.PresentStream
import dev.agdroid.ssh.ecKeyPair
import dev.agdroid.ssh.ecOpenSsh
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Страницы поверх терминала и карточка вопроса против FakeMac (WebView в Robolectric не рисует: проверяем обвязку). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ru")
class PaneOverlayTest {
    @get:Rule val rule = createComposeRule()
    private val mac = FakeMac()
    private val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
    private val pane = "11111111-1111-1111-1111-111111111111"
    private val pageId = "6AC1F12D-6865-4A48-9E7D-51A055FFBBC1"
    private lateinit var stream: PresentStream
    private var rev = 10

    @After fun tearDown() { stream.close(); Thread.sleep(200); mac.close() }

    private fun send(kind: String, body: String) { mac.presentOut!!("""{"gen":7,"kind":"$kind","rev":${rev++},$body}""") }

    private fun show() {
        stream = PresentStream({ HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }, "S", pane, backoffMs = { 50 })
        stream.start()
        runBlocking { withTimeout(5000) { stream.link.first { it == PresentStream.Link.LIVE } } }
        stream.setLeading(true)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
        rule.setContent { MaterialTheme(colorScheme = darkColorScheme()) { Box(Modifier.fillMaxSize()) { PaneOverlay(stream.pages) }; AskDialog(stream) } }
    }

    private fun waitTag(tag: String) = rule.waitUntil(5000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
    private fun waitGone(tag: String) = rule.waitUntil(5000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty() }

    private fun openUrlPage(nav: Boolean = true) =
        send("page.request", """"page":{"page":"$pageId","offer":9,"token":"T","identity":"example.com","javascript":false,"navigation":$nav,"pane":"$pane","source":{"url":{"_0":"https://example.com/"}}}""")

    @Test fun pageOpensOverTerminalWithBarAndClosesByCross() {
        show()
        openUrlPage()
        waitTag("pane-page")
        rule.onNodeWithTag("page-bar").assertExists()
        rule.onNodeWithText("example.com").assertExists() // заголовка ещё нет — имя страницы
        rule.onNodeWithContentDescription("Назад").assertExists() // навигация есть у URL-страницы с navigation
        rule.onNodeWithContentDescription("Закрыть страницу").performClick()
        waitGone("pane-page")
        mac.awaitPresent { it.contains("page.closed") && !it.contains("reason") }
    }

    @Test fun noNavigationButtonsWithoutNavigation() {
        show()
        openUrlPage(nav = false)
        waitTag("pane-page")
        assertTrue(rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Назад")).fetchSemanticsNodes().isEmpty())
    }

    @Test fun hideByUserShowsChipAndChipBringsPageBack() {
        show()
        openUrlPage()
        waitTag("pane-page")
        rule.onNodeWithContentDescription("Показать терминал").performClick()
        waitTag("page-show")
        mac.awaitPresent { it.contains("page.state") && it.contains("\"hidden\":true") }
        rule.onNodeWithTag("page-show").performClick()
        waitGone("page-show")
        mac.awaitPresent { it.contains("page.state") && it.contains("\"hidden\":false") }
    }

    @Test fun macHideCommandIsAppliedAndAcknowledged() {
        show()
        openUrlPage()
        waitTag("pane-page")
        send("page.command", """"page":{"page":"$pageId","seq":5,"action":"hide"}""")
        waitTag("page-show")
        mac.awaitPresent { it.contains("page.state") && it.contains("\"appliedSeq\":5") && it.contains("\"hidden\":true") }
        send("page.command", """"page":{"page":"$pageId","seq":6,"action":"show"}""")
        waitGone("page-show")
        mac.awaitPresent { it.contains("\"appliedSeq\":6") && it.contains("\"hidden\":false") }
    }

    @Test fun macCloseRemovesPage() {
        show()
        openUrlPage()
        waitTag("pane-page")
        send("page.close", """"page":{"page":"$pageId","reason":"closed"}""")
        waitGone("pane-page")
    }

    @Test fun askCardAnswersWithButtonAndDestructiveIsShown() {
        show()
        send("ask.request", """"ask":{"id":"A","owner":7,"offer":2,"title":"Удалить ветку?","message":"Локально","buttons":[{"id":"keep","label":"Оставить"},{"id":"del","label":"Удалить"}],"defaultID":"keep","destructiveID":"del","pane":"$pane"}""")
        waitTag("ask")
        rule.onNodeWithText("Удалить ветку?").assertExists()
        rule.onNodeWithText("Локально").assertExists()
        rule.onNodeWithTag("ask:del").performClick()
        mac.awaitPresent { it == """{"gen":7,"kind":"ask.resolve","rev":0,"ask":{"button":"del","id":"A","offer":2,"owner":7}}""" }
        waitTag("ask-sent") // «Ответ отправлен», пока мак не снимет вопрос
        rule.onNodeWithText("Ответ отправлен").assertExists()
        send("ask.dismiss", """"ask":{"id":"A","owner":7}""")
        waitGone("ask")
    }

    @Test fun inputAskSendsTypedTextAndCancelIsEscape() {
        show()
        send("ask.request", """"ask":{"id":"I","owner":7,"title":"Имя ветки?","buttons":[{"id":"cancel","label":"Отмена"},{"id":"ok","label":"OK"}],"cancelID":"cancel","defaultID":"ok","input":{"mode":"line","value":"","placeholder":"feature/…"}}""")
        waitTag("ask")
        rule.onNodeWithTag("ask-input").performTextInput("feature/x")
        rule.onNodeWithTag("ask:ok").performClick()
        mac.awaitPresent { it == """{"gen":7,"kind":"ask.resolve","rev":0,"ask":{"button":"ok","id":"I","owner":7,"text":"feature/x"}}""" }
        send("ask.request", """"ask":{"id":"J","owner":7,"title":"Ещё?","buttons":[{"id":"cancel","label":"Отмена"},{"id":"ok","label":"OK"}],"cancelID":"cancel","input":{"mode":"line","value":""}}""")
        rule.waitUntil(5000) { rule.onAllNodes(androidx.compose.ui.test.hasText("Ещё?")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("ask:cancel").performClick()
        mac.awaitPresent { it == """{"gen":7,"kind":"ask.resolve","rev":0,"ask":{"id":"J","owner":7}}""" }
    }

    @Test fun choiceAskWithOtherRow() {
        show()
        send("ask.request", """"ask":{"id":"K","owner":7,"offer":4,"title":"Какую базу?","message":"Claude Code · 1 of 2","buttons":[{"id":"agent","label":"In Claude"},{"id":"next","label":"Next"}],"cancelID":"agent","defaultID":"next","choices":{"checked":[],"choices":[{"id":"0","label":"Postgres","subtitle":"Relational"},{"id":"1","label":"SQLite"}],"multiple":false,"other":"Other"}}""")
        waitTag("ask")
        rule.onNodeWithText("Relational").assertExists()
        rule.onNodeWithTag("ask-choice:1").performClick()
        rule.onNodeWithTag("ask-other").performTextInput("MySQL") // свой ответ забирает выбор у радио
        rule.onNodeWithTag("ask:next").performClick()
        mac.awaitPresent { it == """{"gen":7,"kind":"ask.resolve","rev":0,"ask":{"button":"next","id":"K","offer":4,"owner":7,"selected":[],"text":"MySQL"}}""" }
    }

    @Test fun invalidAnswerKeepsButtonDisabled() {
        show()
        send("ask.request", """"ask":{"id":"L","owner":7,"title":"Строка?","buttons":[{"id":"ok","label":"OK"}],"input":{"mode":"line","value":"a\nb"}}""")
        waitTag("ask")
        rule.onNodeWithTag("ask:ok").assertIsNotEnabled() // перевод строки в однострочном поле мак не примет
    }

    @Test fun askCardExpiresWithoutAnswer() {
        show()
        send("ask.request", """"ask":{"id":"B","owner":7,"title":"Быстро?","buttons":[{"id":"y","label":"Да"}],"remaining":0.3}""")
        waitTag("ask")
        rule.mainClock.advanceTimeBy(1000)
        waitGone("ask")
    }

    @Test fun pendingExternalPromptDismissesOnHostHidePageCoverAndAskAndWorksAfterReshow() {
        stream = PresentStream({ HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }, "S", pane, backoffMs = { 50 })
        stream.start()
        runBlocking { withTimeout(5000) { stream.link.first { it == PresentStream.Link.LIVE } } }
        stream.setLeading(true)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }

        var root: android.view.View? = null
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            val askShown = stream.ask.collectAsState().value != null
            MaterialTheme(colorScheme = darkColorScheme()) {
                Box(Modifier.fillMaxSize()) { PaneOverlay(stream.pages, askShown = askShown) }
                AskDialog(stream)
            }
        }
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val promptTitle = ctx.getString(dev.agdroid.R.string.page_open_browser)
        fun findWebViews(v: android.view.View): List<android.webkit.WebView> = (v as? android.webkit.WebView)?.let { listOf(it) }
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { findWebViews(g.getChildAt(it)) } } ?: emptyList()
        fun extReq(url: String) = object : android.webkit.WebResourceRequest {
            override fun getUrl() = android.net.Uri.parse(url)
            override fun isForMainFrame() = true
            override fun isRedirect() = false
            override fun hasGesture() = true
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }

        openUrlPage()
        waitTag("pane-page")
        val w = findWebViews(root!!.rootView).first()
        val shadow = org.robolectric.Shadows.shadowOf(w)

        // 1) Open prompt, then Mac hides the page -> prompt dismissed; Mac re-shows -> stale prompt stays gone, fresh tap works
        assertTrue(shadow.webViewClient.shouldOverrideUrlLoading(w, extReq("https://other.example/1")))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertExists()

        send("page.command", """"page":{"page":"$pageId","seq":11,"action":"hide"}""")
        waitTag("page-show")
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        send("page.command", """"page":{"page":"$pageId","seq":12,"action":"show"}""")
        waitGone("page-show")
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        assertTrue(shadow.webViewClient.shouldOverrideUrlLoading(w, extReq("https://other.example/2")))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertExists()

        // 2) Covering page arrives on top -> prompt on lower page dismissed; closing cover does not resurrect it
        val coverId = "7BD2F23E-6865-4A48-9E7D-51A055FFBBC2"
        send("page.request", """"page":{"page":"$coverId","offer":10,"token":"T2","identity":"cover.example","javascript":false,"navigation":false,"source":{"url":{"_0":"https://cover.example/"}}}""")
        rule.waitUntil(5000) { rule.onAllNodes(androidx.compose.ui.test.hasText(promptTitle)).fetchSemanticsNodes().isEmpty() }

        send("page.close", """"page":{"page":"$coverId","reason":"closed"}""")
        rule.waitUntil(5000) { rule.onAllNodes(hasTestTag("pane-page")).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        assertTrue(shadow.webViewClient.shouldOverrideUrlLoading(w, extReq("https://other.example/3")))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertExists()

        // 3) Ask card covers the page -> prompt dismissed; dismissing ask leaves it gone and allows fresh prompt
        send("ask.request", """"ask":{"id":"A1","owner":7,"offer":2,"title":"Confirm?","buttons":[{"id":"ok","label":"OK"}],"defaultID":"ok","pane":"$pane"}""")
        waitTag("ask")
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        send("ask.dismiss", """"ask":{"id":"A1","owner":7}""")
        waitGone("ask")
        rule.onNodeWithText(promptTitle).assertDoesNotExist()

        assertTrue(shadow.webViewClient.shouldOverrideUrlLoading(w, extReq("https://other.example/4")))
        rule.waitForIdle()
        rule.onNodeWithText(promptTitle).assertExists()
    }
}
