package dev.agdroid.core

import dev.agdroid.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Причина отказа словами для человека; то, что сказал ведущий, — как есть. */
fun ReviewFailure.text(): UiText = when (this) {
    ReviewFailure.Unknown -> UiText.of(R.string.review_unknown)
    is ReviewFailure.Ended -> UiText.of(if (submitted) R.string.review_was_submitted else R.string.review_was_cancelled)
    is ReviewFailure.Stale -> UiText.of(R.string.review_stale)
    is ReviewFailure.Refused -> UiText.raw(reason)
    is ReviewFailure.Open -> UiText.of(R.string.review_open, cards.joinToString(", "))
    is ReviewFailure.NotSaved -> UiText.of(R.string.review_not_saved, reason)
    is ReviewFailure.Local -> UiText.of(when (why) {
        ReviewFailure.Why.GONE -> R.string.review_gone
        ReviewFailure.Why.PAUSED -> R.string.review_paused
        ReviewFailure.Why.TOO_LONG -> R.string.review_too_long
        ReviewFailure.Why.UNREADABLE -> R.string.review_unreadable
        ReviewFailure.Why.NO_ANSWER -> R.string.review_may_be_lost
    })
}

/**
 * Правила экрана проверки (agterm `ReviewModel`): что делает выбор, как открытый редактор сохраняется и возвращает прежнее,
 * что не даёт отправить и о чём спрашиваем дважды. Черновик держит [holder]. Всё — на потоке [scope].
 */
class ReviewModel(val review: Review, private val holder: ReviewHolder, private val scope: CoroutineScope) {
    /** Что пишет редактор: ответ на карточку или заметку. */
    sealed interface Target {
        data class Card(val id: String) : Target
        data class Note(val anchor: ReviewAnchor) : Target
    }

    /** [id] отличает редактор от прежних: текст может прийти с опозданием. */
    class Editor internal constructor(val id: Int, val target: Target, internal var original: ReviewReply) {
        /** Что редактор сам записал последним. */
        internal var written: ReviewReply? = null
        var text = original.text; internal set
        /** [text], каким он ушёл в черновик: тот его обрезает. */
        internal var stored = original.text
        /** Открыт на пустом месте: отмена ничего не оставит. */
        val isNew get() = original.text.isEmpty()
    }

    /** Вопрос или отказ, который кнопка показывает несколько секунд. [confirms] — второе нажатие сработает. */
    data class Alert(val button: Button, val label: UiText, val confirms: Boolean) {
        enum class Button { SUBMIT, CANCEL }
    }

    enum class Submitted { UNSAVED, UNANSWERED, ASKED, SENT }

    var draft = holder.view.value?.draft ?: ReviewDraft(); private set
    var editor: Editor? = null; private set
    /** Вопросы, которые не дали отправить и всё ещё без ответа. */
    var missing: Set<String> = emptySet(); private set
    var alert: Alert? = null; private set
    var unsaved = holder.view.value?.unsaved ?: false; private set
    /** Отправку или отмену ведущий ещё не подтвердил. */
    var ending = false; private set
    private var refusal: ReviewFailure? = null
    /** Что не вышло у самого экрана; видно до следующей правки. */
    private var report: UiText? = null
    /** Черновик не взял текст открытого редактора: это могло остановить переход на другой экран. */
    private var wasRefused = false
    private var alertJob: Job? = null
    private var saving: Job? = null
    private var closed = false
    private var editors = 0

    var onChange: () -> Unit = {}
    /** Закончить с проверкой; вернуть отказ, если не вышло. */
    var onEnd: suspend (ReviewExit) -> ReviewFailure? = { null }
    /** Закрыть страницу здесь, а проверку, чей ведущий молчит, оставить открытой. */
    var onLeave: () -> Unit = {}

    private val watching = scope.launch { holder.view.collect { readDraft(); takeBack(); onChange() } }

    init { holder.onOvertaken = ::overtaken }

