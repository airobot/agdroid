package dev.agdroid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.agdroid.R
import dev.agdroid.core.CatalogQuestion
import dev.agdroid.core.PresentationAsk
import dev.agdroid.core.isQuestionExpired
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import kotlin.math.ceil

/** Ресурс подписи известной кнопки хоста; незнакомая (null) показывается как есть. */
fun buttonLabelRes(label: String): Int? = when (label) {
    "In Claude" -> R.string.btn_in_claude
    "Send" -> R.string.btn_send
    "Next" -> R.string.btn_next
    "Other" -> R.string.btn_other
    "OK" -> R.string.btn_ok
    "Cancel" -> R.string.btn_cancel
    else -> null
}

/** Подпись кнопки хоста на языке приложения. */
@Composable
fun buttonLabel(label: String): String = buttonLabelRes(label)?.let { stringResource(it) } ?: label

/** «Claude Code · 1 of 2» → по шаблону языка ([of] — «%1$s из %2$s»). */
fun stepLabel(message: String, of: String): String =
    message.replace(Regex("(\\d+) of (\\d+)")) { m -> of.format(m.groupValues[1], m.groupValues[2]) }

/** Остаток до срока вопроса: «59:58», «1:02:03»; null — срока нет. */
fun countdown(expires: Double?, nowMs: Long): String? {
    expires ?: return null
    val left = ceil((expires * 1000.0 - nowMs) / 1000.0).toLong().coerceAtLeast(0)
    val h = left / 3600; val m = left % 3600 / 60; val s = left % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * Карточка удержанного вопроса (docs/protocol/02 §3.3; iOS `QuestionSheet.swift` + `AskCard.swift`).
 * Общая форма (`FormDraft` + `AskFormFields`), срок по `CatalogQuestion.expires` и кнопки хоста в `FlowRow`.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun QuestionCard(
    session: String,
    question: CatalogQuestion,
    busy: Boolean,
    note: String?,
    onAnswer: (button: String, answer: JsonObject) -> Unit,
    onOpenSession: () -> Unit,
    onDismiss: () -> Unit,
    clock: () -> Long = System::currentTimeMillis,
) {
    val ask = remember(question.ask) { PresentationAsk.of(question.ask) }
    if (ask == null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.question_in, dev.agdroid.core.TextSymbols.plain(session))) },
            text = { Text(stringResource(R.string.question_cannot_show)) },
            confirmButton = { TextButton(onClick = onOpenSession) { Text(stringResource(R.string.open_session)) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        )
        return
    }
    var draft by remember(ask.id, ask.offer) { mutableStateOf(ask.draft()) }
    var now by remember(ask.id, question.expires) { mutableLongStateOf(clock()) }
    LaunchedEffect(ask.id, question.expires) {
        val exp = question.expires ?: return@LaunchedEffect
        val deadlineMs = (exp * 1000.0).toLong()
        while (true) {
            now = clock()
            if (isQuestionExpired(exp, now)) break
            delay(minOf(1000L, (deadlineMs - now).coerceAtLeast(1L)))
        }
    }
    val expired = isQuestionExpired(question.expires, now)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("question"),
    ) {
        Column(
            Modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val of = stringResource(R.string.step_of)
                val left = countdown(question.expires, now)?.let { stringResource(R.string.time_left, it) }
                val head = listOfNotNull(dev.agdroid.core.TextSymbols.plain(session), ask.message?.let { stepLabel(it, of) }, left)
                Text(
                    head.joinToString(" · "),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onOpenSession) { Text(stringResource(R.string.open_session)) }
            }
            question.context?.takeIf { it.isNotBlank() }?.let {
                QuestionExcerpt(it)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
            }
            Text(ask.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 4.dp))
            AskFormFields(ask.formInput, ask.formChoices, draft, enabled = !busy && !expired) { draft = it }
            val status = note ?: when {
                busy -> stringResource(R.string.sending)
                expired -> stringResource(R.string.answer_ended)
                else -> null
            }
            status?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(top = 6.dp).testTag("question-note"),
                )
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ask.buttons.forEach { b ->
                    val enabled = !busy && ask.answer(b.id, draft, question.expires, now) != null
                    val destructive = b.id == ask.destructiveID
                    val m = Modifier.testTag("ask:${b.id}")
                    val send = {
                        val current = clock()
                        now = current
                        ask.answer(b.id, draft, question.expires, current)?.let { onAnswer(b.id, it) }
                        Unit
                    }
                    if (b.id == ask.defaultID) {
                        Button(
                            onClick = send,
                            modifier = m,
                            enabled = enabled,
                            colors = if (destructive) ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ) else ButtonDefaults.buttonColors(),
                        ) { Text(buttonLabel(b.label)) }
                    } else {
                        OutlinedButton(
                            onClick = send,
                            modifier = m,
                            enabled = enabled,
                            colors = if (destructive) ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ) else ButtonDefaults.outlinedButtonColors(),
                            border = if (destructive && enabled) BorderStroke(1.dp, MaterialTheme.colorScheme.error)
                            else ButtonDefaults.outlinedButtonBorder(enabled),
                        ) { Text(buttonLabel(b.label)) }
                    }
                }
            }
        }
    }
}
