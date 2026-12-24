package dev.agdroid.ui

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.agdroid.core.CatalogInfo
import dev.agdroid.core.SessionInfo

/**
 * Строка info сессии под строкой контекста (iOS Views/InfoLine.swift): начертания и цвета мака, цветные эмодзи
 * мельче и по центру строки, как в боковой панели мака. Строку, которую нельзя разобрать, не показываем.
 */
@Composable
fun InfoLine(info: CatalogInfo, alpha: Float, modifier: Modifier = Modifier) {
    val spans = SessionInfo.spans(info) ?: return
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    val text = buildAnnotatedString {
        for (span in spans) for ((piece, emoji) in emojiRuns(span.text)) {
            val color = span.color?.let(::tintColor)?.let { if (span.dim) it.copy(alpha = 0.55f) else it }
                ?: if (span.dim) secondary.copy(alpha = 0.6f) else secondary
            withStyle(SpanStyle(
                color = color.copy(alpha = color.alpha * alpha),
                fontWeight = if (span.bold) FontWeight.SemiBold else null,
                fontStyle = if (span.italic) FontStyle.Italic else null,
                fontFamily = if (span.code) FontFamily.Monospace else null,
                // полноразмерный эмодзи выглядит крупным и сидит низко (`SidebarInfoCellView` мака)
                fontSize = if (emoji) 0.7.em else androidx.compose.ui.unit.TextUnit.Unspecified,
                baselineShift = if (emoji) BaselineShift(0.12f) else null,
            )) { append(piece) }
        }
    }
    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, modifier = modifier)
}

/** Куски цветных эмодзи и остального текста (`SessionInfoSpan.emojiRuns`): текстовый по умолчанию эмодзи — только с VS16. */
internal fun emojiRuns(text: String): List<Pair<String, Boolean>> {
    val runs = mutableListOf<Pair<StringBuilder, Boolean>>()
    val graphemes = java.text.BreakIterator.getCharacterInstance()
    graphemes.setText(text)
    var start = graphemes.first()
    var end = graphemes.next()
    while (end != java.text.BreakIterator.DONE) {
        val g = text.substring(start, end)
        val first = g.codePointAt(0)
        val emoji = '\uFE0E' !in g && UCharacter.hasBinaryProperty(first, UProperty.EMOJI) &&
            (UCharacter.hasBinaryProperty(first, UProperty.EMOJI_PRESENTATION) || '\uFE0F' in g)
        val last = runs.lastOrNull()
        if (last != null && last.second == emoji) last.first.append(g) else runs += StringBuilder(g) to emoji
        start = end; end = graphemes.next()
    }
    return runs.map { it.first.toString() to it.second }
}