    /** Сохранить набранное и больше не следить за проверкой. */
    fun close() {
        if (closed) return
        store()
        closed = true
        watching.cancel()
        alertJob?.cancel()
        editor = null
    }

    val pause get() = holder.view.value?.pause ?: ReviewView.Pause.ENDING.takeIf { ending }
    val isAway get() = holder.view.value?.away == true
    val isSaving get() = holder.view.value?.saving == true

    /** Что надо знать о последней правке или почему править сейчас нельзя. */
    val problem: UiText? get() = when (pause) {
        ReviewView.Pause.ENDING -> UiText.of(R.string.review_ending)
        ReviewView.Pause.MOVING -> UiText.of(R.string.review_moving)
        null -> refusal?.text() ?: report ?: when (val p = holder.view.value?.problem) {
            is ReviewView.Problem.Refused -> p.failure.text()
            ReviewView.Problem.MayBeLost -> UiText.of(R.string.review_may_be_lost)
            null -> null
        }
    }

    // ---- черновик

    private fun readDraft() {
        val now = holder.view.value ?: return
        draft = now.draft
        unsaved = now.unsaved
        missing = if (draft.blocking(review).isEmpty()) emptySet() else missing intersect draft.unanswered(review).map { it.id }.toSet()
    }

    /** Заметку, в которой ведущий отказал после «Сохранить», снова открыть в редакторе: её текста больше нигде нет. */
    private fun takeBack() {
        val note = holder.view.value?.returned?.firstOrNull() ?: return
        if (closed) return
        val target = Target.Note(note.anchor)
        if (editor == null && open(target)) editor!!.text = note.text
        val e = editor?.takeIf { it.target == target } ?: return
        e.stored = saved(target).text
        holder.typing = true
        wasRefused = true
        holder.reclaimed(note)
    }

    /** Отмена открытого редактора вернёт то, что написал кто-то ещё, пока текст был в пути. */
    private fun overtaken(edit: ReviewEdit) {
        val e = editor ?: return
        when (edit) {
            is ReviewEdit.Note -> if (e.target == Target.Note(edit.anchor)) e.original = ReviewReply(text = edit.text)
            is ReviewEdit.Reply -> if (e.target == Target.Card(edit.card)) e.original = edit.reply
        }
    }

    /** false — черновик правку не взял; ту, которую не принял диск ведущего, он взял. */
    private fun send(edit: ReviewEdit, isUndo: Boolean = false): Boolean {
        refusal = null
        report = null
        if (pause != null) return false
        refusal = (if (isUndo) holder.undo(edit) else holder.apply(edit)).takeIf { it !is ReviewFailure.NotSaved }
        readDraft()
        return refusal == null
    }

    fun report(problem: UiText) {
        report = problem
        onChange()
    }

    /** Снять показанную причину, которой больше нет. */
    fun retract(problem: UiText) {
        if (report != problem && refusal?.text() != problem) return
        report = null
        refusal = null
        onChange()
    }

    /** Повторить то, что не принял диск: черновик это держит, поэтому подойдёт любая правка, и та же заметка на [file] тоже. */
    fun saveAgain(file: ReviewAnchor) {
        send(ReviewEdit.Note(file, draft.note(file).orEmpty()))
        onChange()
    }

    fun saved(target: Target): ReviewReply = when (target) {
        is Target.Card -> draft.replies[target.id] ?: ReviewReply()
        is Target.Note -> ReviewReply(text = draft.note(target.anchor).orEmpty())
    }

    /** Каким [target] рисуется: выбора, который заменяет набираемый текст, уже нет. */
    fun shown(target: Target): ReviewReply {
        val reply = saved(target)
        return if (editor?.let { it.target == target && replacesPick(it) } == true) reply.copy(picks = emptyList()) else reply
    }

    private fun replacesPick(e: Editor) = e.target is Target.Card && review.card(e.target.id)?.multi == false && e.text.isNotBlank()

