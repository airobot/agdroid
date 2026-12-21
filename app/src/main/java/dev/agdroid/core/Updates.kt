package dev.agdroid.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Новая версия на GitHub Releases: сообщить, показать, что нового, и по просьбе пользователя поставить APK релиза
 * (ui/UpdateInstall). Ставится только файл из этого репозитория, совпавший с суммой `.sha256` того же релиза;
 * подпись сверяет сам Android: APK с другим ключом поверх приложения не встанет.
 */
object Updates {
    const val LATEST_URL = "https://api.github.com/repos/airobot/agdroid/releases/latest"
    const val DAY_MS = 24L * 60 * 60 * 1000

    /** Файлы релиза качаются только отсюда (GitHub затем перенаправляет на своё хранилище). */
    const val ASSETS = "https://github.com/airobot/agdroid/releases/download/"

    /** [notes] — раздел CHANGELOG.md, который релиз несёт как описание (markdown); [apk] и [sha256] — файлы релиза. */
    data class Release(val version: String, val page: String, val notes: String = "", val apk: String? = null, val sha256: String? = null)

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
        val assets = (o["assets"] as? JsonArray).orEmpty().mapNotNull { a ->
            val name = ((a as? JsonObject)?.get("name") as? JsonPrimitive)?.content ?: return@mapNotNull null
            val url = (a["browser_download_url"] as? JsonPrimitive)?.content?.takeIf { it.startsWith(ASSETS) } ?: return@mapNotNull null
            name to url
        }.toMap()
        val apk = assets["agdroid-$version.apk"]
        // без суммы ставить нечего сверять: такой релиз — только страница
        val sha = assets["agdroid-$version.apk.sha256"]
        Release(version, page, ((o["body"] as? JsonPrimitive)?.content ?: "").take(NOTES_MAX), apk?.takeIf { sha != null }, sha?.takeIf { apk != null })
    }.getOrNull()

    const val NOTES_MAX = 16000

    /** Версия из CHANGELOG: заголовок `## [X.Y.Z] - дата` и текст до следующего. */
    data class Version(val version: String, val date: String, val notes: String)

    /** Вышедшие версии CHANGELOG по порядку файла (новые сверху); `[Unreleased]` и вступление до первой версии не показываются. */
    fun history(changelog: String): List<Version> {
        val head = Regex("""^## \[([^\]]+)](?:\s*-\s*(.*))?$""")
        val out = mutableListOf<Version>()
        var version: String? = null; var date = ""; val body = StringBuilder()
        fun flush() { version?.takeIf { parts(it) != null }?.let { out += Version(it, date, body.toString().trim()) } }
        changelog.lines().forEach { line ->
            val m = head.find(line.trimEnd())
            if (m != null) { flush(); version = m.groupValues[1]; date = m.groupValues[2].trim(); body.clear() }
            else if (version != null) body.append(line).append('\n')
        }
        flush()
        return out
    }

    /** Сумма из файла `.sha256` (`<hex>  <имя>`, как печатает shasum) совпала с суммой скачанного APK. */
    fun digestMatches(sha256File: String, actualHex: String): Boolean {
        val expected = sha256File.trim().substringBefore(' ').lowercase()
        return Regex("[0-9a-f]{64}").matches(expected) && expected == actualHex.lowercase()
    }

    private val ruBlock = Regex("""<details lang="ru">.*?</summary>(.*?)</details>""", RegexOption.DOT_MATCHES_ALL)

    /**
     * Текст релиза на языке приложения: русский раздел релиз несёт в `<details lang="ru">` (release.yml).
     * Нет русского — английский; английскому русский блок не нужен.
     */
    fun localized(body: String, language: String): String {
        val ru = ruBlock.find(body)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
        return if (language == "ru" && ru != null) ru else ruBlock.replace(body, "")
    }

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
