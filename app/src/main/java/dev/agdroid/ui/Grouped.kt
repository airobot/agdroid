package dev.agdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Фон карточки-группы: белый на светлой теме, чуть светлее фона на тёмной и чёрной. */
val groupColor: Color
    @Composable get() = MaterialTheme.colorScheme.let { if (it.background.luminance() > 0.5f) it.surfaceContainerLowest else it.surfaceContainerHigh }

/**
 * Строка карточки-группы, как сгруппированные списки iOS: строки [count] штук идут одной скруглённой
 * карточкой с отступами от краёв, между строками — тонкий разделитель с отступом под значок.
 */
@Composable
fun Modifier.groupedItem(index: Int, count: Int, dividerInset: Dp = 56.dp): Modifier {
    val r = 20.dp
    val top = if (index == 0) r else 0.dp
    val bottom = if (index == count - 1) r else 0.dp
    val line = MaterialTheme.colorScheme.outlineVariant
    return this.padding(horizontal = 16.dp)
        .clip(RoundedCornerShape(top, top, bottom, bottom))
        .background(groupColor)
        .drawBehind {
            if (index > 0) drawLine(line, Offset(dividerInset.toPx(), 0f), Offset(size.width, 0f), strokeWidth = 1.dp.toPx())
        }
}

/** Списки и настройки на широком экране (раскрытый складной, планшет): не шире 720 dp, по центру. */
fun Modifier.readable(): Modifier = this.fillMaxWidth()
    .wrapContentWidth(androidx.compose.ui.Alignment.CenterHorizontally)
    .widthIn(max = 720.dp)

/** Весь экран-список (заголовок, содержимое, плавающая кнопка) на широком экране — колонкой не шире 720 dp по центру. */
fun Modifier.readableScreen(background: Color): Modifier = this.fillMaxSize().background(background)
    .wrapContentWidth(androidx.compose.ui.Alignment.CenterHorizontally)
    .widthIn(max = 720.dp)
