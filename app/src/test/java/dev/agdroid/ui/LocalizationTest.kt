package dev.agdroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import dev.agdroid.R
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.CatalogStatus
import dev.agdroid.core.SessionRow
import dev.agdroid.core.UiText
import dev.agdroid.ssh.CatalogStream
import dev.agdroid.ssh.PaneController
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Английская версия интерфейса (язык по умолчанию) и полнота русского перевода. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en")
class LocalizationTest {
    @get:Rule val rule = createComposeRule()
    private val pane = listOf(CatalogPane("P", "agterm-1"))

    @Test fun sessionsInEnglish() {
        val blocked = CatalogSession("A", "Tasks", status = CatalogStatus("blocked"), panes = pane)
        rule.setContent {
            MaterialTheme {
                SessionsScreen("macbook-pro", CatalogStream.State(CatalogStream.Status.Live, listOf(
                    SessionRow.Header("", SessionRow.Kind.NEEDS_YOU), SessionRow.Item(blocked, "QA", "W", 0)), fresh = true),
                    onOpen = {}, onRetry = {}, onForget = {})
            }
        }
        rule.onNodeWithText("NEEDS YOU").assertExists()
        rule.onNodeWithText("waiting").assertExists()
        rule.onNodeWithText("connected over ssh").assertExists()
        rule.onNodeWithTag("filter").performClick()
        rule.onNodeWithText("Busy or changed in the last hour").assertExists()
    }

    @Test fun terminalInEnglish() {
        rule.setContent {
            MaterialTheme {
                TerminalChrome("agdroid-test", PaneController.Phase.TakenBack, false, onTakeBack = {}, onKey = {}, onCtrl = {}, subtitle = "macbook-pro") { androidx.compose.foundation.layout.Box(it) }
            }
        }
        rule.onNodeWithText("macbook-pro · Mac is driving").assertExists()
        rule.onNodeWithText("Take back").assertExists()
        rule.onNodeWithContentDescription("Keyboard").assertExists()
    }

    @Test fun coreTextsResolveInEnglish() {
        val c = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("Reconnecting: connection dropped",
            UiText.of(R.string.phase_reconnecting, UiText.of(R.string.link_dropped)).get(c))
        assertEquals("timeout", UiText.raw("timeout").get(c))
    }

    @Test fun everyStringHasRussian() {
        fun names(path: String): Set<String> {
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path))
            val list = doc.getElementsByTagName("string")
            return (0 until list.length).map { list.item(it).attributes.getNamedItem("name").nodeValue }.toSet()
        }
        val en = names("src/main/res/values/strings.xml") - "app_name"
        val ru = names("src/main/res/values-ru/strings.xml")
        assertEquals("нет перевода", emptySet<String>(), en - ru)
        assertEquals("лишние в русском", emptySet<String>(), ru - en)
    }
}
