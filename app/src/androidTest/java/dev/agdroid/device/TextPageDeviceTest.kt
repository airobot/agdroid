package dev.agdroid.device

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.core.TextLog
import dev.agdroid.core.TextPage
import dev.agdroid.core.TextSeed
import dev.agdroid.core.TextState
import dev.agdroid.ssh.PageServeClient
import dev.agdroid.ui.TextController
import dev.agdroid.ui.TextPageView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Реальный `TextPageView` в настоящем WebView на устройстве/эмуляторе:
 * инертность HTML-подобного текста, поиск сквозь ANSI и highlight.js (включая fallback `<mark>`),
 * номера строк с seeded `wrap` и JSONL/CSV, чанковый рендер 20k строк, прокрутка diff > 256 KiB,
 * скрытие/пауза/сдвиг якоря поиска/ротация лога.
 */
@RunWith(AndroidJUnit4::class)
class TextPageDeviceTest {

    // ActivityScenario uses Android's real main dispatcher (unlike createComposeRule's virtual TestCoroutineScheduler)
    private fun withContent(content: @Composable () -> Unit, block: (ActivityScenario<ComponentActivity>) -> Unit) {
        val scenario = ActivityScenario.launch(ComponentActivity::class.java)
        try {
            scenario.onActivity { it.setContent { MaterialTheme { content() } } }
            block(scenario)
        } finally {
            scenario.close()
        }
    }

    private fun <T> onMain(timeoutMs: Long = 5_000, block: suspend () -> T): T =
        runBlocking(Dispatchers.Main) { withTimeout(timeoutMs) { block() } }

    private fun eval(controller: TextController, expr: String, timeoutMs: Long = 5_000): String {
        val raw = onMain(timeoutMs) { controller.js(expr) } ?: "null"
        return runCatching { (Json.parseToJsonElement(raw) as? JsonPrimitive)?.content ?: raw }.getOrDefault(raw)
    }

    private fun until(timeoutMs: Long = 10_000, check: () -> Boolean) {
        val end = System.nanoTime() + timeoutMs * 1_000_000
        while (!check() && System.nanoTime() < end) Thread.sleep(50)
        assertTrue("condition timed out after ${timeoutMs}ms", check())
    }

    private fun page(id: String, path: String, line: Int? = null, log: TextLog? = null, seed: TextSeed? = null) =
        PresentationPage(id, "T", path.substringAfterLast('/'), PageSource.Text(path, line), textLog = log, textSeed = seed)

    private fun stamp(inode: Long = 10, size: Long): JsonObject = JsonObject(mapOf(
        "device" to JsonPrimitive(1), "inode" to JsonPrimitive(inode), "size" to JsonPrimitive(size),
        "modifiedSeconds" to JsonPrimitive(size), "modifiedNanoseconds" to JsonPrimitive(0),
    ))

    @Test fun hostileHtmlLikeInputStaysInert() {
        val hostile = "const safe = 1;\n" +
            "<script>window.__pwn='script';document.title='pwn'</script>\n" +
            "<img src=x onerror=\"window.__pwn='img';document.title='pwn'\">\n"
        val controller = TextController(log = false, follow = false, path = "/tmp/hostile.js")
        val loaded = AtomicBoolean(false)
        withContent({
            TextPageView(
                page("hostile-js", "/tmp/hostile.js"),
                fetch = { PageServeClient.Response("text/plain", hostile.toByteArray()) },
                tail = null,
                controller = controller,
                onLoad = { w, _ -> if (w.load == "loaded") loaded.set(true) },
            )
        }) {
            until { loaded.get() }
            val check = eval(controller, """[
                typeof window.__pwn,
                document.title,
                document.querySelectorAll('#agterm-code script, #agterm-code img').length,
                document.getElementById('agterm-code').textContent.includes('<script>') && document.getElementById('agterm-code').textContent.includes('<img src=x'),
                document.querySelectorAll('#agterm-code .hljs-keyword').length > 0
            ].join('|')""")
            assertEquals("undefined||0|true|true", check)

            onMain {
                controller.show("\u001B[31m<script>window.__pwn='ansi'</script><img src=x onerror=\"window.__pwn='ansi'\">\u001B[0m\n")
            }
            val ansiCheck = eval(controller, """[
                typeof window.__pwn,
                document.title,
                document.querySelectorAll('#agterm-code script, #agterm-code img').length,
                document.getElementById('agterm-code').textContent.includes('<script>')
            ].join('|')""")
            assertEquals("undefined||0|true", ansiCheck)
        }
    }

