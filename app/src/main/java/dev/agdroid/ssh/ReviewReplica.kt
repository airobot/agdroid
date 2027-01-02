package dev.agdroid.ssh

import dev.agdroid.R
import dev.agdroid.core.FolderAnswer
import dev.agdroid.core.FolderReview
import dev.agdroid.core.MarkdownPage
import dev.agdroid.core.Review
import dev.agdroid.core.ReviewContent
import dev.agdroid.core.ReviewDraft
import dev.agdroid.core.ReviewEdit
import dev.agdroid.core.ReviewExit
import dev.agdroid.core.ReviewFailure
import dev.agdroid.core.ReviewFailure.Why
import dev.agdroid.core.ReviewFlush
import dev.agdroid.core.ReviewHolder
import dev.agdroid.core.ReviewJson
import dev.agdroid.core.ReviewNote
import dev.agdroid.core.ReviewReply
import dev.agdroid.core.ReviewShownFile
import dev.agdroid.core.ReviewPictures
import dev.agdroid.core.ReviewPush
import dev.agdroid.core.ReviewReceipt
import dev.agdroid.core.ReviewRequest
import dev.agdroid.core.ReviewState
import dev.agdroid.core.ReviewView
import dev.agdroid.core.ReviewView.Pause
import dev.agdroid.core.ReviewView.Problem
import dev.agdroid.core.TextPage
import dev.agdroid.core.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Проверки, чей последний набранный здесь текст мог не дойти: об этом скажет их следующий экран. */
object ReviewLosses {
    private val _ids = MutableStateFlow<List<String>>(emptyList())
    val ids: StateFlow<List<String>> = _ids
    fun note(id: String) = _ids.update { if (id in it) it else it.takeLast(31) + id }
    fun clear(id: String) = _ids.update { it - id }
}

/**
 * Копия проверки на телефоне (iOS `ReviewReplica`): правки видны сразу, уходят по одной и держатся, пока их не подтвердил
 * ведущий. Владеет каналом страницы: набранное доходит и после ухода с неё.
 *
 * Всё состояние живёт на одном потоке — потоке [scope]; методы звать с него же. [scope] переживает экран: по нему идёт [finish].
 */
class ReviewReplica(private val client: PageServeClient, private val scope: CoroutineScope) : ReviewHolder {
    class Source(val text: String, val content: ReviewContent, val pictures: ReviewPictures)
    var state: ReviewState? = null; private set
    var source: Source? = null; private set
    private val _view = MutableStateFlow<ReviewView?>(null)
    override val view: StateFlow<ReviewView?> = _view

    /** Отдать текст открытого редактора через [apply]; вернуть отказ, если не вышло. */
    var saveScreen: (suspend () -> ReviewFailure?)? = null
    override var typing = false
        set(value) { field = value; tellUnsent() }

    private var refusal: ReviewFailure? = null
    /** Почему текст редактора не сохранился на последний flush. */
    private var unsaved: ReviewFailure? = null
    private var lossy = false
    /** Какой flush остановил ввод: вернёт его только resume с тем же токеном. */
    private var paused: String? = null
    private var flushing: String? = null
    /** Flush, на который экран ещё не отдал свой текст. */
    private var asked: String? = null
    private var ending = false
    private var ended = false
    /** Идёт [exit]: он переживает страницу. */
    private var exiting: CompletableDeferred<Unit>? = null
    private var closing = false
    /** Сколько раз черновик на экране менял кто-то ещё. */
    private var outsideChanges = 0
    /** Неподтверждённая правка и версия файла, на которой она сделана. [isGivenUp] — если ведущий её не взял, снова не слать. */
    private data class Pending(val edit: ReviewEdit, val version: Int?, val isUndo: Boolean, val isGivenUp: Boolean = false)
    private val waiting = ArrayDeque<Pending>()
    private var sending: Pending? = null
    private val pending get() = listOfNotNull(sending) + waiting
    private var returned = emptyList<ReviewNote>()
    override var file: ReviewShownFile? = null
    override var onOvertaken: ((ReviewEdit) -> Unit)? = null
    override val versions get() = pending.mapNotNullTo(HashSet()) { it.version }
    private var pumping = false
    private var told = false
    private var telling = false
    private val idle = mutableListOf<CompletableDeferred<Unit>>()

    init { client.onReviewPush = { push -> scope.launch { receive(push) } } }

    private val pause get() = when { ending -> Pause.ENDING; paused != null -> Pause.MOVING; else -> null }

