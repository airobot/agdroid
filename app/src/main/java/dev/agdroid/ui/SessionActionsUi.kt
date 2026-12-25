package dev.agdroid.ui

import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.GppBad
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import dev.agdroid.R
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.CatalogSnapshot
import dev.agdroid.core.MacFeed
import dev.agdroid.core.SessionAction
import dev.agdroid.core.UiText

/**
 * Действия долгого нажатия (iOS SessionsView `RowAction`): у усыплённой — «Разбудить», «Усыпить на», «Режим
 * пробуждения», у живой — остальные; SNOOZE и WAKE_MODE раскрывают подменю.
 */
enum class RowAction { UNSNOOZE, SNOOZE, WAKE_MODE, RENAME, DUPLICATE, COMPANION, FLAG, CLOSE }

/** Сессия к закрытию с компаньонами, которых мак сейчас перечисляет под ней: этот набор и ждёт закрытие. */
data class Closing(val id: String, val name: String, val window: String, val catalog: String, val companions: List<CatalogSession>)

fun closing(windows: List<Pair<MacFeed.Window, CatalogSnapshot>>, id: String, window: String): Closing? {
    val snapshot = windows.firstOrNull { it.first.id == window }?.second ?: return null
    if (snapshot.catalogID.isEmpty()) return null
    val session = snapshot.workspaces.flatMap { it.sessions }.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: return null
    return Closing(session.id, session.name, window, snapshot.catalogID, SessionAction.companions(snapshot, session.id))
}

/**
 * Новая сессия: папка из каталога окна или новая по имени (iOS `NewSessionSheet`). Окно выбирается, только когда их
 * несколько; новая папка уходит в выбранное окно. Без окон — почему их нет ([refused] — мак отказал), загрузка — только
 * пока каталог в пути (iOS #1429).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewSessionSheet(windows: List<Pair<MacFeed.Window, CatalogSnapshot>>, refused: List<Pair<MacFeed.Window, UiText>>, loading: Boolean,
                    onPick: (SessionAction, String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf(windows.firstOrNull()?.first?.id) }
    val destination = windows.firstOrNull { it.first.id == picked }?.first?.id ?: windows.firstOrNull()?.first?.id
    val trimmed = name.trim()
    val createNamed = { if (trimmed.isNotEmpty() && destination != null) onPick(SessionAction.NewWorkspace(trimmed), destination) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().testTag("new-session")) {
            item { Text(stringResource(R.string.new_session), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp)) }
            if (windows.isEmpty() && !loading) item {
                val context = androidx.compose.ui.platform.LocalContext.current
                Column(Modifier.padding(24.dp).testTag("new-session-unavailable"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (refused.isEmpty()) Text(stringResource(R.string.new_session_no_windows), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    refused.forEach { (window, reason) ->
                        val text = reason.get(context)
                        Text(if (refused.size > 1) "${window.name}: $text" else text, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            else if (windows.isEmpty()) item {
                Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(20.dp)); Text(stringResource(R.string.new_session_loading))
                }
            }
            for ((window, snapshot) in windows) {
                if (windows.size > 1) item { SheetTitle(window.name) }
                val ordered = snapshot.workspaces.sortedBy { if (it.root == true) 0 else 1 }
                items(ordered, key = { "${window.id}:${it.id}" }) { w ->
                    val tint = tintColor(w.tint)
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = { Icon(if (w.root == true) Icons.Outlined.Terminal else Icons.Outlined.GridView, null, tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant) },
                        headlineContent = { Text(if (w.root == true) stringResource(R.string.workspace_root) else w.name, color = tint ?: MaterialTheme.colorScheme.onSurface) },
                        modifier = Modifier.clickable { onPick(SessionAction.New(w.id), window.id) }.testTag("new-session-workspace:${w.name}"),
                    )
                }
            }
            item { SheetTitle(stringResource(R.string.new_session_workspace)) }
            if (windows.size > 1) item {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    windows.forEach { (w, _) -> FilterChip(selected = destination == w.id, onClick = { picked = w.id }, label = { Text(w.name) }) }
                }
            }
            item {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.workspace_name)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { createNamed() }),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).testTag("new-session-workspace-name"))
            }
            item {
                TextButton(onClick = createNamed, enabled = trimmed.isNotEmpty() && destination != null,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).testTag("new-session-create")) {
                    Text(stringResource(R.string.new_session_create))
                }
            }
        }
    }
}

@Composable
private fun SheetTitle(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 24.dp, top = 16.dp, bottom = 4.dp))
}

@Composable
fun RenameDialog(current: String, onRename: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(TextFieldValue(current, TextRange(current.length))) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.session_rename_title, current)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.session_name)) },
                    trailingIcon = { ClearButton(name.text) { name = TextFieldValue("") } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onRename(name.text.trim()) }),
                    modifier = Modifier.focusOnShow().testTag("rename-field"))
                Text(stringResource(R.string.session_rename_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = { TextButton(onClick = { onRename(name.text.trim()) }, modifier = Modifier.testTag("rename-do")) { Text(stringResource(R.string.session_rename_do)) } },
    )
}

@Composable
fun CloseDialog(group: Closing, host: String, onClose: () -> Unit, onDismiss: () -> Unit) {
    val text = stringResource(R.string.session_close_text, host) +
        if (group.companions.isEmpty()) "" else " " + stringResource(R.string.session_close_companions, group.companions.joinToString(", ") { it.name })
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.session_close_title, group.name, host)) },
        text = { Text(text) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(onClick = onClose, modifier = Modifier.testTag("close-do")) {
                Text(stringResource(R.string.session_terminate), color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

/** Пока мак выполняет действие: список не трогаем, повторно не шлём. */
@Composable
fun WorkingDialog(label: String) {
    AlertDialog(
        onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        confirmButton = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.testTag("working")) {
                CircularProgressIndicator(Modifier.size(24.dp)); Text(label)
            }
        },
    )
}

