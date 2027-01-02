package dev.agdroid.core

import dev.agdroid.R
import dev.agdroid.core.FileListing.Entry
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Гонки страницы файлов: медленный ответ не подменяет показанное, обновление ничего не отнимает (iOS `PhoneFiles`). */
class FolderModelTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private var entries = listOf(Entry("a.txt"), Entry("b.txt"), Entry("dir/c.txt"))
    private val base = FileListing.Base("c0")
    private var version = 1
    private val asked = mutableListOf<FolderRequest>()
    /** Ответ, который придёт позже: ключ — путь файла или «list». */
    private val held = mutableMapOf<String, CompletableDeferred<Unit>>()
    private var broken: UiText? = null
    private var start = FolderAnswer.Start(FolderAnswer.Place(), null, null, null)
    private var ticks = mutableListOf<CompletableDeferred<Unit>>()
    private val reports = mutableListOf<Pair<FolderState, FolderChange?>>()
    private var stamps = mutableMapOf<String, Int>()
    private fun stamp(path: String) = buildJsonObject { put("size", JsonPrimitive(stamps[path] ?: 0)) }

    private val model = FolderModel("/r", scope, ask = { r ->
        asked += r
        when (r) {
            is FolderRequest.Open -> FolderAnswer.Opened("/r", true, emptyList(), start)
            is FolderRequest.List -> {
                held["list"]?.await()
                broken?.let { FolderAnswer.Failed(it) } ?: FolderAnswer.Listed(version, FileListing(entries, "main", base).takeIf { r.known != version }, r.shown?.let(::stamp))
            }
            is FolderRequest.Find -> FolderAnswer.Found(entries.firstOrNull { it.path == r.path })
            is FolderRequest.File -> { held[r.path]?.await(); val e = entries.firstOrNull { it.path == r.path }
                FolderAnswer.File("/r/${r.path}", stamp(r.path), if (r.showsDiff) FolderAnswer.Changes("@@ -1 +1 @@\n-x\n+y\n", emptyList()) else null, e, base) }
            is FolderRequest.Copy, is FolderRequest.Keeps -> error("только в проверке папки")
        }
    }, onReport = { s, c -> reports += s to c }, work = kotlin.coroutines.EmptyCoroutineContext, now = { 0 },
        pause = { CompletableDeferred<Unit>().also { ticks += it }.await() })

    @After fun tearDown() = model.close()

    private val v get() = model.view.value
    private fun tap(path: String) = model.tapped(v.tree.rows.single { it.path == path })
    /** Прошло время до следующего обновления. */
    private fun tick() { ticks.last().complete(Unit) }
    private fun ready() = model.loaded(v.front!!.shown!!, null)
    private fun begin() { model.setOnScreen(true); model.start() }

    @Test fun aSlowFileNeverShowsOverTheOnePickedAfterIt() {
        begin()
        val slow = CompletableDeferred<Unit>().also { held["a.txt"] = it }
        tap("a.txt"); model.back(); tap("b.txt"); ready()
        slow.complete(Unit)
        assertEquals("b.txt" to "/r/b.txt", v.front!!.path to v.front!!.shown!!.file)
        model.back()
        assertNull(v.front)
    }

    @Test fun aRefreshThatFailsKeepsTheListAndSaysItIsOld() {
        begin()
        broken = UiText.raw("gone")
        tick()
        assertTrue(v.listed && v.tree.rows.isNotEmpty() && v.failure == null)
        assertEquals(UiText.of(R.string.files_old, UiText.raw("gone")), v.note)
        broken = null
        tick()
        assertNull(v.note)
    }

    @Test fun aChangedFileIsReadAgainInPlaceAndAGoneOneLeavesTheList() {
        begin(); tap("a.txt"); ready()
        val shown = v.front!!.shown!!
        tick()
        assertEquals("нечего перечитывать", shown, v.front!!.shown)
        stamps["a.txt"] = 1
        tick()
        assertTrue(v.front!!.isReady && v.front!!.shown!!.revision == shown.revision + 1)
        entries = entries.drop(1); version++
        tick()
        assertNull(v.front)
        assertNotNull(v.tree.selected)
    }

    // под изменениями файл остаётся загруженным, и его место с ним
    @Test fun turningDiffOffReturnsTheSameFile() {
        begin(); tap("a.txt"); ready()
        val own = v.front!!.own
        model.setDiff(true); ready()
        assertNotNull(v.front!!.changes)
        assertEquals(own, v.front!!.own)
        model.setDiff(false)
        assertEquals(own, v.front!!.shown)
        assertTrue(v.front!!.isReady)
    }

    @Test fun changesMadeFromANewerListWaitForIt() {
        begin(); tap("a.txt"); ready()
        entries = listOf(Entry("a.txt", mark = FileListing.Mark.MODIFIED)) + entries.drop(1); version++
        model.setDiff(true)
        assertEquals(FileListing.Mark.MODIFIED, v.tree.entry("a.txt")!!.mark)
        assertNotNull(v.front!!.changes)
    }

    // место репозитория на маке меняет только человек, а не команда или перечитывание
    @Test fun onlyWhatThePersonDidIsToldAsTheirs() {
        begin()
        assertTrue(reports.all { it.second == null })
        tap("dir"); assertEquals(FolderChange(opened = setOf("dir"), selected = "dir"), reports.last { it.second != null }.second)
        reports.clear()
        scope.async { model.openFile("b.txt") }
        assertEquals("b.txt", v.front!!.path)
        assertTrue(reports.isNotEmpty() && reports.all { it.second == null })
    }

    @Test fun aCommandAnswersOnceTheFileIsThereOrSaysWhyNot() {
        begin()
        val open = scope.async { model.openFile("b.txt") }
        assertFalse(open.isCompleted)
        ready()
        assertNull(open.getCompleted())
        assertEquals("no such file in the folder shown: nope", scope.async { model.openFile("nope") }.getCompleted())
        val late = scope.async { model.openFile("a.txt") }
        model.back()
        assertEquals("the page was changed meanwhile", late.getCompleted())
    }

    @Test fun afterALostConnectionTheListStaysTheList() {
        val state = FolderState("/r", selected = "a.txt", shown = "a.txt")
        start = start.copy(state = state)
        begin()
        assertEquals("a.txt", v.front?.path)
        val again = FolderModel("/r", scope, ask = { r -> if (r is FolderRequest.Open) FolderAnswer.Opened("/r", true, emptyList(), start) else FolderAnswer.Listed(1, FileListing(entries), null) },
            work = kotlin.coroutines.EmptyCoroutineContext)
        again.start(FolderModel.LeftOff("/r", "a.txt"))
        assertTrue(again.view.value.listed && again.view.value.front == null)
    }

    @Test fun withoutGitAFolderIsReadWhenItOpensAndTheFilterReadsAll() {
        val asks = mutableListOf<FolderRequest>()
        val plain = FolderModel("/p", scope, ask = { r -> asks += r
            if (r is FolderRequest.Open) FolderAnswer.Opened("/p", false, emptyList(), start)
            else FolderAnswer.Listed(asks.size, FileListing(listOf(Entry("d", FileListing.Kind.FOLDER)), isGit = false), null) }, work = kotlin.coroutines.EmptyCoroutineContext)
        plain.start()
        plain.tapped(plain.view.value.tree.rows.single())
        assertEquals(setOf("d"), (asks.last() as FolderRequest.List).open)
        plain.filter("x")
        assertTrue((asks.last() as FolderRequest.List).whole)
    }
}
