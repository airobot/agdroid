package dev.agdroid.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.agdroid.core.CatalogStatus
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Метка статуса агента (iOS StatusMark.swift): форма и цвет, что задал мак (`agtermctl session status --shape --color`),
 * мигание при `--blink`. Формы — набор agtermCore `StatusShape`; незнакомая рисуется кругом. При отключённых
 * анимациях системы Compose не крутит бесконечный переход, и метка просто горит.
 */
@Composable
fun StatusMark(status: CatalogStatus, modifier: Modifier = Modifier, size: Dp = 10.dp, color: Color = statusColor(status)) {
    val alpha = if (status.blink == true) {
        val t = rememberInfiniteTransition(label = "blink")
        t.animateFloat(1f, 0.2f, infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "blink").value
    } else 1f
    Canvas(modifier.size(size).alpha(alpha).testTag("status-mark:${status.shape ?: "circle"}")) { drawShape(status.shape, color) }
}

private fun DrawScope.drawShape(shape: String?, color: Color) {
    val w = size.width
    val h = size.height
    fun poly(vararg p: Pair<Float, Float>) = drawPath(Path().apply {
        moveTo(p[0].first * w, p[0].second * h); p.drop(1).forEach { lineTo(it.first * w, it.second * h) }; close()
    }, color)
    when (shape) {
        "square" -> drawRoundRect(color, Offset(w * 0.08f, h * 0.08f), size.copy(w * 0.84f, h * 0.84f), CornerRadius(w * 0.15f))
        "triangle" -> poly(0.5f to 0.05f, 0.98f to 0.92f, 0.02f to 0.92f)
        "triangle-down" -> poly(0.02f to 0.08f, 0.98f to 0.08f, 0.5f to 0.95f)
        "play" -> poly(0.12f to 0.02f, 0.95f to 0.5f, 0.12f to 0.98f)
        "diamond" -> poly(0.5f to 0f, 1f to 0.5f, 0.5f to 1f, 0f to 0.5f)
        "capsule" -> drawRoundRect(color, Offset(0f, h * 0.25f), size.copy(w, h * 0.5f), CornerRadius(h * 0.25f))
        "star" -> drawPath(star(w, h, 5, 0.42f), color)
        "seal" -> drawPath(star(w, h, 12, 0.8f), color)
        "bolt" -> poly(0.6f to 0f, 0.15f to 0.58f, 0.47f to 0.58f, 0.38f to 1f, 0.85f to 0.4f, 0.53f to 0.4f)
        "bell" -> {
            drawPath(Path().apply {
                moveTo(w * 0.5f, h * 0.05f)
                cubicTo(w * 0.2f, h * 0.05f, w * 0.2f, h * 0.35f, w * 0.2f, h * 0.55f)
                lineTo(w * 0.05f, h * 0.78f); lineTo(w * 0.95f, h * 0.78f); lineTo(w * 0.8f, h * 0.55f)
                cubicTo(w * 0.8f, h * 0.35f, w * 0.8f, h * 0.05f, w * 0.5f, h * 0.05f); close()
            }, color)
            drawCircle(color, w * 0.12f, Offset(w * 0.5f, h * 0.88f))
        }
        // у iOS checkmark — линия без заливки, её рисуют жирной
        "checkmark" -> drawPath(Path().apply { moveTo(w * 0.1f, h * 0.55f); lineTo(w * 0.4f, h * 0.85f); lineTo(w * 0.92f, h * 0.15f) },
            color, style = Stroke(w * 0.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        else -> drawCircle(color, w * 0.42f)
    }
}

private fun star(w: Float, h: Float, points: Int, inner: Float) = Path().apply {
    val cx = w / 2; val cy = h / 2; val r = w / 2
    for (i in 0 until points * 2) {
        val rr = if (i % 2 == 0) r else r * inner
        val a = -PI / 2 + i * PI / points
        val x = cx + (rr * cos(a)).toFloat(); val y = cy + (rr * sin(a)).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}
