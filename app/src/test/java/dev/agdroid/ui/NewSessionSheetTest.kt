package dev.agdroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.CatalogSnapshot
import dev.agdroid.core.CatalogWorkspace
import dev.agdroid.core.MacFeed
import dev.agdroid.core.SessionAction
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** С несколькими окнами мака новая сессия и новая папка появляются в том окне, которое выбрал пользователь. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "ru")
class NewSessionSheetTest {
    @get:Rule val rule = createComposeRule()

    @Test fun aNewSessionAndANewFolderLandInTheChosenWindow() {
        val windows = listOf(
            MacFeed.Window("WIN-1", "Работа") to CatalogSnapshot("e", 1, "C1", listOf(CatalogWorkspace("WS-1", "api"))),
            MacFeed.Window("WIN-2", "Дом") to CatalogSnapshot("e", 1, "C2", listOf(CatalogWorkspace("WS-2", "notes"))),
        )
        val picked = mutableListOf<Pair<SessionAction, String>>()
        rule.setContent { MaterialTheme { NewSessionSheet(windows, emptyList(), loading = false, onPick = { a, w -> picked += a to w }, onDismiss = {}) } }

        rule.onNodeWithTag("new-session-workspace:notes").performClick()
        assertEquals(SessionAction.New("WS-2") to "WIN-2", picked.single())

        rule.onNode(hasText("Дом") and hasClickAction()).performScrollTo().performClick()
        rule.onNodeWithTag("new-session-workspace-name").performScrollTo().performTextInput("  docs  ")
        rule.onNodeWithTag("new-session").performScrollToNode(hasTestTag("new-session-create"))
        rule.onNodeWithTag("new-session-create").performClick()
        assertEquals(SessionAction.NewWorkspace("docs") to "WIN-2", picked.last())
    }
}
