package dev.agdroid.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.agdroid.R
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.PaneSides

/** Половины разделённой сессии над терминалом, как сегменты iOS: «Левая | Правая» или «Верхняя | Нижняя». */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PaneSwitcher(session: CatalogSession, shown: String, onSwitch: (String) -> Unit) {
    val labels = PaneSides.labels(session)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("pane-switch")) {
        session.panes.forEachIndexed { i, p ->
            val l = labels[i]
            val side = stringResource(when (l.side) {
                PaneSides.Side.LEFT -> R.string.pane_left; PaneSides.Side.RIGHT -> R.string.pane_right
                PaneSides.Side.TOP -> R.string.pane_top; PaneSides.Side.BOTTOM -> R.string.pane_bottom
            })
            val text = when { l.stopped -> stringResource(R.string.pane_stopped, side); l.asking -> "$side ◆"; else -> side }
            SegmentedButton(
                selected = p.identity == shown,
                onClick = { if (p.identity != shown) onSwitch(p.identity) },
                enabled = !l.stopped && p.endpoint != null,
                shape = SegmentedButtonDefaults.itemShape(i, session.panes.size),
                modifier = Modifier.testTag("pane-switch:$i"),
            ) { Text(text, maxLines = 1) }
        }
    }
}