    private fun publish() {
        val s = state ?: return
        var draft = s.draft
        pending.forEach { if (!it.isGivenUp) draft = draft.applying(it.edit) }
        val problem = refusal?.let(Problem::Refused) ?: Problem.MayBeLost.takeIf { lossy || s.review.id in ReviewLosses.ids.value }
        // номера правок считает ведущий: показываем последний подтверждённый
        _view.value = ReviewView(draft.copy(revision = s.draft.revision), s.unsaved, problem, pause, sending != null || waiting.isNotEmpty(), s.away, returned)
    }

    // ---- чтение

    /** Прочитать проверку и её текст; IOException — канал или ведущий не дал. */
    suspend fun load() {
        readState()
        val s = state!!
        if (s.lossy) { lossy = true; publish() }
        if (!s.readable) return
        val pictures = withContext(Dispatchers.IO) { ReviewJson.pictures(client.fetch("pictures").body) }
        source = read("text", s.review, pictures)
    }

    /** Перечитать diff: файлы целиком или строки вокруг правок и заметок, какие они сейчас. */
    suspend fun loadText(whole: Boolean) {
        val s = state ?: return
        source = read(if (whole) "whole" else "text", s.review, source?.pictures ?: return)
    }

    private suspend fun read(part: String, review: Review, pictures: ReviewPictures) = withContext(Dispatchers.IO) {
        val text = client.fetch(part).body.toString(Charsets.UTF_8)
        Source(text, ReviewContent.of(text, review), pictures)
    }

    /** Текст версии файла папки; картинки markdown лежат у мака рядом с ним. */
    suspend fun fileText(copied: FolderAnswer.Copied): FolderReview.Text = withContext(Dispatchers.IO) {
        try {
            val text = TextPage.validate(client.fetch(copied.content).body) ?: return@withContext FolderReview.Text(null, problem = UiText.of(R.string.text_binary))
            val markdown = MarkdownPage.isMarkdown(copied.path)
            val pictures = if (!markdown) emptyMap() else try {
                ReviewJson.filePictures(client.fetch(copied.content.substringBeforeLast('/') + "/pictures.json").body)
            } catch (e: IOException) { if (client.closed) throw e; emptyMap() } catch (_: IllegalArgumentException) { emptyMap() }
            FolderReview.Text(ReviewContent.document(text, blocks = markdown), pictures)
        } catch (e: IOException) { FolderReview.Text(null, problem = UiText.from(e)) }
    }

    private suspend fun readState() {
        val fresh = withContext(Dispatchers.IO) {
            val body = client.fetch("state").body
            try { ReviewJson.state(body) } catch (e: IllegalArgumentException) { throw IOException("not a review", e) }
        }
        val known = state?.draft
        // пока читали, ведущий мог подтвердить правку новее прочитанного
        if (known != null && fresh.draft.revision < known.revision) return
        if (known != null && known != fresh.draft) outsideChanges++
        state = fresh
        if (known != null) overtake(known, fresh.draft)
        publish()
    }

    /** Места, которые изменил кто-то ещё, пока правка отсюда в пути: отмену такого места бросаем, а с ней и текст, который она отменяла. */
    private fun overtake(before: ReviewDraft, fresh: ReviewDraft) {
        val landed = sending?.let { before.applying(it.edit) } ?: before
        for (item in pending.mapTo(LinkedHashSet()) { it.edit.item }) {
            val edit = pending.first { it.edit.item == item }.edit
            fun held(draft: ReviewDraft): ReviewEdit = when (edit) {
                is ReviewEdit.Note -> ReviewEdit.Note(edit.anchor, draft.note(edit.anchor).orEmpty())
                is ReviewEdit.Reply -> ReviewEdit.Reply(edit.card, draft.replies[edit.card] ?: ReviewReply())
            }
            val now = held(fresh)
            if (now == held(before) || now == held(landed)) continue
            val undone = waiting.removeAll { it.isUndo && it.edit.item == item }
            sending?.let { if (it.edit.item == item && (it.isUndo || undone)) sending = it.copy(isGivenUp = true) }
            onOvertaken?.invoke(now)
        }
    }

    private suspend fun receive(push: ReviewPush) {
        when (push) {
            ReviewPush.Refresh -> try { readState() } catch (_: IOException) {}
            is ReviewPush.Flush -> {
                asked = push.token
                saveEditor()
                if (asked != push.token) return
                asked = null
                flushing = push.token
                paused = push.token
                publish()
                settle()
            }
            is ReviewPush.Resume -> {
                if (asked == push.token) asked = null
                if (paused != push.token) return
                flushing = null
                paused = null
                publish()
            }
        }
    }

    // ---- правки

    /** Взять правку: на экране она сразу, к ведущему уходит следом. Отказ — правка не принята. */
    override fun apply(edit: ReviewEdit) = queue(edit, isUndo = false)

    override fun undo(edit: ReviewEdit) = queue(edit, isUndo = true)

