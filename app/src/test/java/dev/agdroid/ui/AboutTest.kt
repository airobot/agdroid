package dev.agdroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** «О приложении»: пометка о неофициальности и лицензии стороннего кода, текст каждой есть в assets. */
@RunWith(AndroidJUnit4::class)
class AboutTest {
    @get:Rule val rule = createComposeRule()

    @Test fun everyLicenseTextIsBundled() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        LICENSES.forEach { l -> assertTrue(l.asset, assets.open(l.asset).bufferedReader().readText().length > 500) }
    }

    @Test fun settingsShowUnofficialNoteAndOpenALicense() {
        rule.setContent { MaterialTheme { SettingsScreen(onBack = {}) } }
        rule.onNodeWithText("Not affiliated", substring = true).performScrollTo()
        rule.onNodeWithTag("about-licenses").performScrollTo().performClick()
        rule.onNodeWithTag("license:ConnectBot sshlib").performClick()
        rule.onNodeWithTag("license-text").assertTextContains("Apache License", substring = true)
    }
}
