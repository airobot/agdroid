package dev.agdroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.R
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.CatalogSession
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Закрытие сессии убивает её процессы на маке: только явной кнопкой, и видно, какие связанные сессии уйдут вместе с ней. */
@RunWith(AndroidJUnit4::class)
class CloseDialogTest {
    @get:Rule val rule = createComposeRule()

    @Test fun cancelKeepsTheSessionAndTheCompanionsAreNamed() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val tests = CatalogSession("T", "tests", panes = listOf(CatalogPane("P2", "agterm-2")), parent = "A")
        var closes = 0
        var dismissed = 0
        rule.setContent {
            MaterialTheme { CloseDialog(Closing("A", "api", "W", "C", listOf(tests)), "Mac Studio", onClose = { closes++ }, onDismiss = { dismissed++ }) }
        }
        rule.onNode(hasText("tests", substring = true)).assertIsDisplayed()
        rule.onNodeWithText(ctx.getString(R.string.cancel)).performClick()
        assertEquals(0 to 1, closes to dismissed)
        rule.onNodeWithTag("close-do").performClick()
        assertEquals(1, closes)
    }
}
