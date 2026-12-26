package dev.agdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.Hud
import dev.agdroid.core.HudPosition
import dev.agdroid.core.HudSpec
import dev.agdroid.core.HudSpinner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** HUD мака лежит над терминалом, но не забирает его касания: по нему нажимают, чтобы открыть клавиатуру. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class HudPanelTest {
    @get:Rule val rule = createComposeRule()

    @Test fun aTapOnTheHudReachesTheTerminalUnderIt() {
        var taps = 0
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().clickable { taps++ })
                HudPanel(Hud(HudSpec("Deploying api", detail = "step 3 of 5", position = HudPosition.CENTER), null, 1, null), Color.Black, Color.White, 14f)
            }
        }
        rule.onNodeWithContentDescription("Deploying api\nstep 3 of 5").performTouchInput { click(center) }
        rule.waitForIdle()
        assertEquals(1, taps)
    }

    @Test fun alignLeadingKeepsLeftEdgeAnchoredWhenStageLengthChanges() {
        rule.mainClock.autoAdvance = false
        var stage by mutableStateOf("Step 1\nWaiting")
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                HudPanel(
                    Hud(
                        HudSpec(stage, spinner = HudSpinner.DOT, sizePercent = 70, alignLeading = true),
                        null, 1, null,
                    ),
                    Color.Black, Color.White, 14f,
                )
            }
        }
        rule.mainClock.advanceTimeByFrame()
        val shortFirstLeft = rule.onNodeWithText("Step 1").getUnclippedBoundsInRoot().left
        val shortSecondLeft = rule.onNodeWithText("Waiting").getUnclippedBoundsInRoot().left
        val panelLeft = rule.onNodeWithContentDescription("Step 1\nWaiting").getUnclippedBoundsInRoot().left
        assertEquals(shortFirstLeft.value, shortSecondLeft.value, 0.5f)
        assertTrue("Expected text aligned near panel start: text=$shortFirstLeft panel=$panelLeft", shortFirstLeft > panelLeft)

        // удлиняем сообщение в той же фиксированной панели: левый край текста остаётся на месте (у центрированной панели он ушёл бы влево)
        rule.runOnUiThread {
            stage = "Step 2: build passed\nStill running build"
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
        val longFirstLeft = rule.onNodeWithText("Step 2: build passed").getUnclippedBoundsInRoot().left
        val longSecondLeft = rule.onNodeWithText("Still running build").getUnclippedBoundsInRoot().left
        assertEquals(shortFirstLeft.value, longFirstLeft.value, 0.5f)
        assertEquals(longFirstLeft.value, longSecondLeft.value, 0.5f)
    }

    @Test fun markdownTableAndBareUrlRenderWithUnderline() {
        val message = "| h | url |\n|---|---|\n| w | https://a.io |\n| 日本 | /tmp/отчёт.md |"
        rule.setContent {
            Box(Modifier.fillMaxSize()) {
                HudPanel(Hud(HudSpec(message, position = HudPosition.TOP_LEFT, markdown = true, sticky = true), null, 1, null), Color.Black, Color.White, 12f)
            }
        }
        val texts = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .flatMap { it.config[SemanticsProperties.Text] }
        val urlAnnotated = texts.firstOrNull { "https://a.io" in it.text }
            ?: error("Missing url row; rendered=${texts.map { it.text }}")
        assertEquals("│ w    │ https://a.io  │", urlAnnotated.text)
        assertTrue(urlAnnotated.spanStyles.any { it.item.textDecoration == TextDecoration.Underline && urlAnnotated.text.substring(it.start, it.end) == "https://a.io" })

        val pathAnnotated = texts.firstOrNull { "/tmp/отчёт.md" in it.text }
            ?: error("Missing unicode path row; rendered=${texts.map { it.text }}")
        assertEquals("│ 日本 │ /tmp/отчёт.md │", pathAnnotated.text)
        assertTrue(pathAnnotated.spanStyles.any { it.item.textDecoration == TextDecoration.Underline && pathAnnotated.text.substring(it.start, it.end) == "/tmp/отчёт.md" })
    }

    @Test fun clippedBareUrlInNarrowTableDropsUnderline() {
        val message = "| https://example.com/${"a".repeat(140)} |\n|---|"
        rule.setContent {
            Box(Modifier.size(240.dp, 600.dp)) {
                HudPanel(Hud(HudSpec(message, sizePercent = 20, markdown = true), null, 1, null), Color.Black, Color.White, 14f)
            }
        }
        val texts = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .flatMap { it.config[SemanticsProperties.Text] }
        val annotated = texts.firstOrNull { "https://" in it.text }
            ?: error("Missing clipped row; rendered=${texts.map { it.text }}")
        assertTrue("Expected clipped row: ${annotated.text}", annotated.text.endsWith("…"))
        assertTrue(annotated.spanStyles.none { it.item.textDecoration == TextDecoration.Underline })
    }
}