    private fun put(reply: ReviewReply, target: Target, isUndo: Boolean = false) = send(when (target) {
        is Target.Card -> ReviewEdit.Reply(target.id, reply)
        is Target.Note -> ReviewEdit.Note(target.anchor, reply.text)
    }, isUndo)

    // ---- редактор

    /** Карточка открывается вместо другого редактора, сохранив его текст; заметка ждёт, пока он закроется. */
    fun open(target: Target): Boolean {
        if (pause != null) return false
        editor?.let { if (it.target == target || target is Target.Note || !leave() || editor != null) return false }
        disarm()
        editor = Editor(++editors, target, saved(target))
        return true
    }

    /** Текст открытого редактора; в черновик уходит в пределах полсекунды. */
    fun typed(text: String) {
        val e = editor ?: return
        if (e.text == text) return
        e.text = text
        holder.typing = true
        disarm()
        if (saving == null) saving = scope.launch {
            delay(AUTOSAVE_MS)
            saving = null
            store()
            onChange()
        }
    }

    /** Сохранить набранное, не закрывая редактор; false — черновик не взял. */
    fun store(): Boolean = store(overCommand = false)

    private fun store(overCommand: Boolean): Boolean {
        saving?.cancel()
        saving = null
        if (!write(overCommand)) { wasRefused = true; return false }
        holder.typing = false
        return true
    }

    // текст, которого человек не менял, ложится поверх чужой правки только по его «Сохранить»: он отправляет то, что видит
    private fun write(overCommand: Boolean): Boolean {
        val e = editor
        if (closed || e == null || (!overCommand && e.text == e.stored)) return true
        // и правка, о которой подписка ещё не сказала
        readDraft()
        val held = saved(e.target)
        if (e.text == held.text) { e.stored = e.text; return true }
        if (!put(held.copy(picks = if (replacesPick(e)) emptyList() else held.picks, text = e.text), e.target)) return false
        // отмена вернёт последнюю чужую правку, а не то, что было до неё
        if (held != (e.written ?: e.original)) e.original = held
        e.written = saved(e.target)
        e.stored = e.text
        return true
    }

    private fun closeEditor() {
        saving?.cancel()
        saving = null
        if (editor == null) return
        editor = null
        holder.typing = false
        if (wasRefused) {
            wasRefused = false
            refusal = null
            holder.refusedTextIsGone()
        }
        takeBack()
    }

    /** «Сохранить»: закрывает редактор; непринятый текст остаётся в открытом, и ответ — false. */
    fun save(): Boolean {
        if (editor == null) return true
        if (!store(overCommand = true)) return false
        closeEditor()
        return true
    }

    /** Закрыть редактор, уходя в другое место: пишется только то, что человек изменил. */
    fun leave(): Boolean {
        if (!store()) return false
        closeEditor()
        return true
    }

    /** Отдать открытый редактор перед уходом проверки на другой экран; отказ — почему не вышло. */
    fun handOver(): ReviewFailure? = if (closed || leave()) null else refusal ?: ReviewFailure.Local(ReviewFailure.Why.PAUSED)

    /** Вернуть, что было до редактора, если после него этого не менял кто-то ещё. */
    fun cancelEditor() {
        val e = editor ?: return
        readDraft()
        if (e.written != null && saved(e.target) == e.written) put(e.original, e.target, isUndo = true)
        closeEditor()
    }

    fun deleteText() {
        val e = editor ?: return
        put(saved(e.target).copy(text = ""), e.target)
        closeEditor()
    }

    // ---- выбор

