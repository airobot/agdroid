package dev.agdroid.ui

import org.robolectric.annotation.Config
import dev.agdroid.core.UiText
import dev.agdroid.R
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.longClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.CatalogSnapshot
import dev.agdroid.core.CatalogStatus
import dev.agdroid.core.CatalogWorkspace
import dev.agdroid.core.SessionRow
import dev.agdroid.ssh.CatalogStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ru") // тексты проверяем по-русски; английский — в LocalizationTest
class SessionsScreenTest {
    @get:Rule val rule = createComposeRule()

    private val pane = listOf(CatalogPane("P", "agterm-1"))
    private val blocked = CatalogSession("A", "Задачи", status = CatalogStatus("blocked"), panes = pane, context = "ждёт ответа")
    private val done = CatalogSession("B", "Релизы", status = CatalogStatus("completed"), panes = pane)
    private val held = CatalogSession("C", "Спит", panes = listOf(CatalogPane("Q", "agterm-2", held = true)))

    private fun show(state: CatalogStream.State, opened: MutableList<String> = mutableListOf(), retries: IntArray = IntArray(1)) {
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SessionsScreen("mac", state, onOpen = { opened += it.session.id }, onRetry = { retries[0]++ }, onForget = {})
            }
        }
    }

    // системный розовый от красного на строке не отличить: по каждому каналу они расходились не больше чем на 37
    @Test fun aPinkWorkspaceIsNotMistakenForARedOne() {
        val pink = tintColor("pink")!!; val red = tintColor("red")!!
        assertTrue(maxOf(kotlin.math.abs(pink.green - red.green), kotlin.math.abs(pink.blue - red.blue)) > 0.3f)
    }

    @Test fun showsSectionsStatusesAndOpens() {
        val opened = mutableListOf<String>()
        show(CatalogStream.State(CatalogStream.Status.Live, listOf(
            SessionRow.Header("", SessionRow.Kind.NEEDS_YOU), SessionRow.Item(blocked, "QA", "W", 0),
            SessionRow.Header("Релизы"), SessionRow.Item(done, "Релизы", "W", 0), SessionRow.Item(held, "Релизы", "W", 0),
        ), fresh = true), opened)
        rule.onNodeWithText("ЖДУТ ВАС").assertExists()
        rule.onNodeWithText("ждёт").assertExists()
        rule.onNodeWithText("готово").assertExists()
        rule.onNodeWithText("ждёт ответа").assertExists()
        rule.onNodeWithTag("session:A").performClick()
        assertEquals(listOf("A"), opened)
        // без запущенной панели строка бледная, но нажимается: экран хоста скажет, почему она не открылась
        rule.onNodeWithTag("session:C").performClick()
        assertEquals(listOf("A", "C"), opened)
    }

    @Test fun theOtherSizeOpensFromTheRowMenuOnlyForALiveTerminalInAFreshList() {
        val other = mutableListOf<String>()
        val rows = listOf(SessionRow.Header("Релизы"), SessionRow.Item(done, "Релизы", "W", 0))
        var fresh by androidx.compose.runtime.mutableStateOf(true)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SessionsScreen("mac", CatalogStream.State(CatalogStream.Status.Live, rows, fresh = fresh), onOpen = {}, onRetry = {}, onForget = {},
                    otherSize = R.string.open_host_size_once, onOpenOtherSize = { other += it.session.id })
            }
        }
        rule.onNodeWithTag("session:B").performTouchInput { longClick() }
        rule.onNodeWithText("Открыть в текущем размере").performClick()
        assertEquals(listOf("B"), other)
        // каталог переподключается: строку видно, но действовать по ней нельзя (iOS `stale`)
        fresh = false
        rule.waitForIdle()
        rule.onNodeWithTag("session:B").performTouchInput { longClick() }
        rule.onNodeWithTag("row-other-size").assertDoesNotExist()
    }

    // истёкшую строку info мак очищает сам, а из устаревшего каталога очистка не дойдёт: тогда строку не показываем
    @Test fun theInfoLineHidesWhileTheListIsOutOfDate() {
        val info = done.copy(info = dev.agdroid.core.CatalogInfo("деплой идёт"))
        val rows = listOf(SessionRow.Header("Релизы"), SessionRow.Item(info, "Релизы", "W", 0))
        var fresh by androidx.compose.runtime.mutableStateOf(true)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SessionsScreen("mac", CatalogStream.State(CatalogStream.Status.Live, rows, fresh = fresh), onOpen = {}, onRetry = {}, onForget = {})
            }
        }
        rule.onNodeWithTag("info:B", useUnmergedTree = true).assertExists()
        fresh = false
        rule.onNodeWithTag("info:B", useUnmergedTree = true).assertDoesNotExist()
    }

    // свёрнутый док панелей не захватывает страницу; развёрнутый — страницу показанной вкладки, а меню заголовка
    // закрывает на маке именно ту панель, что показана (`--page`), а не ту, что мак мог поставить взамен
    @Test fun aFoldedPanelDockClaimsNothingAndItsMenuActsOnTheShownPanel() {
        fun snap(page: String) = dev.agdroid.core.CatalogSnapshot("e", 1, panel = dev.agdroid.core.CatalogPanel(page, "Деплои", 200))
        val windows = listOf(dev.agdroid.core.MacFeed.Window("WIN-1", "Работа") to snap("P-1"), dev.agdroid.core.MacFeed.Window("WIN-2", "Дом") to snap("P-2"))
        val claimed = mutableListOf<String>()
        val commands = mutableListOf<Pair<String, String>>()
        SessionsShown.setSidebarPanels(androidx.test.core.app.ApplicationProvider.getApplicationContext(), true)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SessionsScreen("mac", CatalogStream.State(CatalogStream.Status.Live, listOf(SessionRow.Header("Релизы"), SessionRow.Item(done, "Релизы", "WIN-1", 0)),
                    fresh = true, windows = windows), onOpen = {}, onRetry = {}, onForget = {},
                    panelLink = { tab -> claimed += tab.panel.page; dev.agdroid.ssh.PageLink({ error("offline") }, tab.window) },
                    onPanelCommand = { verb, tab -> commands += verb to "${tab.window}/${tab.panel.page}" })
            }
        }
        rule.onNodeWithTag("panel-dock").assertExists()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), claimed)
        rule.onNodeWithTag("panel-fold").performClick()
        rule.waitForIdle()
        assertEquals(listOf("P-1"), claimed)
        rule.onNodeWithText("Дом").performClick()
        rule.waitForIdle()
        assertEquals(listOf("P-1", "P-2"), claimed)
        rule.onNodeWithTag("panel-menu").performClick()
        rule.onNodeWithTag("panel-close").performClick()
        assertEquals(listOf("close" to "WIN-2/P-2"), commands)
    }

    // пока панели не включены в Настройках, под списком их нет и страницу с мака никто не просит (iOS 78c157cf)
    @Test fun panelsStayAwayUntilTurnedOnInSettings() {
        val snap = dev.agdroid.core.CatalogSnapshot("e", 1, panel = dev.agdroid.core.CatalogPanel("P-1", "Деплои", 200))
        val claimed = mutableListOf<String>()
        var settings by androidx.compose.runtime.mutableStateOf(false)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                if (settings) SettingsScreen(onBack = {})
                else SessionsScreen("mac", CatalogStream.State(CatalogStream.Status.Live, listOf(SessionRow.Header("Релизы"), SessionRow.Item(done, "Релизы", "WIN-1", 0)),
                    fresh = true, windows = listOf(dev.agdroid.core.MacFeed.Window("WIN-1", "Работа") to snap)), onOpen = {}, onRetry = {}, onForget = {},
                    panelLink = { tab -> claimed += tab.panel.page; dev.agdroid.ssh.PageLink({ error("offline") }, tab.window) },
                    initialPanelFolded = false)
            }
        }
        rule.onNodeWithTag("panel-dock").assertDoesNotExist()
        assertEquals(emptyList<String>(), claimed)
        settings = true
        rule.onNodeWithTag("sidebar-panels").performScrollTo().performClick()
        settings = false
        rule.onNodeWithTag("panel-dock").assertExists()
        rule.waitForIdle()
        assertEquals(listOf("P-1"), claimed)
    }

    @Test fun retryingShowsReasonAndButton() {
        val retries = IntArray(1)
        show(CatalogStream.State(CatalogStream.Status.Retrying(UiText.raw("timeout"))), retries = retries)
        rule.onNodeWithText("Нет связи: timeout. Сессии на маке работают, повторю сам.").assertExists()
        rule.onNodeWithText("Повторить").performClick()
        assertEquals(1, retries[0])
    }

    @Test fun refusedShowsReason() {
        show(CatalogStream.State(CatalogStream.Status.Refused(UiText.of(R.string.agterm_update))))
        rule.onNodeWithText("Обновите agterm на маке, чтобы видеть сессии").assertExists()
    }

    @Test fun emptyMac() {
        show(CatalogStream.State(CatalogStream.Status.Live, emptyList(), fresh = true))
        rule.onNodeWithText("На маке нет открытых сессий").assertExists()
    }

    @Test fun connectingHasNoRetryButton() {
        show(CatalogStream.State())
        rule.onNodeWithText("Подключаюсь…").assertExists()
        rule.onNodeWithText("Повторить").assertDoesNotExist()
    }

    @Test fun searchAndFold() {
        val rows = listOf(
            SessionRow.Header("Релизы"), SessionRow.Item(done, "Релизы", "W", 0),
            SessionRow.Header("QA"), SessionRow.Item(blocked, "QA", "W", 0),
        )
        // поиск по контексту: «ждёт ответа» есть только у «Задачи»
        assertEquals(listOf<SessionRow>(SessionRow.Header("QA"), rows[3]), visibleRows(rows, "ответа", emptySet()))
        // свёрнутая папка остаётся заголовком без сессий
        assertEquals(listOf(rows[0], rows[2], rows[3]), visibleRows(rows, "", setOf("Релизы")))
        // при поиске папки не сворачиваются
        assertEquals(listOf(rows[0], rows[1]), visibleRows(rows, "Рел", setOf("Релизы")))
    }

    // свёрнутое окно прячет свои папки, но не свою сессию в «Ждут вас»
    @Test fun foldedWindowKeepsNeedsYou() {
        val waiting = SessionRow.Item(blocked, "QA", "W2", 0)
        val rows = listOf(
            SessionRow.Header("", SessionRow.Kind.NEEDS_YOU), waiting,
            SessionRow.Header("one", SessionRow.Kind.WINDOW, key = "W1"), SessionRow.Header("Релизы"), SessionRow.Item(done, "Релизы", "W1", 0),
            SessionRow.Header("two", SessionRow.Kind.WINDOW, key = "W2"), SessionRow.Header("QA"), waiting,
        )
        assertEquals(listOf(rows[0], rows[1], rows[2], rows[3], rows[4], rows[5]), visibleRows(rows, "", setOf(windowFold("W2"))))
    }

    @Test fun homeFolderIsNotShown() {
        assertEquals(null, folderOf("/Users/me"))
        assertEquals("agterm-android", folderOf("/Users/me/Documents/Projects/agterm-android"))
        assertEquals("tmp", folderOf("/tmp"))
    }

    @Test fun foldingHidesSessions() {
        show(CatalogStream.State(CatalogStream.Status.Live, listOf(SessionRow.Header("Релизы"), SessionRow.Item(done, "Релизы", "W", 0)), fresh = true))
        rule.onNodeWithTag("session:B").assertExists()
        rule.onNodeWithTag("workspace:Релизы").performClick()
        rule.onNodeWithTag("session:B").assertDoesNotExist()
    }

    @Test fun recentFilterKeepsBusyAndRecentlyChanged() {
        val now = 1_000_000.0
        val idleOld = SessionRow.Item(CatalogSession("D", "Старая", status = CatalogStatus("idle"), statusSince = now - 3600, panes = pane), "QA", "W", 0)
        val idleNew = SessionRow.Item(CatalogSession("E", "Свежая", status = CatalogStatus("idle"), statusSince = now - 60, panes = pane), "QA", "W", 0)
        val busy = SessionRow.Item(CatalogSession("F", "Работает", status = CatalogStatus("active"), statusSince = now - 7200, panes = pane), "QA", "W", 0)
        val plain = SessionRow.Item(CatalogSession("G", "Шелл", panes = pane), "QA", "W", 0)
        val rows = listOf(SessionRow.Header("QA"), idleOld, idleNew, busy, plain)
        // за 5 минут: свежая и занятая; старая и шелл без статуса уходят
        assertEquals(listOf(rows[0], idleNew, busy), visibleRows(rows, "", emptySet(), cutoff = now - 300))
        // фильтр раскрывает свёрнутую папку, как поиск
        assertEquals(listOf(rows[0], idleNew, busy), visibleRows(rows, "", setOf("QA"), cutoff = now - 300))
        assertEquals(rows, visibleRows(rows, "", emptySet(), cutoff = null))
    }

    @Test fun flaggedKeepsNeedsYouWholeAndListsFlaggedCompanionsApart() {
        val parent = CatalogSession("P1", "Сервер", panes = pane)
        val companion = CatalogSession("C1", "логи", parent = "P1", flagged = true, panes = pane)
        val rows = listOf(
            SessionRow.Header("", SessionRow.Kind.NEEDS_YOU), SessionRow.Item(blocked, "QA", "W", 0),
            SessionRow.Header("QA"), SessionRow.Item(parent, "QA", "W", 0), SessionRow.Item(companion, "QA", "W", 1, companionOf = "Сервер"),
            SessionRow.Item(blocked, "QA", "W", 0),
        )
        // вопрос в «Ждут вас» не прячется фильтром; в папке — только отмеченный компаньон, отдельно и с именем родителя
        assertEquals(listOf(rows[0], rows[1], rows[2], SessionRow.Item(companion, "QA", "W", 0, parentName = "Сервер", companionOf = "Сервер")),
            visibleRows(rows, "", emptySet(), flagged = true))
    }

    // с настройкой «Ждут вас» сужается до отмеченных, но ждущая сессия не пропадает молча: фильтр считает скрытые
    @Test fun onlyFlaggedInNeedsYouHidesTheOthersAndCountsThem() {
        val flaggedBlocked = blocked.copy(id = "B2", name = "релиз", flagged = true)
        val rows = listOf(
            SessionRow.Header("", SessionRow.Kind.NEEDS_YOU), SessionRow.Item(blocked, "QA", "W", 0), SessionRow.Item(flaggedBlocked, "QA", "W", 0),
            SessionRow.Header("QA"), SessionRow.Item(blocked, "QA", "W", 0), SessionRow.Item(flaggedBlocked, "QA", "W", 0),
        )
        assertEquals(listOf(rows[0], rows[2], rows[3], rows[5]), visibleRows(rows, "", emptySet(), flagged = true, flaggedNeedsYou = true))
        assertEquals(1, hiddenFromNeedsYou(rows))
        // без фильтра по флагу настройка ничего не прячет
        assertEquals(rows, visibleRows(rows, "", emptySet(), flagged = false, flaggedNeedsYou = true))
    }

    @Test fun groupsAreRunsOfSessions() {
        val rows = listOf(SessionRow.Header("A"), SessionRow.Item(done, "A", "W", 0), SessionRow.Item(held, "A", "W", 0),
            SessionRow.Header("B"), SessionRow.Item(blocked, "B", "W", 0))
        assertEquals(listOf(0 to 1, 0 to 2, 1 to 2, 0 to 1, 0 to 1), groupPositions(rows))
    }

    @Test fun filterMenuNarrowsList() {
        show(CatalogStream.State(CatalogStream.Status.Live, listOf(
            SessionRow.Header("Релизы"), SessionRow.Item(done, "Релизы", "W", 0),
            SessionRow.Item(CatalogSession("H", "Тихая", status = CatalogStatus("idle"), statusSince = 1.0, panes = pane), "Релизы", "W", 0),
        ), fresh = true))
        rule.onNodeWithTag("session:H").assertExists()
        rule.onNodeWithTag("filter").performClick()
        rule.onNodeWithText("Заняты или менялись за 15 минут").performClick()
        rule.onNodeWithTag("session:B").assertExists()
        rule.onNodeWithTag("session:H").assertDoesNotExist()
    }

    // корневая сессия со статусом blocked попадает и в «Ждут вас», и в дерево без заголовка папки:
    // ключи LazyColumn, карточки-группы и поиск обязаны различать разделы, иначе список падает с duplicate key
    @Test fun blockedRootSessionRendersWithoutDuplicateKeys() {
        val snap = CatalogSnapshot("e", 1, "CAT-1", workspaces = listOf(
            CatalogWorkspace("ROOT", "", root = true, sessions = listOf(blocked, done)),
        ))
        val rows = dev.agdroid.core.SessionList.build(listOf(dev.agdroid.core.MacFeed.Window("", "") to snap))
        assertEquals(listOf(0 to 1, 0 to 1, 0 to 2, 1 to 2), groupPositions(rows))
        assertEquals(1, hiddenFromNeedsYou(rows))
        // поиск по обычной корневой сессии не приклеивает к ней заголовок «Ждут вас»
        val filtered = visibleRows(rows, "Релизы", emptySet())
        assertEquals(listOf(rows[3]), filtered)
        show(CatalogStream.State(CatalogStream.Status.Live, rows, fresh = true,
            windows = listOf(dev.agdroid.core.MacFeed.Window("", "") to snap), hostKind = "server"))
        assertEquals(2, rule.onAllNodes(androidx.compose.ui.test.hasTestTag("session:A")).fetchSemanticsNodes().size)
        rule.onNodeWithTag("session:B").assertExists()
    }
}
