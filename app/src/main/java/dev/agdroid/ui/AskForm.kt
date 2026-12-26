package dev.agdroid.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.agdroid.core.AskForm
import dev.agdroid.core.FormDraft

/**
 * Поля формы вопроса `agtermctl ask` и удержанного вопроса из каталога (iOS `AskCard.swift`):
 * поле ввода без автоисправления/автозаглавных или список выбора с постоянно видимой строкой «Другое».
 */
@Composable
fun AskFormFields(
    input: AskForm.Input?,
    choices: AskForm.Choices?,
    draft: FormDraft,
    enabled: Boolean,
    onChange: (FormDraft) -> Unit,
) {
    if (input != null) {
        OutlinedTextField(
            value = draft.text,
            onValueChange = { onChange(draft.withText(it)) },
            enabled = enabled,
            singleLine = !input.multiline,
            minLines = if (input.multiline) 3 else 1,
            maxLines = if (input.multiline) 8 else 1,
            placeholder = input.placeholder?.let { p -> { Text(p) } },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("ask-input"),
        )
    } else if (choices != null) {
        Column(Modifier.padding(top = 8.dp)) {
            choices.items.forEachIndexed { i, c ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = enabled) { onChange(draft.toggle(i)) }
                        .padding(vertical = 4.dp)
                        .testTag("ask-choice:${c.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Mark(c.id in draft.checked, choices.multiple, enabled) { onChange(draft.toggle(i)) }
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(c.label, style = MaterialTheme.typography.bodyLarge)
                        c.subtitle?.takeIf { it.isNotBlank() }?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            choices.other?.let { hint ->
                // отмечает только сам кружок: касание поля ставит курсор и не снимает набранный ответ
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    Box(Modifier.testTag("ask-other-mark")) {
                        Mark(draft.otherSelected, choices.multiple, enabled && draft.otherEnabled) {
                            onChange(draft.toggle(choices.items.size))
                        }
                    }
                    OutlinedTextField(
                        value = draft.text,
                        onValueChange = { onChange(draft.withText(it)) },
                        modifier = Modifier.padding(start = 8.dp).fillMaxWidth().testTag("ask-other"),
                        enabled = enabled,
                        singleLine = true,
                        placeholder = { Text(buttonLabel(hint)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun Mark(checked: Boolean, multiple: Boolean, enabled: Boolean, onClick: () -> Unit) =
    if (multiple) Checkbox(checked, { onClick() }, enabled = enabled)
    else RadioButton(checked, onClick, enabled = enabled)