    private fun queue(edit: ReviewEdit, isUndo: Boolean): ReviewFailure? {
        val review = state?.review ?: return ReviewFailure.Local(Why.GONE)
        if (client.closed) {
            if (!ended) ReviewLosses.note(review.id)
            publish()
            return ReviewFailure.Local(Why.GONE)
        }
        if (pause != null) return ReviewFailure.Local(Why.PAUSED)
        file?.refusal(edit)?.let { return ReviewFailure.Refused(it) }
        val content = source?.content ?: return ReviewFailure.Local(Why.UNREADABLE)
        val checked = content.check(edit, review) ?: return when (edit) {
            is ReviewEdit.Note -> ReviewFailure.Local(if (content.holds(edit.anchor)) Why.TOO_LONG else Why.UNREADABLE)
            is ReviewEdit.Reply -> ReviewFailure.Local(Why.TOO_LONG)
        }
        refusal = null
        lossy = false
        ReviewLosses.clear(review.id)
        waiting.removeAll { it.edit.item == checked.item }
        waiting += Pending(checked, file?.version(checked), isUndo)
        publish()
        tellUnsent()
        send()
        return null
    }

    override fun reclaimed(note: ReviewNote) { returned = returned - note; publish() }

    override fun refusedTextIsGone() {
        // текст вернувшейся заметки ушёл вместе с редактором
        if (returned.isEmpty() && (refusal as? ReviewFailure.Refused)?.let { it.reason == file?.refusal } == true) { refusal = null; publish() }
        scope.launch { ask(ReviewRequest.RefusedTextGone) }
    }

    private fun flushAnswer(): ReviewFlush {
        (refusal ?: unsaved)?.let { return ReviewFlush.Refused(words(it)) }
        return if (waiting.isNotEmpty()) ReviewFlush.Lost else if (state?.unsaved == true) ReviewFlush.Unsaved else ReviewFlush.Saved
    }

    // причину увидит человек у ведущего, поэтому словами agterm
    private fun words(f: ReviewFailure) = when (f) {
        is ReviewFailure.Refused -> f.reason
        is ReviewFailure.Local -> when (f.why) {
            Why.GONE -> "the connection to the review is gone"
            Why.PAUSED -> "the review takes no change now"
            Why.TOO_LONG -> "the text is too long"
            Why.UNREADABLE -> "the reviewed text cannot be read"
            Why.NO_ANSWER -> "The last text you typed may be missing"
        }
        else -> "the last change was not taken"
    }

    /** Закончить с проверкой здесь; null — вышло. */
    suspend fun exit(exit: ReviewExit): ReviewFailure? {
        val done = CompletableDeferred<Unit>().also { exiting = it }
        try {
            return when (exit) {
                ReviewExit.SUBMIT -> submit()
                ReviewExit.CANCEL -> cancel()
                ReviewExit.LATER -> later()
            }
        } finally { done.complete(Unit) }
    }

    /** Вернуть проверку в её сессию, когда всё набранное здесь подтверждено. */
    private suspend fun later(): ReviewFailure? {
        saveEditor()
        unsaved?.let { return it }
        return ending {
            settled()
            refusal ?: if (waiting.isNotEmpty()) ReviewFailure.Local(Why.GONE) else failure(ReviewRequest.Later)
        }
    }

    /** Отправить ответ, каким человек его сейчас видит, когда всё подтверждено; null — принят. Чужая правка его отменяет. */
    suspend fun submit(): ReviewFailure? = ending {
        val seen = outsideChanges
        settled()
        val s = state
        when {
            refusal != null -> refusal
            s == null || waiting.isNotEmpty() -> ReviewFailure.Local(Why.GONE)
            outsideChanges != seen -> ReviewFailure.Stale(s.draft.revision)
            else -> failure(ReviewRequest.Submit(s.draft.revision)).also {
                if (it is ReviewFailure.Stale) try { readState() } catch (_: IOException) {}
            }
        }
    }

    /** Отменить проверку без ответа; null — отменена. */
    suspend fun cancel(): ReviewFailure? = ending { failure(ReviewRequest.Cancel) }

    // законченная проверка ввода больше не берёт
    private suspend fun ending(end: suspend () -> ReviewFailure?): ReviewFailure? {
        ending = true
        publish()
        val failure = end()
        ended = failure == null
        if (failure != null) ending = false
        publish()
        return failure
    }

    private suspend fun saveEditor() { unsaved = saveScreen?.invoke() }

    /** Экран закрыт: дослать набранное, сказать ведущему, что больше ничего не будет, и закрыть канал. */
    suspend fun finish() {
        // ведущий убирает страницу раньше, чем сюда дойдёт его ответ
        exiting?.await()
        if (ended) return withContext(Dispatchers.IO) { client.close() }
        saveEditor()
        saveScreen = null
        closing = true
        settled()
        val answer = flushAnswer()
        val id = state?.review?.id
        if (!ended && id != null && answer != ReviewFlush.Saved && answer != ReviewFlush.Unsaved) ReviewLosses.note(id)
        ask(ReviewRequest.Flushed(null, answer))
        withContext(Dispatchers.IO) { client.close() }
    }