    @Test fun searchFindsMatchesAcrossAnsiAndHighlightedSpansInNativeAndFallbackModes() {
        val kt = "fun helloWorld(): Int {\n    // fun helloWorld again\n    return 42\n}\n"
        val ktCtl = TextController(log = false, follow = false, path = "/tmp/app.kt")
        val ktLoaded = AtomicBoolean(false)
        withContent({
            TextPageView(
                page("search-kt", "/tmp/app.kt"),
                fetch = { PageServeClient.Response("text/plain", kt.toByteArray()) },
                tail = null,
                controller = ktCtl,
                onLoad = { w, _ -> if (w.load == "loaded") ktLoaded.set(true) },
            )
        }) {
            until { ktLoaded.get() }
            assertEquals("true", eval(ktCtl, "document.querySelectorAll('#agterm-code .hljs-keyword').length > 0"))
            onMain { ktCtl.search("fun helloWorld") }
            assertEquals(2, ktCtl.state.value.matches)
            assertEquals(1, ktCtl.state.value.current)

            // Force fallback <mark> mode and verify cross-span matches are actually marked and navigable
            eval(ktCtl, "window.__agForceFallback = true")
            onMain { ktCtl.search("fun helloWorld") }
            val marked = eval(ktCtl, "Array.from(document.querySelectorAll('#agterm-code mark.agterm-m.agterm-cur')).map(m => m.textContent).join('')")
            assertEquals("fun helloWorld", marked)
            assertTrue(eval(ktCtl, "document.querySelectorAll('#agterm-code mark.agterm-m').length").toInt() >= 3)
            onMain { ktCtl.step(true) }
            assertEquals(2, ktCtl.state.value.current)
            assertEquals("fun helloWorld", eval(ktCtl, "Array.from(document.querySelectorAll('#agterm-code mark.agterm-m.agterm-cur')).map(m => m.textContent).join('')"))

            // ANSI truecolor + 16-color cross-span search in fallback mode too
            val ansi = "\u001B[31merr\u001B[0m\u001B[1;38;2;10;20;30morCode\u001B[0m\u001B]0;ignored\u0007\n"
            onMain { ktCtl.show(ansi) }
            val dom = eval(ktCtl, """[
                document.getElementById('agterm-code').textContent.includes('\u001b'),
                document.getElementById('agterm-code').textContent.trim(),
                document.querySelectorAll('#agterm-code span[style*="rgb(10, 20, 30)"]').length
            ].join('|')""")
            assertEquals("false|errorCode|1", dom)
            onMain { ktCtl.search("errorCode") }
            assertEquals(1, ktCtl.state.value.matches)
            assertEquals("errorCode", eval(ktCtl, "Array.from(document.querySelectorAll('#agterm-code mark.agterm-m.agterm-cur')).map(m => m.textContent).join('')"))
        }
    }

    @Test fun seededWrapReservesFinalGutterWidthAndAlignsNumbersWithWrappedLines() {
        // 120 lines -> 3-digit gutter width; line 1 sits right at the empty-vs-3-digit gutter boundary, line 2 always wraps
        val text = buildString {
            append("a".repeat(24)).append("\n")
            append("b".repeat(32)).append("\n")
            for (i in 3..120) append("line$i\n")
        }
        val seed = TextSeed(following = null, query = null, wrap = true, revision = 0)
        val ctl = TextController(log = false, follow = false, seed = seed, path = "/tmp/wrap.txt")
        val loaded = AtomicBoolean(false)
        withContent({
            Box(Modifier.width(240.dp).fillMaxHeight()) {
                TextPageView(
                    page("seeded-wrap", "/tmp/wrap.txt", seed = seed),
                    fetch = { PageServeClient.Response("text/plain", text.toByteArray()) },
                    tail = null,
                    controller = ctl,
                    onLoad = { w, _ -> if (w.load == "loaded") loaded.set(true) },
                )
            }
        }) {
            until { loaded.get() }
            val align = eval(ctl, """(() => {
                const gutter = document.getElementById('agterm-gutter');
                const tn = gutter && gutter.firstChild;
                const line1 = document.querySelectorAll('#agterm-code .agterm-line')[1];
                const line2 = document.querySelectorAll('#agterm-code .agterm-line')[2];
                if (!tn || !line1 || !line2) return 'missing';
                const idx3 = tn.data.indexOf('\n3\n') + 1;
                if (idx3 <= 0) return 'no-num-3';
                const gr = document.createRange();
                gr.setStart(tn, idx3);
                gr.setEnd(tn, idx3 + 1);
                const cw = document.createTreeWalker(line2, NodeFilter.SHOW_TEXT);
                const cn = cw.nextNode();
                if (!cn) return 'no-code-text';
                const cr = document.createRange();
                cr.setStart(cn, 0);
                cr.setEnd(cn, 1);
                const gTop = gr.getBoundingClientRect().top;
                const cTop = cr.getBoundingClientRect().top;
                const wrapped = line1.offsetHeight > 22;
                const ok = Math.abs(gTop - cTop) <= 2 ? 'true' : (gTop.toFixed(1) + 'vs' + cTop.toFixed(1));
                return [wrapped, ok].join('|');
            })()""")
            assertEquals("true|true", align)
        }
    }

