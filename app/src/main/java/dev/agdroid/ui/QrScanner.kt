package dev.agdroid.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.agdroid.R
import dev.agdroid.core.QrDecode
import java.util.concurrent.Executors

/** Что сейчас с камерой: есть доступ, можно спросить, отказано насовсем (только через настройки), камеры нет. */
enum class CameraAccess { GRANTED, ASK, DENIED_FOREVER, NO_CAMERA }

/** Разрешение уже спрашивали и отказали, а система больше диалог не покажет — остаются настройки приложения. */
fun cameraAccess(hasCamera: Boolean, granted: Boolean, askedBefore: Boolean, rationale: Boolean): CameraAccess = when {
    !hasCamera -> CameraAccess.NO_CAMERA
    granted -> CameraAccess.GRANTED
    askedBefore && !rationale -> CameraAccess.DENIED_FOREVER
    else -> CameraAccess.ASK
}

private tailrec fun Context.activity(): Activity? = this as? Activity ?: (this as? ContextWrapper)?.baseContext?.activity()

/**
 * Сканер QR-кода сопряжения: камера (CameraX) и распознавание (ZXing), без Google Play services.
 * Отдаёт только код agterm (`agterm://…`); чужой QR — подсказка, сканирование идёт дальше.
 */
@Composable
fun QrScanner(onCode: (String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val hasCamera = remember { ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var askedBefore by rememberSaveable { mutableStateOf(false) }
    fun check() = cameraAccess(hasCamera,
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED, askedBefore,
        ctx.activity()?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true)
    var access by remember { mutableStateOf(check()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { askedBefore = true; access = check() }
    // из настроек приложения возвращаются в тот же экран: доступ мог появиться
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) access = check() }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }
    // первое открытие сразу спрашивает систему; объяснение остаётся под диалогом
    LaunchedEffect(Unit) { if (access == CameraAccess.ASK && !askedBefore) ask.launch(Manifest.permission.CAMERA) }

    Surface(Modifier.fillMaxWidth().widthIn(max = 480.dp).testTag("qr-scanner"), shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Box {
            when (access) {
                CameraAccess.GRANTED -> CameraPreview(onCode)
                else -> Column(Modifier.padding(20.dp).padding(end = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(when (access) {
                        CameraAccess.NO_CAMERA -> R.string.camera_none
                        CameraAccess.DENIED_FOREVER -> R.string.camera_denied
                        else -> R.string.camera_why
                    }), Modifier.testTag("camera-note"))
                    when (access) {
                        CameraAccess.ASK -> FilledTonalButton({ ask.launch(Manifest.permission.CAMERA) }, Modifier.testTag("camera-allow")) {
                            Text(stringResource(R.string.camera_allow)) }
                        CameraAccess.DENIED_FOREVER -> FilledTonalButton({
                            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
                        }, Modifier.testTag("camera-settings")) { Text(stringResource(R.string.camera_settings)) }
                        else -> {}
                    }
                }
            }
            IconButton(onClose, Modifier.align(Alignment.TopEnd).testTag("qr-close")) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
        }
    }
}

@Composable
private fun CameraPreview(onCode: (String) -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var foreign by remember { mutableStateOf(false) }
    val done = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val worker = remember { Executors.newSingleThreadExecutor() }
    val provider = remember { ProcessCameraProvider.getInstance(ctx) }
    DisposableEffect(Unit) { onDispose { runCatching { provider.get().unbindAll() }; worker.shutdown() } }
    Column {
        AndroidView({ c ->
            PreviewView(c).also { view ->
                provider.addListener({
                    val cameras = provider.get()
                    val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                    val decoder = QrDecode()
                    val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    analysis.setAnalyzer(worker) { image ->
                        image.use {
                            if (done.get()) return@use
                            val plane = it.planes[0]
                            val bytes = ByteArray(plane.buffer.remaining()).also { b -> plane.buffer.get(b) }
                            val text = decoder.decode(bytes, it.width, it.height, plane.rowStride) ?: return@use
                            if (text.startsWith("agterm://") && done.compareAndSet(false, true)) view.post { onCode(text) }
                            else if (!text.startsWith("agterm://")) view.post { foreign = true }
                        }
                    }
                    val camera = if (cameras.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA
                        else CameraSelector.DEFAULT_FRONT_CAMERA
                    runCatching { cameras.unbindAll(); cameras.bindToLifecycle(owner, camera, preview, analysis) }
                }, ContextCompat.getMainExecutor(c))
            }
        }, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)).testTag("camera-preview"))
        Text(stringResource(if (foreign) R.string.qr_not_agterm else R.string.qr_point),
            Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium,
            color = if (foreign) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
