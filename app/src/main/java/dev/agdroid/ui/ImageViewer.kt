package dev.agdroid.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.FixedScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.agdroid.R

/**
 * Картинка из терминала на весь экран: щипок увеличивает, палец двигает увеличенную, двойное нажатие — на весь экран
 * или обратно. В iPhone-приложении картинок в терминале нет; форма — полноэкранный просмотр Material с крестиком.
 * Claude Code шлёт в терминал превью в несколько сотен точек: растянутое на экран, оно расплывается. Поэтому мелкая
 * картинка открывается в целое число раз крупнее ([ImageScale]) и без сглаживания, а крупная вписывается в экран.
 */
@Composable
fun ImageViewer(image: Bitmap, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val bitmap = remember(image) { image.asImageBitmap() }
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        // нажатие прячет кнопку, чтобы ничто не закрывало картинку; «Назад» закрывает и без неё
        var chrome by remember { mutableStateOf(true) }
        val density = LocalDensity.current.density
        Box(Modifier.fillMaxSize().background(Color.Black).testTag("image-viewer")) {
            var box by remember { mutableStateOf(IntSize.Zero) }
            val fit = ImageScale.fit(image.width, image.height, box.width, box.height)
            val base = ImageScale.base(fit, density)
            // во сколько раз щипок может увеличить: хотя бы до экрана, а мелкую — ещё вчетверо
            val most = maxOf(8f, fit / base)
            Image(bitmap, stringResource(R.string.image_title),
                contentScale = remember(base) { FixedScale(base) },
                // целый масштаб без сглаживания: каждая точка превью — ровный квадрат, без мыла
                filterQuality = if (base >= 1f) FilterQuality.None else FilterQuality.Medium,
                modifier = Modifier.fillMaxSize().onSizeChanged { box = it }
                    .pointerInput(most) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, most)
                            offset = if (scale == 1f) Offset.Zero else clampOffset(offset + pan, scale, size.width, size.height)
                        }
                    }
                    .pointerInput(fit, base) {
                        // мелкая — на весь экран и обратно, крупная — вдвое и обратно
                        val step = if (fit / base > 1.25f) fit / base else 2f
                        detectTapGestures(onTap = { chrome = !chrome }, onDoubleTap = { scale = if (scale > 1f) 1f else step; offset = Offset.Zero })
                    }
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y))
            androidx.compose.animation.AnimatedVisibility(chrome, Modifier.align(Alignment.TopStart),
                enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
                IconButton(onClick = onClose, colors = IconButtonDefaults.iconButtonColors(containerColor = Color.Black.copy(alpha = 0.5f), contentColor = Color.White),
                    modifier = Modifier.safeDrawingPadding().padding(8.dp).testTag("image-close")) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.close))
                }
            }
        }
    }
}

/** Масштаб картинки на экране: точек экрана на точку картинки. */
object ImageScale {
    /** Целиком в экран. */
    fun fit(width: Int, height: Int, boxWidth: Int, boxHeight: Int): Float =
        if (width <= 0 || height <= 0 || boxWidth <= 0 || boxHeight <= 0) 1f else minOf(boxWidth.toFloat() / width, boxHeight.toFloat() / height)

    /**
     * Как открыть: крупная вписывается в экран, мелкая увеличивается в целое число раз — примерно до размера на маке
     * (точка превью на Retina — пол-точки интерфейса, у телефона [density] пикселей на dp) и не больше экрана.
     */
    fun base(fit: Float, density: Float): Float {
        if (fit <= 1f) return fit
        val natural = maxOf(1, kotlin.math.round(density / 2f).toInt())
        return minOf(natural, kotlin.math.floor(fit).toInt()).toFloat()
    }
}

/** Увеличенная картинка сдвигается не дальше своих краёв. */
private fun clampOffset(offset: Offset, scale: Float, width: Int, height: Int): Offset {
    val x = width * (scale - 1) / 2
    val y = height * (scale - 1) / 2
    return Offset(offset.x.coerceIn(-x, x), offset.y.coerceIn(-y, y))
}
