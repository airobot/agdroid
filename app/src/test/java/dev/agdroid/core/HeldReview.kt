package dev.agdroid.core

import kotlinx.coroutines.flow.MutableStateFlow

/** Черновик в памяти: берёт каждую правку, которую пропускает [check]. */
open class HeldReview(draft: ReviewDraft = ReviewDraft(), private val check: (ReviewEdit) -> ReviewEdit? = { it }) : ReviewHolder {
    override val view = MutableStateFlow<ReviewView?>(ReviewView(draft))
    override var typing = false
    var given = 0
    override fun apply(edit: ReviewEdit): ReviewFailure? {
        file?.refusal(edit)?.let { return ReviewFailure.Refused(it) }
        val checked = check(edit) ?: return ReviewFailure.Local(ReviewFailure.Why.TOO_LONG)
        view.value = view.value!!.let { it.copy(draft = it.draft.applying(checked)) }
        return null
    }
    override fun undo(edit: ReviewEdit) = apply(edit)
    override fun reclaimed(note: ReviewNote) { view.value = view.value!!.let { it.copy(returned = it.returned - note) } }
    override var file: ReviewShownFile? = null
    override var versions = emptySet<Int>()
    override suspend fun settled() {}
    override var onOvertaken: ((ReviewEdit) -> Unit)? = null
    override fun refusedTextIsGone() { given++ }
}