    @Test fun wrappedJsonlKeepsOriginalLineGutterAndJump() {
        val jsonl = "{\"id\":1,\"msg\":\"${"w".repeat(200)}\"}\n{\"id\":2,\"tag\":\"target\"}\n{\"id\":3}\n"
        val ctl = TextController(log = false, follow = false, path = "/tmp/events.jsonl")
        val loaded = AtomicBoolean(false)
        withContent({
            TextPageView(
                page("jsonl", "/tmp/events.jsonl", line = 2),
                fetch = { PageServeClient.Response("text/plain", jsonl.toByteArray()) },
                tail = null,
                controller = ctl,
                onLoad = { w, _ -> if (w.load == "loaded") loaded.set(true) },
            )
        }) {
            until { loaded.get() }
            onMain {
                ctl.setExpand(true)
                ctl.setWrap(true)
            }
            val jsonlGutter = eval(ctl, """(() => {
                const gutter = document.getElementById('agterm-gutter');
                const g = gutter.textContent.split('\n');
                const nums = g.filter(x => x.length > 0);
                const band = document.querySelector('.agterm-band');
                const line4 = document.querySelectorAll('#agterm-code .agterm-line')[4];
                const pre = document.getElementById('agterm-pre');
                if (!band || !line4 || !gutter.firstChild) return 'missing';
                const bandTop = parseFloat(band.style.top);
                const rec2Top = pre.offsetTop + line4.offsetTop;
                const idx2 = gutter.firstChild.data.indexOf('\n2\n') + 1;
                const gr = document.createRange();
                gr.setStart(gutter.firstChild, idx2);
                gr.setEnd(gutter.firstChild, idx2 + 1);
                const cw = document.createTreeWalker(line4, NodeFilter.SHOW_TEXT);
                const cn = cw.nextNode();
                if (!cn) return 'no-code-text';
                const cr = document.createRange();
                cr.setStart(cn, 0);
                cr.setEnd(cn, 1);
                const gTop = gr.getBoundingClientRect().top;
                const cTop = cr.getBoundingClientRect().top;
                const aligned = Math.abs(gTop - cTop) <= 2 ? 'true' : (gTop.toFixed(1) + 'vs' + cTop.toFixed(1));
                return [nums.join(','), g.length > 11, Math.abs(bandTop - rec2Top) <= 2, aligned].join('|');
            })()""")
            assertEquals("1,2,3|true|true|true", jsonlGutter)
        }
    }

    @Test fun csvMultilineRecordKeepsOriginalLineGutterAndInteriorLineJump() {
        // Line 1: header; Lines 2 & 3: single quoted multiline record on shown row 1; Line 4: shown row 2
        val csv = "col1,col2\n\"rowA\nrowB\",val\nlast1,last2\n"
        val csvCtl = TextController(log = false, follow = false, path = "/tmp/data.csv")
        val csvLoaded = AtomicBoolean(false)
        withContent({
            TextPageView(
                page("csv", "/tmp/data.csv", line = 3),
                fetch = { PageServeClient.Response("text/plain", csv.toByteArray()) },
                tail = null,
                controller = csvCtl,
                onLoad = { w, _ -> if (w.load == "loaded") csvLoaded.set(true) },
            )
        }) {
            until { csvLoaded.get() }
            // Jumping to line 3 (the interior line of the multiline record) lands on shown row 1
            val csvCheck = eval(csvCtl, """(() => {
                const g = document.getElementById('agterm-gutter').textContent.split('\n').filter(x => x.length > 0);
                const band = document.querySelector('.agterm-band');
                const row1 = document.querySelectorAll('#agterm-code .agterm-line')[1];
                const pre = document.getElementById('agterm-pre');
                if (!band || !row1) return 'missing';
                const ok = Math.abs(parseFloat(band.style.top) - (pre.offsetTop + row1.offsetTop)) <= 2;
                return [g.join(','), ok].join('|');
            })()""")
            assertEquals("1,2,4|true", csvCheck)
        }
    }

