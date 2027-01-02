package dev.agdroid.core

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Проверка документа или diff (agterm #1468, `Review.swift`, `ReviewCards.swift`): что агент показал и что человек на это
 * написал. Черновик живёт у ведущего, телефон держит копию.
 */
@Serializable
enum class ReviewKind { @SerialName("document") DOCUMENT, @SerialName("diff") DIFF, @SerialName("html") HTML, @SerialName("folder") FOLDER }

/** Сторона diff, по которой считаются номера строк. */
@Serializable
enum class ReviewSide { @SerialName("old") OLD, @SerialName("new") NEW }

/** Строки исходника с 1, обе включительно. */
@Serializable
data class ReviewLines(val first: Int, val last: Int) {
    val label get() = if (first == last) "$first" else "$first-$last"
}

/** Место карточки или заметки. Без [lines] — весь документ или весь файл [path]; [path] бывает у diff и папки, [side] — только у diff. */
@Serializable
data class ReviewAnchor(val path: String? = null, val side: ReviewSide? = null, val lines: ReviewLines? = null)

/** Вопрос, замечание или пояснение агента на строках. */
@Serializable
data class ReviewCard(
    val id: String,
    val kind: Kind,
    val text: String,
    val anchor: ReviewAnchor = ReviewAnchor(),
    val options: List<Option> = emptyList(),
    val multi: Boolean = false,
) {
    @Serializable
    enum class Kind { @SerialName("question") QUESTION, @SerialName("remark") REMARK, @SerialName("change") CHANGE }

    @Serializable
    data class Option(val label: String, val description: String = "", val recommended: Boolean = false, val checked: Boolean = false)

    /**
     * Ответ, каким его берёт карточка: известные варианты в своём порядке, без [multi] не больше одного, свой текст вместо
     * одиночного выбора, «ничего из этого» — только одно и только у [multi]. null — такой ответ не годится.
     */
    fun normalized(reply: ReviewReply): ReviewReply? {
        if (ReviewText.tooLong(reply.text)) return null
        val chosen = reply.picks.toSet()
        val picks = options.map { it.label }.filter { it in chosen }
        if (picks.size != chosen.size || (!multi && picks.size > 1)) return null
        if (reply.none && !(multi && picks.isEmpty())) return null
        if (!multi && picks.isNotEmpty() && reply.text.isNotBlank()) return null
        val seeded = reply.seeded && reply.text.isEmpty() && picks == options.filter { it.checked }.map { it.label }
        return ReviewReply(picks, reply.text, reply.none, seeded)
    }
}

@Serializable
data class Review(
    val id: String,
    val title: String,
    /** Имя документа в ответе: файл, папка или команда git, которой сделан diff. */
    val path: String,
    val kind: ReviewKind,
    val cards: List<ReviewCard> = emptyList(),
    val tag: String? = null,
) {
    fun card(id: String) = cards.firstOrNull { it.id == id }

    /** Первая карточка проверки папки в порядке её дерева. */
    val firstCard get() = cards.minWithOrNull(compareBy<ReviewCard, String>(FileTree.order) { it.anchor.path.orEmpty() }.thenBy { it.anchor.lines?.first ?: -1 })
}

@Serializable
data class ReviewNote(val anchor: ReviewAnchor, val text: String)

/** [none] — отвергнуты все варианты; [seeded] — отмечено самим агентом, человек ещё ничего не вводил. */
@Serializable
data class ReviewReply(val picks: List<String> = emptyList(), val text: String = "", val none: Boolean = false, val seeded: Boolean = false) {
    val isAnswer get() = none || picks.isNotEmpty() || text.isNotBlank()
}

object ReviewText {
    /** Предел одной заметки или ответа в байтах UTF-8. */
    const val MAX_BYTES = 64 shl 10
    fun tooLong(text: String) = text.length > MAX_BYTES || text.toByteArray().size > MAX_BYTES
}

/** Одна правка черновика; пустая заметка или ответ убирает его. */
sealed interface ReviewEdit {
    data class Note(val anchor: ReviewAnchor, val text: String) : ReviewEdit
    data class Reply(val card: String, val reply: ReviewReply) : ReviewEdit

    /** Что правка задаёт: новая правка того же места заменяет ту, что ещё ждёт отправки. */
    val item: Any get() = when (this) { is Note -> anchor; is Reply -> card }

    /** Убирает заметку. */
    val isBlankNote get() = this is Note && text.isBlank()
}

/** Черновик человека. [revision] растёт с каждой правкой: экран со старым черновиком узнаёт об этом. */
@Serializable
data class ReviewDraft(val revision: Int = 0, val notes: List<ReviewNote> = emptyList(), val replies: Map<String, ReviewReply> = emptyMap()) {
    fun note(anchor: ReviewAnchor) = notes.firstOrNull { it.anchor == anchor }?.text

    /** Файлы diff или папки, о которых есть карточки и заметки. */
    fun paths(review: Review): Set<String> = (review.cards.map { it.anchor } + notes.map { it.anchor }).mapNotNullTo(HashSet()) { it.path }

    fun isAnswered(card: ReviewCard) = replies[card.id]?.isAnswer == true

    fun unanswered(review: Review) = review.cards.filter { it.kind == ReviewCard.Kind.QUESTION && !isAnswered(it) }

    /** Вопросы, которые не дают отправить: без ответа и без заметки на весь файл, которая объясняет почему. */
    fun blocking(review: Review) = unanswered(review).filter { note(ReviewAnchor(path = it.anchor.path)) == null }

    /** Есть ли что терять при отмене. */
    val holdsInput get() = notes.isNotEmpty() || replies.values.any { it.isAnswer && !it.seeded }

    /** Черновик после правки, которую уже приняла [ReviewContent.check]; тот же самый, если она ничего не меняет. */
    fun applying(edit: ReviewEdit): ReviewDraft {
        val next = when (edit) {
            is ReviewEdit.Note -> {
                val text = edit.text.trimEnd()
                val at = notes.indexOfFirst { it.anchor == edit.anchor }
                val note = ReviewNote(edit.anchor, text)
                copy(notes = when {
                    text.isEmpty() -> notes.filterNot { it.anchor == edit.anchor }
                    at >= 0 -> notes.mapIndexed { i, old -> if (i == at) note else old }
                    else -> notes + note
                })
            }
            is ReviewEdit.Reply -> {
                val old = replies[edit.card] ?: ReviewReply()
                val reply = ReviewReply(edit.reply.picks, edit.reply.text.trimEnd(), edit.reply.none)
                // редактор, закрытый без правки, ещё не ответ человека
                val seeded = edit.reply.seeded || (old.seeded && reply == old.copy(seeded = false))
                copy(replies = if (reply.isAnswer) replies + (edit.card to reply.copy(seeded = seeded)) else replies - edit.card)
            }
        }
        return if (next == this) this else next.copy(revision = revision + 1)
    }
}

/** Проверка, какой её читает экран. */
@Serializable
data class ReviewState(
    val review: Review,
    val draft: ReviewDraft,
    /** Последняя правка только в памяти ведущего: его диск её не принял. */
    val unsaved: Boolean = false,
    val fit: Boolean = false,
    /** Можно показать diff с целыми файлами. */
    val wholeFits: Boolean = false,
    /** false — самого текста уже нет, остались карточки и заметки. */
    val readable: Boolean = true,
    /** Набранное на прошлом экране могло не дойти. */
    val lossy: Boolean = false,
    /** Показана над чужой сессией: «Позже» вернёт её домой. */
    val away: Boolean = false,
)

/** Почему ведущий не принял запрос. */
sealed interface ReviewFailure {
    data object Unknown : ReviewFailure
    data class Ended(val submitted: Boolean) : ReviewFailure
    /** Правка к старому черновику; [revision] — нынешняя. */
    data class Stale(val revision: Int) : ReviewFailure
    /** Причина словами ведущего. */
    data class Refused(val reason: String) : ReviewFailure
    /** Вопросы без ответа, которые не дают отправить. */
    data class Open(val cards: List<String>) : ReviewFailure
    /** Диск ведущего не принял правку, она осталась в его памяти. */
    data class NotSaved(val reason: String) : ReviewFailure
    /** Отказ самого телефона, до ведущего не дошло. */
    data class Local(val why: Why) : ReviewFailure

    enum class Why { GONE, PAUSED, TOO_LONG, UNREADABLE, NO_ANSWER }
}

/** Черновик, каким его видит экран: вместе с тем, что ведущий ещё не подтвердил. */
data class ReviewView(
    val draft: ReviewDraft,
    val unsaved: Boolean = false,
    val problem: Problem? = null,
    /** Почему проверка сейчас не берёт ввод. */
    val pause: Pause? = null,
    val saving: Boolean = false,
    /** Показана над чужой сессией. */
    val away: Boolean = false,
    /** Заметки, в которых ведущий отказал уже после [ReviewHolder.apply]: текст ждёт, пока экран снова его покажет. */
    val returned: List<ReviewNote> = emptyList(),
) {
    enum class Pause { ENDING, MOVING }
    sealed interface Problem {
        data class Refused(val failure: ReviewFailure) : Problem
        data object MayBeLost : Problem
    }
}

/** Чем человек заканчивает с проверкой на этом экране. */
enum class ReviewExit { SUBMIT, CANCEL, LATER }

/** Файл проверки папки на экране — в той версии, которую человек видит: на ней и делаются заметки. [refusal] — почему на ней нельзя. */
data class ReviewShownFile(val path: String, val version: Int, val refusal: String? = null) {
    fun version(edit: ReviewEdit) = version.takeIf { edit is ReviewEdit.Note && edit.anchor.path == path }
    /** Убрать заметку можно и тогда, когда новую не принять. */
    fun refusal(edit: ReviewEdit) = refusal.takeIf { version(edit) != null && !edit.isBlankNote }
}

/** Кто держит черновик для экрана (agterm `ReviewHolder`). */
interface ReviewHolder {
    /** null — ещё не прочитан. */
    val view: StateFlow<ReviewView?>
    /** Есть ли в открытом редакторе текст, которого [apply] ещё не брал. */
    var typing: Boolean
    fun apply(edit: ReviewEdit): ReviewFailure?
    /** Вернуть место к тому, что в [edit], если его раньше не изменит кто-то ещё. */
    fun undo(edit: ReviewEdit): ReviewFailure?
    /** Экран показал текст вернувшейся заметки ([ReviewView.returned]). */
    fun reclaimed(note: ReviewNote)
    /** Файл проверки папки на экране. */
    var file: ReviewShownFile?
    /** Версии, на которых сделаны ещё не подтверждённые правки. */
    val versions: Set<Int>
    /** Дождаться ответа на каждую отправленную правку или обрыва. */
    suspend fun settled()
    /** Кто-то ещё изменил место, правка которого отсюда ещё в пути; говорит, что там теперь. */
    var onOvertaken: ((ReviewEdit) -> Unit)?
    /** Редактор с текстом, который не удалось сохранить, закрыт: остановленный им переход может продолжиться. */
    fun refusedTextIsGone()
}

/** Чем закончилась просьба ведущего отдать всё набранное. */
sealed interface ReviewFlush {
    data object Saved : ReviewFlush
    data object Unsaved : ReviewFlush
    data class Refused(val reason: String) : ReviewFlush
    data object Lost : ReviewFlush
}

sealed interface ReviewReceipt {
    data class Done(val revision: Int) : ReviewReceipt
    data class Failed(val failure: ReviewFailure) : ReviewReceipt
}

sealed interface ReviewRequest {
    /** [version] — версия файла папки, на которой сделана заметка. */
    data class Edit(val edit: ReviewEdit, val revision: Int, val version: Int? = null) : ReviewRequest
    data class Submit(val revision: Int) : ReviewRequest
    data object Cancel : ReviewRequest
    /** Вернуть проверку, показанную над чужой сессией, в свою: ответят позже. */
    data object Later : ReviewRequest
    /** Ответ на [ReviewPush.Flush]; без токена — последнее слово закрытого экрана. */
    data class Flushed(val token: String?, val answer: ReviewFlush) : ReviewRequest
    /** Текст, который не удалось сохранить, человек выбросил: он мог держать переход на другой экран. */
    data object RefusedTextGone : ReviewRequest
    /** Есть ли на телефоне текст, не дошедший до ведущего. */
    data class Unsent(val unsent: Boolean) : ReviewRequest
}

sealed interface ReviewPush {
    /** Черновик изменил кто-то ещё. */
    data object Refresh : ReviewPush
    /** Остановить ввод и отдать всё, что ещё не отправлено. */
    data class Flush(val token: String) : ReviewPush
    /** Вернуть ввод после [Flush] с тем же токеном. */
    data class Resume(val token: String) : ReviewPush
}

/** JSON проверки: Swift пишет enum объектом `{"случай":{"_0":…,"метка":…}}`, nil пропускает. */
object ReviewJson {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    /** Исключение, если это не состояние проверки. */
    fun state(data: ByteArray): ReviewState = json.decodeFromString(data.toString(Charsets.UTF_8))

    /** Картинки проверки по ссылке, которая их называет: сам документ и карточки. */
    fun pictures(data: ByteArray): ReviewPictures {
        val o = json.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonObject
        fun part(name: String) = (o[name] as? JsonObject).orEmpty().mapValues { java.util.Base64.getDecoder().decode(it.value.jsonPrimitive.content) }
        return ReviewPictures(part("document"), part("cards"))
    }

    /** Картинки одного файла папки по ссылкам из его текста. */
    fun filePictures(data: ByteArray): Map<String, ByteArray> =
        json.parseToJsonElement(data.toString(Charsets.UTF_8)).jsonObject.mapValues { java.util.Base64.getDecoder().decode(it.value.jsonPrimitive.content) }

    fun request(r: ReviewRequest): String = when (r) {
        is ReviewRequest.Edit -> case("edit") { put("_0", edit(r.edit)); put("revision", r.revision); r.version?.let { put("version", it) } }
        is ReviewRequest.Submit -> case("submit") { put("revision", r.revision) }
        ReviewRequest.Cancel -> case("cancel")
        ReviewRequest.Later -> case("later")
        is ReviewRequest.Flushed -> case("flushed") { r.token?.let { put("_0", it) }; put("_1", flush(r.answer)) }
        ReviewRequest.RefusedTextGone -> case("refusedTextGone")
        is ReviewRequest.Unsent -> case("unsent") { put("_0", r.unsent) }
    }.toString()

    /** null — не ответ на запрос проверки. */
    fun receipt(text: String): ReviewReceipt? = runCatching {
        val (name, body) = named(json.parseToJsonElement(text))
        when (name) {
            "done" -> ReviewReceipt.Done(body.getValue("revision").jsonPrimitive.int)
            "failed" -> ReviewReceipt.Failed(failure(body.getValue("_0")))
            else -> null
        }
    }.getOrNull()

    fun push(data: ByteArray): ReviewPush? = runCatching {
        val (name, body) = named(json.parseToJsonElement(data.toString(Charsets.UTF_8)))
        when (name) {
            "refresh" -> ReviewPush.Refresh
            "flush" -> ReviewPush.Flush(body.getValue("_0").jsonPrimitive.content)
            "resume" -> ReviewPush.Resume(body.getValue("_0").jsonPrimitive.content)
            else -> null
        }
    }.getOrNull()

    private fun failure(e: JsonElement): ReviewFailure {
        val (name, body) = named(e)
        val value = body["_0"]
        return when (name) {
            "ended" -> ReviewFailure.Ended((value as? JsonPrimitive)?.contentOrNull == "submitted")
            "stale" -> ReviewFailure.Stale(value!!.jsonPrimitive.int)
            "refused" -> ReviewFailure.Refused(value!!.jsonPrimitive.content)
            "open" -> ReviewFailure.Open(value!!.jsonArray.map { it.jsonPrimitive.content })
            "notSaved" -> ReviewFailure.NotSaved(value!!.jsonPrimitive.content)
            else -> ReviewFailure.Unknown
        }
    }

    private fun edit(e: ReviewEdit) = when (e) {
        is ReviewEdit.Note -> case("note") { put("_0", json.encodeToJsonElement(e.anchor)); put("_1", e.text) }
        is ReviewEdit.Reply -> case("reply") { put("card", e.card); put("_1", json.encodeToJsonElement(e.reply)) }
    }

    private fun flush(f: ReviewFlush) = when (f) {
        ReviewFlush.Saved -> case("saved")
        ReviewFlush.Unsaved -> case("unsaved")
        is ReviewFlush.Refused -> case("refused") { put("_0", f.reason) }
        ReviewFlush.Lost -> case("lost")
    }

    private fun case(name: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) =
        buildJsonObject { put(name, buildJsonObject(body)) }

    private fun named(e: JsonElement): Pair<String, JsonObject> = e.jsonObject.entries.single().let { it.key to it.value.jsonObject }
}

class ReviewPictures(val document: Map<String, ByteArray> = emptyMap(), val cards: Map<String, ByteArray> = emptyMap())
