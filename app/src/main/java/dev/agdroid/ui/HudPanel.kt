package dev.agdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agdroid.core.Hud
import dev.agdroid.core.HudLayout
import dev.agdroid.core.HudMarkdown
import dev.agdroid.core.HudPosition
import dev.agdroid.core.HudSpinner
import dev.agdroid.ssh.PresentStream
import kotlinx.coroutines.delay

/**
 * HUD мака над терминалом, как iPhone (`ios/App/Views/HudPanel.swift`, место — `PaneView.swift`): ширина и строки —
 * как у панели мака в терминале этого размера, над страницами, но не на клавишах; касания проходят в терминал.
 */
@Composable
fun HudOverlay(stream: PresentStream, background: Color, foreground: Color) {
    val hud = stream.hud.collectAsState().value ?: return
    // мак снимает панель по своему таймеру; здесь — остаток его времени, а не заданное заново
    LaunchedEffect(hud) { hud.remaining?.let { delay((it * 1000).toLong()); stream.expireHud(hud) } }
    HudPanel(hud, background, foreground, storedFontSize(LocalContext.current))
}

@Composable
fun HudPanel(hud: Hud, terminalBackground: Color, terminalForeground: Color, fontSp: Float) {
    val spec = hud.spec
    val style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = (spec.fontSize?.toFloat() ?: fontSp).sp)
    val measurer = rememberTextMeasurer()
    val cell = remember(style) { measurer.measure("M", style).size }
    val background = hexColor(spec.backgroundColor) ?: terminalBackground
    val foreground = hexColor(spec.textColor) ?: terminalForeground
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().testTag("pane-hud")) {
        val paneW = constraints.maxWidth.toDouble()
        val paneH = constraints.maxHeight.toDouble()
        val layout = remember(spec, cell, paneW, paneH) {
            HudLayout.nativeLayout(spec, cell.width.toDouble(), cell.height.toDouble(), paneW, paneH)
        }
        val margin = if (spec.sticky) 0f else HudPosition.EDGE_MARGIN_PERCENT / 100f
        val horizontal = if (spec.position.horizontal == HudPosition.Band.MIDDLE) 0.dp else with(density) { (paneW * margin).toFloat().toDp() }
        val vertical = if (spec.position.vertical == HudPosition.Band.MIDDLE) 0.dp else with(density) { (paneH * margin).toFloat().toDp() }
        val gutter = if (spec.spinner == null) 0 else cell.width * 2
        // мак считает эмодзи и широкие символы за клетку, а рисуются они шире: ширина — по настоящему тексту,
        // в пределах, что мак отводит панели (80% терминала, у sticky у края — весь)
        val most = paneW * (if (spec.sticky && spec.position != HudPosition.CENTER) 100 else HudLayout.MAX_SIZE_PERCENT) / 100
        val padding = cell.width * HudLayout.HORIZONTAL_PADDING * 2
        val maxText = (most - padding - gutter).coerceAtLeast(0.0)
        val inner = remember(layout, style, foreground, maxText, gutter) {
            val drawn = layout.rows.maxOfOrNull { measurer.measure(text(it, foreground), style).size.width } ?: 0
            maxOf(cell.width * layout.textColumns, drawn).toDouble().coerceAtMost(maxText) + gutter
        }
        val outer = maxOf(paneW * layout.widthPercent / 100, inner + padding).coerceAtMost(maxOf(most, inner + padding))
        val corner = if (spec.frame) 8.dp else 0.dp
        val shape = RoundedCornerShape(corner)
        val leading = spec.markdown || spec.alignLeading
        Box(Modifier.fillMaxSize().padding(horizontal = horizontal, vertical = vertical), contentAlignment = alignment(spec.position)) {
            Column(
                Modifier.width(with(density) { outer.toFloat().toDp() })
                    .background(background, shape)
                    .then(if (spec.frame) Modifier.border(1.dp, Color.White.copy(alpha = 0.30f), shape) else Modifier)
                    .padding(
                        horizontal = with(density) { (cell.width * HudLayout.HORIZONTAL_PADDING).toDp() },
                        vertical = if (spec.frame) with(density) { cell.height.toDp() } else 0.dp,
                    )
                    .semantics { contentDescription = (listOf(spec.message) + listOfNotNull(spec.detail)).joinToString("\n") },
                horizontalAlignment = if (spec.alignLeading) Alignment.Start else Alignment.CenterHorizontally,
            ) {
                // как HudPanelContent: простой текст — по центру; markdown и alignLeading — от левого края (с отступом под спиннер)
                Column(
                    horizontalAlignment = if (leading) Alignment.Start else Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Top,
                ) {
                    layout.rows.forEachIndexed { index, row ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val spinner = spec.spinner
                            if (index == 0 && spinner != null) Spinner(spinner, style, foreground, with(density) { gutter.toDp() })
                            else if (leading && gutter > 0) Box(Modifier.width(with(density) { gutter.toDp() }))
                            Text(text(row, foreground), style = style, color = foreground, maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Spinner(spinner: HudSpinner, style: TextStyle, color: Color, width: androidx.compose.ui.unit.Dp) {
    var frame by remember(spinner) { mutableIntStateOf(0) }
    LaunchedEffect(spinner) { while (true) { delay(spinner.intervalMs); frame = (frame + 1) % spinner.frames.size } }
    Text(spinner.frames[frame], style = style, color = color, modifier = Modifier.width(width), maxLines = 1)
}

private fun alignment(position: HudPosition) = when (position) {
    HudPosition.TOP_LEFT -> Alignment.TopStart
    HudPosition.TOP_CENTER -> Alignment.TopCenter
    HudPosition.TOP_RIGHT -> Alignment.TopEnd
    HudPosition.CENTER_LEFT -> Alignment.CenterStart
    HudPosition.CENTER -> Alignment.Center
    HudPosition.CENTER_RIGHT -> Alignment.CenterEnd
    HudPosition.BOTTOM_LEFT -> Alignment.BottomStart
    HudPosition.BOTTOM_CENTER -> Alignment.BottomCenter
    HudPosition.BOTTOM_RIGHT -> Alignment.BottomEnd
}

private fun text(row: List<HudMarkdown.Run>, foreground: Color): AnnotatedString = buildAnnotatedString {
    for (run in row) {
        val s = run.style
        val decoration = listOfNotNull(
            TextDecoration.LineThrough.takeIf { s and HudMarkdown.STRIKETHROUGH != 0 },
            TextDecoration.Underline.takeIf { s and HudMarkdown.UNDERLINE != 0 },
        )
        pushStyle(SpanStyle(
            fontWeight = if (s and HudMarkdown.BOLD != 0) FontWeight.Bold else null,
            fontStyle = if (s and HudMarkdown.ITALIC != 0) FontStyle.Italic else null,
            textDecoration = if (decoration.isEmpty()) null else TextDecoration.combine(decoration),
            color = if (s and HudMarkdown.DIM != 0) foreground.copy(alpha = 0.6f) else Color.Unspecified,
        ))
        append(run.text)
        pop()
    }
}

/** Цвет мака: `#rrggbb` или без `#`, как его принимает хост. */
internal fun hexColor(raw: String?): Color? {
    val hex = raw?.removePrefix("#") ?: return null
    if (hex.length != 6) return null
    return hex.toLongOrNull(16)?.let { Color(0xFF000000 or it) }
}