    @Test fun largePlainFileUsesChunkedDomSupportsLateLineJumpAndLazySearch() {
        val big = buildString(260_000) {
            for (i in 1..20_000) {
                if (i == 19_500) append("NEEDLE_19500\n") else append("row $i\n")
            }
        }
        val ctl = TextController(log = false, follow = false, path = "/tmp/many.txt")
        val loaded = AtomicBoolean(false)
        withContent({
            TextPageView(
                page("big-plain", "/tmp/many.txt", line = 19_500),
                fetch = { PageServeClient.Response("text/plain", big.toByteArray()) },
                tail = null,
                controller = ctl,
                onLoad = { w, _ -> if (w.load == "loaded") loaded.set(true) },
            )
        }) {
            until { loaded.get() }
            val dom = eval(ctl, """[
                document.querySelectorAll('#agterm-code .agterm-chunk').length,
                document.querySelectorAll('#agterm-code .agterm-line').length,
                document.scrollingElement.scrollTop > 100000
            ].join('|')""")
            assertEquals("40|0|true", dom)

            onMain { ctl.search("NEEDLE_19500") }
            assertEquals(1, ctl.state.value.matches)
            assertEquals(1, ctl.state.value.current)
            assertEquals("NEEDLE_19500", eval(ctl, "agCurrentMatchLine()"))
        }
    }

    @Test fun chunkBoundaryBlankLinesKeepGutterAndTargetBandAligned() {
        // 4,001 lines -> chunked mode (500/chunk); blank lines at 500 and 1,000 sit on chunk boundaries;
        // line 1 is long enough to wrap when wrap=true.
        val text = buildString(64_000) {
            append("w".repeat(160)).append("\n")
            for (i in 2..4_001) {
                when (i) {
                    500, 1_000 -> append("\n")
                    1_001 -> append("MARKER_1001\n")
                    else -> append("r$i\n")
                }
            }
        }
        val ctl = TextController(log = false, follow = false, path = "/tmp/chunks.txt")
        val loaded = AtomicBoolean(false)
        withContent({
            TextPageView(
                page("chunk-blanks", "/tmp/chunks.txt", line = 1_001),
                fetch = { PageServeClient.Response("text/plain", text.toByteArray()) },
                tail = null,
                controller = ctl,
                onLoad = { w, _ -> if (w.load == "loaded") loaded.set(true) },
            )
        }) {
            until { loaded.get() }
            val probe = """(() => {
                const chunks = document.querySelectorAll('#agterm-code .agterm-chunk');
                const gutter = document.getElementById('agterm-gutter');
                const band = document.querySelector('.agterm-band');
                const c2 = chunks[2];
                if (!c2 || !c2.firstChild || !gutter || !gutter.firstChild || !band) return 'missing';
                const mIdx = c2.firstChild.data.indexOf('MARKER_1001');
                const gIdx = gutter.firstChild.data.indexOf('\n1001\n') + 1;
                if (mIdx < 0 || gIdx <= 0) return 'not-found';
                const cr = document.createRange();
                cr.setStart(c2.firstChild, mIdx);
                cr.setEnd(c2.firstChild, mIdx + 1);
                const gr = document.createRange();
                gr.setStart(gutter.firstChild, gIdx);
                gr.setEnd(gutter.firstChild, gIdx + 4);
                const cRect = cr.getBoundingClientRect();
                const gRect = gr.getBoundingClientRect();
                const bRect = band.getBoundingClientRect();
                const glyphAligned = Math.abs(gRect.top - cRect.top) <= 2 ? 'true' : (gRect.top.toFixed(1) + 'vs' + cRect.top.toFixed(1));
                const bandAligned = Math.abs((bRect.top + bRect.height / 2) - (cRect.top + cRect.height / 2)) <= 2 ? 'true' : (bRect.top.toFixed(1) + 'vs' + cRect.top.toFixed(1));
                return [chunks.length, glyphAligned, bandAligned].join('|');
            })()"""

            // Verify BEFORE running search in unwrapped mode
            assertEquals("9|true|true", eval(ctl, probe))

            // Verify BEFORE running search in wrapped mode too
            onMain { ctl.setWrap(true) }
            assertEquals("9|true|true", eval(ctl, probe))

            // Finally verify lazy search still finds MARKER_1001
            onMain { ctl.search("MARKER_1001") }
            assertEquals(1, ctl.state.value.matches)
            assertEquals("MARKER_1001", eval(ctl, "agCurrentMatchLine()"))
        }
    }

