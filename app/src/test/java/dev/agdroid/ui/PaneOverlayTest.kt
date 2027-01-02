package dev.agdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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

    private var interactive by androidx.compose.runtime.mutableStateOf(true)

    private fun show(under: @androidx.compose.runtime.Composable () -> Unit = {}) {
        stream = PresentStream({ HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }, "S", pane, backoffMs = { 50 })
        stream.start()
        runBlocking { withTimeout(5000) { stream.link.first { it == PresentStream.Link.LIVE } } }
        stream.setLeading(true)
        mac.awaitPresent { it.contains("lead.report") && it.contains(pane) }
        rule.setContent { MaterialTheme(colorScheme = darkColorScheme()) { Box(Modifier.fillMaxSize()) { under(); PaneOverlay(stream.pages, interactive = interactive) }; AskDialog(stream) } }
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

    // касание чужой панели закрыло бы страницу на устройстве, которое её теперь ведёт
    @Test fun aPageOfAPaneAnotherDeviceTookIgnoresTouches() {
        show()
        openUrlPage()
        waitTag("pane-page")
        interactive = false
        val cross = rule.onNodeWithTag("page-close")
        cross.performTouchInput { click() }
        cross.performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) // так нажимает TalkBack
        rule.onNodeWithTag("pane-page").assertExists()
        interactive = true
        cross.performTouchInput { click() }
        waitGone("pane-page")
    }

    // страницы нет (WebView в Robolectric её не покажет), а проверку всё равно можно отменить — и не с первого раза, если есть заметки
    @Test fun theCrossOfAReviewCancelsItAndAsksFirst() {
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        mac.review = { requests += it; """{"done":{"revision":1}}""" }
        mac.pageTokens += "T"
        mac.pageFiles["state"] = "" to """{"draft":{"notes":[{"anchor":{},"text":"n"}],"replies":{},"revision":1},"fit":false,"lossy":false,"readable":true,"review":{"cards":[],"id":"R","kind":"document","path":"/p.txt","title":"plan"},"unsaved":false,"wholeFits":false}""".toByteArray()
        mac.pageFiles["text"] = "" to "one\n".toByteArray()
        mac.pageFiles["pictures"] = "" to """{"cards":{},"document":{}}""".toByteArray()
        show()
        send("page.request", """"page":{"page":"$pageId","offer":9,"token":"T","identity":"plan","javascript":false,"navigation":false,"pane":"$pane","source":{"review":{"id":"R","title":"plan","format":{"text":{"path":"/p.txt"}}}}}""")
        waitTag("review-error")
        rule.onNodeWithTag("page-close").performClick()
        rule.onNodeWithText("Удалить заметки (1)?").assertExists()
        assertTrue(requests.none { "cancel" in it })
        rule.onNodeWithTag("page-close").performClick()
        rule.waitUntil(5000) { """{"cancel":{}}""" in requests }
        send("page.close", """"page":{"page":"$pageId","reason":"closed"}""")
        waitGone("pane-page")
    }

    // быстрый набор обгоняет перерисовку: поле, сверяясь с прежним фильтром, теряло буквы
    @Test fun fastTypingInTheFilterLosesNoLetters() {
        // буква приходит между отрисовкой кадра и тем, что поле делает после неё
        var frame by androidx.compose.runtime.mutableIntStateOf(0)
        var afterFrame: () -> Unit = {}
        openFolder { androidx.compose.runtime.LaunchedEffect(frame) { afterFrame() } } // стоит раньше страницы, поэтому и выполнится раньше
        val field = rule.onNodeWithTag("files-filter")
        field.performTextInput("r")
        // как клавиатура: дописывает к тому, что в поле сейчас
        val type = field.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.InsertTextAtCursor].action!!
        var typed = 1
        afterFrame = { if (typed < 8) type(androidx.compose.ui.text.AnnotatedString("readme12"[typed++].toString())) }
        rule.mainClock.autoAdvance = false
        for (n in 1..7) { rule.runOnUiThread { frame++; androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications() }; rule.mainClock.advanceTimeUntil(1_000) { typed > n } }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        org.junit.Assert.assertEquals(8, typed)
        org.junit.Assert.assertEquals("readme12", field.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)
    }

    private fun openFolder(worktrees: String = "[]", under: @androidx.compose.runtime.Composable () -> Unit = {}) {
        var root = "/r"
        mac.pageTokens += "T"
        mac.folder = { r -> when {
            "\"open\"" in r && "\"list\"" !in r -> { if ("/w" in r) root = "/w"; """{"opened":{"_0":{"root":"$root","isGit":true,"worktrees":$worktrees,"start":{"place":{"open":[],"ignored":false}}}}}""" }
            "\"list\"" in r -> """{"listed":{"version":1,"listing":{"isGit":true,"branch":"main","entries":[{"path":"${if (root == "/w") "other" else "gone"}.txt","kind":"file","mark":"D","isIgnored":false}]}}}"""
            else -> """{"file":{"_0":{}}}"""
        } }
        show(under)
        send("page.request", """"page":{"page":"$pageId","offer":9,"token":"T","identity":"r","javascript":false,"navigation":false,"pane":"$pane","source":{"folder":{"root":"/r"}}}""")
        waitTag("file:gone.txt")
    }

    // «назад» из файла — к списку, а не к терминалу под страницей
    @Test fun backFromAFileOfTheFolderReturnsToTheList() {
        var under = 0
        lateinit var back: androidx.activity.OnBackPressedDispatcher
        openFolder {
            back = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            androidx.activity.compose.BackHandler { under++ }
        }
        rule.onNodeWithTag("file:gone.txt").performClick()
        waitTag("files-back")
        rule.runOnUiThread { back.onBackPressed() }
        waitGone("files-back")
        rule.onNodeWithTag("file:gone.txt").assertExists()
        org.junit.Assert.assertEquals(0, under)
    }

    // на планшете список остаётся рядом с открытым файлом: выбор другой рабочей копии при нём ничего не делал бы
    @Test @Config(qualifiers = "ru-w1280dp-h800dp") fun besideAnOpenFileAnotherWorktreeCanBeChosen() {
        val trees = """[{"branch":"main","isMain":true,"path":"/r"},{"branch":"feature","isMain":false,"path":"/w"}]"""
        openFolder(trees)
        rule.onNodeWithTag("file:gone.txt").performClick()
        waitGone("files-pick")
        rule.onNodeWithTag("file:gone.txt").assertExists()
        rule.onNodeWithTag("files-worktrees").performClick()
        rule.onNodeWithText("feature").performClick()
        waitTag("file:other.txt")
        waitTag("files-pick")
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

    // под скрытой страницей оказывалась вторая, а не терминал
    @Test fun oneTapShowsTheTerminalUnderTwoPages() {
        show()
        openUrlPage()
        send("page.request", """"page":{"page":"7AC1F12D-6865-4A48-9E7D-51A055FFBBC1","offer":10,"token":"U","identity":"example.org","javascript":false,"navigation":true,"source":{"url":{"_0":"https://example.org/"}}}""")
        rule.waitUntil(5000) { stream.pages.shown.value.size == 2 }
        rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Показать терминал"))[1].performClick()
        waitTag("page-show")
        assertTrue(stream.pages.shown.value.all { it.state.hidden })
    }

    // скрытая страница оставалась прозрачной поверх терминала и забирала его касания
    @Test fun aHiddenPageLetsTouchesThrough() {
        var taps = 0
        show { Box(Modifier.fillMaxSize().testTag("under").clickable { taps++ }) }
        openUrlPage()
        waitTag("pane-page")
        rule.onNodeWithContentDescription("Показать терминал").performClick()
        waitTag("page-show")
        rule.onRoot().performTouchInput { click(center) }
        rule.waitForIdle()
        assertTrue("нажатий: $taps", taps == 1)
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

    // подтверждённая, но не выполненная команда: на маке человек ждал бы обновлённую страницу
    @Test fun macReloadCommandsReachThePage() {
        lateinit var root: android.view.View
        show { root = androidx.compose.ui.platform.LocalView.current }
        openUrlPage()
        waitTag("pane-page")
        fun web(v: android.view.View = root.rootView): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { web(g.getChildAt(it)) } }
        rule.waitForIdle()
        val page = org.robolectric.Shadows.shadowOf(web()!!)
        assertTrue(page.lastLoadedUrl == "https://example.com/")
        rule.runOnUiThread { web()!!.loadUrl("about:blank") }
        listOf("reloadCurrent", "reloadOriginal").forEachIndexed { i, action ->
            send("page.command", """"page":{"page":"$pageId","seq":${i + 1},"action":"$action"}""")
            rule.waitUntil(5000) { stream.pages.shown.value.single().state.appliedSeq == i + 1 }
        }
        rule.waitUntil(5000) { rule.waitForIdle(); page.lastLoadedUrl == "https://example.com/" }
        assertTrue(page.reloadInvocations == 1)
    }
}
