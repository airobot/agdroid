package dev.agdroid.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Какие версии файлов проверки папки есть на экране (agtermCore `ReviewVersions`): заметка делается на той, что показана, а мак
 * хранит каждую, о которой ему сказали. Всё — на потоке [scope].
 */
class ReviewVersions(private val model: ReviewModel, private val holder: ReviewHolder, private val scope: CoroutineScope, private val ask: suspend (FolderRequest) -> FolderAnswer) {
    /** Версия показанного файла, которая уже у страницы или читается. */
    private var current: FolderAnswer.Copied? = null
    /** Последнее чтение, о котором знает мак. */
    private var told: ReviewReading? = null
    /** Номер чтения, с которым ушла последняя просьба о файле. */
    private var asked = 0
    private var closed = false
    /** Показанный файл, пока текст, на котором сделана чужая заметка, ещё в пути. */
    private var awaited: String? = null
    private var noted = paths()
    private var wasHeld = false

    fun close() { closed = true }

    private fun paths() = model.draft.paths(model.review)

    /** Текст на экране должен остаться: заметку на нём пишут, она в пути или вернулась с отказом. */
    val isHeld get() = model.editor != null || model.isSaving || holder.view.value?.returned?.isNotEmpty() == true

    /** Проверка изменилась; true — текст на экране больше ничто не держит. */
    fun follow(): Boolean {
        val now = paths(); val held = isHeld; val path = shown?.path
        val isNew = path != null && path in now && path !in noted
        val isFree = wasHeld && !held
        // заметка с этого экрана сделана на том, что он показывает
        if (isNew && !wasHeld && !held) awaited = path
        if (awaited?.let { it !in now } == true) awaited = null
        noted = now
        wasHeld = held
        return isFree
    }

    /** Заметки на [path] прячем, пока на странице не тот текст, на котором они сделаны. */
    fun hides(path: String?) = awaited != null && awaited == path

    /** Дождаться ответа на каждую отправленную заметку; false — какая-то ещё держит файл на экране. */
    suspend fun settle(): Boolean { holder.settled(); return !isHeld }

    val shown get() = holder.file

    fun request(path: String): FolderRequest {
        val reading = reading()
        asked = reading.number
        return FolderRequest.Copy(path, reading)
    }

    /** Мак уже слышал о более позднем чтении: версию, которой он ответил, он мог и выбросить. */
    val isOvertaken get() = told?.number != asked

    private fun reading() = needs((told?.number ?: 0) + 1).also { told = it }

    /** Мак прислал версию и теперь хранит её для этой страницы. */
    fun take(copied: FolderAnswer.Copied) {
        current = copied
        told = told?.let { it.copy(kept = it.kept + copied.version) }
        shown?.takeIf { it.version == copied.version }?.let { show(it.copy(refusal = copied.refusal)) }
    }

    // отказ уходящего файла ничего не говорит о следующем
    private fun show(file: ReviewShownFile?) {
        val refusal = holder.file?.refusal
        holder.file = file
        if (refusal != null && refusal != file?.refusal) model.retract(UiText.raw(refusal))
    }

    /** Текст версии на экране. */
    fun painted(copied: FolderAnswer.Copied, path: String) {
        if (shown?.path != path || shown?.version != copied.version) show(ReviewShownFile(path, copied.version, copied.refusal))
        if (copied.isCopy || awaited != path) awaited = null
        report()
    }

    fun fileGone() {
        current = null
        awaited = null
        show(null)
    }

    private fun needs(number: Int): ReviewReading {
        val target = (model.editor?.target as? ReviewModel.Target.Note)?.anchor?.path
        return ReviewReading(number, setOfNotNull(current?.version, shown?.version), holder.versions, shown?.takeIf { target != null && it.path == target }?.version)
            .let { it.copy(kept = it.kept + it.pending + setOfNotNull(it.editing)) }
    }

    /** Сказать маку, какие версии нужны, если это изменилось. Начатое чтение он из-за этого бросит, и о нём спросят снова. */
    fun report() {
        val last = told ?: return
        if (closed || needs(last.number) == last) return
        val reading = reading()
        scope.launch {
            val refusal = (ask(FolderRequest.Keeps(reading)) as? FolderAnswer.Kept)?.refusal ?: return@launch
            if (closed || shown?.version != reading.editing) return@launch
            holder.file = shown?.copy(refusal = refusal)
            model.report(UiText.raw(refusal))
        }
    }

    /** Можно ли сейчас писать заметку на [anchor]; если нет, говорит почему. */
    fun canWrite(anchor: ReviewAnchor): Boolean {
        val file = shown?.takeIf { it.path == anchor.path } ?: return false
        model.report(UiText.raw(file.refusal ?: return true))
        return false
    }
}