    @Test fun diffTracksFileOnScrollAndNavigatesAbove256KiBThreshold() {
        val filler = (1..3400).joinToString("\n") { " val line$it = \"${"x".repeat(70)}\"" }
        val tailLines = (1..160).joinToString("\n") { " val tail$it = $it" }
        val bigDiff = buildString {
            append("diff --git a/src/first.kt b/src/first.kt\n")
            append("--- a/src/first.kt\n")
            append("+++ b/src/first.kt\n")
            append("@@ -1,3402 +1,3402 @@\n")
            append("-val firstOld = 1\n")
            append("+val firstNew = 2\n")
            append(filler).append("\n")
            append(" val endFirst = true\n")
            append("diff --git a/src/second.kt b/src/second.kt\n")
            append("--- a/src/second.kt\n")
            append("+++ b/src/second.kt\n")
            append("@@ -1,162 +1,162 @@\n")
            append("-val secondOld = 1\n")
            append("+val SECOND_MARKER = 2\n")
            append(tailLines).append("\n")
            append(" val keep = 3\n")
        }
        assertTrue("diff must exceed 256 KiB", TextPage.utf8Bytes(bigDiff) > TextPage.MAX_HIGHLIGHT_BYTES)

        val ctl = TextController(log = false, follow = false, path = "/tmp/big.patch")
        val loaded = AtomicBoolean(false)
        withContent({
            TextPageView(
                page("big-diff", "/tmp/big.patch"),
                fetch = { PageServeClient.Response("text/plain", bigDiff.toByteArray()) },
                tail = null,
                controller = ctl,
                onLoad = { w, _ -> if (w.load == "loaded") loaded.set(true) },
            )
        }) {
            until { loaded.get() }
            assertEquals(TextState.Files(2, 1, "src/first.kt"), ctl.state.value.files)
            assertEquals(2, ctl.state.value.changes?.count)
            assertEquals("0", eval(ctl, "document.querySelectorAll('#agterm-code .hljs-keyword').length"))
            assertTrue(eval(ctl, "document.querySelectorAll('.agterm-added').length").toInt() >= 2)

            onMain { ctl.search("SECOND_MARKER") }
            assertEquals(1, ctl.state.value.matches)

            eval(ctl, "window.scrollTo(0, document.documentElement.scrollHeight)")
            until { ctl.state.value.files == TextState.Files(2, 2, "src/second.kt") }

            val stepped = onMain { ctl.stepChange(true) }
            assertTrue(stepped != null && stepped.count == 2 && stepped.current in 1..2)
        }
    }

