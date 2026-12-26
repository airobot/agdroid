package dev.agdroid.ui

import androidx.compose.ui.Modifier

import androidx.compose.foundation.layout.fillMaxSize

import androidx.compose.ui.test.getBoundsInRoot

import androidx.compose.foundation.clickable
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.down
import androidx.compose.ui.test.up
import dev.agdroid.core.PasteOutcome
import org.junit.Assert.assertFalse
import org.robolectric.annotation.Config
import dev.agdroid.core.UiText
import dev.agdroid.R
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assert
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.ssh.PaneController
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ru") // тексты проверяем по-русски; английский — в LocalizationTest
class TerminalChromeTest {
    @get:Rule val rule = createComposeRule()

    private val keys = mutableListOf<TerminalKey>()
    private var takes = 0
    private var ctrlTaps = 0
    private val composed = mutableListOf<Pair<String, Boolean>>()

    private fun show(phase: PaneController.Phase, ctrl: Boolean = false) {
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", phase, ctrl, onTakeBack = { takes++ }, onKey = { keys += it }, onCtrl = { ctrlTaps++ },
                    onCompose = { t, send -> composed += t to send; PasteOutcome.SENT }) { Box(it.testTag("term")) }
            }
        }
    }

    @Test fun liveHasNoBannerAndKeysWork() {
        show(PaneController.Phase.Live)
        rule.onNodeWithText("Забрать").assertDoesNotExist()
        rule.onNodeWithText("Esc").performClick()
        rule.onNodeWithText("Tab").performClick()
        rule.onNodeWithText("Ctrl").performClick()
        assertEquals(listOf(TerminalKey.ESC, TerminalKey.TAB), keys)
        assertEquals(1, ctrlTaps)
    }

    // сменился размер — agy и подобные печатают весь разговор заново
    @Test fun theOpeningProgressLeavesTheTerminalItsSize() {
        var phase by mutableStateOf<PaneController.Phase>(PaneController.Phase.Opening)
        val heights = mutableSetOf<Int>()
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", phase, false, onTakeBack = {}, onKey = {}, onCtrl = {}) {
                    Box(it.onSizeChanged { size -> heights += size.height })
                }
            }
        }
        rule.onNodeWithTag("phase-progress").assertExists()
        phase = PaneController.Phase.Live
        rule.onNodeWithTag("phase-progress").assertDoesNotExist()
        assertEquals(1, heights.size)
    }

    @Test fun takenBackOffersTakeBack() {
        show(PaneController.Phase.TakenBack)
        rule.onNodeWithText("Сессию ведёт мак: смотрите, печатать нельзя").assertExists()
        rule.onNodeWithText("Забрать").performClick()
        assertEquals(1, takes)
    }

    @Test fun phasesHaveReadableText() {
        assertEquals(UiText.of(R.string.phase_opening), phaseLabel(PaneController.Phase.Opening))
        assertEquals(UiText.of(R.string.phase_reconnecting, UiText.of(R.string.link_dropped)), phaseLabel(PaneController.Phase.Reconnecting(UiText.of(R.string.link_dropped))))
        assertEquals(UiText.of(R.string.session_gone), phaseLabel(PaneController.Phase.Gone(UiText.of(R.string.session_gone))))
        assertEquals(null, phaseLabel(PaneController.Phase.Live))
    }

    @Test fun failedOffersRetry() {
        show(PaneController.Phase.Failed(UiText.of(R.string.open_timeout)))
        rule.onNodeWithText("Не получилось: Сессия не открылась вовремя").assertExists()
        rule.onNodeWithText("Забрать").assertDoesNotExist()
        rule.onNodeWithText("Повторить").performClick()
        assertEquals(1, takes)
    }

    @Test fun composeSendsOrInsertsAndKeysWaitWhileOpen() {
        var sends by mutableStateOf(true)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", PaneController.Phase.Live, false, onTakeBack = {}, onKey = { keys += it }, onCtrl = {},
                    onCompose = { t, send -> composed += t to send; PasteOutcome.SENT }, composeSends = sends) { Box(it.testTag("term")) }
            }
        }
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithText("Отправить").assertIsNotEnabled() // пустой текст не уходит
        // пока панель открыта, клавиши под ней спрятаны и не печатают
        rule.onNodeWithText("Esc").assertDoesNotExist()
        rule.onNodeWithTag("compose-field").performTextInput("да")
        rule.onNodeWithText("Отправить").performClick()
        sends = false
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").performTextInput("привет, Claude")
        rule.onNodeWithText("Вставить").performClick()
        assertEquals(listOf("да" to true, "привет, Claude" to false), composed)
        assertEquals(emptyList<TerminalKey>(), keys)
    }

    // набранное для Claude не теряется: ни системным «Назад», ни страницей поверх, ни концом сессии — тогда его можно скопировать
    @Test fun aDraftOutlivesBackAPageAndTheSessionEnding() {
        val compose = ComposeState()
        var phase by mutableStateOf<PaneController.Phase>(PaneController.Phase.Live)
        var covered by mutableStateOf(false)
        var back: androidx.activity.OnBackPressedDispatcher? = null
        rule.setContent {
            back = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", phase, false, onTakeBack = {}, onKey = { keys += it }, onCtrl = {},
                    onCompose = { t, send -> composed += t to send; PasteOutcome.SENT }, compose = compose, covered = covered) { Box(it.testTag("term")) }
            }
        }
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").performTextInput("миграцию не катим")
        rule.runOnUiThread { back!!.onBackPressed() }
        rule.onNodeWithTag("compose-field").assertDoesNotExist()
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").assertTextEquals("миграцию не катим")
        covered = true
        rule.onNodeWithTag("compose-field").assertDoesNotExist()
        covered = false
        phase = PaneController.Phase.Gone(UiText.of(R.string.session_gone))
        rule.onNodeWithTag("copy-draft").performClick()
        val clip = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            .getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()
        assertEquals("миграцию не катим", clip)
        assertEquals(emptyList<Pair<String, Boolean>>(), composed)
        assertEquals(emptyList<TerminalKey>(), keys)
    }

    // ушли из сессии и вернулись — набранное на месте, а «Отмена» с текстом не стирает его без вопроса (iOS #1332)
    @Test fun aDraftOutlivesLeavingTheSessionAndCancelAsksBeforeErasingIt() {
        val drafts = dev.agdroid.core.ComposeDrafts()
        var screen by mutableStateOf(1)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                // новый экран той же панели: состояние «Текста» создаётся заново, как после возврата из списка
                androidx.compose.runtime.key(screen) {
                    val compose = androidx.compose.runtime.remember { ComposeState(drafts = drafts, pane = "P", session = "S") }
                    TerminalChrome("agdroid-test", PaneController.Phase.Live, false, onTakeBack = {}, onKey = { keys += it }, onCtrl = {},
                        onCompose = { t, send -> composed += t to send; PasteOutcome.SENT }, compose = compose) { Box(it.testTag("term")) }
                }
            }
        }
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").performTextInput("миграцию не катим")
        rule.onNodeWithText("Отмена").performClick()
        rule.onNodeWithTag("draft-keep").performClick()
        rule.onNodeWithTag("compose-field").assertDoesNotExist()
        screen = 2
        rule.onNodeWithTag("draft-dot", useUnmergedTree = true).assertExists()
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").assertTextEquals("миграцию не катим")
        rule.onNodeWithText("Отмена").performClick()
        rule.onNodeWithTag("draft-delete").performClick()
        screen = 3
        rule.onNodeWithTag("draft-dot", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").assert(androidx.compose.ui.test.SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
        assertEquals(emptyList<Pair<String, Boolean>>(), composed)
        assertEquals(emptyList<TerminalKey>(), keys)
    }

    // прокрутили страницу вниз: она занимает экран поверх панелей, а терминал под ней не меняет размер — иначе мак
    // перестроил бы свою панель под чужой размер
    @Test fun anExpandedPageCoversTheBarsWithoutResizingTheTerminal() {
        var expand by mutableStateOf(false)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", PaneController.Phase.Live, false, onTakeBack = {}, onKey = {}, onCtrl = {}, onBack = {},
                    covered = true, expandOverlay = expand, overlay = { Box(Modifier.fillMaxSize().testTag("page")) }) { Box(it.testTag("term")) }
            }
        }
        val term = rule.onNodeWithTag("term").getBoundsInRoot()
        val page = rule.onNodeWithTag("page").getBoundsInRoot()
        assertEquals(term, page)
        expand = true
        rule.waitForIdle()
        assertEquals(term, rule.onNodeWithTag("term").getBoundsInRoot())
        val open = rule.onNodeWithTag("page").getBoundsInRoot()
        val back = rule.onNodeWithContentDescription("Назад").getBoundsInRoot()
        assertTrue("$open covers $back", open.top <= back.top && open.bottom > term.bottom)
        expand = false
        rule.waitForIdle()
        assertEquals(term, rule.onNodeWithTag("page").getBoundsInRoot())
    }

    // Яндекс Клавиатура досылает подчёркнутое слово уже после «Отправить»: отправленное не возвращается черновиком
    @Test fun aWordTheKeyboardCommitsAfterSendDoesNotComeBackAsADraft() {
        val compose = ComposeState()
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", PaneController.Phase.Live, false, onTakeBack = {}, onKey = { keys += it }, onCtrl = {},
                    onCompose = { t, send -> composed += t to send; PasteOutcome.SENT }, compose = compose) { Box(it.testTag("term")) }
            }
        }
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").performTextInput("миграцию не")
        rule.mainClock.autoAdvance = false
        rule.onNodeWithTag("compose-send").performClick()
        // поле ещё не ушло с экрана, а клавиатура уже дописывает слово
        rule.onNodeWithTag("compose-field").performTextInput(" катим")
        rule.mainClock.autoAdvance = true
        rule.onNodeWithTag("compose-field").assertDoesNotExist()
        assertEquals(listOf("миграцию не" to true), composed)
        assertEquals("", compose.text)
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").assert(androidx.compose.ui.test.SemanticsMatcher.expectValue(
            androidx.compose.ui.semantics.SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
    }

    @Test fun arrowsAreTappable() {
        show(PaneController.Phase.Live)
        rule.onNodeWithContentDescription("Вверх").performClick()
        rule.waitForIdle()
        assertEquals(TerminalKey.UP, keys.firstOrNull())
    }

    @Test fun keyRowSendsKeys() {
        show(PaneController.Phase.Live)
        rule.onNodeWithText("^C").performClick()
        rule.onNodeWithText("⇧Tab").performClick()
        rule.onNodeWithContentDescription("Enter").performClick()
        assertEquals(listOf(TerminalKey.CTRL_C, TerminalKey.SHIFT_TAB, TerminalKey.ENTER), keys)
    }

    @Test fun subtitleShowsHostAndPhase() {
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", PaneController.Phase.TakenBack, false, onTakeBack = {}, onKey = {}, onCtrl = {}, subtitle = "mac") { Box(it) }
            }
        }
        rule.onNodeWithText("ведёт мак").assertExists()
    }

    @Test fun arrowsFormInvertedT() {
        show(PaneController.Phase.Live)
        val up = rule.onNodeWithContentDescription("Вверх").fetchSemanticsNode().boundsInRoot
        val down = rule.onNodeWithContentDescription("Вниз").fetchSemanticsNode().boundsInRoot
        val left = rule.onNodeWithContentDescription("Влево").fetchSemanticsNode().boundsInRoot
        val right = rule.onNodeWithContentDescription("Вправо").fetchSemanticsNode().boundsInRoot
        // ↑ ровно над ↓, ← и → в одной строке с ↓ по бокам
        assertEquals(up.center.x, down.center.x, 1f)
        assertTrue(up.bottom <= down.top)
        assertEquals(left.center.y, down.center.y, 1f)
        assertEquals(right.center.y, down.center.y, 1f)
        assertTrue(left.right <= down.left && down.right <= right.left)
    }

    @Test fun refusedComposePreservesDraftAndShowsReasonUntilEdited() {
        val compose = ComposeState()
        var outcome by mutableStateOf(PasteOutcome.REFUSED)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", PaneController.Phase.Live, false, onTakeBack = {}, onKey = {}, onCtrl = {},
                    onCompose = { t, send -> composed += t to send; outcome }, compose = compose) { Box(it.testTag("term")) }
            }
        }
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").performTextInput("строка 1\nстрока 2")
        rule.onNodeWithTag("compose-send").performClick()
        // черновик не стёрся, панель открыта, показана причина отказа
        rule.onNodeWithTag("compose-panel").assertExists()
        rule.onNodeWithTag("compose-reason").assertExists()
        assertEquals("строка 1\nстрока 2", compose.text)
        // правка текста снимает предупреждение
        rule.onNodeWithTag("compose-field").performTextInput("!")
        rule.onNodeWithTag("compose-reason").assertDoesNotExist()
    }

    @Test fun composeLocksDuringReturnGapAndClosesWhenSettled() {
        val compose = ComposeState()
        var sending by mutableStateOf(false)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", PaneController.Phase.Live, false, onTakeBack = {}, onKey = {}, onCtrl = {},
                    sending = sending,
                    onCompose = { t, send ->
                        composed += t to send
                        sending = true
                        PasteOutcome.SENT
                    },
                    compose = compose) { Box(it.testTag("term")) }
            }
        }
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").performTextInput("ls")
        rule.onNodeWithTag("compose-send").performClick()
        // пока ждём Enter, кнопки заблокированы и повторное нажатие не отправляет дважды
        rule.onNodeWithTag("compose-panel").assertExists()
        rule.onNodeWithTag("compose-send").assertIsNotEnabled()
        rule.onNodeWithTag("compose-cancel").assertIsNotEnabled()
        rule.onNodeWithTag("compose-send").performClick()
        assertEquals(listOf("ls" to true), composed)
        // Enter ушёл — панель закрылась и черновик очистился
        sending = false
        rule.onNodeWithTag("compose-panel").assertDoesNotExist()
        assertEquals("", compose.text)
    }

    @Test fun pasteRefusedShowsAlertDialog() {
        var refused by mutableStateOf(true)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", PaneController.Phase.Live, false, onTakeBack = {}, onKey = {}, onCtrl = {},
                    pasteRefused = refused, onDismissPasteRefused = { refused = false }) { Box(it.testTag("term")) }
            }
        }
        rule.onNodeWithTag("paste-refused-dialog").assertExists()
        rule.onNodeWithTag("paste-refused-ok").performClick()
        assertFalse(refused)
        rule.onNodeWithTag("paste-refused-dialog").assertDoesNotExist()
    }

    @Test fun keyBarDisablesTypingWhenNotLiveNoPresenceOrCoveredAndStopsRepeat() {
        var phase by mutableStateOf<PaneController.Phase>(PaneController.Phase.Live)
        var presenceOk by mutableStateOf(true)
        var covered by mutableStateOf(false)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", phase, false, onTakeBack = {}, onKey = { keys += it }, onCtrl = { ctrlTaps++ },
                    presenceOk = presenceOk, covered = covered) { Box(it.testTag("term")) }
            }
        }
        // удерживаем стрелку и теряем аренду — повтор сразу замолкает и не шлёт скрытых байтов
        rule.mainClock.autoAdvance = false
        rule.onNodeWithContentDescription("Вверх").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(520)
        val beforeDrop = keys.size
        assertTrue("expected repeat while open, got $beforeDrop", beforeDrop >= 2)
        presenceOk = false
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        assertEquals(beforeDrop, keys.size)
        rule.mainClock.advanceTimeBy(500)
        assertEquals(beforeDrop, keys.size)
        // даже если аренда вернулась, пока палец не подняли — повтор не продолжается
        presenceOk = true
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(500)
        assertEquals(beforeDrop, keys.size)
        rule.onNodeWithContentDescription("Вверх").performTouchInput { up() }
        rule.mainClock.autoAdvance = true

        // без аренды клавиши ввода отключены, а «Текст» ещё открывается (с подсказкой о паузе)
        presenceOk = false
        rule.onNodeWithText("Esc").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Вставить").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Вверх").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Текст").assertIsEnabled()

        // под страницей или при TakenBack отключено всё, включая «Текст»
        presenceOk = true
        covered = true
        rule.onNodeWithText("Esc").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Текст").assertIsNotEnabled()

        covered = false
        phase = PaneController.Phase.TakenBack
        rule.onNodeWithText("Esc").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Текст").assertIsNotEnabled()
    }

    @Test fun composePanelSitsAboveHudOverlay() {
        var hudClicks = 0
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                TerminalChrome("agdroid-test", PaneController.Phase.Live, false, onTakeBack = {}, onKey = {}, onCtrl = {},
                    onCompose = { t, send -> composed += t to send; PasteOutcome.SENT },
                    overlay = { Box(Modifier.fillMaxSize().testTag("hud-overlay").clickable { hudClicks++ }) }) {
                    Box(it.testTag("term"))
                }
            }
        }
        rule.onNodeWithContentDescription("Текст").performClick()
        rule.onNodeWithTag("compose-field").performTextInput("над HUD")
        val sendRect = rule.onNodeWithTag("compose-send").fetchSemanticsNode().boundsInRoot
        val hudRect = rule.onNodeWithTag("hud-overlay").fetchSemanticsNode().boundsInRoot
        assertTrue("compose-send $sendRect must overlap hud $hudRect", sendRect.overlaps(hudRect))
        // физическое касание по координатам корня в области перекрытия: побеждает кнопка «Отправить», а не HUD
        rule.onRoot().performTouchInput { click(sendRect.center) }
        assertEquals(0, hudClicks)
        assertEquals(listOf("над HUD" to true), composed)
    }
}
