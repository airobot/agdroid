package dev.agdroid.ui

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.CatalogEndpoint
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.CatalogStatus
import dev.agdroid.core.PaneSides
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ru")
class PaneSwitcherTest {
    @get:Rule val rule = createComposeRule()

    private val end = CatalogEndpoint("/zmx", "/tmp")
    private fun session(axis: String? = null, heldRight: Boolean = false, statusPane: String? = null) = CatalogSession(
        id = "s", name = "split", axis = axis, status = statusPane?.let { CatalogStatus("needsInput", it) },
        panes = listOf(CatalogPane("A", "a", end), CatalogPane("B", "b", end, held = heldRight)))

    @Test fun labelsFollowAxisStopAndQuestion() {
        assertEquals(listOf(PaneSides.Side.LEFT, PaneSides.Side.RIGHT), PaneSides.labels(session()).map { it.side })
        assertEquals(listOf(PaneSides.Side.TOP, PaneSides.Side.BOTTOM), PaneSides.labels(session("horizontal")).map { it.side })
        assertEquals(listOf(false, true), PaneSides.labels(session(heldRight = true)).map { it.stopped })
        assertEquals(listOf(false, true), PaneSides.labels(session(statusPane = "b")).map { it.asking })
    }

    @Test fun switchesToTheOtherHalf() {
        var picked: String? = null
        rule.setContent { PaneSwitcher(session(statusPane = "B"), shown = "A") { picked = it } }
        rule.onNodeWithTag("pane-switch:0").assertIsSelected()
        rule.onNodeWithText("Правая ◆").performClick()
        assertEquals("B", picked)
    }

    @Test fun stoppedHalfIsDisabled() {
        rule.setContent { PaneSwitcher(session("horizontal", heldRight = true), shown = "A") {} }
        rule.onNodeWithText("Нижняя · остановлена").assertIsNotEnabled()
    }
}
