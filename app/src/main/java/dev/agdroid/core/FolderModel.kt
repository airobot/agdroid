package dev.agdroid.core

import dev.agdroid.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlin.coroutines.CoroutineContext

/** Страница проверки папки под [FolderModel]: рисует текст с карточками или одни карточки над списком, картинкой и изменениями. */
interface FolderReview {
    val hasFailed: Boolean
    /** Другой файл ещё в пути на страницу: заметку на уходящем не открывать. */
    var isMoving: Boolean
    fun load()
    /** Дождаться, пока странице можно отдать текст; false — не вышло или она закрыта. */
    suspend fun ready(): Boolean
    /** Закрыть редактор, сохранив текст; false — остался открыт. */
    suspend fun leaveFile(): Boolean
    suspend fun read(copied: FolderAnswer.Copied): Text
    /** Показать [file]; false — не дошёл. Файлы идут по одному, побеждает последний. [shown] вызывается, когда страница уже на нём. */
    suspend fun show(file: ReviewPage.File, text: Text?, isWanted: () -> Boolean = { true }, shown: () -> Unit): Boolean
    fun go(target: ReviewModel.Target, writes: Boolean)

    class Text(val document: ReviewContent.Document?, val pictures: Map<String, ByteArray> = emptyMap(), val problem: UiText? = null)
}

/**
 * Страница файлов на телефоне: дерево папки списком и выбранный файл перед ним (iOS `PhoneFiles`). [ask] спрашивает мак,
 * [scope] — однопоточный, все вызовы с него.
 */
