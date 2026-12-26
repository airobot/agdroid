package dev.agdroid.core

/** Правила PDF-страницы, как в agterm `PdfPage.swift`: 64 MiB и заголовок `%PDF-` с нулевого байта. */
object PdfPage {
    const val MAX_BYTES = 64 * 1024 * 1024
    const val MIME_TYPE = "application/pdf"
    private val SIGNATURE = byteArrayOf('%'.code.toByte(), 'P'.code.toByte(), 'D'.code.toByte(), 'F'.code.toByte(), '-'.code.toByte())

    sealed interface Check {
        data object Ok : Check
        data object TooLarge : Check
        data object NotPdf : Check
    }

    class Invalid(val reason: Check) : IllegalArgumentException(reason.toString())

    fun isPdf(bytes: ByteArray): Boolean {
        if (bytes.size < SIGNATURE.size) return false
        for (i in SIGNATURE.indices) {
            if (bytes[i] != SIGNATURE[i]) return false
        }
        return true
    }

    fun check(bytes: ByteArray, maxBytes: Int = MAX_BYTES): Check = when {
        bytes.size > maxBytes -> Check.TooLarge
        !isPdf(bytes) -> Check.NotPdf
        else -> Check.Ok
    }

    fun requireValid(bytes: ByteArray, maxBytes: Int = MAX_BYTES) {
        val result = check(bytes, maxBytes)
        if (result != Check.Ok) throw Invalid(result)
    }

    /**
     * Допустимый диапазон `translationY` для `TransformOrigin.Center` при масштабе [scale].
     * Короткая страница, которая помещается по высоте после масштаба, не уходит за экран;
     * страница выше экрана ограничивается своими краями, не открывая пустоту.
     */
    fun verticalTranslationBounds(
        viewportHeight: Float,
        contentTop: Float,
        contentBottom: Float,
        scale: Float,
    ): ClosedFloatingPointRange<Float> {
        if (scale <= 1f || viewportHeight <= 0f) return 0f..0f
        val half = viewportHeight / 2f
        val topAtZero = (half - contentTop) * scale - half
        val bottomAtBottom = half - (contentBottom - half) * scale
        return minOf(topAtZero, bottomAtBottom)..maxOf(topAtZero, bottomAtBottom)
    }
}
