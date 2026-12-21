package dev.agdroid.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Снимки экранов, которых нет в docs/, для карты покрытия (scripts/coverage-map.sh), не тест: без AGDROID_MAP_SHOTS
 * пропускается и пишет только в app/build/coverage-map/shots.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "ru-w411dp-h891dp-night-xxhdpi", sdk = [35])
class CoverageMapShots {
    @get:Rule val rule = createComposeRule()

    @Before fun only() = assumeTrue(System.getenv("AGDROID_MAP_SHOTS") != null)

    @Test fun welcome() {
        rule.setContent { AgTheme { WelcomeScreen(notifications = {}, onDone = {}) } }
        save("welcome")
    }

    @Test fun lock() {
        rule.setContent { AgTheme { LockScreen(onUnlock = {}, onBack = {}) } }
        save("lock")
    }

    @Test fun changelog() {
        rule.setContent { AgTheme { ChangelogScreen(onBack = {}) } }
        save("changelog")
    }

    private fun save(name: String) {
        rule.waitForIdle()
        val dir = File("build/coverage-map/shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use {
            rule.onNode(isRoot()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