class FolderModel(
    root: String,
    private val scope: CoroutineScope,
    private val ask: suspend (FolderRequest) -> FolderAnswer,
    /** Сообщить маку, что показано и что сделал человек с прошлого раза. */
    private val onReport: (FolderState, FolderChange?) -> Unit = { _, _ -> },
    /** Список показан или не прочитан: `loading` | `loaded` | `failed`. */
    private val onLoad: (String, UiText?) -> Unit = { _, _ -> },
    private val words: (UiText) -> String = UiText::toString,
    private val work: CoroutineContext = Dispatchers.Default,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val pause: suspend (Long) -> Unit = { delay(it) },
    /** Папку проверяют: заметки делаются на страницах её файлов. */
    private val page: FolderReview? = null,
) {
    /** Что нарисовать на месте файла: сам файл [file] или его изменения [patch]; новый [revision] — прочитать заново, не теряя места. */
    data class Shown(val file: String, val stamp: JsonObject?, val patch: String? = null, val revision: Int = 0)

    /** Файл перед списком. [own] живёт и под [changes]: выключенный Diff возвращает его на то же место. */
    data class Front(val path: String, val isReady: Boolean = false, val message: UiText? = null, val notes: List<UiText> = emptyList(),
                     val own: Shown? = null, val changes: Shown? = null,
                     /** Текст рисует страница проверки; [isCopy] — он с карточкой или заметкой и остаётся, что бы ни было в файле. */
                     val inReview: Boolean = false, val isCopy: Boolean = false) {
        val shown get() = changes ?: own
    }

    /** Где человек был в списке: после обрыва мак откроет выбранный файл сам, а человек его не открывал. */
    data class LeftOff(val root: String, val selected: String?)

    data class View(
        val root: String, val tree: FileTree = FileTree(), val branch: String? = null, val worktrees: List<FileListing.Worktree> = emptyList(),
        val base: FileListing.Base? = null, val note: UiText? = null, val isGit: Boolean = true, val ignored: Boolean = false,
        val diff: Boolean = false, val front: Front? = null, val listed: Boolean = false,
        /** Выросло — прокрутить список к выбранной строке. */
        val scroll: Int = 0,
        /** С чем открыть текст файла, на котором страница была до переноса. */
        val seed: TextSeed? = null,
        /** Папку не прочитать, списка нет. */
        val failure: UiText? = null,
        /** Почему не перейти к карточке или заметке. */
        val refusal: UiText? = null,
        /** Сколько заметок на каждом файле; [isWriting] — открыт редактор. */
        val notes: Map<String, Int> = emptyMap(), val isWriting: Boolean = false,
    )

    private data class Showing(val path: String, val entry: FileListing.Entry?, val base: FileListing.Base?, val diff: Boolean, val isNoted: Boolean)
    private class Jump(val path: String, val target: ReviewModel.Target, val writes: Boolean)

    private val _view = MutableStateFlow(View(root))
    val view: StateFlow<View> = _view
    private var v: View
        get() = _view.value
        set(value) { _view.value = value }

    private var change: FolderChange? = null
    private var isRead = false
    private var opened = false
    private var started = false
    private var openedFolder: String? = null
    private var left: Pair<String, TextSeed?>? = null
    private var last: LeftOff? = null
    private var closed = false
    private var onScreen = false
    /** Счётчик чтений папки: ответ на прежнее отбрасываем. */
    private var listing = 0
    private var version: Int? = null
    private var next: Job? = null
    private var reading: Job? = null
    /** Счётчик того, о чём страницу просили: медленный ответ на прежнее отбрасываем. */
    private var picks = 0
    private var opening: Pair<Showing, Job>? = null
    private var showing: Showing? = null
    private var stamp: JsonObject? = null
    private var loading = CompletableDeferred<Unit>()
    private var review: ReviewModel? = null
    private var versions: ReviewVersions? = null
    /** Карточка или заметка в файле, который ещё открывается. */
    private var wanted: Jump? = null
    private var moves = 0

    val leftOff: LeftOff? get() = if (v.listed && v.front == null) LeftOff(v.root, v.tree.selected) else null

    fun start(last: LeftOff? = null) { this.last = last; locate(null) }

    fun close() {
        closed = true
        versions?.close()
        loading.complete(Unit)
        scope.cancel()
    }

    /** Мак просит перечитать страницу, или это кнопка. */
    fun reload() {
        v.front?.shown?.let { place(v.front!!.copy(isReady = false), it.file, it.patch, again = true) }
        if (page != null && (review == null || page.hasFailed)) {
            page.load()
            if (v.front == null) scope.launch { emptyPage() }
        }
        locate(if (started) v.root else null)
    }

    fun setOnScreen(value: Boolean) {
        val was = onScreen
        onScreen = value
        if (!value) next?.cancel() else if (!was && v.listed) list()
    }

    // ---- папка

    private fun locate(wanted: String?) {
        listing++
        next?.cancel()
        if (v.failure != null) { v = v.copy(failure = null); onLoad("loading", null) }
        val mine = listing
        reading = scope.launch {
            if (page?.ready() == false) return@launch
            val answer = ask(FolderRequest.Open(wanted))
            if (mine != listing || closed) return@launch
            if (answer !is FolderAnswer.Opened) return@launch failed(answer, 0)
            if (!started) begin(answer)
            opened = true
            v = v.copy(worktrees = answer.worktrees, branch = v.branch ?: answer.worktrees.firstOrNull { it.path == v.root }?.branch)
            list()
        }
    }

    private fun begin(answer: FolderAnswer.Opened) {
        started = true
        val start = answer.start
        val state = start.state
        if (state == null) {
            openedFolder = start.folder
            v = v.copy(root = answer.root, tree = FileTree.at(start.place.open, start.place.selected, start.folder), ignored = start.place.ignored)
            // проверка, на которую ещё не отвечали, открывается на первой карточке
            review?.takeIf { it.draft.revision == 0 }?.review?.firstCard?.let { card -> card.anchor.path?.let { wanted = Jump(it, ReviewModel.Target.Card(card.id), false) } }
            return
        }
        v = v.copy(root = answer.root, tree = FileTree.at(state.open, state.selected, narrowed = state.narrowed), ignored = state.ignored, diff = state.diff)
        // рядом с выбранной папкой мак держит последний файл, а человек не там
        left = state.shown?.takeIf { it == state.selected }?.let { it to start.text }
        if (last == LeftOff(v.root, state.selected)) left = null
    }

    private fun list() {
        if (!opened || closed) return
        listing++
        next?.cancel()
        val mine = listing; val shown = v.front?.path; val open = state().listed
        val isCut = open.size < v.tree.open.size
        val whole = v.tree.filter.isNotEmpty()
        val request = FolderRequest.List(v.root, open, whole, v.ignored, version, shown)
        reading = scope.launch {
            val began = now()
            val answer = ask(request)
            if (answer !is FolderAnswer.Listed || unread(answer) != null) {
                if (mine == listing && !closed) failed(answer, now() - began)
                return@launch
            }
            val nodes = answer.listing?.let { withContext(work) { FileTree.Nodes(it) } }
            if (mine != listing || closed) return@launch
            refresh(now() - began)
            // текст под заметкой, которую пишут, остаётся, и его строка тоже
            if (versions?.isHeld == true) return@launch
            // у того, что ещё открывается, текста, который мог бы устареть, нет
            if (shown != null && shown == v.front?.path && showing?.path == shown && !showsCopy && answer.stamp != stamp) { endOpening(); showing = null }
            if (answer.listing != null && nodes != null) {
                version = answer.version; isRead = answer.version > 0
                take(answer.listing, nodes)
                if (isCut && (!v.isGit || v.ignored)) v = v.copy(note = UiText.of(R.string.files_too_many_open))
            }
            reportLoaded()
            // фильтр набрали, пока читались только открытые папки
            if (!v.isGit && !whole && v.tree.filter.isNotEmpty()) list() else settle()
        }
    }

    /** Ждём и чтение, начатое вместо того, которого ждали. */
    private suspend fun finishReading() {
        var waited = -1
        while (waited != listing) { waited = listing; reading?.join() }
    }

    private fun take(found: FileListing, nodes: FileTree.Nodes) {
        val selected = v.tree.selected
        v = v.copy(branch = found.branch, base = found.base, note = found.note?.let(UiText::raw), isGit = found.isGit, tree = v.tree.take(nodes))
        if (v.listed) return
        val folder = openedFolder
        if (folder != null && v.tree.selected != selected) v = v.copy(tree = v.tree.select(folder))
        v = v.copy(listed = true, scroll = v.scroll + 1)
        wanted?.let { return jump(it, byUser = false) }
        left?.let { (path, seed) -> if (v.tree.entry(path)?.kind == FileListing.Kind.FILE) { v = v.copy(seed = seed); open(path) } }
        left = null
    }

    /** Почему папку не прочитать; null — ответ о ней. */
    private fun unread(answer: FolderAnswer): UiText? = when (answer) {
        is FolderAnswer.Listed -> if (answer.version == 0 && answer.listing != null && isRead) answer.listing.note?.let(UiText::raw) ?: UiText.of(R.string.files_unread) else null
        is FolderAnswer.Failed -> answer.reason
        else -> UiText.of(R.string.files_unread)
    }

    private fun failed(answer: FolderAnswer, spent: Long) {
        val message = unread(answer) ?: UiText.of(R.string.files_unread)
        if (!v.listed) { v = v.copy(failure = message); return onLoad("failed", message) }
        refresh(spent)
        // следующий удачный список сменит строку
        version = null
        v = v.copy(note = UiText.of(R.string.files_old, message))
        reportLoaded()
    }

    // прочитанный список не скрывает, что страница проверки не открылась
    private fun reportLoaded() { if (page?.hasFailed != true) onLoad("loaded", null) }

    /** Медленный репозиторий спрашиваем реже, а невидимую страницу не обновляем вовсе. */
    private fun refresh(spent: Long) {
        next?.cancel()
        if (!onScreen || closed) return
        next = scope.launch { pause(maxOf(2_000, spent * 10)); list() }
    }

    /** Обновление не трогает показанное, если прочлось бы то же самое. */
    private fun settle() {
        report()
        val path = v.front?.path ?: return
        if (v.tree.lacks(path) || v.tree.entry(path)?.kind == FileListing.Kind.FOLDER) return back()
        read()
    }

    private fun report() {
        if (!started || closed) return
        val done = change
        change = null
        onReport(state(), done)
    }

    private fun remember(done: FolderChange) { change = change?.then(done) ?: done }

    private fun state(): FolderState {
        val tree = v.tree; val front = v.front
        return FolderState(v.root, tree.open, tree.selected, tree.selected?.let { tree.entry(it)?.kind }, tree.base.ifEmpty { null },
            v.isGit && v.ignored, v.isGit && v.diff, front?.path, front?.changes != null,
            v.base?.let { it.main ?: it.commit?.let { "HEAD" } }, front?.message?.let(words))
    }

    // ---- список

    fun tapped(row: FileTree.Row) {
        picks++
        val pick = picks; val front = v.front
        v = v.copy(tree = v.tree.select(row.path), refusal = null)
        if (row.kind == FileListing.Kind.FOLDER) return setOpen { it.setOpen(row.path, !row.isOpen) }
        remember(FolderChange(selected = row.path))
        // список рядом с файлом: заметку на нём сначала сохранить
        if (versions != null && front != null && front.path != row.path) scope.launch {
            moving {
                val isLeft = leave()
                if (pick != picks || closed) return@moving
                if (isLeft) open(row.path) else { v = v.copy(tree = v.tree.select(front.path)); report() }
            }
        } else open(row.path)
    }

    /** Показать одну папку; пустая — снова всю. */
    fun narrow(folder: String) = setOpen(remembered = false) { it.narrow(folder) }

    private fun setOpen(remembered: Boolean = true, f: (FileTree) -> FileTree) {
        picks++
        val before = v.tree.open
        v = v.copy(tree = f(v.tree))
        val after = v.tree.open
        if (remembered) remember(FolderChange(after - before, before - after, v.tree.selected))
        // без git и в игнорируемой папке содержимое читают, когда её открыли
        if ((!v.isGit || v.ignored) && !before.containsAll(after)) list()
        report()
    }

    fun toggleIgnored() {
        if (!v.isGit) return
        picks++
        v = v.copy(ignored = !v.ignored)
        remember(FolderChange(ignored = v.ignored))
        report()
        list()
    }

    fun filter(text: String) {
        val to = text.take(TextState.MAX_QUERY); val began = v.tree.filter.isEmpty()
        if (to == v.tree.filter) return
        picks++
        v = v.copy(tree = v.tree.filtered(to))
        if (!v.isGit && (began || to.isEmpty())) list()
        report()
    }

    /** Другая рабочая копия репозитория, на том же месте. */
    fun show(worktree: FileListing.Worktree) {
        if (worktree.path == v.root || v.front != null) return
        picks++
        opened = false; version = null; openedFolder = null; left = null; isRead = false
        v = View(worktree.path, FileTree.at(v.tree.open, v.tree.selected), worktree.branch, v.worktrees, ignored = v.ignored, diff = v.diff, scroll = v.scroll)
        onLoad("loading", null)
        report()
        locate(worktree.path)
    }

    // ---- файл

    fun back() {
        if (v.front == null) return
        picks++
        if (versions == null) return closeFile()
        val pick = picks
        scope.launch {
            moving {
                if (!leave() || pick != picks || closed) return@moving
                endOpening()
                emptyPage()
                if (pick == picks && !closed) closeFile()
            }
        }
    }

    private fun closeFile() {
        endOpening()
        stamp = null; showing = null
        loading.complete(Unit)
        v = v.copy(front = null, seed = null)
        versions?.fileGone()
        report()
        list()
    }

    private suspend fun moving(move: suspend () -> Unit) {
        page?.isMoving = ++moves > 0
        try { move() } finally { page?.isMoving = --moves > 0 }
    }

    /** Страница проверки без файла: над списком остаются её кнопки и общие карточки. */
    private suspend fun emptyPage() { if (review != null) page?.show(ReviewPage.File(), null) { versions?.fileGone() } }

    /** Текст, на котором пишут заметку, уходит с экрана, только когда она дошла до мака. */
    private suspend fun leave(): Boolean {
        val versions = versions ?: return true
        return page!!.leaveFile() && versions.settle()
    }

    /** Команда мака `openFile`: null — файл показан, иначе почему нет. */
    suspend fun openFile(to: String): String? = go(to, byUser = false)

    private suspend fun go(to: String, byUser: Boolean): String? {
        var why: String? = MOVED
        moving { why = show(to.removeSuffix("/"), byUser) }
        return why
    }

    /** До ответа, что такой файл есть, страница остаётся как была. */
    private suspend fun show(path: String, byUser: Boolean): String? {
        picks++
        val pick = picks
        if (!v.listed) finishReading()
        if (pick != picks || !opened || closed) return MOVED
        if (v.front != null && v.front?.path != path && !leave()) return UNSAVED
        if (pick != picks || closed) return MOVED
        val answer = ask(FolderRequest.Find(v.root, path))
        if (pick != picks || closed) return MOVED
        if (answer is FolderAnswer.Failed) return words(answer.reason)
        val found = (answer as? FolderAnswer.Found)?.entry ?: return missing(path)
        val showsMore = v.isGit && found.isIgnored && !v.ignored
        v = v.copy(tree = v.tree.filtered("").openParents(path), ignored = v.ignored || showsMore)
        if (v.tree.entry(path)?.kind != found.kind) {
            list()
            finishReading()
            if (pick != picks || closed) return MOVED
        }
        if (v.tree.entry(path) == null) return missing(path)
        v = v.copy(tree = v.tree.reveal(path), scroll = v.scroll + 1)
        if (byUser) remember(FolderChange(selected = path, ignored = true.takeIf { showsMore }))
        if (found.kind == FileListing.Kind.FOLDER) {
            if (v.front == null) { report(); return null }
            emptyPage()
            if (pick != picks || closed) return MOVED
            closeFile()
            return null
        }
        open(path)
        finishOpening()
        if (pick != picks || closed || v.front?.path != path) return MOVED
        return unsettled()
    }

    /** Команда мака `diff`: что стало (`on` | `off`) или почему нет. */
    suspend fun diff(toggle: String?): Pair<Boolean, String> {
        if (!v.listed) finishReading()
        if (closed) return false to MOVED
        if (!v.isGit) return false to "the folder is not in a git repository"
        val on = TextPage.desired(toggle, v.diff); val before = picks
        if (on != v.diff) versions?.let {
            if (v.isWriting) return false to "a note is being written, save or cancel it first"
            if (!it.settle()) return false to UNSAVED
        }
        if (before != picks || closed) return false to MOVED
        setDiff(on)
        val pick = picks
        finishOpening()
        if (pick != picks || closed || v.diff != on) return false to MOVED
        return unsettled()?.let { false to it } ?: (true to if (on) "on" else "off")
    }

    // файл показан или сказал, почему нет
    private fun unsettled() = if (v.front?.let { it.isReady || it.message != null } != false) null else v.note?.let(words) ?: UNREAD

    private fun open(path: String) {
        v = v.copy(refusal = null)
        if (path != v.front?.path) {
            showing = null; stamp = null
            loading.complete(Unit)
            v = v.copy(front = Front(path), seed = v.seed.takeIf { left?.first == path })
        }
        report()
        read()
    }

    private fun endOpening() { opening?.second?.cancel(); opening = null }

    private suspend fun finishOpening() {
        while (!closed) {
            val job = opening?.second
            if (job != null) { job.join(); continue }
            // следующая команда — уже странице файла: она должна быть
            val waited = loading
            waited.await()
            if (opening == null && waited === loading) return
        }
    }

    /** Показать изменения файла и тех, что откроют после него, или снова сами файлы. */
    fun setDiff(on: Boolean) {
        if (!v.isGit || on == v.diff || v.isWriting) return
        picks++
        v = v.copy(diff = on)
        report()
        read()
    }

    private fun read() {
        val path = v.front?.path ?: return endOpening()
        if (versions?.isHeld == true) return
        val diff = v.isGit && v.diff
        val wanted = Showing(path, v.tree.entry(path), v.base.takeIf { diff }, diff, path in noted)
        if (opening?.first == wanted) return
        endOpening()
        if (wanted == showing) return
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            read(wanted)
            if (isActive) opening = null
        }
        opening = wanted to job
        job.start()
    }

    private suspend fun read(wanted: Showing) {
        val request = FolderRequest.File(v.root, wanted.path, wanted.diff)
        val versions = versions
        // без проверки и файл, и его изменения приходят одним ответом
        val answer = if (versions == null || wanted.diff) ask(request) else null
        if (closed) return
        if (answer is FolderAnswer.File && wanted.diff && (answer.entry != wanted.entry || answer.base != wanted.base)) {
            // изменения сняты с более нового списка: под прежними пометками и базой они бы не сошлись
            version = null
            list()
            return finishReading()
        }
        if (answer != null && answer !is FolderAnswer.File) return show(wanted, null, (answer as? FolderAnswer.Failed)?.reason ?: UiText.of(R.string.files_unread), null)
        val compared = answer as? FolderAnswer.File
        if (versions == null || compared?.changes?.patch != null) return show(wanted, compared?.path, null, compared)
        if (!wanted.isNoted && wanted.entry?.refusal != null) {
            val found = ask(request.copy(showsDiff = false))
            if (!closed) show(wanted, (found as? FolderAnswer.File)?.path, (found as? FolderAnswer.Failed)?.reason, (found as? FolderAnswer.File)?.copy(changes = compared?.changes))
            return
        }
        while (true) {
            val copied = ask(versions.request(wanted.path))
            if (closed) return
            // начатое чтение сменилось более поздним: версию мак мог и выбросить
            if (copied is FolderAnswer.Copied && versions.isOvertaken || copied == CANCELLED) continue
            if (copied !is FolderAnswer.Copied) return show(wanted, "${v.root}/${wanted.path}", (copied as? FolderAnswer.Failed)?.reason ?: UiText.of(R.string.files_unread), null)
            versions.take(copied)
            return show(wanted, "${v.root}/${wanted.path}", copied.problem?.let(UiText::raw), FolderAnswer.File(null, compared?.stamp ?: copied.stamp, compared?.changes, null, null), copied)
        }
    }

    private suspend fun show(wanted: Showing, file: String?, problem: UiText?, found: FolderAnswer.File?, copied: FolderAnswer.Copied? = null) {
        val patch = found?.changes?.patch; val path = wanted.path
        val refusal = if (patch != null) null else problem ?: if (copied != null) null else wanted.entry?.refusal ?: if (file == null) UiText.of(R.string.files_outside) else null
        var front = Front(path, isReady = refusal != null, message = refusal, notes = found?.changes?.notes.orEmpty(), isCopy = copied?.isCopy == true)
        var own = file ?: "${v.root}/$path"
        if (page != null && review != null) moving {
            var text: FolderReview.Text? = null
            if (copied != null && refusal == null) {
                if (PageSource.viewing(path).let { it is PageSource.Text || it is PageSource.Markdown }) {
                    text = page.read(copied)
                    front = front.copy(isReady = true, inReview = text.problem == null, message = text.problem)
                } else own = copied.content
            }
            // заметка могла вернуться с отказом: текст, о котором она, остаётся под ней
            fun isStillWanted() = !closed && opening?.first == wanted && versions?.isHeld != true
            if (!isStillWanted()) return@moving
            // место карточки страница считает по своей высоте, поэтому всю её получает до текста
            if (front.inReview) v = v.copy(front = v.front?.copy(inReview = true))
            val isShown = page.show(ReviewPage.File(path.takeIf { patch == null }, front.inReview), text, ::isStillWanted) { if (copied != null) versions?.painted(copied, path) else versions?.fileGone() }
            if (isShown && !closed) finish(wanted, front, found, own, patch)
        } else finish(wanted, front, found, own, patch)
    }

    private fun finish(wanted: Showing, front: Front, found: FolderAnswer.File?, file: String, patch: String?) {
        stamp = found?.stamp
        showing = wanted
        place(front, file.takeIf { front.message == null && !front.inReview }, patch)
        showWanted()
    }

    /** Показать файл, оставив уже открытую страницу, если она про то же. */
    private fun place(next: Front, file: String?, patch: String?, again: Boolean = false) {
        val old = v.front?.takeIf { it.path == next.path }
        fun renewed(was: Shown?, now: Shown) = when {
            was == null || was.file != now.file -> now.copy(revision = (was?.revision ?: 0) + 1)
            again || was.stamp != now.stamp || was.patch != now.patch -> now.copy(revision = was.revision + 1)
            else -> was
        }
        val own = if (file == null) null else if (patch != null) old?.own?.takeIf { it.file == file } else renewed(old?.own, Shown(file, stamp))
        val changes = if (file == null || patch == null) null else renewed(old?.changes, Shown(file, stamp, patch))
        var front = next.copy(own = own, changes = changes)
        val isKept = front.shown != null && (front.shown == old?.shown || patch == null && front.shown == old?.own)
        if (isKept) {
            // вернулся тот же файл: он уже загружен
            front = front.copy(isReady = old!!.isReady || old.changes != null, message = if (front.shown == old.shown) old.message else null)
        } else {
            // прежний текст остаётся на экране, пока не придёт новый
            val renews = old?.shown?.let { it.file == front.shown?.file && (it.patch != null) == (front.shown?.patch != null) } == true
            if (front.shown != null && renews && !again) front = front.copy(isReady = old!!.isReady)
            loading.complete(Unit)
            loading = CompletableDeferred()
            if (front.shown == null) loading.complete(Unit)
        }
        v = v.copy(front = front)
        report()
    }

    /** Страница файла прочитала [shown] или не смогла. */
    fun loaded(shown: Shown, error: String?) {
        val front = v.front ?: return
        if (front.shown != shown || closed) return
        v = v.copy(front = front.copy(isReady = true, message = error?.let(UiText::raw)))
        loading.complete(Unit)
        report()
    }

    // ---- проверка папки

    private val noted: Set<String> get() = review?.let { it.draft.paths(it.review) }.orEmpty()

    /** Копия остаётся как есть, когда меняется сам файл. */
    private val showsCopy get() = versions != null && !v.diff && v.front?.path in noted

    /** Проверка прочитана, на странице её ещё нет. */
    fun reviewRead(model: ReviewModel, holder: ReviewHolder) {
        review = model
        versions?.close()
        versions = ReviewVersions(model, holder, scope, ask)
        reviewChanged()
    }

    fun canWrite(anchor: ReviewAnchor) = versions?.canWrite(anchor) == true

    /** Заметки на файле ждут текста, на котором сделаны. */
    fun hidesNotes(path: String?) = versions?.hides(path) == true

    /** Сменился черновик, открытый редактор или место, которое нужно странице. */
    fun reviewChanged() {
        val review = review ?: return
        val versions = versions ?: return
        if (closed) return
        v = v.copy(notes = review.draft.notes.mapNotNull { it.anchor.path }.groupingBy { it }.eachCount(), isWriting = review.editor != null)
        val isFree = versions.follow()
        versions.report()
        if (!isFree && showing?.let { it.isNoted != it.path in noted } != true) return
        read()
        if (isFree) list()
    }

    /** Открыть файл, о котором карточка или заметка, и встать на неё; [writes] — с редактором. */
    fun jump(target: ReviewModel.Target, writes: Boolean) {
        val anchor = when (target) { is ReviewModel.Target.Card -> review?.review?.card(target.id)?.anchor; is ReviewModel.Target.Note -> target.anchor }
        jump(Jump(anchor?.path ?: return, target, writes), byUser = true)
    }

    private fun jump(to: Jump, byUser: Boolean) {
        wanted = to
        v = v.copy(diff = false)
        scope.launch {
            val refusal = go(to.path, byUser) ?: return@launch showWanted()
            if (refusal == MOVED) return@launch
            wanted = null
            v = v.copy(refusal = when (refusal) { UNSAVED -> UiText.of(R.string.files_unsaved); missing(to.path) -> UiText.of(R.string.files_missing, to.path); else -> UiText.raw(refusal) })
        }
    }

    private fun showWanted() {
        val to = wanted?.takeIf { it.path == v.front?.path && !v.diff } ?: return
        wanted = null
        page?.go(to.target, to.writes)
    }

    private companion object {
        // это читает команда на маке, слова его же
        const val MOVED = "the page was changed meanwhile"
        const val UNSAVED = "the open note could not be saved"
        val CANCELLED = FolderAnswer.Failed(UiText.raw("cancelled"))
        const val UNREAD = "the page could not be read"
        fun missing(path: String) = "no such file in the folder shown: $path"
    }
}
