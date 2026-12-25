package dev.agdroid.ui

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.termux.view.TerminalView
import dev.agdroid.core.CatalogEndpoint
import dev.agdroid.core.CatalogPane
import dev.agdroid.ssh.PaneController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A program can put any address behind its text: a link from the terminal opens nothing until the user saw it (agterm #1327). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class TerminalLinkTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val pane = CatalogPane("11111111-1111-1111-1111-111111111111", "agterm-1", CatalogEndpoint("/z", "/Users/me/zmx"))

    private fun View.terminal(): TerminalView? = this as? TerminalView
        ?: (this as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { g.getChildAt(it).terminal() } }

    @Test fun theTextKeepsOffBothScreenEdges() {
        rule.setContent { TerminalScreen("t", PaneController({ throw java.io.IOException("no Mac") }, pane, false)) }
        val terminal = rule.onNodeWithTag("terminal").fetchSemanticsNode().boundsInRoot
        val screen = rule.onRoot().fetchSemanticsNode().boundsInRoot
        assertTrue("$terminal в $screen", terminal.left > screen.left && terminal.right < screen.right)
    }

    @Test fun aTappedLinkShowsItsWholeAddressAndOpensOnlyOnOpen() {
        val controller = PaneController({ throw java.io.IOException("no Mac") }, pane, false)
        rule.setContent { TerminalScreen("t", controller) }
        val url = "https://example.com/a?next=https://other.example/b"
        rule.runOnIdle { rule.activity.window.decorView.terminal()!!.mClient.onOpenLink(url) }
        rule.onNodeWithTag("link-address").assertTextEquals(url)
        assertNull(shadowOf(rule.activity).nextStartedActivity)
        rule.onNodeWithTag("link-open").performClick()
        val opened = shadowOf(rule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals(url, opened.dataString)
    }
}
