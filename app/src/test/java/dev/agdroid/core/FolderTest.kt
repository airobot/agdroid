package dev.agdroid.core

import dev.agdroid.R
import dev.agdroid.core.FileListing.Entry
import dev.agdroid.core.FileListing.Kind
import dev.agdroid.core.FileListing.Mark
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Папка: разговор с agterm-server 0.51.1 (снят с настоящего) и правила дерева (agterm `FileTreeTests`). */
class FolderTest {
    private val talk = File("../docs/protocol/fixtures/folder.ndjson").readLines().map { Json.parseToJsonElement(it).jsonObject }
        .asReversed() // `open` без папки спрашивали дважды: нужен первый
        .associate { it.getValue("ask") to it.getValue("answer").toString() }
    private val root = "/home/agterm/demo"

    /** Вопрос, каким его пишет телефон, должен быть среди тех, на которые сервер ответил. */
    private fun ask(r: FolderRequest) = FolderAnswer.parse(talk.getValue(Json.parseToJsonElement(r.json())))
    private fun file(path: String) = ask(FolderRequest.File(root, path, true)) as FolderAnswer.File

    @Test fun theServerUnderstandsThePhoneAndThePhoneItsAnswers() {
        talk.values.forEach { assertNotNull(it, FolderAnswer.parse(it)) }
        val opened = ask(FolderRequest.Open(null)) as FolderAnswer.Opened
        assertEquals(listOf("main" to true, "feature" to false), opened.worktrees.map { it.branch to it.isMain })
        val listed = ask(FolderRequest.List(root, emptySet(), false, false, null, null)) as FolderAnswer.Listed
        assertEquals("src/oldname.txt", listed.listing!!.entries.single { it.mark == Mark.RENAMED }.from)
        val same = ask(FolderRequest.List(root, emptySet(), false, false, 1, "src/core/Main.kt")) as FolderAnswer.Listed
        assertTrue(same.listing == null && same.stamp != null)
        assertNull((ask(FolderRequest.Find(root, "nope")) as FolderAnswer.Found).entry)
        assertEquals("no such folder: /etc", (ask(FolderRequest.Open("/etc")) as FolderAnswer.Failed).reason.toString())
    }

    @Test fun aReviewedFileComesAsTheCopyTheMacKeeps() {
        val lines = File("../docs/protocol/fixtures/folder-review.ndjson").readLines().map { Json.parseToJsonElement(it).jsonObject }
        fun told(r: FolderRequest) = FolderAnswer.parse(lines.single { it["ask"] == Json.parseToJsonElement(r.json()) }.getValue("answer").toString())
        fun copy(path: String, number: Int, vararg kept: Int) = told(FolderRequest.Copy(path, ReviewReading(number, kept.toSet()))) as FolderAnswer.Copied
        copy("README.md", 1).let { assertTrue(it.isCopy && it.stamp == null && it.problem == null); assertTrue(it.content.endsWith("/files/2/content.md")) }
        copy("src/main.go", 2, 1).let { assertEquals(4, it.version); assertTrue(!it.isCopy && it.stamp != null) }
        assertNotNull(copy("img/bin.dat", 3, 1).problem)
        fun keeps(number: Int, version: Int) = (told(FolderRequest.Keeps(ReviewReading(number, setOf(version), editing = version))) as FolderAnswer.Kept).refusal
        assertNull(keeps(4, 1))
        assertNotNull(keeps(5, 99))
    }

    @Test fun aPageComesBackToWhereThePhoneSaidItWas() {
        val state = talk.values.mapNotNull { (FolderAnswer.parse(it) as? FolderAnswer.Opened)?.start?.state }.single()
        assertEquals(setOf("src", "src/core") to "src/core/Main.kt", state.open to state.selected)
    }

