package dev.agdroid.core

import android.content.Context

/**
 * Текст для человека из ядра: строковый ресурс с параметрами (переводится по языку приложения)
 * или готовая строка — то, что прислали мак или сеть. Ядро гоняется в JVM-тестах, поэтому строку
 * разворачивает уже интерфейс ([get]).
 */
data class UiText(val id: Int, val args: List<Any> = emptyList()) {
    /** Для логов и тестов: готовая строка как есть, ресурс — номером с параметрами. */
    override fun toString(): String = if (id == 0) args.firstOrNull()?.toString().orEmpty() else "R#$id$args"

    fun get(c: Context): String = if (id == 0) args.firstOrNull()?.toString().orEmpty()
        else c.getString(id, *args.map { if (it is UiText) it.get(c) else it }.toTypedArray())

    companion object {
        fun raw(s: String) = UiText(0, listOf(s))
        fun of(id: Int, vararg args: Any) = UiText(id, args.toList())
        /** Текст ошибки: свой, если она его знает, иначе message как есть. */
        fun from(e: Throwable): UiText = (e as? HasUiText)?.text ?: raw(e.message ?: e.javaClass.simpleName)
    }
}

/** Ошибка с текстом для человека: интерфейс показывает [text] на языке приложения, а не message. */
interface HasUiText { val text: UiText }