    @Test fun logHideAloneShiftOrdinalAppendRotationAndStaleLateRead() {
        val s1 = stamp(inode = 10, size = 20)
        val sStale = stamp(inode = 10, size = 999)
        val s2 = stamp(inode = 10, size = 35)
        val s3 = stamp(inode = 10, size = 8)

        val phase = AtomicInteger(0)
        val readyForStale = AtomicBoolean(false)
        val resumeStamp = AtomicReference<JsonObject?>(null)
        val inFlightStarted = CountDownLatch(1)
        val releaseStale = CountDownLatch(1)
        val staleReleasedCleanly = AtomicBoolean(false)
        val staleReturned = CountDownLatch(1)
        val unchangedDone = CountDownLatch(1)
        val appendDone = CountDownLatch(1)
        val allowRotate = AtomicBoolean(false)
        val rotateDone = CountDownLatch(1)

        val ctl = TextController(log = true, follow = true, path = "/tmp/app.log")
        var active by mutableStateOf(true)
        val activeCommitted = AtomicBoolean(true)
        val loaded = AtomicBoolean(false)

        withContent({
            SideEffect { activeCommitted.set(active) }
            TextPageView(
                page("log-test", "/tmp/app.log", log = TextLog(tail = 100, follow = true)),
                fetch = { error("unused") },
                tail = { reqStamp ->
                    when (phase.get()) {
                        0 -> {
                            phase.set(1)
                            // Line 0: "err zero" (match 1), Line 1: "err one" (match 2), Line 2: "ok"
                            PageServeClient.LogRead(s1, 0, "err zero\nerr one\nok\n".toByteArray())
                        }
                        1 -> if (!readyForStale.get()) null else {
                            phase.set(2)
                            inFlightStarted.countDown()
                            staleReleasedCleanly.set(releaseStale.await(15, TimeUnit.SECONDS))
                            staleReturned.countDown()
                            PageServeClient.LogRead(sStale, 0, "STALE_CORRUPT\n".toByteArray())
                        }
                        2 -> {
                            phase.set(3)
                            resumeStamp.set(reqStamp)
                            unchangedDone.countDown()
                            null
                        }
                        3 -> {
                            phase.set(4)
                            appendDone.countDown()
                            // Drops earlier MATCHING line "err zero\n" (9 bytes -> offset=4 + "zero\n"=5 -> startOffset=9),
                            // and appends "err tail\n": match 2 ("err one") MUST shift from ordinal 2 -> 1!
                            PageServeClient.LogRead(s2, 4, "zero\nerr one\nok\nerr tail\n".toByteArray())
                        }
                        else -> if (!allowRotate.get()) null else {
                            rotateDone.countDown()
                            PageServeClient.LogRead(s3, 0, byteArrayOf(0, 0) + "fresh\n".toByteArray())
                        }
                    }
                },
                controller = ctl,
                active = active,
                onLoad = { w, _ -> if (w.load == "loaded") loaded.set(true) },
            )
        }) { scenario ->
            until { loaded.get() }
            assertEquals(s1, ctl.logTracker.stamp)
            assertEquals(3, ctl.state.value.log?.lines)

            // Fresh search while following picks last hit (2 of 2 = "err one") and keeps following
            onMain { ctl.search("err") }
            assertEquals(2, ctl.state.value.matches)
            assertEquals(2, ctl.state.value.current)
            assertEquals("err one", eval(ctl, "agCurrentMatchLine()"))
            assertEquals(true, ctl.state.value.following)

            // Zero-hit step keeps following
            onMain {
                ctl.search("no-such-token")
                ctl.step(true)
            }
            assertEquals(true, ctl.state.value.following)

            // Restore active search on "err" (anchored on line 1 = "err one", ordinal 2/2)
            onMain { ctl.search("err") }
            assertEquals(2, ctl.state.value.current)

            // Hide ALONE (without setting following=false!) while tick #2 is in flight;
            // gate tick #2 until search setup completes so slow emulator ticks never time out releaseStale early
            readyForStale.set(true)
            assertTrue(inFlightStarted.await(5, TimeUnit.SECONDS))
            scenario.onActivity { active = false }
            until { !activeCommitted.get() }
            releaseStale.countDown()
            assertTrue(staleReturned.await(5, TimeUnit.SECONDS))
            assertTrue("stale read must not have timed out before hide", staleReleasedCleanly.get())
            scenario.onActivity {}

            assertEquals(true, ctl.state.value.following)
            assertEquals(s1, ctl.logTracker.stamp)
            assertFalse(eval(ctl, "document.getElementById('agterm-code').textContent").contains("STALE_CORRUPT"))

            // Unhide -> sends preserved s1, gets unchanged (null), keeps s1
            scenario.onActivity { active = true }
            assertTrue(unchangedDone.await(5, TimeUnit.SECONDS))
            assertEquals(s1, resumeStamp.get())
            assertEquals(s1, ctl.logTracker.stamp)

            // Append dropping earlier matching line "err zero" + adding "err tail":
            // surviving match "err one" MUST shift ordinal 2 -> 1 (not pick last match 2 "err tail")!
            assertTrue(appendDone.await(5, TimeUnit.SECONDS))
            until { ctl.logTracker.stamp == s2 && ctl.state.value.current == 1 }
            assertEquals(2, ctl.state.value.matches)
            assertEquals("err one", eval(ctl, "agCurrentMatchLine()"))

            // Stepping on a non-zero match pauses follow and syncs following = false to Kotlin
            onMain { ctl.step(true) }
            assertEquals(2, ctl.state.value.current)
            assertEquals("err tail", eval(ctl, "agCurrentMatchLine()"))
            assertEquals(false, ctl.state.value.following)

            // Resume -> copytruncate rotation with NUL hole advances stamp to s3 cleanly
            allowRotate.set(true)
            onMain { ctl.setFollowing(true) }
            assertTrue(rotateDone.await(5, TimeUnit.SECONDS))
            until { ctl.logTracker.stamp == s3 && ctl.state.value.log?.lines == 1 }
            assertEquals("fresh", eval(ctl, "document.getElementById('agterm-code').textContent.trim()"))
            assertEquals(false, ctl.state.value.log?.unreadable)
        }
    }

