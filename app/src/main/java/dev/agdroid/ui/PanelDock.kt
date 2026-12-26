package dev.agdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.agdroid.R
import dev.agdroid.core.Panels
import dev.agdroid.ssh.PageLink
import kotlinx.coroutines.delay

/**
 * Панели окон мака под списком сессий (iOS SidebarPanelDock, #1372), как мак держит панель окна над низом боковой колонки:
 * вкладка на окно, заголовок сворачивает док только на телефоне. Страница грузится, пока док развёрнут и список на
 * экране; поиск прячет док, не закрывая страницу. Меню заголовка — перезагрузка и закрытие панели на маке.
 */
@Composable
fun PanelDock(
    tabs: List<Panels.Tab>,
    shown: Panels.Tab,
    named: Boolean,
    folded: Boolean,
    live: Boolean,
    hidden: Boolean,
    onToggle: () -> Unit,
    onChoose: (String) -> Unit,
    /** `reload` или `close` панели на маке; null — сейчас мак не принимает команд, меню неактивно. */
    onCommand: ((String) -> Unit)?,
    link: (Panels.Tab) -> PageLink,
) {
    val maxHeight = (LocalConfiguration.current.screenHeightDp * Panels.MAX_SHARE).dp
    var title by remember(shown.window, shown.panel.page) { mutableStateOf<String?>(null) }
    Column((if (hidden) Modifier.height(0.dp).clipToBounds() else Modifier)
        .fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).navigationBarsPadding().testTag("panel-dock")) {
        HorizontalDivider()
        if (tabs.size > 1) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp).testTag("panel-tabs")) {
                tabs.forEachIndexed { i, tab ->
                    SegmentedButton(selected = tab.window == shown.window, onClick = { onChoose(tab.window) },
                        shape = SegmentedButtonDefaults.itemShape(i, tabs.size)) { Text(tab.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        Header(if (named) "${shown.name} · ${title ?: shown.panel.title}" else title ?: shown.panel.title, folded, onToggle, onCommand)
        if (!folded) Box(Modifier.fillMaxWidth().height(minOf(shown.panel.height.dp, maxHeight)).testTag("panel-page")) {
            val error = shown.panel.error
            when {
                error != null -> Failure(error)
                !live -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> PanelPage(shown, link, onCommand, interactive = !hidden, onTitle = { title = it })
            }
        }
    }
}

@Composable
private fun Header(title: String, folded: Boolean, onToggle: () -> Unit, onCommand: ((String) -> Unit)?) {
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).clickable(onClick = onToggle).padding(vertical = 12.dp).testTag("panel-title"),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Box {
            IconButton(onClick = { menu = true }, enabled = onCommand != null, modifier = Modifier.testTag("panel-menu")) {
                Icon(Icons.Outlined.MoreVert, stringResource(R.string.panel_actions))
            }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.page_reload)) }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                    onClick = { menu = false; onCommand?.invoke("reload") }, modifier = Modifier.testTag("panel-reload"))
                DropdownMenuItem(text = { Text(stringResource(R.string.panel_close)) }, leadingIcon = { Icon(Icons.Outlined.Close, null) },
                    onClick = { menu = false; onCommand?.invoke("close") }, modifier = Modifier.testTag("panel-close"))
            }
        }
        IconButton(onClick = onToggle, modifier = Modifier.testTag("panel-fold")) {
            Icon(Icons.Outlined.ExpandMore, stringResource(if (folded) R.string.expand else R.string.collapse),
                Modifier.size(20.dp).rotate(if (folded) 180f else 0f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Страница панели: свой захват на каждую страницу панели и каждую попытку; перезагрузка на маке грузит файл заново. */
@Composable
private fun PanelPage(tab: Panels.Tab, makeLink: (Panels.Tab) -> PageLink, onCommand: ((String) -> Unit)?, interactive: Boolean, onTitle: (String?) -> Unit) {
    var attempt by remember(tab.window, tab.panel.page) { mutableIntStateOf(0) }
    val link = remember(tab.window, tab.panel.page, attempt) { makeLink(tab) }
    DisposableEffect(link) { link.start(); onDispose { link.close() } }
    val phase by link.state.collectAsState()
    var refusal by remember(link) { mutableStateOf<String?>(null) }
    LaunchedEffect(refusal) { if (refusal != null) { delay(Panels.REFUSAL_MS); refusal = null } }
    val ctx = LocalContext.current
    Box(Modifier.fillMaxSize()) {
        val page = when (val p = phase) {
            is PageLink.Phase.Live -> p.page
            is PageLink.Phase.Reconnecting -> p.page
            else -> null
        }
        when (val p = phase) {
            is PageLink.Phase.Failed -> Failure(p.reason.get(ctx), retry = { attempt++ })
            PageLink.Phase.Gone -> Failure(stringResource(R.string.panel_gone))
            else -> if (page == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        // новый захват (обрыв канала) грузит страницу заново: мак мог перезагрузить панель, пока канала не было
        if (page != null) key(tab.panel.reload, page.token) {
            PageWeb(page, link::fetch, showNavigation = false, bridge = link::bridge, onRefused = { if (it in Panels.phoneRefusals) refusal = it },
                refusesText = true, takesBack = false, interactive = interactive, onClose = { onCommand?.invoke("close") }, onLoad = { load, _ -> if (load.title != null) onTitle(load.title) })
        }
        refusal?.let { why ->
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .clickable { refusal = null }.testTag("panel-refusal")) {
                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.WarningAmber, null, Modifier.size(18.dp))
                    Text(why, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun Failure(message: String, retry: (() -> Unit)? = null) =
    Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (retry != null) TextButton(onClick = retry) { Text(stringResource(R.string.retry)) }
    }
