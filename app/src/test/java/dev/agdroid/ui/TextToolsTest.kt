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
import kotlinx.coroutines.async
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
        it.evalJs = { "[0,0]" }; it.ready.complete(Unit); kotlinx.coroutines.runBlocking { it.show(patch) }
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
        val j = TextController(log = false, follow = false, path = "/tmp/r.jsonl").also {
            it.evalJs = { "[0,0]" }; it.ready.complete(Unit); it.show("{\"a\":1}\n")
        }
        assertEquals(Triple(true, "expanded", null), j.run(cmd("expand", "on"), true))
        assertEquals(true, j.state.value.expand)
        assertEquals(Triple(true, "collapsed", null), j.run(cmd("expand"), true))
        assertEquals(Triple(false, null, "no diff page"), j.run(cmd("changes"), true))
        val log = TextController(log = true, follow = true, path = "/tmp/r.jsonl")
        assertEquals(Triple(false, null, "log page: expand works on a static page"), log.run(cmd("expand"), true))
    }

    @Test fun diffFilePickerFiltersAndKeepsOriginalIndexes() {
        val multi = patch + "diff --git a/src/three.kt b/src/three.kt\n--- a/src/three.kt\n+++ b/src/three.kt\n@@ -1 +1 @@\n-e\n+f\n"
        val c = TextController(log = false, follow = false, path = "/tmp/m.patch").also {
            it.evalJs = { "[0,0]" }; it.ready.complete(Unit); kotlinx.coroutines.runBlocking { it.show(multi) }
        }
        rule.setContent {
            MaterialTheme { val s by c.state.collectAsState(); TextTools(c, s, false, onSearch = {}, onOpenSearch = {}) }
        }
        rule.onNodeWithTag("text-files").performClick()
        rule.onNodeWithTag("text-files-filter").performTextInput("three")
        rule.waitForIdle()
        rule.onNodeWithText("1. src/one.kt").assertDoesNotExist()
        rule.onNodeWithText("3. src/three.kt").performClick()
        rule.waitForIdle()
        assertEquals(dev.agdroid.core.TextState.Files(3, 3, "src/three.kt"), c.state.value.files)
    }

    @Test fun logStatusShowsClippedIndicatorAndZeroHitStepKeepsFollowing() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val clippedMark = ctx.getString(dev.agdroid.R.string.log_clipped)
        val c = controller()
        c.report(dev.agdroid.core.LogReport(lines = 42, clipped = false))
        kotlinx.coroutines.runBlocking {
            c.search("absent")
            c.step(true)
        }
        assertEquals(true, c.state.value.following)
        rule.setContent {
            MaterialTheme { val s by c.state.collectAsState(); TextTools(c, s, false, onSearch = {}, onOpenSearch = {}) }
        }
        assertEquals(false, rule.onNodeWithTag("log-status").fetchSemanticsNode().config
            .getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() }
            .joinToString("") { it.text }.contains(clippedMark))
        c.report(dev.agdroid.core.LogReport(lines = 42, clipped = true))
        rule.waitForIdle()
        rule.onNodeWithTag("log-status").assertTextContains(clippedMark, substring = true)
    }

    @Test fun failedRenderNullDoesNotCommitStampAndPollingRetriesWithPriorStamp() {
        val s1 = kotlinx.serialization.json.JsonObject(mapOf("device" to kotlinx.serialization.json.JsonPrimitive(1),
            "inode" to kotlinx.serialization.json.JsonPrimitive(10), "size" to kotlinx.serialization.json.JsonPrimitive(10)))
        val s2 = kotlinx.serialization.json.JsonObject(mapOf("device" to kotlinx.serialization.json.JsonPrimitive(1),
            "inode" to kotlinx.serialization.json.JsonPrimitive(10), "size" to kotlinx.serialization.json.JsonPrimitive(20)))
        val c = TextController(log = true, follow = true, path = "/tmp/a.log")

        // Strict parsePair rejects malformed, quoted, extra-element, and impossible [cur,total] acks
        kotlinx.coroutines.runBlocking {
            for (bad in listOf("null", "[0,0,1]", "[\"0\",\"0\"]", "[2,1]", "[0,2]")) {
                c.evalJs = { bad }
                org.junit.Assert.assertFalse("expected reject for $bad", c.show("line1\n"))
            }
        }

        // Exercise real TextPageView polling: tick #1 succeeds (s1), tick #2 fails agRender (null) so tick #3 MUST resend s1
        var renderReply = "[0,0]"
        val seenStamps = java.util.concurrent.CopyOnWriteArrayList<kotlinx.serialization.json.JsonObject?>()
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        c.evalJs = { expr -> if (expr.startsWith("agRender(")) renderReply else "0" }
        val page = dev.agdroid.core.PresentationPage(
            "poll-retry", "T", "a.log", dev.agdroid.core.PageSource.Text("/tmp/a.log", null),
            textLog = dev.agdroid.core.TextLog(tail = 100, follow = true),
        )
        rule.setContent {
            MaterialTheme {
                TextPageView(
                    page = page,
                    fetch = { error("unused") },
                    tail = { reqStamp ->
                        seenStamps += reqStamp
                        when (calls.incrementAndGet()) {
                            1 -> dev.agdroid.ssh.PageServeClient.LogRead(s1, 0, "line1\n".toByteArray())
                            2 -> { renderReply = "null"; dev.agdroid.ssh.PageServeClient.LogRead(s2, 0, "line1\nline2\n".toByteArray()) }
                            else -> { renderReply = "[0,0]"; dev.agdroid.ssh.PageServeClient.LogRead(s2, 0, "line1\nline2\n".toByteArray()) }
                        }
                    },
                    controller = c,
                )
            }
        }
        rule.waitUntil(5_000) { c.logTracker.stamp == s1 }
        rule.mainClock.advanceTimeBy(1_100)
        rule.waitUntil(5_000) { calls.get() >= 2 }
        rule.waitForIdle()
        assertEquals(s1, c.logTracker.stamp)

        rule.mainClock.advanceTimeBy(1_100)
        rule.waitUntil(5_000) { c.logTracker.stamp == s2 }
        assertEquals(listOf(null, s1, s1), seenStamps.take(3))
    }

    @Test fun pausedFailedInitialLogClearsErrorOverlayOnRecovery() {
        val s1 = kotlinx.serialization.json.JsonObject(mapOf("device" to kotlinx.serialization.json.JsonPrimitive(1),
            "inode" to kotlinx.serialization.json.JsonPrimitive(10), "size" to kotlinx.serialization.json.JsonPrimitive(10)))
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val failText = ctx.getString(dev.agdroid.R.string.page_load_failed)
        val c = TextController(log = true, follow = false, path = "/tmp/p.log")
        var reply = "null"
        c.evalJs = { expr -> if (expr.startsWith("agRender(")) reply else "0" }
        val page = dev.agdroid.core.PresentationPage(
            "paused-recover", "T", "p.log", dev.agdroid.core.PageSource.Text("/tmp/p.log", null),
            textLog = dev.agdroid.core.TextLog(tail = 100, follow = false),
        )
        rule.setContent {
            MaterialTheme {
                TextPageView(
                    page = page,
                    fetch = { error("unused") },
                    tail = { dev.agdroid.ssh.PageServeClient.LogRead(s1, 0, "ok\n".toByteArray()) },
                    controller = c,
                )
            }
        }
        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithText(failText).assertExists(); true }.getOrDefault(false)
        }
        reply = "[0,0]"
        kotlinx.coroutines.runBlocking { c.setFollowing(true) }
        rule.waitUntil(5_000) { c.logTracker.stamp == s1 }
        rule.waitForIdle()
        rule.onNodeWithText(failText).assertDoesNotExist()
    }

    @Test fun failedExpandPreservesPreviousModeAndLineMapping() = kotlinx.coroutines.runBlocking {
        val c = TextController(log = false, follow = false, path = "/tmp/r.jsonl")
        val calls = mutableListOf<String>()
        var renderReply = "[0,0]"
        c.evalJs = { expr ->
            calls += expr
            when {
                expr.startsWith("agRender(") -> renderReply
                expr == "agTopShown()" -> "0"
                else -> "0"
            }
        }
        org.junit.Assert.assertTrue(c.show("{\"a\":1}\n{\"b\":2}\n"))
        assertEquals(false, c.state.value.expand)
        c.goLine(2)
        assertEquals("agLineRange(1,1)", calls.last())

        // Failed expand render must preserve expand=false, collapsed LineMap, and report failure
        renderReply = "null"
        val cmd = dev.agdroid.core.Presentation.PageCommand("P", 1, "expand", toggle = "on")
        assertEquals(Triple(false, null, "render failed"), c.run(cmd, true))
        assertEquals(false, c.state.value.expand)
        c.goLine(2)
        assertEquals("agLineRange(1,1)", calls.last())
    }

    @Test fun expandToggleDuringInitialLoadAndReloadPublishesNewestSourceAndMode() = kotlinx.coroutines.runBlocking {
        kotlinx.coroutines.withTimeout(5_000) {
            fun expandCmd(toggle: String? = null) =
                dev.agdroid.core.Presentation.PageCommand("P", 1, "expand", toggle = toggle)
            val c = TextController(log = false, follow = false, path = "/tmp/events.jsonl")
            val renderedPayloads = mutableListOf<String>()
            var renderReply = "[0,0]"
            c.evalJs = { expr ->
                if (expr.startsWith("agRender(")) {
                    renderedPayloads += expr.removePrefix("agRender(").removeSuffix(")")
                    renderReply
                } else "0"
            }

            // 1. Mac run(expand) during held initial prepare() awaits settlement & agrees with applied state
            val entered1 = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release1 = kotlinx.coroutines.CompletableDeferred<Unit>()
            c.prepareHook = {
                if (!entered1.isCompleted) {
                    entered1.complete(Unit)
                    release1.await()
                }
            }
            val load1 = launch { org.junit.Assert.assertTrue(c.show("{\"v\":1}\n")) }
            entered1.await()
            val cmd1 = async { c.run(expandCmd("on"), true) }
            kotlinx.coroutines.yield()
            org.junit.Assert.assertFalse("command must wait for render ack", cmd1.isCompleted)
            release1.complete(Unit)
            assertEquals(Triple(true, "expanded", null), cmd1.await())
            load1.join()
            assertEquals(true, c.state.value.expand)
            org.junit.Assert.assertTrue("expected expanded v1 payload: ${renderedPayloads.last()}",
                renderedPayloads.last().contains("\"records\":[0,3]") && renderedPayloads.last().contains("\\\"v\\\": 1"))

            // 2. Two ordered toggles during held reload prepare(): second undoes first, first reports superseded failure
            renderedPayloads.clear()
            val entered2 = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release2 = kotlinx.coroutines.CompletableDeferred<Unit>()
            c.prepareHook = {
                if (!entered2.isCompleted) {
                    entered2.complete(Unit)
                    release2.await()
                }
            }
            c.beginSourceLoad()
            val load2 = launch { org.junit.Assert.assertTrue(c.show("{\"v\":2}\n")) }
            entered2.await()
            val firstToggle = async { c.run(expandCmd(), true) } // true -> false
            kotlinx.coroutines.yield()
            val secondToggle = async { c.run(expandCmd(), true) } // false -> true (undoes first!)
            kotlinx.coroutines.yield()
            release2.complete(Unit)
            assertEquals(Triple(false, null, "render failed"), firstToggle.await())
            assertEquals(Triple(true, "expanded", null), secondToggle.await())
            load2.join()
            assertEquals(true, c.state.value.expand)
            assertEquals(1, renderedPayloads.size)
            org.junit.Assert.assertTrue("expected expanded v2 payload: ${renderedPayloads.single()}",
                renderedPayloads.single().contains("\"records\":[0,3]") && renderedPayloads.single().contains("\\\"v\\\": 2"))

            // 3. Null ack during held prepare() makes Mac command fail and leaves applied state intact
            val entered3 = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release3 = kotlinx.coroutines.CompletableDeferred<Unit>()
            c.prepareHook = {
                if (!entered3.isCompleted) {
                    entered3.complete(Unit)
                    release3.await()
                }
            }
            renderReply = "null"
            val load3 = launch { org.junit.Assert.assertFalse(c.show("{\"v\":3}\n")) }
            entered3.await()
            val failedCmd = async { c.run(expandCmd("off"), true) }
            kotlinx.coroutines.yield()
            release3.complete(Unit)
            assertEquals(Triple(false, null, "render failed"), failedCmd.await())
            load3.join()
            assertEquals(true, c.state.value.expand)

            // 4. Two serial Mac toggle commands with distinct sequence numbers carry their corresponding applied states
            c.prepareHook = null
            renderReply = "[0,0]"
            val seq1 = dev.agdroid.core.Presentation.PageCommand("P", 10, "expand")
            val seq2 = dev.agdroid.core.Presentation.PageCommand("P", 11, "expand")
            assertEquals(Triple(true, "collapsed", null), c.run(seq1, true))
            assertEquals(false, c.state.value.expand)
            assertEquals(Triple(true, "expanded", null), c.run(seq2, true))
            assertEquals(true, c.state.value.expand)
        }
    }

    @Test fun rejectedOrTimedOutExpandNeverMutatesEventualLayoutAndBoundsIdleJs() = kotlinx.coroutines.runBlocking {
        kotlinx.coroutines.withTimeout(5_000) {
            fun expandCmd(seq: Int, toggle: String? = null) =
                dev.agdroid.core.Presentation.PageCommand("P", seq, "expand", toggle = toggle)
            val c = TextController(log = false, follow = false, path = "/tmp/events.jsonl")
            val renderedPayloads = mutableListOf<String>()
            var withholdJs = false
            c.evalJs = { expr ->
                if (withholdJs) kotlinx.coroutines.CompletableDeferred<String?>().await()
                if (expr.startsWith("agRender(")) {
                    renderedPayloads += expr.removePrefix("agRender(").removeSuffix(")")
                    "[0,0]"
                } else "0"
            }

            // (a) Collapsed JSONL -> beginSourceLoad() -> run(expand=on) fails -> deliver file -> stays collapsed!
            org.junit.Assert.assertTrue(c.show("{\"v\":1}\n"))
            assertEquals(false, c.state.value.expand)
            c.beginSourceLoad()
            assertEquals(Triple(false, null, "render failed"), c.run(expandCmd(1, "on"), true))
            renderedPayloads.clear()
            org.junit.Assert.assertTrue(c.show("{\"v\":2}\n"))
            assertEquals(false, c.state.value.expand)
            org.junit.Assert.assertFalse("rejected expand must not expand delivered file",
                renderedPayloads.last().contains("\"records\""))

            // (b) Hold preparation -> setExpand(true, timeoutMs = 50) times out -> release -> stays collapsed & next toggle works!
            renderedPayloads.clear()
            val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            c.prepareHook = {
                if (!entered.isCompleted) {
                    entered.complete(Unit)
                    release.await()
                }
            }
            val load = launch { org.junit.Assert.assertTrue(c.show("{\"v\":3}\n")) }
            entered.await()
            org.junit.Assert.assertFalse(c.setExpand(true, timeoutMs = 50))
            release.complete(Unit)
            load.join()
            assertEquals(false, c.state.value.expand)
            org.junit.Assert.assertFalse("timed-out expand must not publish expanded layout",
                renderedPayloads.last().contains("\"records\""))
            // Subsequent toggle agrees with collapsed state and expands cleanly
            c.prepareHook = null
            assertEquals(Triple(true, "expanded", null), c.run(expandCmd(2), true))
            assertEquals(true, c.state.value.expand)

            // (c) Withheld JS callback on idle setExpand fails within budget and unblocks the next command
            withholdJs = true
            org.junit.Assert.assertFalse(c.setExpand(false, timeoutMs = 60))
            assertEquals(true, c.state.value.expand)
            withholdJs = false
            assertEquals(Triple(true, "collapsed", null), c.run(expandCmd(3, "off"), true))
            assertEquals(false, c.state.value.expand)
        }
    }

    @Test fun idleExpandTimeoutAfterAgRenderDispatchReconcilesDomAndLineJumps() = kotlinx.coroutines.runBlocking {
        kotlinx.coroutines.withTimeout(5_000) {
            fun expandCmd(seq: Int, toggle: String? = null) =
                dev.agdroid.core.Presentation.PageCommand("P", seq, "expand", toggle = toggle)
            val c = TextController(log = false, follow = false, path = "/tmp/two.jsonl")
            val renderedPayloads = mutableListOf<String>()
            val jumpCalls = mutableListOf<String>()
            val reconciled = kotlinx.coroutines.CompletableDeferred<Unit>()
            var waitingForReconcile = false

            c.evalJs = { expr ->
                when {
                    expr.startsWith("agRender(") -> {
                        val payload = expr.removePrefix("agRender(").removeSuffix(")")
                        renderedPayloads += payload
                        if (waitingForReconcile && !payload.contains("\"records\"")) reconciled.complete(Unit)
                        "[0,0]"
                    }
                    expr.startsWith("agLineRange(") -> { jumpCalls += expr; "null" }
                    expr == "agTopShown()" -> "0"
                    else -> "0"
                }
            }

            // Load 2 collapsed JSONL records
            org.junit.Assert.assertTrue(c.show("{\"a\":1}\n{\"b\":2}\n"))
            assertEquals(false, c.state.value.expand)

            // Allow agTopShown to return, hold ONLY the first Expand ack past the deadline via beforeRenderResult
            val enteredAck = kotlinx.coroutines.CompletableDeferred<Unit>()
            val releaseAck = kotlinx.coroutines.CompletableDeferred<Unit>()
            c.beforeRenderResult = {
                if (!enteredAck.isCompleted) {
                    enteredAck.complete(Unit)
                    releaseAck.await()
                }
            }
            renderedPayloads.clear()
            org.junit.Assert.assertFalse(c.setExpand(true, timeoutMs = 200))
            enteredAck.await()
            assertEquals(false, c.state.value.expand)

            // Release late ack: view-owned renderSource MUST reconcile DOM back to collapsed!
            waitingForReconcile = true
            releaseAck.complete(Unit)
            reconciled.await()
            kotlinx.coroutines.yield()

            org.junit.Assert.assertFalse("reconciled DOM must be collapsed: ${renderedPayloads.last()}",
                renderedPayloads.last().contains("\"records\""))
            assertEquals(false, c.state.value.expand)
            c.goLine(2)
            assertEquals("agLineRange(1,1)", jumpCalls.last())

            // Subsequent toggle agrees with collapsed DOM and expands cleanly
            c.beforeRenderResult = null
            assertEquals(Triple(true, "expanded", null), c.run(expandCmd(2), true))
            assertEquals(true, c.state.value.expand)
            org.junit.Assert.assertTrue(renderedPayloads.last().contains("\"records\":[0,3,6]"))
            c.goLine(2)
            assertEquals("agLineRange(3,5)", jumpCalls.last())
        }
    }

    @Test fun reloadDuringAgTopShownNeverRendersOldSourceUnderNewToken() = kotlinx.coroutines.runBlocking {
        kotlinx.coroutines.withTimeout(5_000) {
            val c = TextController(log = false, follow = false, path = "/tmp/ab.jsonl")
            val renderedPayloads = mutableListOf<String>()
            val topEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
            val topRelease = kotlinx.coroutines.CompletableDeferred<Unit>()
            var holdTop = false

            c.evalJs = { expr ->
                when {
                    expr == "agTopShown()" -> {
                        if (holdTop && !topEntered.isCompleted) {
                            topEntered.complete(Unit)
                            topRelease.await()
                        }
                        "0"
                    }
                    expr.startsWith("agRender(") -> {
                        renderedPayloads += expr.removePrefix("agRender(").removeSuffix(")")
                        "[0,0]"
                    }
                    else -> "0"
                }
            }

            // Load source A, then start Expand on A and hold inside agTopShown()
            org.junit.Assert.assertTrue(c.show("{\"src\":\"A\"}\n"))
            holdTop = true
            val expandA = async { c.setExpand(true, timeoutMs = 2_000) }
            topEntered.await()

            // Load source B while A's agTopShown() is suspended (even without beginSourceLoad)
            holdTop = false
            org.junit.Assert.assertTrue(c.show("{\"src\":\"B\"}\n"))
            topRelease.complete(Unit)
            org.junit.Assert.assertFalse(expandA.await())
            kotlinx.coroutines.yield()

            org.junit.Assert.assertTrue("B must remain the last rendered content: ${renderedPayloads.last()}",
                renderedPayloads.last().contains("\\\"src\\\":\\\"B\\\"") || renderedPayloads.last().contains("\\\"src\\\": \\\"B\\\""))
            org.junit.Assert.assertFalse("stale A must not overwrite B: ${renderedPayloads.last()}",
                renderedPayloads.last().contains("\\\"src\\\":\\\"A\\\"") || renderedPayloads.last().contains("\\\"src\\\": \\\"A\\\""))
        }
    }

    @Test fun permanentlyLostAgRenderCallbackDoesNotStrandSubsequentExpandRetry() = kotlinx.coroutines.runBlocking {
        kotlinx.coroutines.withTimeout(5_000) {
            val c = TextController(log = false, follow = false, path = "/tmp/recover.jsonl")
            val renderedPayloads = mutableListOf<String>()
            val jumpCalls = mutableListOf<String>()
            var renderCount = 0
            val firstExpandEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
            // Never completed: simulates a permanently lost WebView evaluateJavascript callback
            val lostCallback = kotlinx.coroutines.CompletableDeferred<String?>()

            c.evalJs = { expr ->
                when {
                    expr.startsWith("agRender(") -> {
                        renderCount += 1
                        val payload = expr.removePrefix("agRender(").removeSuffix(")")
                        renderedPayloads += payload
                        if (renderCount == 2) {
                            // First post-load agRender callback is lost indefinitely
                            firstExpandEntered.complete(Unit)
                            lostCallback.await()
                        } else "[0,0]"
                    }
                    expr.startsWith("agLineRange(") -> { jumpCalls += expr; "null" }
                    expr == "agTopShown()" -> "0"
                    else -> "0"
                }
            }

            // Initial load (render #1) succeeds collapsed
            org.junit.Assert.assertTrue(c.show("{\"a\":1}\n{\"b\":2}\n"))
            assertEquals(false, c.state.value.expand)

            // First Expand (render #2) loses its agRender callback and times out without ever releasing it
            org.junit.Assert.assertFalse(c.setExpand(true, timeoutMs = 150))
            firstExpandEntered.await()
            assertEquals(false, c.state.value.expand)
            c.goLine(2)
            assertEquals("agLineRange(1,1)", jumpCalls.last())

            // Retry Expand WITHOUT releasing lostCallback: supersedes stalled idle job and succeeds cleanly!
            org.junit.Assert.assertTrue(c.setExpand(true, timeoutMs = 1_000))
            assertEquals(true, c.state.value.expand)
            org.junit.Assert.assertTrue("retry must render expanded payload: ${renderedPayloads.last()}",
                renderedPayloads.last().contains("\"records\":[0,3,6]"))
            c.goLine(2)
            assertEquals("agLineRange(3,5)", jumpCalls.last())
        }
    }
}
