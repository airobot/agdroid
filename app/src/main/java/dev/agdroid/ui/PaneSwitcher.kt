package dev.agdroid.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.agdroid.R
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.PaneSides

/**
 * Половины разделённой сессии над терминалом, как сегменты iOS: «Левая | Правая» или «Верхняя | Нижняя». Карандаш —
 * у половины ждёт черновик [drafted]; остановленная половина с черновиком нажимается и предлагает его скопировать:
 * сам черновик остаётся до её запуска (iOS #1332).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaneSwitcher(session: CatalogSession, shown: String, drafted: Set<String> = emptySet(), drafts: dev.agdroid.core.ComposeDrafts? = null,
                 onSwitch: (String) -> Unit) {
    val labels = PaneSides.labels(session)
    var stopped by remember { mutableStateOf<String?>(null) }
    stopped?.let { id ->
        val clipboard = LocalClipboardManager.current
        AlertDialog(onDismissRequest = { stopped = null }, title = { Text(stringResource(R.string.split_side_stopped)) },
            text = { Text(stringResource(R.string.split_side_stopped_draft)) },
            dismissButton = { TextButton(onClick = { stopped = null }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(drafts?.text(id).orEmpty())); stopped = null },
                modifier = Modifier.testTag("stopped-copy")) { Text(stringResource(R.string.copy_draft)) } })
    }
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("pane-switch")) {
        session.panes.forEachIndexed { i, p ->
            val l = labels[i]
            val side = sideName(l.side)
            val draft = p.identity in drafted && p.identity != shown
            val base = when { l.stopped -> stringResource(R.string.pane_stopped, side); l.asking -> "$side ◆"; else -> side }
            val text = if (draft) "$base ✎" else base
            val stoppedDraft = l.stopped && draft
            SegmentedButton(
                selected = p.identity == shown,
                onClick = { if (stoppedDraft) stopped = p.identity else if (p.identity != shown) onSwitch(p.identity) },
                enabled = stoppedDraft || (!l.stopped && p.endpoint != null),
                shape = SegmentedButtonDefaults.itemShape(i, session.panes.size),
                modifier = Modifier.testTag("pane-switch:$i"),
            ) { Text(text, maxLines = 1) }
        }
    }
}

@Composable
private fun sideName(side: PaneSides.Side) = stringResource(when (side) {
    PaneSides.Side.LEFT -> R.string.pane_left; PaneSides.Side.RIGHT -> R.string.pane_right
    PaneSides.Side.TOP -> R.string.pane_top; PaneSides.Side.BOTTOM -> R.string.pane_bottom
})

/** Имя показанной половины для подзаголовка, с ◆, если вопрос агента — в ней. */
@Composable
fun shownSideLabel(session: CatalogSession, shown: String): String? {
    val i = session.panes.indexOfFirst { it.identity == shown }.takeIf { it >= 0 } ?: return null
    val l = PaneSides.labels(session)[i]
    return sideName(l.side) + if (l.asking) " ◆" else ""
}