    private suspend fun failure(request: ReviewRequest): ReviewFailure? = when (val r = ask(request)) {
        is ReviewReceipt.Done -> null
        is ReviewReceipt.Failed -> r.failure
        null -> ReviewFailure.Local(Why.GONE)
    }

    /** null — ответа не было. */
    private suspend fun ask(request: ReviewRequest): ReviewReceipt? = withContext(Dispatchers.IO) {
        try {
            ReviewJson.receipt(client.review(ReviewJson.request(request)))
        } catch (_: PageServeClient.TooLong) {
            ReviewReceipt.Failed(ReviewFailure.Local(Why.TOO_LONG))
        } catch (_: PageServeClient.Lost) {
            null
        } catch (e: PageServeClient.Failed) {
            ReviewReceipt.Failed(ReviewFailure.Refused(e.message.orEmpty()))
        } catch (_: IOException) {
            null
        }
    }

    private fun send() {
        if (pumping) return
        pumping = true
        scope.launch {
            while (waiting.isNotEmpty()) {
                var next = waiting.removeFirst()
                sending = next
                val receipt = ask(ReviewRequest.Edit(next.edit, state!!.draft.revision, next.version))
                // пока ждали, правку могли бросить
                next = sending ?: next
                sending = null
                if (receipt == null) { putBack(next); break }
                val goesOn = take(receipt, next)
                publish()
                if (!goesOn) break
            }
            if (waiting.isNotEmpty()) ReviewLosses.note(state!!.review.id)
            pumping = false
            publish()
            settle()
            tellUnsent()
        }
    }

    /** false — дальше отправлять некому. */
    private suspend fun take(receipt: ReviewReceipt, sent: Pending): Boolean {
        val edit = sent.edit
        when (receipt) {
            is ReviewReceipt.Done -> {
                // состояние новее этой правки мы уже прочитали: в нём она есть, а поверх могла лечь чужая
                if (receipt.revision < state!!.draft.revision) return true
                confirm(edit, unsaved = false)
                if (state!!.draft.revision != receipt.revision) try { readState() } catch (_: IOException) {}
            }
            is ReviewReceipt.Failed -> when (val f = receipt.failure) {
                is ReviewFailure.NotSaved -> confirm(edit, unsaved = true)
                is ReviewFailure.Stale -> {
                    putBack(sent)
                    try { readState() } catch (_: IOException) { return false }
                }
                else -> {
                    if (sent.version != null && edit is ReviewEdit.Note) {
                        if (file?.version == sent.version) file = file?.copy(refusal = words(f))
                        // у более новой правки будет свой ответ, а у убранной заметки нет текста, который можно потерять
                        if (hasNewer(sent) || edit.isBlankNote) return true
                        returned = returned.filterNot { it.anchor == edit.anchor } + ReviewNote(edit.anchor, edit.text)
                    }
                    refusal = f
                    return f is ReviewFailure.Refused || f is ReviewFailure.Local
                }
            }
        }
        return true
    }

    // не принятая правка ещё впереди, если за ней не идёт более новая того же места
    private fun putBack(sent: Pending) { if (!hasNewer(sent) && !sent.isGivenUp) waiting.addFirst(sent) }

    private fun hasNewer(sent: Pending) = waiting.any { it.edit.item == sent.edit.item }

    private fun confirm(edit: ReviewEdit, unsaved: Boolean) { state = state!!.let { it.copy(draft = it.draft.applying(edit), unsaved = unsaved) } }

    /** Держать ведущего в курсе, есть ли здесь не дошедший текст: по обрыву он решит, предупреждать ли о потере. */
    private fun tellUnsent() {
        if (telling) return
        telling = true
        scope.launch {
            while (true) {
                val unsent = typing || sending != null || waiting.isNotEmpty() || refusal != null
                if (unsent == told || ask(ReviewRequest.Unsent(unsent)) == null) break
                told = unsent
            }
            telling = false
        }
    }

    override suspend fun settled() {
        if (pumping) CompletableDeferred<Unit>().also { idle += it }.await()
    }

    private fun settle() {
        if (pumping) return
        idle.forEach { it.complete(Unit) }
        idle.clear()
        // на flush, пришедший при уходе со страницы, ответит finish
        val token = flushing.takeUnless { closing } ?: return
        flushing = null
        val answer = flushAnswer()
        scope.launch { ask(ReviewRequest.Flushed(token, answer)) }
    }
}