    /** Нажат вариант [index]; у [ReviewCard.multi] за вариантами идут «ничего из этого» и «выбрать все». */
    fun choose(index: Int, card: ReviewCard): Boolean {
        val labels = card.options.map { it.label }
        val count = if (labels.isEmpty()) 0 else labels.size + if (card.multi) 2 else 0
        if (index !in 0 until count || pause != null) return false
        disarm()
        val target = Target.Card(card.id)
        val replaces = editor?.target == target && !card.multi
        if (replaces) closeEditor() else if (editor?.target != target && !leave()) return false
        val old = saved(target)
        val reply = when {
            // выбор во время набора заменяет текст, даже если под ним сохранён тот же выбор
            !card.multi -> old.copy(picks = if (!replaces && old.picks == listOf(labels[index])) emptyList() else listOf(labels[index]), text = "")
            index < labels.size -> old.copy(picks = if (labels[index] in old.picks) old.picks - labels[index] else old.picks + labels[index], none = false)
            index == labels.size -> old.copy(picks = emptyList(), none = !old.none)
            else -> old.copy(picks = if (old.picks.size == labels.size) emptyList() else labels, none = false)
        }
        put(reply, target)
        editor?.takeIf { it.target == target }?.let { e ->
            val now = saved(target)
            fun ReviewReply.choiceOf(r: ReviewReply) = copy(picks = r.picks, none = r.none, seeded = r.seeded)
            e.original = e.original.choiceOf(now)
            e.written = e.written?.choiceOf(now)
        }
        return true
    }

    // ---- конец

    /** [asks] — если есть что отправлять, просит нажать ещё раз (с клавиатуры). */
    fun submit(asks: Boolean = false): Submitted {
        if (!save() || editor != null) return Submitted.UNSAVED
        val blocking = draft.blocking(review)
        if (blocking.isNotEmpty()) {
            missing = blocking.map { it.id }.toSet()
            show(Alert(Alert.Button.SUBMIT, UiText.of(R.string.review_unanswered, blocking.size), confirms = false))
            return Submitted.UNANSWERED
        }
        if (asks && draft.holdsInput && !confirmed(Alert.Button.SUBMIT)) {
            show(Alert(Alert.Button.SUBMIT, UiText.of(R.string.review_press_again), confirms = true))
            return Submitted.ASKED
        }
        end(ReviewExit.SUBMIT)
        return Submitted.SENT
    }

    /** Закончить без ответа; если есть что терять — со второго раза. */
    fun cancel() {
        // ведущий молчит: второе нажатие закрывает страницу здесь, проверка у него остаётся
        if (ending) return onLeave()
        val typing = editor?.let { it.text.isNotBlank() && saved(it.target).text.isEmpty() } == true
        val notes = draft.notes.size + if (typing) 1 else 0
        val answers = draft.replies.values.count { !it.seeded }
        if (notes + answers > 0 && !confirmed(Alert.Button.CANCEL)) return show(Alert(Alert.Button.CANCEL, when {
            notes == 0 -> UiText.of(R.string.review_discard_answers, answers)
            answers == 0 -> UiText.of(R.string.review_discard_notes, notes)
            else -> UiText.of(R.string.review_discard_both, notes + answers)
        }, confirms = true))
        end(ReviewExit.CANCEL)
    }

    /** Отложить проверку, показанную над чужой сессией: она вернётся в свою. */
    fun later() {
        if (!isAway) return
        if (leave()) end(ReviewExit.LATER) else onChange()
    }

    private fun confirmed(button: Alert.Button) = alert?.button == button && alert?.confirms == true

    private fun end(exit: ReviewExit) {
        if (ending) return
        disarm()
        ending = true
        scope.launch {
            val failure = onEnd(exit) ?: return@launch
            ending = false
            refusal = failure
            onChange()
        }
    }

    private fun show(next: Alert) {
        alert = next
        alertJob?.cancel()
        alertJob = scope.launch { delay(ALERT_MS); disarm() }
        onChange()
    }

    /** Снять вопрос с кнопки. */
    fun disarm() {
        if (alert == null) return
        alert = null
        alertJob?.cancel()
        onChange()
    }

    private companion object {
        const val AUTOSAVE_MS = 500L
        const val ALERT_MS = 3000L
    }
}