@Composable
fun OutcomeDialog(host: String, text: String, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(host) }, text = { Text(text) },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("outcome-ok")) { Text(stringResource(R.string.ok)) } },
    )
}

/** Свои команды мака (iOS `CustomCommandsSheet`): null — ещё загружаются. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomCommandsSheet(host: String, names: List<String>?, failure: String?, onRun: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp).testTag("custom-commands")) {
            Text(stringResource(R.string.custom_commands), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
            when {
                failure != null -> Text(failure, Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                names == null -> CircularProgressIndicator(Modifier.padding(24.dp).size(24.dp))
                names.isEmpty() -> Text(stringResource(R.string.custom_commands_none, host), Modifier.padding(horizontal = 24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> names.forEach { n ->
                    ListItem(headlineContent = { Text(n) }, colors = ListItemDefaults.colors(containerColor = Color.Transparent), modifier = Modifier.clickable { onRun(n) }.testTag("custom-command:$n"))
                }
            }
        }
    }
}

@Composable
fun HostNameDialog(current: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(TextFieldValue(current, TextRange(current.length))) }
    val trimmed = name.text.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.host_rename_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.session_name)) },
                    trailingIcon = { ClearButton(name.text) { name = TextFieldValue("") } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { onSave(trimmed) }),
                    modifier = Modifier.focusOnShow().testTag("host-name-field"))
                Text(stringResource(R.string.session_rename_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = { TextButton(onClick = { onSave(trimmed) }, modifier = Modifier.testTag("host-name-save")) { Text(stringResource(R.string.save)) } },
    )
}

/**
 * Поле окна в фокусе с первого кадра, курсор в конце имени. Выделять имя нельзя: клавиатура Яндекса не видит
 * выделение, поставленное до её подключения, и вставляет текст в начало. Стереть целиком — кнопкой ✕.
 */
@Composable
private fun Modifier.focusOnShow(): Modifier {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    return focusRequester(focus)
}

@Composable
private fun ClearButton(text: String, onClear: () -> Unit) {
    if (text.isNotEmpty()) androidx.compose.material3.IconButton(onClick = onClear, modifier = Modifier.testTag("field-clear")) {
        Icon(androidx.compose.material.icons.Icons.Filled.Clear, stringResource(R.string.clear))
    }
}

/**
 * Хост показал не тот ключ, что закреплён при сопряжении (iOS HostKeyMismatchView.swift): подключиться всё равно
 * нельзя, только удалить хост и сопрячь заново. Отпечатки можно выделить, чтобы сверить с маком.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun HostKeyMismatchScreen(name: String, paired: String, presented: String, onBack: () -> Unit, onRemove: () -> Unit) {
    androidx.compose.material3.Scaffold(topBar = {
        androidx.compose.material3.TopAppBar(title = { Text(name) }, navigationIcon = {
            androidx.compose.material3.IconButton(onClick = onBack) {
                androidx.compose.material3.Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
        })
    }) { inner ->
        androidx.compose.foundation.layout.Column(Modifier.padding(inner).padding(16.dp).testTag("key-mismatch"),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.Icon(Icons.Filled.GppBad, null, tint = MaterialTheme.colorScheme.error)
                androidx.compose.foundation.layout.Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.key_changed_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
            }
            Text(stringResource(R.string.key_changed_body, name), style = MaterialTheme.typography.bodyMedium)
            androidx.compose.foundation.text.selection.SelectionContainer {
                androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.key_paired), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(paired, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    androidx.compose.foundation.layout.Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.key_presented), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(presented, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.testTag("mismatch-presented"))
                }
            }
            androidx.compose.material3.Button(onClick = onRemove, modifier = Modifier.testTag("mismatch-remove"),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError)) { Text(stringResource(R.string.forget)) }
        }
    }
}

/** Отпечаток закреплённого ключа (`"<type> <base64>"`) в том же виде, что у предъявленного. */
fun pairedFingerprint(openSshKey: String): String =
    openSshKey.split(' ').getOrNull(1)?.let { runCatching { dev.agdroid.core.Remote.fingerprint(java.util.Base64.getDecoder().decode(it)) }.getOrNull() }
        ?: openSshKey