    @Test fun cancelledRenderCallbackAfterDomUpdateDoesNotDoubleShiftAnchor() {
        val s1 = stamp(inode = 10, size = 20)
        val s2 = stamp(inode = 10, size = 35)
        val phase = AtomicInteger(0)
        val readyForS2 = AtomicBoolean(false)
        val domUpdated = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val resumePollDone = CountDownLatch(1)
        val armed = AtomicBoolean(false)

        val ctl = TextController(log = true, follow = true, path = "/tmp/replay.log")
        var active by mutableStateOf(true)
        val activeCommitted = AtomicBoolean(true)
        val loaded = AtomicBoolean(false)

        ctl.beforeRenderResult = {
            if (armed.compareAndSet(true, false)) {
                domUpdated.countDown()
                kotlinx.coroutines.withContext(Dispatchers.IO) { releaseCallback.await(15, TimeUnit.SECONDS) }
            }
        }

        withContent({
            SideEffect { activeCommitted.set(active) }
            TextPageView(
                page("log-replay", "/tmp/replay.log", log = TextLog(tail = 100, follow = true)),
                fetch = { error("unused") },
                tail = { reqStamp ->
                    when (phase.get()) {
                        0 -> {
                            phase.set(1)
                            PageServeClient.LogRead(s1, 0, "err zero\nerr one\nok\n".toByteArray())
                        }
                        1 -> if (!readyForS2.get()) null else {
                            phase.set(2)
                            armed.set(true)
                            PageServeClient.LogRead(s2, 4, "zero\nerr one\nok\nerr tail\n".toByteArray())
                        }
                        else -> {
                            // No further append: Mac sees stale s1 != s2 and returns s2 again
                            if (reqStamp == s1) {
                                resumePollDone.countDown()
                                PageServeClient.LogRead(s2, 4, "zero\nerr one\nok\nerr tail\n".toByteArray())
                            } else null
                        }
                    }
                },
                controller = ctl,
                active = active,
                onLoad = { w, _ -> if (w.load == "loaded") loaded.set(true) },
            )
        }) { scenario ->
            until { loaded.get() }
            onMain { ctl.search("err") }
            assertEquals(2, ctl.state.value.current)
            assertEquals("err one", eval(ctl, "agCurrentMatchLine()"))

            // Wait until tick #2 has ALREADY updated WebView DOM to s2, then hide before Kotlin accepts callback
            readyForS2.set(true)
            assertTrue(domUpdated.await(5, TimeUnit.SECONDS))
            assertTrue(eval(ctl, "document.getElementById('agterm-code').textContent").contains("err tail"))
            scenario.onActivity { active = false }
            until { !activeCommitted.get() }
            releaseCallback.countDown()
            scenario.onActivity {}

            // Kotlin kept s1 because render callback was cancelled before commit
            assertEquals(s1, ctl.logTracker.stamp)

            // Resume with no further append: replayed s1->s2 must NOT double-shift "err one" off line 0!
            scenario.onActivity { active = true }
            assertTrue(resumePollDone.await(5, TimeUnit.SECONDS))
            until { ctl.logTracker.stamp == s2 }
            assertEquals(2, ctl.state.value.matches)
            assertEquals(1, ctl.state.value.current)
            assertEquals("err one", eval(ctl, "agCurrentMatchLine()"))
        }
    }

    @Test fun cancelledRenderCallbackThenAppendWhileHiddenPreservesMatch() {
        val s1 = stamp(inode = 10, size = 20)
        val s2 = stamp(inode = 10, size = 35)
        val s3 = stamp(inode = 10, size = 46)
        val phase = AtomicInteger(0)
        val readyForS2 = AtomicBoolean(false)
        val domUpdated = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val resumePollDone = CountDownLatch(1)
        val armed = AtomicBoolean(false)

        val ctl = TextController(log = true, follow = true, path = "/tmp/replay-s3.log")
        var active by mutableStateOf(true)
        val activeCommitted = AtomicBoolean(true)
        val loaded = AtomicBoolean(false)

        ctl.beforeRenderResult = {
            if (armed.compareAndSet(true, false)) {
                domUpdated.countDown()
                kotlinx.coroutines.withContext(Dispatchers.IO) { releaseCallback.await(15, TimeUnit.SECONDS) }
            }
        }

        withContent({
            SideEffect { activeCommitted.set(active) }
            TextPageView(
                page("log-replay-s3", "/tmp/replay-s3.log", log = TextLog(tail = 100, follow = true)),
                fetch = { error("unused") },
                tail = { reqStamp ->
                    when (phase.get()) {
                        0 -> {
                            phase.set(1)
                            PageServeClient.LogRead(s1, 0, "err zero\nerr one\nok\n".toByteArray())
                        }
                        1 -> if (!readyForS2.get()) null else {
                            phase.set(2)
                            armed.set(true)
                            PageServeClient.LogRead(s2, 4, "zero\nerr one\nok\nerr tail\n".toByteArray())
                        }
                        else -> {
                            // Another line appended while hidden: Mac sees stale s1 != s3 and returns s3
                            if (reqStamp == s1) {
                                resumePollDone.countDown()
                                PageServeClient.LogRead(s3, 4, "zero\nerr one\nok\nerr tail\nerr newer\n".toByteArray())
                            } else null
                        }
                    }
                },
                controller = ctl,
                active = active,
                onLoad = { w, _ -> if (w.load == "loaded") loaded.set(true) },
            )
        }) { scenario ->
            until { loaded.get() }
            onMain { ctl.search("err") }
            assertEquals(2, ctl.state.value.current)
            assertEquals("err one", eval(ctl, "agCurrentMatchLine()"))

            // Tick #2 renders s2 into WebView DOM, then hide cancels Kotlin callback so Kotlin keeps s1
            readyForS2.set(true)
            assertTrue(domUpdated.await(5, TimeUnit.SECONDS))
            assertTrue(eval(ctl, "document.getElementById('agterm-code').textContent").contains("err tail"))
            scenario.onActivity { active = false }
            until { !activeCommitted.get() }
            releaseCallback.countDown()
            scenario.onActivity {}
            assertEquals(s1, ctl.logTracker.stamp)

            // Unhide -> Mac returns s3 (same inode/startOffset as DOM's s2, appended "err newer"):
            // DOM computes S2->S3 shift directly, so "err one" stays match 1 of 3 instead of jumping to "err newer"!
            scenario.onActivity { active = true }
            assertTrue(resumePollDone.await(5, TimeUnit.SECONDS))
            until { ctl.logTracker.stamp == s3 }
            assertEquals(3, ctl.state.value.matches)
            assertEquals(1, ctl.state.value.current)
            assertEquals("err one", eval(ctl, "agCurrentMatchLine()"))
        }
    }

