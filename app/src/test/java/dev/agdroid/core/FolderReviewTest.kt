package dev.agdroid.core

import dev.agdroid.core.FileListing.Entry
import dev.agdroid.core.ReviewModel.Target
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Проверка папки: заметка не теряется и не ложится на текст, которого человек не видел (iOS `PhoneFiles`, agtermCore `ReviewVersions`). */
class FolderReviewTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val card = ReviewCard("A1", ReviewCard.Kind.QUESTION, "Why?", ReviewAnchor("b.txt", lines = ReviewLines(2, 2)))
    private val review = Review("R", "r", "/r", ReviewKind.FOLDER, listOf(card))
    private val holder = HeldReview(ReviewDraft(revision = 1))
    private val asked = mutableListOf<FolderRequest>()
    /** Что в файлах сейчас; версия мака — новая на каждое чтение, пока на файле нет заметки. */
    private val texts = mutableMapOf("a.txt" to 1, "b.txt" to 1)
    private val copies = mutableMapOf<String, FolderAnswer.Copied>()
    private var versions = 0
    private var copying: CompletableDeferred<Unit>? = null
    private val ticks = mutableListOf<CompletableDeferred<Unit>>()

    /** Страница проверки: что на ней показано и уходит ли с неё редактор. */
    private val page = object : FolderReview {
        override val hasFailed = false
        override var isMoving = false
        var shown = ReviewPage.File() to 0
        var answers = true
        val went = mutableListOf<Pair<Target, Boolean>>()
        override fun load() {}
        override suspend fun ready() = true
        override suspend fun leaveFile() = answers && review().leave()
        override suspend fun read(copied: FolderAnswer.Copied) = FolderReview.Text(ReviewContent.document(copied.content, false))
        override suspend fun show(file: ReviewPage.File, text: FolderReview.Text?, isWanted: () -> Boolean, shown: () -> Unit): Boolean {
            if (!isWanted()) return false
            this.shown = file to (text?.document?.lines?.single()?.substringAfterLast(' ')?.toInt() ?: 0)
            shown()
            return true
        }
        override fun go(target: Target, writes: Boolean) { went += target to writes }
    }
    private fun review() = model
    private val model = ReviewModel(review, holder, scope)

    private val files = FolderModel("/r", scope, ask = { r ->
        asked += r
        when (r) {
            is FolderRequest.Open -> FolderAnswer.Opened("/r", true, emptyList(), FolderAnswer.Start(FolderAnswer.Place(), null, null, null))
            is FolderRequest.List -> FolderAnswer.Listed(1, FileListing(listOf(Entry("a.txt"), Entry("b.txt")), "main").takeIf { r.known != 1 }, r.shown?.let(::stamp))
            is FolderRequest.Find -> FolderAnswer.Found(Entry(r.path))
            is FolderRequest.File -> FolderAnswer.File("/r/${r.path}", stamp(r.path), FolderAnswer.Changes("@@ -1 +1 @@\n-x\n+y\n", emptyList()), Entry(r.path), null)
            is FolderRequest.Copy -> {
                copying?.await()
                copies[r.path] ?: FolderAnswer.Copied(r.path, ++versions, "text ${texts[r.path]}", null, r.path in model.draft.paths(review), null, stamp(r.path))
            }
            is FolderRequest.Keeps -> FolderAnswer.Kept(null)
        }
    }, work = kotlin.coroutines.EmptyCoroutineContext, now = { 0 }, pause = { CompletableDeferred<Unit>().also { ticks += it }.await() }, page = page)

    init {
        model.onChange = files::reviewChanged
        files.reviewRead(model, holder)
        files.setOnScreen(true)
        files.start()
    }

    @After fun tearDown() { files.close(); model.close() }

    private fun stamp(path: String) = buildJsonObject { put("size", JsonPrimitive(texts[path])) }
    private fun tap(path: String) = files.tapped(files.view.value.tree.rows.single { it.path == path })
    private fun tick() { ticks.last().complete(Unit) }
    private fun at(path: String) = ReviewAnchor(path, lines = ReviewLines(1, 1))
    /** Экран говорит о каждом действии с редактором, как после сообщения страницы. */
    private fun <T> act(f: () -> T): T = f().also { files.reviewChanged() }
    private val front get() = files.view.value.front

    @Test fun theTextUnderANoteBeingTypedStaysWhenTheFileIsRewritten() {
        tap("a.txt")
        assertTrue(files.canWrite(at("a.txt")) && act { model.open(Target.Note(at("a.txt"))) })
        val version = holder.file!!.version
        model.typed("mine")
        texts["a.txt"] = 2
        tick()
        assertEquals(1, page.shown.second)
        // мак обязан хранить версию, на которой пишут
        assertEquals(version, (asked.last { it is FolderRequest.Keeps } as FolderRequest.Keeps).reading.editing)
        act { model.deleteText() }
        assertEquals("без заметки показан новый текст", 2, page.shown.second)
    }

    @Test fun aFileIsNotLeftUntilItsNoteIsSafe() {
        tap("a.txt")
        act { model.open(Target.Note(at("a.txt"))); model.typed("mine") }
        page.answers = false
        files.back(); assertEquals("a.txt", front?.path)
        tap("b.txt"); assertEquals("a.txt" to "a.txt", front?.path to files.view.value.tree.selected)
        assertEquals("the open note could not be saved", scope.async { files.openFile("b.txt") }.getCompleted())
        assertFalse(scope.async { files.diff("on") }.getCompleted().first)
        page.answers = true
        tap("b.txt")
        assertEquals("b.txt", front?.path)
        assertEquals("mine", model.draft.note(at("a.txt")))
        assertFalse(page.isMoving)
    }

    @Test fun aCardOfAnotherFileOpensThatFileEvenFromChanges() {
        tap("a.txt"); files.setDiff(true)
        assertTrue("над изменениями заметок нет", page.shown.first.path == null && front?.changes != null)
        files.jump(Target.Card("A1"), writes = true)
        assertEquals(ReviewPage.File("b.txt", hasText = true), page.shown.first)
        assertEquals(listOf<Pair<Target, Boolean>>(Target.Card("A1") to true), page.went)
        assertFalse(files.view.value.diff)
    }

    // чтение сменилось более поздним: версию из прежнего ответа мак мог уже выбросить
    @Test fun aVersionTheMacMayHaveDroppedIsAskedForAgain() {
        tap("a.txt")
        copying = CompletableDeferred()
        texts["a.txt"] = 2
        tick()
        act { model.open(Target.Note(at("a.txt"))) } // редактор открыли, пока шёл новый текст
        copying!!.complete(Unit); copying = null
        assertEquals("редактор держит прежний", 1, page.shown.second)
        act { model.cancelEditor() }
        assertEquals(2, page.shown.second)
    }

    @Test fun aNoteFromTheMacWaitsForTheTextItWasMadeOn() {
        tap("a.txt")
        copies["a.txt"] = FolderAnswer.Copied("a.txt", 50, "text 7", null, true, null, null)
        copying = CompletableDeferred()
        holder.apply(ReviewEdit.Note(at("a.txt"), "the Mac's"))
        assertTrue(files.hidesNotes("a.txt"))
        copying!!.complete(Unit)
        assertFalse(files.hidesNotes("a.txt"))
        assertEquals(7, page.shown.second)
        assertEquals(mapOf("a.txt" to 1), files.view.value.notes)
    }

    @Test fun aVersionThatTakesNoNoteSaysWhyBeforeAnythingIsTyped() {
        copies["a.txt"] = FolderAnswer.Copied("a.txt", 9, "text 1", null, false, "no room", null)
        tap("a.txt")
        assertFalse(files.canWrite(at("a.txt")))
        assertEquals("no room", model.problem.toString())
        tap("b.txt")
        assertNull("отказ ушёл вместе с файлом", model.problem)
    }
}
