package dev.agdroid.ssh

import dev.agdroid.core.ReviewAnchor
import dev.agdroid.core.ReviewEdit
import dev.agdroid.core.ReviewExit
import dev.agdroid.core.ReviewFailure
import dev.agdroid.core.ReviewLines
import dev.agdroid.core.ReviewModel
import dev.agdroid.core.ReviewShownFile
import dev.agdroid.core.ReviewView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Набранное в проверке доходит до ведущего и не теряется молча (iOS `ReviewChannelTests`). */
class ReviewReplicaTest {
    private val mac = FakeMac()
    private val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
    private val conn = HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone))
    private val executor = Executors.newSingleThreadExecutor()
    private val main = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val origin = Origin()
    private val second = ReviewAnchor(lines = ReviewLines(2, 2))

    @After fun tearDown() { scope.cancel(); conn.close(); executor.shutdown(); mac.close() }

    /** Ведущий проверки: держит заметки и номер правки, старой правке отвечает `stale`. */
    private inner class Origin {
        val id = "0E7C2B7A-3F0B-4B3B-9B57-000000000001"
        val notes = LinkedHashMap<String, String>()
        var revision = 0
        var kind = "document"
        val requests = CopyOnWriteArrayList<String>()
        /** Ответить на правку по-своему; null — как обычно. */
        @Volatile var onEdit: ((String) -> String?)? = null
        @Volatile var onLater: () -> Unit = {}
        @Volatile var silent = false
        val texts: List<String> get() = synchronized(this) { notes.values.toList() }

        fun publish() = synchronized(this) {
            val list = notes.entries.joinToString(",") { """{"anchor":${it.key},"text":"${it.value}"}""" }
            mac.pageFiles["state"] = "" to """{"draft":{"notes":[$list],"replies":{},"revision":$revision},"fit":false,"lossy":false,"readable":true,"review":{"cards":[],"id":"$id","kind":"$kind","path":"\/tmp\/plan.txt","title":"plan"},"unsaved":false,"wholeFits":false}""".toByteArray()
        }

        /** Правка с самого мака: командой или другим экраном. */
        fun change(anchor: String, text: String) { synchronized(this) { notes[anchor] = text; revision++ }; publish(); say("""{"refresh":{}}""") }

        fun say(push: String) = mac.pageSay!!("""{"data":"${Base64.getEncoder().encodeToString(push.toByteArray())}","id":0,"kind":"review.push"}""")

        fun answer(request: String): String? {
            requests += request
            if (silent) return null
            val (name, body) = Json.parseToJsonElement(request).jsonObject.entries.single()
            val at = (body as JsonObject)["revision"]?.jsonPrimitive?.content?.toInt()
            if (at != null && at != revision) return """{"failed":{"_0":{"stale":{"_0":$revision}}}}"""
            if (name == "later") onLater()
            if (name == "edit") {
                onEdit?.invoke(request)?.let { return it }
                val note = body.getValue("_0").jsonObject.getValue("note").jsonObject
                synchronized(this) { notes[note.getValue("_0").toString()] = (note.getValue("_1") as JsonPrimitive).content; revision++ }
                publish()
            }
            return done()
        }
        fun done(revision: Int = this.revision) = """{"done":{"revision":$revision}}"""
    }

    private fun open(): ReviewReplica = runBlocking(main) {
        origin.publish()
        mac.pageFiles["text"] = "" to "one\ntwo\nthree\n".toByteArray()
        mac.pageFiles["pictures"] = "" to """{"cards":{},"document":{}}""".toByteArray()
        mac.review = origin::answer
        val token = "T${mac.commands.size}"
        mac.pageTokens += token
        ReviewReplica(conn.pageServe(token), scope).also { it.load() }
    }

    private fun ReviewReplica.note(text: String, at: ReviewAnchor = second) = runBlocking(main) { apply(ReviewEdit.Note(at, text)) }
    private fun ReviewReplica.until(what: (ReviewView) -> Boolean) = runBlocking { withTimeout(5000) { view.first { it != null && what(it) }!! } }
    private fun until(what: () -> Boolean) { val end = System.nanoTime() + 5_000_000_000; while (!what()) { check(System.nanoTime() < end) { "not in time" }; Thread.sleep(5) } }

    @Test fun aChangeOnTheMacNeverDropsWhatIsBeingTyped() {
        val screen = open()
        synchronized(origin) { origin.notes["{}"] = "from a script"; origin.revision++ } // мак ещё не сказал об этом телефону
        origin.publish()
        assertNull(screen.note("first", ReviewAnchor(lines = ReviewLines(1, 1)))) // её ведущий вернёт как `stale`
        assertNull(screen.note("ty"))
        assertNull(screen.note("typed"))
        assertEquals("typed", screen.view.value!!.draft.note(second))
        val shown = screen.until { !it.saving }
        assertEquals(listOf("from a script", "first", "typed"), origin.texts)
        assertEquals("from a script", shown.draft.note(ReviewAnchor()))
        assertEquals("typed", shown.draft.note(second))
    }

    // правку на маке прочитали раньше, чем пришёл ответ на свою: старый текст ложился поверх нового
    @Test fun aLateReceiptDoesNotCoverANewerChange() {
        val screen = open()
        origin.onEdit = {
            origin.revision++
            origin.change("""{"lines":{"first":2,"last":2}}""", "the Mac's")
            until { screen.view.value!!.draft.revision == 2 }
            origin.done(revision = 1)
        }
        screen.note("mine")
        assertEquals("the Mac's", screen.until { !it.saving }.draft.note(second))
    }

    @Test fun aFlushTakesTheOpenEditorAndHoldsInputUntilItsOwnResume() {
        val screen = open()
        screen.saveScreen = { screen.apply(ReviewEdit.Note(second, "half a sent")) }
        origin.say("""{"flush":{"_0":"F-1"}}""")
        until { origin.requests.any { "flushed" in it } }
        assertEquals("""{"flushed":{"_0":"F-1","_1":{"saved":{}}}}""", origin.requests.single { "flushed" in it })
        assertEquals(listOf("half a sent"), origin.texts)
        assertNotNull(screen.note("more"))
        origin.say("""{"resume":{"_0":"ANOTHER"}}""")
        origin.change("{}", "from a script")
        assertNotNull(screen.until { it.draft.notes.size == 2 }.pause)
        origin.say("""{"resume":{"_0":"F-1"}}""")
        screen.until { it.pause == null }
        assertNull(screen.note("more"))
    }

    @Test fun textCutOffByALostConnectionIsNeverCalledSaved() {
        val screen = open()
        origin.silent = true
        screen.note("cut off")
        until { origin.requests.any { "cut off" in it } }
        mac.pageServeDrop!!()
        assertEquals(ReviewView.Problem.MayBeLost, screen.until { it.problem != null }.problem)
        assertNotNull(runBlocking(main) { screen.submit() })
        assertNotNull(screen.note("one more key"))
        origin.silent = false
        val next = open()
        assertEquals(ReviewView.Problem.MayBeLost, next.view.value!!.problem)
        next.note("typed again")
        assertNull(next.until { !it.saving }.problem)
    }

    @Test fun lastWordsArriveAfterThePageIsGone() {
        val screen = open()
        screen.saveScreen = { screen.apply(ReviewEdit.Note(second, "last words")) }
        runBlocking(main) { withTimeout(5000) { screen.finish() } }
        assertEquals(listOf("last words"), origin.texts)
        assertEquals("""{"flushed":{"_1":{"saved":{}}}}""", origin.requests.last { "flushed" in it })
        assertFalse(origin.id in ReviewLosses.ids.value)
    }

    // ведущий убирает страницу раньше, чем телефон прочтёт его ответ: набранное считалось бы потерянным
    @Test fun aReviewPutOffTakesWhatWasTypedAlong() {
        val screen = open()
        val held = CountDownLatch(1)
        origin.onLater = { held.await(5, TimeUnit.SECONDS) }
        screen.saveScreen = { screen.apply(ReviewEdit.Note(second, "just typed")) }
        val exit = scope.async { screen.exit(ReviewExit.LATER) }
        until { origin.requests.any { "later" in it } }
        assertEquals(listOf("just typed"), origin.texts)
        val finish = scope.async { screen.finish() }
        held.countDown()
        runBlocking { withTimeout(5000) { assertNull(exit.await()); finish.await() } }
        assertFalse(origin.id in ReviewLosses.ids.value)
    }

    @Test fun submitSendsOnlyWhatThePersonHasSeen() {
        val screen = open()
        val held = CountDownLatch(1)
        origin.onEdit = { held.await(5, TimeUnit.SECONDS); null }
        screen.note("typed")
        val first = scope.async { screen.submit() }
        screen.until { it.pause != null }
        assertNotNull(screen.note("typed after Submit"))
        until { origin.requests.any { "typed" in it } }
        origin.change("{}", "from a script")
        screen.until { it.draft.notes.size == 2 && it.draft.revision == 1 }
        held.countDown()
        assertTrue(runBlocking { withTimeout(5000) { first.await() } } is ReviewFailure.Stale)
        assertTrue(origin.requests.none { "submit" in it })
        assertNull(runBlocking(main) { withTimeout(5000) { screen.submit() } })
        assertEquals("""{"submit":{"revision":${origin.revision}}}""", origin.requests.last { "submit" in it })
    }

    @Test fun aRefusedOrUnsavedEditIsSaid() {
        val screen = open()
        origin.onEdit = { """{"failed":{"_0":{"notSaved":{"_0":"disk full"}}}}""" }
        screen.note("kept in memory")
        assertEquals("kept in memory", screen.until { it.unsaved }.draft.note(second))
        origin.onEdit = { """{"failed":{"_0":{"refused":{"_0":"no such line"}}}}""" }
        origin.revision = 1
        screen.note("refused")
        assertEquals(ReviewView.Problem.Refused(ReviewFailure.Refused("no such line")), screen.until { it.problem != null }.problem)
        origin.say("""{"flush":{"_0":"F-1"}}""")
        until { origin.requests.any { "F-1" in it } }
        assertTrue(origin.requests.single { "F-1" in it }.contains("""{"refused":{"_0":"no such line"}}"""))
    }

    private val inFile = ReviewAnchor("a.txt", lines = ReviewLines(1, 1))
    private fun openFolder(): ReviewReplica { origin.kind = "folder"; return open().also { runBlocking(main) { it.file = ReviewShownFile("a.txt", 3) } } }

    // «Сохранить» закрыло редактор раньше, чем мак отказал: текста больше нигде нет
    @Test fun aNoteRefusedAfterSaveComesBackToItsEditor() {
        val screen = openFolder()
        val model = runBlocking(main) { ReviewModel(screen.state!!.review, screen, scope) }
        val held = CountDownLatch(1)
        origin.onEdit = { held.await(5, TimeUnit.SECONDS); """{"failed":{"_0":{"refused":{"_0":"the version is gone"}}}}""" }
        runBlocking(main) { assertTrue(model.open(ReviewModel.Target.Note(inFile))); model.typed("long thought"); assertTrue(model.save()); assertNull(model.editor) }
        held.countDown()
        until { model.editor?.text == "long thought" }
        assertEquals("3", Json.parseToJsonElement(origin.requests.first { "edit" in it }).jsonObject.getValue("edit").jsonObject.getValue("version").jsonPrimitive.content)
        // на этой версии больше не писать, а сам текст остаётся в редакторе
        runBlocking(main) { assertFalse(model.save()); assertEquals("long thought", model.editor!!.text); model.cancelEditor() }
        assertNull(screen.until { it.problem == null && !it.saving }.draft.note(inFile))
    }

    @Test fun cancellingDoesNotUndoWhatTheMacWroteMeanwhile() {
        val screen = openFolder()
        val model = runBlocking(main) { ReviewModel(screen.state!!.review, screen, scope) }
        val held = CountDownLatch(1)
        origin.onEdit = { held.await(5, TimeUnit.SECONDS); """{"failed":{"_0":{"stale":{"_0":1}}}}""" }
        runBlocking(main) { model.open(ReviewModel.Target.Note(inFile)); model.typed("half"); assertTrue(model.store()) }
        until { origin.requests.any { "half" in it } }
        runBlocking(main) { model.cancelEditor() } // отмена ждёт за набранным
        origin.onEdit = null
        origin.change("""{"lines":{"first":1,"last":1},"path":"a.txt"}""", "the Mac's")
        until { screen.view.value!!.draft.note(inFile) == "the Mac's" }
        held.countDown()
        assertEquals("the Mac's", screen.until { !it.saving }.draft.note(inFile))
        runBlocking(main) { withTimeout(5000) { screen.settled() } }
        assertTrue("the Mac's" in origin.texts)
    }
}