    @Test fun whatLinesCannotShowIsSaidInWords() {
        assertNotNull(file("src/fresh.txt").changes!!.patch)
        assertNotNull(file("src/gone.txt").changes!!.patch) // удалённый показывает, что в нём было
        file("src/newname.txt").changes!!.let { assertNull(it.patch); assertEquals(listOf(UiText.of(R.string.review_fact_renamed, "src/oldname.txt")), it.notes) }
        file("img/bin.dat").changes!!.let { assertNull(it.patch); assertTrue(UiText.of(R.string.review_fact_binary) in it.notes) }
        assertEquals(listOf(UiText.of(R.string.files_no_changes)), file("docs/t.csv").changes!!.notes)
        assertNull(file("outside").path)
    }

    private fun tree(vararg entries: Entry, isGit: Boolean = true) = FileTree().take(FileTree.Nodes(FileListing(entries.toList(), isGit = isGit)))
    private fun FileTree.names() = rows.map { it.path }

    @Test fun foldersComeFirstAndAPathIsNeverBothAFileAndAFolder() {
        val t = tree(Entry("b.txt"), Entry("A.txt"), Entry("z/in.txt", mark = Mark.MODIFIED), Entry("repo", Kind.REPOSITORY),
            Entry("was", mark = Mark.DELETED), Entry("was/now.txt"), Entry("link"), Entry("link/old.txt", mark = Mark.DELETED))
        assertEquals(listOf("repo", "was", "z", "A.txt", "b.txt", "link"), t.names())
        assertEquals(listOf("z"), t.rows.filter { it.holdsMark && it.kind == Kind.FOLDER }.map { it.path })
        // папка, от которой остались одни удалённые, сама удалена
        assertEquals(listOf("gone"), tree(Entry("gone/a", mark = Mark.DELETED), Entry("half/a", mark = Mark.DELETED), Entry("half/b")).rows.filter { it.mark == Mark.DELETED }.map { it.path })
    }

    @Test fun aRefreshMovesTheSelectionOfAGoneRowToItsNeighbour() {
        val t = tree(Entry("a"), Entry("b"), Entry("c")).select("b")
        fun after(vararg paths: String) = t.take(FileTree.Nodes(FileListing(paths.map { Entry(it) }))).selected
        assertEquals("b", after("0", "a", "b"))
        assertEquals("c", after("a", "c"))
        assertEquals("a", after("a"))
    }

    @Test fun aFoundFileStaysInSightWhenTheFilterGoes() {
        val t = tree(Entry("src/deep/Main.kt"), Entry("src/Util.kt"), Entry("main.md")).filtered("main")
        assertEquals(listOf("src", "src/deep", "src/deep/Main.kt", "main.md"), t.names())
        assertEquals("src/deep/Main.kt", t.selected)
        assertTrue("src/deep/Main.kt" in t.filtered("").names())
        val many = tree(*Array(FileTree.MAX_MATCHES + 5) { Entry("f$it") }).filtered("f")
        assertEquals(FileTree.MAX_MATCHES + 1 to FileTree.MAX_MATCHES, many.matches to many.rows.size)
    }

    // такое имя показалось бы как «readme.txt»
    @Test fun aNameCannotHideWhatItIs() = assertEquals("readme\\u{202e}txt.exe", FileTree.shown("readme\u202Etxt.exe"))

    // кадр канала — не больше 256 КБ вместе с base64, отчёт — вместе со всем остальным
    @Test fun aTreeWithManyOpenFoldersStillFitsAFrame() {
        val open = (0 until 20_000).map { "folder with a long name $it" }.toSet() + setOf("zz", "zz/top")
        val state = FolderState("/r", open, selected = "zz/top/file.txt")
        assertTrue(state.json().toString().length < 40_000)
        assertTrue(PageServeFrame.folder(1, FolderRequest.List("/r", state.listed, false, true, 1, null).json()).length < PageServeFrame.MAX_LINE)
        assertTrue(state.listed.containsAll(setOf("zz", "zz/top")))
    }
}
