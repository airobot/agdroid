package dev.agdroid.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dev.agdroid.R
import dev.agdroid.core.HudMarkdown

/**
 * Текст Claude перед вопросом (iOS QuestionExcerpt.swift): свёрнут до [COLLAPSED_LINES] строк с «ещё», чтобы вопрос
 * под ним оставался на виду; строчная разметка, ссылки без перехода.
 */
@Composable
fun QuestionExcerpt(text: String) {
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    var clipped by remember(text) { mutableStateOf(false) }
    val rendered = remember(text) { rendered(text) }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Text(stringResource(R.string.claude_said).uppercase(), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        SelectionContainer {
            Text(rendered, style = MaterialTheme.typography.bodyMedium, maxLines = if (expanded) Int.MAX_VALUE else COLLAPSED_LINES,
                onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow }, modifier = Modifier.testTag("question-excerpt"))
        }
        if (expanded || clipped) TextButton(onClick = { expanded = !expanded },
            modifier = Modifier.align(Alignment.End).testTag("question-excerpt-more")) {
            Text(stringResource(if (expanded) R.string.excerpt_less else R.string.excerpt_more))
        }
    }
}

const val COLLAPSED_LINES = 5

private fun rendered(text: String): AnnotatedString = buildAnnotatedString {
    HudMarkdown.inlineLines(text).forEachIndexed { n, line ->
        if (n > 0) append('\n')
        for (run in line) {
            val s = run.style
            pushStyle(SpanStyle(
                fontWeight = if (s and HudMarkdown.BOLD != 0) FontWeight.Bold else null,
                fontStyle = if (s and HudMarkdown.ITALIC != 0) FontStyle.Italic else null,
                fontFamily = if (s and HudMarkdown.CODE != 0) FontFamily.Monospace else null,
                textDecoration = if (s and HudMarkdown.STRIKETHROUGH != 0) TextDecoration.LineThrough else null,
            ))
            append(run.text)
            pop()
        }
    }
}
