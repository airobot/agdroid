package dev.agdroid.core

import dev.agdroid.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Картинка из буфера для `agtermctl paste receive` (agtermCore `PasteBundle`, `PasteOffer.imageName`): PNG и JPEG как были, остальное — JPEG. */
class PastedImage(val data: ByteArray, isPng: Boolean, at: LocalDateTime = LocalDateTime.now()) {
    val name = "clipboard-" + at.format(STAMP) + if (isPng) ".png" else ".jpg"

    /** Строка версии и заголовок записи; за ними [data]. */
    fun header(): ByteArray = ("agterm-paste 1\n" + buildJsonObject {
        put("kind", JsonPrimitive("file")); put("path", JsonPrimitive(name)); put("root", JsonPrimitive(0)); put("size", JsonPrimitive(data.size))
    } + "\n").toByteArray()

    companion object {
        /** Больше мак не примет (`PasteBundle.Limits.standard`). */
        const val MAX_BYTES = 100 * 1024 * 1024
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", java.util.Locale.ROOT)
    }
}

/** Ответ `paste receive`: путь на хосте или почему его нет (agtermCore `PasteStaging.Reply`). */
sealed interface PasteReply {
    data class Staged(val path: String) : PasteReply
    data class Refused(val reason: UiText) : PasteReply

    companion object {
        /** Так ArgumentParser выходит, не узнав команду: agterm на хосте старше 0.44. */
        private const val USAGE = 64

        fun of(status: Int?, stdout: String): PasteReply {
            if (status == USAGE) return Refused(UiText.of(R.string.paste_old_host))
            val reply = runCatching { Json.parseToJsonElement(stdout.trim()).jsonObject }.getOrNull()
            val path = ((reply?.get("paths") as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.contentOrNull
            if (path != null && (status ?: 0) == 0) return Staged(path)
            val error = (reply?.get("error") as? JsonPrimitive)?.contentOrNull
            return Refused(error?.let(UiText::raw) ?: UiText.of(R.string.paste_not_copied))
        }
    }
}

/** Путь как один аргумент оболочки; обычный путь не меняется (agtermCore `ShellEscape`). */
object ShellEscape {
    private const val SIGNIFICANT = "\\ ()[]{}<>\"'`!#$&;|*?\t\n\r"
    fun path(path: String) = buildString { for (c in path) { if (c in SIGNIFICANT) append('\\'); append(c) } }
}
