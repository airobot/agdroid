package dev.agdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.Hud
import dev.agdroid.core.HudPosition
import dev.agdroid.core.HudSpec
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** HUD мака лежит над терминалом, но не забирает его касания: по нему нажимают, чтобы открыть клавиатуру. */
@RunWith(AndroidJUnit4::class)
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
}
