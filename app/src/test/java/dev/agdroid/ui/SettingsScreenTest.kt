package dev.agdroid.ui

import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Экран настроек: уведомления первым разделом с правилом, когда они приходят; тема переключается и запоминается. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ru")
class SettingsScreenTest {
    @get:Rule val rule = createComposeRule()

    @After fun tearDown() { Appearance.theme.value = ThemeMode.SYSTEM }

    @Test fun notificationsSectionWithRule() {
        rule.setContent { MaterialTheme { SettingsScreen(onBack = {}, notifications = { ListItem(headlineContent = { Text("переключатель") }, modifier = Modifier.testTag("notifications")) }) } }
        rule.onNodeWithText("Уведомления").assertExists()
        rule.onNodeWithTag("notifications").assertExists()
        rule.onNodeWithText("мак свободен", substring = true).assertExists()
    }

    @Test fun themeChoiceIsApplied() {
        rule.setContent { MaterialTheme { SettingsScreen(onBack = {}) } }
        rule.onNodeWithTag("theme:BLACK").performScrollTo().performClick()
        assertEquals(ThemeMode.BLACK, Appearance.theme.value)
    }
}
