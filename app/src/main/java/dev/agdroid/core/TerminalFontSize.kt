package dev.agdroid.core

/** Размер шрифта терминала, как iOS `TerminalFontSize`: один на все панели, 8…20, по умолчанию 11, целые значения. */
object TerminalFontSize {
    const val STANDARD = 11f
    const val MIN = 8f
    const val MAX = 20f

    fun clamped(size: Float): Float = Math.round(size).toFloat().coerceIn(MIN, MAX)
}
