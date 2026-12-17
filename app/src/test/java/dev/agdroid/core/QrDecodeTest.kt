package dev.agdroid.core

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.agdroid.ui.CameraAccess
import dev.agdroid.ui.cameraAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrDecodeTest {
    private val code = "agterm://host?h=mac.example.ts.net&p=22&u=me&fp=SHA256:abc&k=xyz&c=1"

    /** Кадр камеры: код в середине серого шума, строка шире кадра (выравнивание rowStride), светлый код по желанию. */
    private fun frame(dark: Boolean, width: Int = 640, height: Int = 480, stride: Int = 704): ByteArray {
        val m = QRCodeWriter().encode(code, BarcodeFormat.QR_CODE, 300, 300)
        val rnd = java.util.Random(1)
        val y = ByteArray(stride * height) { (100 + rnd.nextInt(40)).toByte() }
        for (r in 0 until height) for (c in 0 until width) {
            val x = c - 170; val yy = r - 90
            if (x in 0 until 300 && yy in 0 until 300) {
                val black = m[x, yy] != dark
                y[r * stride + c] = (if (black) 20 else 235).toByte()
            }
        }
        return y
    }

    @Test fun readsCodeFromAPaddedCameraFrame() = assertEquals(code, QrDecode().decode(frame(false), 640, 480, 704))

    @Test fun readsALightCodeOnDarkScreen() = assertEquals(code, QrDecode().decode(frame(true), 640, 480, 704))

    @Test fun emptyFrameGivesNothing() = assertNull(QrDecode().decode(ByteArray(640 * 480) { 120 }, 640, 480))

    @Test fun cameraAccessStates() {
        assertEquals(CameraAccess.NO_CAMERA, cameraAccess(hasCamera = false, granted = true, askedBefore = false, rationale = false))
        assertEquals(CameraAccess.GRANTED, cameraAccess(true, granted = true, askedBefore = true, rationale = false))
        assertEquals(CameraAccess.ASK, cameraAccess(true, granted = false, askedBefore = false, rationale = false))
        // первый отказ: система ещё покажет диалог
        assertEquals(CameraAccess.ASK, cameraAccess(true, granted = false, askedBefore = true, rationale = true))
        // «больше не спрашивать» или второй отказ: только настройки
        assertEquals(CameraAccess.DENIED_FOREVER, cameraAccess(true, granted = false, askedBefore = true, rationale = false))
    }
}
