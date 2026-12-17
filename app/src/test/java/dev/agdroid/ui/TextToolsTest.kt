package dev.agdroid.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Панель поиска текстовой страницы: фокус в поле и запаздывающее эхо запроса (планшет, 17.12). */
@RunWith(AndroidJUnit4::class)
class TextToolsTest {
    @get:Rule val rule = createComposeRule()

    private fun controller() = TextController(log = true, follow = true).also { it.ready.complete(Unit) } // без WebView js отвечает null сразу

    @Test fun openingSearchFocusesTheField() {
        val c = controller()
        rule.setContent {
            MaterialTheme {
                val s by c.state.collectAsState(); val open by c.searchOpen.collectAsState()
                TextTools(c, s, open, onSearch = {}, onOpenSearch = { c.searchOpen.value = true })
            }
        }
        rule.onNodeWithTag("text-search").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("text-query").assertIsFocused()
    }

    @Test fun lateEchoDoesNotEatTypedLetters() {
        val c = controller()
        rule.setContent {
            MaterialTheme {
                val s by c.state.collectAsState(); val open by c.searchOpen.collectAsState()
                val scope = rememberCoroutineScope()
                // ответ на каждую букву приходит позже следующей буквы, как по сети
                TextTools(c, s, open, onSearch = { q -> scope.launch { delay(300); c.search(q) } }, onOpenSearch = { c.searchOpen.value = true })
            }
        }
        rule.onNodeWithTag("text-search").performClick()
        val word = "PresentStreamTest"
        for (ch in word) { rule.onNodeWithTag("text-query").performTextInput(ch.toString()); rule.mainClock.advanceTimeBy(100) }
        rule.mainClock.advanceTimeBy(2000); rule.waitForIdle()
        rule.onNodeWithTag("text-query").assertTextContains(word)
        assertEquals(word, c.state.value.query)
    }

    @Test fun seededSearchDoesNotGrabTheKeyboard() {
        val c = TextController(log = true, follow = true, seed = dev.agdroid.core.TextSeed(false, "err", false, 2)).also { it.ready.complete(Unit) }
        rule.setContent {
            MaterialTheme {
                val s by c.state.collectAsState(); val open by c.searchOpen.collectAsState()
                TextTools(c, s, open, onSearch = {}, onOpenSearch = { c.searchOpen.value = true })
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("text-query").assertTextContains("err").assertIsNotFocused()
    }

    private val patch = "diff --git a/src/one.kt b/src/one.kt\n--- a/src/one.kt\n+++ b/src/one.kt\n@@ -1 +1 @@\n-a\n+b\n" +
        "diff --git a/docs/two.md b/docs/two.md\n--- a/docs/two.md\n+++ b/docs/two.md\n@@ -1 +1 @@\n-c\n+d\n"

    private fun diff() = TextController(log = false, follow = false, path = "/tmp/x.patch").also {
        it.ready.complete(Unit); kotlinx.coroutines.runBlocking { it.show(patch) }
    }

    @Test fun diffShowsChangeCountAndJumpsToAPickedFile() {
        val c = diff()
        assertEquals(dev.agdroid.core.TextState.Changes(2, 0), c.state.value.changes)
        rule.setContent {
            MaterialTheme { val s by c.state.collectAsState(); TextTools(c, s, false, onSearch = {}, onOpenSearch = {}) }
        }
        rule.onNodeWithTag("text-changes").assertTextContains("2 changes")
        rule.onNodeWithTag("text-files").assertTextContains("1/2", substring = true)
        rule.onNodeWithTag("text-files").performClick()
        rule.onNodeWithText("2. docs/two.md").performClick()
        rule.waitForIdle()
        assertEquals(dev.agdroid.core.TextState.Files(2, 2, "docs/two.md"), c.state.value.files)
        rule.onNodeWithTag("text-files").assertTextContains("2/2", substring = true)
    }

    @Test fun macCommandsReachDiffAndJsonLinesPages() = kotlinx.coroutines.runBlocking {
        val c = diff()
        fun cmd(action: String, toggle: String? = null, file: String? = null) =
            dev.agdroid.core.Presentation.PageCommand("P", 1, action, toggle = toggle, file = file)
        assertEquals(Triple(true, "2 of 2: docs/two.md", null), c.run(cmd("files", file = "docs/two.md"), true))
        assertEquals(Triple(true, "1 of 2: src/one.kt", null), c.run(cmd("files", file = "1"), true))
        assertEquals(Triple(false, null, "no file 3"), c.run(cmd("files", file = "3"), true))
        assertEquals(Triple(false, null, "no JSON Lines page"), c.run(cmd("expand"), true))
        val j = TextController(log = false, follow = false, path = "/tmp/r.jsonl").also { it.ready.complete(Unit) }
        assertEquals(Triple(true, "expanded", null), j.run(cmd("expand", "on"), true))
        assertEquals(true, j.state.value.expand)
        assertEquals(Triple(true, "collapsed", null), j.run(cmd("expand"), true))
        assertEquals(Triple(false, null, "no diff page"), j.run(cmd("changes"), true))
        val log = TextController(log = true, follow = true, path = "/tmp/r.jsonl")
        assertEquals(Triple(false, null, "log page: expand works on a static page"), log.run(cmd("expand"), true))
    }
}
