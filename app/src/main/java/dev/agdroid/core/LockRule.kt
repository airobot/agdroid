package dev.agdroid.core

/**
 * Когда закрывать приложение замком (настройка «Вход по отпечатку», только Android: на iPhone такой нет).
 * Открытие приложения заново — всегда, даже если процесс жив; возврат — если оно пробыло в фоне не меньше [AWAY_MS]: короткий уход (окно PIN,
 * выбор файла, взгляд на другое приложение) замок не ставит, иначе PIN из самого замка закрывал бы его снова.
 */
object LockRule {
    const val AWAY_MS = 60_000L

    /** [leftAt] — когда приложение ушло в фон в этом процессе; null — оно запускается. */
    fun locks(enabled: Boolean, leftAt: Long?, now: Long): Boolean = enabled && (leftAt == null || now - leftAt >= AWAY_MS)
}