    @Test fun cancelledRenderCallbackThenCrlfRollingWindowPreservesMatch() {
        // Exact CRLF rolling-window regression: tail=3, offset=0 full reads.
        // S1: "ok\r\nerr one\r\n" (13B)
        // S2: "ok\r\nerr one\r\nerr tail\r\n" (23B, rendered in DOM, Kotlin ack cancelled -> Kotlin keeps S1)
        // S3: "ok\r\nerr one\r\nerr tail\r\nerr newer\r\n" (34B) -> tail=3 drops "ok\r\n" (4 raw bytes -> startOffset=4)
        val b1 = "ok\r\nerr one\r\n".toByteArray()
        val b2 = "ok\r\nerr one\r\nerr tail\r\n".toByteArray()
        val b3 = "ok\r\nerr one\r\nerr tail\r\nerr newer\r\n".toByteArray()
        val s1 = stamp(inode = 10, size = b1.size.toLong())
        val s2 = stamp(inode = 10, size = b2.size.toLong())
        val s3 = stamp(inode = 10, size = b3.size.toLong())

        val phase = AtomicInteger(0)
        val readyForS2 = AtomicBoolean(false)
        val domUpdated = CountDownLatch(1)
        val releaseCallback = CountDownLatch(1)
        val resumePollDone = CountDownLatch(1)
        val armed = AtomicBoolean(false)

        val ctl = TextController(log = true, follow = true, path = "/tmp/crlf-roll.log")
        var active by mutableStateOf(true)
        val activeCommitted = AtomicBoolean(true)
        val loaded = AtomicBoolean(false)

        ctl.beforeRenderResult = {
            if (armed.compareAndSet(true, false)) {
                domUpdated.countDown()
                kotlinx.coroutines.withContext(Dispatchers.IO) { releaseCallback.await(15, TimeUnit.SECONDS) }
            }
        }

        withContent({
            SideEffect { activeCommitted.set(active) }
            TextPageView(
                page("log-crlf-roll", "/tmp/crlf-roll.log", log = TextLog(tail = 3, follow = true)),
                fetch = { error("unused") },
                tail = { reqStamp ->
                    when (phase.get()) {
                        0 -> {
                            phase.set(1)
                            PageServeClient.LogRead(s1, 0, b1)
                        }
                        1 -> if (!readyForS2.get()) null else {
                            phase.set(2)
                            armed.set(true)
                            PageServeClient.LogRead(s2, 0, b2)
                        }
                        else -> {
                            if (reqStamp == s1) {
                                resumePollDone.countDown()
                                PageServeClient.LogRead(s3, 0, b3)
                            } else null
                        }
                    }
                },
                controller = ctl,
                active = active,
                onLoad = { w, _ -> if (w.load == "loaded") loaded.set(true) },
            )
        }) { scenario ->
            until { loaded.get() }
            onMain { ctl.search("err") }
            assertEquals(1, ctl.state.value.current)
            assertEquals("err one", eval(ctl, "agCurrentMatchLine()"))

            // S2 reaches DOM, then hide cancels Kotlin callback so Kotlin still holds S1
            readyForS2.set(true)
            assertTrue(domUpdated.await(5, TimeUnit.SECONDS))
            assertTrue(eval(ctl, "document.getElementById('agterm-code').textContent").contains("err tail"))
            scenario.onActivity { active = false }
            until { !activeCommitted.get() }
            releaseCallback.countDown()
            scenario.onActivity {}
            assertEquals(s1, ctl.logTracker.stamp)

            // Resume -> S3 drops "ok\r\n" (4 raw bytes -> startOffset=4); rawLineBytes=[4,9,10] drops exactly 1 line
            // without cutting into "err one", so "err one" stays match 1 of 3!
            scenario.onActivity { active = true }
            assertTrue(resumePollDone.await(5, TimeUnit.SECONDS))
            until { ctl.logTracker.stamp == s3 }
            assertEquals(3, ctl.state.value.matches)
            assertEquals(1, ctl.state.value.current)
            assertEquals("err one", eval(ctl, "agCurrentMatchLine()"))
        }
    }
}
