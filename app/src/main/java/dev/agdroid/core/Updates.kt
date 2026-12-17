package dev.agdroid.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Новая версия на GitHub Releases. Приложение только сообщает о ней и открывает страницу релиза:
 * само APK не скачивает и не ставит (нет REQUEST_INSTALL_PACKAGES, сборкам F-Droid так и надо).
 */
object Updates {
    const val LATEST_URL = "https://api.github.com/repos/airobot/agdroid/releases/latest"
    const val DAY_MS = 24L * 60 * 60 * 1000

    /** [notes] — раздел CHANGELOG.md, который релиз несёт как описание (markdown). */
    data class Release(val version: String, val page: String, val notes: String = "")

    enum class Kind { HEADING, ITEM, TEXT }
    data class Note(val kind: Kind, val text: String)

    /** Ответ `releases/latest`; черновик, пререлиз и тег не версии — null. */
    fun parse(body: String): Release? = runCatching {
        val o = Json.parseToJsonElement(body) as JsonObject
        fun b(k: String) = (o[k] as? JsonPrimitive)?.booleanOrNull == true
        if (b("draft") || b("prerelease")) return null
        val tag = (o["tag_name"] as? JsonPrimitive)?.content ?: return null
        val page = (o["html_url"] as? JsonPrimitive)?.content?.takeIf { it.startsWith("https://github.com/") } ?: return null
        val version = tag.removePrefix("v")
        if (parts(version) == null) return null
        Release(version, page, ((o["body"] as? JsonPrimitive)?.content ?: "").take(NOTES_MAX))
    }.getOrNull()

    const val NOTES_MAX = 8000

    /** Описание релиза для экрана обновления: заголовки `###`, пункты `-`/`*`, прочие строки — текст; разметка снята. */
    fun notes(body: String): List<Note> = body.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { line ->
        when {
            line.startsWith("#") -> Note(Kind.HEADING, plain(line.trimStart('#')))
            line.startsWith("- ") || line.startsWith("* ") -> Note(Kind.ITEM, plain(line.substring(2)))
            else -> Note(Kind.TEXT, plain(line))
        }
    }

    private fun plain(s: String) = s.replace(Regex("""\[([^\]]*)]\([^)]*\)"""), "$1").replace(Regex("""[*`]"""), "").trim()

    /** [candidate] новее [current]: сравнение чисел `1.2.10` > `1.2.9`; суффикс сборки (`-debug`) не учитывается. */
    fun newer(candidate: String, current: String): Boolean {
        val a = parts(candidate) ?: return false
        val b = parts(current.substringBefore('-')) ?: return true
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun parts(v: String): List<Int>? = v.split('.').map { it.toIntOrNull() ?: return null }.takeIf { it.isNotEmpty() }

    /** Проверять ли сейчас: включено и с прошлой проверки прошли сутки (часы назад — тоже пора). */
    fun due(enabled: Boolean, last: Long, now: Long) = enabled && (now - last >= DAY_MS || now < last)

    /** Показать плашку: версия новее установленной, её не пропустили, и «Позже» (на сутки) уже истекло. */
    fun offer(found: String?, current: String, skipped: String?, laterUntil: Long = 0, now: Long = 0): String? =
        found?.takeIf { newer(it, current) && it != skipped && now >= laterUntil }
}
