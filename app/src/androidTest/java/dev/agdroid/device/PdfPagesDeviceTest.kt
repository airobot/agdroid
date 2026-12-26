package dev.agdroid.device

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.ssh.PageServeClient
import dev.agdroid.ui.PageControl
import dev.agdroid.ui.PageWeb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Настоящий `PdfPages` с `PdfRenderer` на устройстве: рендер пикселей, повтор, масштаб/панорама и скрытие панелей. */
@RunWith(AndroidJUnit4::class)
class PdfPagesDeviceTest {
    @get:Rule val rule = createComposeRule()

    private fun makeMultiPagePdf(
        pages: Int = 5,
        width: Int = 595,
        height: Int = 842,
        fillColor: Int = Color.WHITE,
        pageColors: List<Int>? = null,
    ): ByteArray {
        val doc = PdfDocument()
        val paint = Paint().apply { color = Color.BLACK; textSize = 36f }
        for (i in 1..pages) {
            val info = PdfDocument.PageInfo.Builder(width, height, i).create()
            val page = doc.startPage(info)
            page.canvas.drawColor(pageColors?.getOrNull(i - 1) ?: fillColor)
            page.canvas.drawText("Page $i", 40f, 80f, paint)
            doc.finishPage(page)
        }
        return ByteArrayOutputStream().also { doc.writeTo(it); doc.close() }.toByteArray()
    }

    private fun waitTag(tag: String) =
        rule.waitUntil(10_000) { rule.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    private fun centerPixel(tag: String): androidx.compose.ui.graphics.Color {
        val map = rule.onNodeWithTag(tag).captureToImage().toPixelMap()
        return map[map.width / 2, map.height / 2]
    }

    @Test fun invalidPdfShowsErrorAndRetryLoadsValidMultiPagePdf() {
        val redPdf = makeMultiPagePdf(pages = 4, fillColor = Color.RED)
        val bluePdf = makeMultiPagePdf(pages = 4, fillColor = Color.BLUE)
        val attempts = AtomicInteger(0)
        val loads = CopyOnWriteArrayList<String>()
        val ctl = PageControl()
        val page = PresentationPage("P-PDF", "T", "report.pdf", PageSource.Pdf("/p/report.pdf"))

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(
                    page,
                    fetch = {
                        val body = when (attempts.incrementAndGet()) {
                            1 -> "%PDF".toByteArray()
                            2 -> redPdf
                            else -> bluePdf
                        }
                        PageServeClient.Response("application/pdf", body)
                    },
                    modifier = Modifier.fillMaxSize(),
                    control = ctl,
                    onLoad = { l, _ -> loads += l.load },
                )
            }
        }

        waitTag("page-error")
        rule.onNodeWithTag("pdf-retry").assertExists()
        assertTrue("expected failed state on 4-byte %PDF", "failed" in loads)

        rule.onNodeWithTag("pdf-retry").performClick()
        waitTag("pdf-list")
        waitTag("pdf-page-0")
        rule.onNodeWithTag("page-error").assertDoesNotExist()
        assertTrue("expected loaded state after retry", "loaded" in loads)
        assertEquals(2, attempts.get())

        val red = centerPixel("pdf-page-0")
        assertTrue("expected rendered red PDF page, got $red", red.red > 0.8f && red.green < 0.2f && red.blue < 0.2f)

        rule.runOnUiThread { ctl.reloadOriginal() }
        rule.waitForIdle()
        rule.waitUntil(10_000) { attempts.get() >= 3 }
        waitTag("pdf-page-0")
        rule.waitUntil(10_000) {
            val c = centerPixel("pdf-page-0")
            c.blue > 0.8f && c.red < 0.2f && c.green < 0.2f
        }
    }

    @Test fun corruptPdfFailsRenderAndRecoversOnRetry() {
        val greenPdf = makeMultiPagePdf(pages = 2, fillColor = Color.GREEN)
        val attempts = AtomicInteger(0)
        val loads = CopyOnWriteArrayList<String>()
        val page = PresentationPage("P-CORRUPT", "T", "corrupt.pdf", PageSource.Pdf("/p/corrupt.pdf"))

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(
                    page,
                    fetch = {
                        val body = if (attempts.incrementAndGet() == 1) "%PDF-1.7\nnot a real pdf body".toByteArray() else greenPdf
                        PageServeClient.Response("application/pdf", body)
                    },
                    modifier = Modifier.fillMaxSize(),
                    onLoad = { l, _ -> loads += l.load },
                )
            }
        }

        waitTag("page-error")
        rule.onNodeWithTag("pdf-retry").assertExists()
        assertTrue("corrupt PDF must report failed", "failed" in loads)
        assertTrue("corrupt PDF must not report loaded", "loaded" !in loads)

        rule.onNodeWithTag("pdf-retry").performClick()
        waitTag("pdf-page-0")
        val green = centerPixel("pdf-page-0")
        assertTrue("expected rendered green PDF page, got $green", green.green > 0.8f && green.red < 0.2f && green.blue < 0.2f)
    }

    @Test fun pinchZoomPanAcrossPagesAndDoubleTapReset() {
        val validPdf = makeMultiPagePdf(pages = 4, pageColors = listOf(Color.WHITE, Color.MAGENTA, Color.WHITE, Color.WHITE))
        val page = PresentationPage("P-ZOOM", "T", "zoom.pdf", PageSource.Pdf("/p/zoom.pdf"))

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(
                    page,
                    fetch = { PageServeClient.Response("application/pdf", validPdf) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        waitTag("pdf-list")
        waitTag("pdf-page-0")
        rule.waitForIdle()

        // SemanticsNode.unclippedBoundsInRoot uses unscaled layout size; measure rendered span via localToRoot
        fun pageSpan(): Pair<Float, Float> {
            val coords = rule.onNodeWithTag("pdf-page-0").fetchSemanticsNode().layoutInfo.coordinates
            val left = coords.localToRoot(Offset.Zero).x
            val right = coords.localToRoot(Offset(coords.size.width.toFloat(), 0f)).x
            return left to (right - left)
        }

        val (baseLeft, baseWidth) = pageSpan()
        assertTrue("expected positive base width", baseWidth > 0f)

        rule.onNodeWithTag("pdf-viewport").performTouchInput {
            pinch(
                start0 = Offset(centerX - 60f, centerY),
                end0 = Offset(centerX - 220f, centerY),
                start1 = Offset(centerX + 60f, centerY),
                end1 = Offset(centerX + 220f, centerY),
            )
        }
        rule.waitForIdle()

        val (leftBeforePan, zoomedWidth) = pageSpan()
        assertTrue("expected pinch to scale up (base=$baseWidth, zoomed=$zoomedWidth)", zoomedWidth > baseWidth * 1.3f)

        rule.onNodeWithTag("pdf-viewport").performTouchInput {
            swipe(
                start = Offset(centerX + 120f, centerY),
                end = Offset(centerX - 120f, centerY),
                durationMillis = 200,
            )
        }
        rule.waitForIdle()

        val (leftAfterPan, _) = pageSpan()
        assertTrue("expected horizontal pan while zoomed (before=$leftBeforePan, after=$leftAfterPan)", leftAfterPan < leftBeforePan - 5f)

        // vertical pan while zoomed should bring page 2 (distinct MAGENTA) into the visible clipped viewport
        val viewportH = rule.onNodeWithTag("pdf-viewport").fetchSemanticsNode().layoutInfo.coordinates.size.height.toFloat()
        repeat(6) {
            val page1InView = rule.onAllNodes(hasTestTag("pdf-page-1")).fetchSemanticsNodes().firstOrNull()?.let { n ->
                val c = n.layoutInfo.coordinates
                val topY = c.localToRoot(Offset.Zero).y
                val bottomY = c.localToRoot(Offset(0f, c.size.height.toFloat())).y
                topY < viewportH - 20f && bottomY > 20f
            } == true
            if (page1InView) return@repeat
            rule.onNodeWithTag("pdf-viewport").performTouchInput {
                swipe(
                    start = Offset(centerX, bottom * 0.85f),
                    end = Offset(centerX, top + (bottom - top) * 0.15f),
                    durationMillis = 200,
                )
            }
            rule.waitForIdle()
        }
        waitTag("pdf-page-1")
        val p1Coords = rule.onNodeWithTag("pdf-page-1").fetchSemanticsNode().layoutInfo.coordinates
        val p1Top = p1Coords.localToRoot(Offset.Zero).y
        val p1Bottom = p1Coords.localToRoot(Offset(0f, p1Coords.size.height.toFloat())).y
        assertTrue("expected page 2 to enter clipped viewport [0, $viewportH] while zoomed (top=$p1Top, bottom=$p1Bottom)",
            p1Top < viewportH && p1Bottom > 0f)
        val viewportMap = rule.onNodeWithTag("pdf-viewport").captureToImage().toPixelMap()
        val hasMagenta = (0 until viewportMap.height step 8).any { y ->
            val px = viewportMap[viewportMap.width / 2, y]
            px.red > 0.8f && px.blue > 0.8f && px.green < 0.2f
        }
        assertTrue("expected page 2's magenta pixels visible in clipped viewport while zoomed", hasMagenta)

        rule.onNodeWithTag("pdf-viewport").performTouchInput { doubleClick(center) }
        rule.waitForIdle()

        // scroll back to top if needed and verify zoom reset
        if (rule.onAllNodes(hasTestTag("pdf-page-0")).fetchSemanticsNodes().isEmpty()) {
            repeat(3) {
                rule.onNodeWithTag("pdf-viewport").performTouchInput {
                    swipeDown(startY = top + (bottom - top) * 0.2f, endY = bottom * 0.8f, durationMillis = 200)
                }
                rule.waitForIdle()
            }
        }
        waitTag("pdf-page-0")
        val (resetLeft, resetWidth) = pageSpan()
        assertEquals(baseWidth, resetWidth, 2f)
        assertEquals(baseLeft, resetLeft, 2f)
    }

    @Test fun shortLandscapePdfCannotPanOutOfView() {
        val landscapePdf = makeMultiPagePdf(pages = 1, width = 800, height = 220, fillColor = Color.CYAN)
        val page = PresentationPage("P-SHORT", "T", "landscape.pdf", PageSource.Pdf("/p/landscape.pdf"))

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(
                    page,
                    fetch = { PageServeClient.Response("application/pdf", landscapePdf) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        waitTag("pdf-page-0")
        rule.waitForIdle()
        val viewportH = rule.onNodeWithTag("pdf-viewport").fetchSemanticsNode().layoutInfo.coordinates.size.height.toFloat()

        // zoom 2x via double tap, then attempt extreme upward and downward pans
        rule.onNodeWithTag("pdf-viewport").performTouchInput { doubleClick(center) }
        rule.waitForIdle()

        for (dir in listOf(-1f, 1f)) {
            rule.onNodeWithTag("pdf-viewport").performTouchInput {
                swipe(
                    start = Offset(centerX, centerY),
                    end = Offset(centerX, centerY + dir * viewportH * 0.45f),
                    durationMillis = 200,
                )
            }
            rule.waitForIdle()
            val c = rule.onNodeWithTag("pdf-page-0").fetchSemanticsNode().layoutInfo.coordinates
            val topY = c.localToRoot(Offset.Zero).y
            val bottomY = c.localToRoot(Offset(0f, c.size.height.toFloat())).y
            assertTrue("short landscape top $topY out of viewport [0, $viewportH]", topY >= -2f && topY < viewportH)
            assertTrue("short landscape bottom $bottomY out of viewport [0, $viewportH]", bottomY > 0f && bottomY <= viewportH + 2f)
        }
    }

    @Test fun scrollDownHidesBarsAndScrollUpReturnsBars() {
        val validPdf = makeMultiPagePdf(pages = 6)
        val bars = CopyOnWriteArrayList<Boolean>()
        val page = PresentationPage("P-BARS", "T", "bars.pdf", PageSource.Pdf("/p/bars.pdf"))

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(
                    page,
                    fetch = { PageServeClient.Response("application/pdf", validPdf) },
                    modifier = Modifier.fillMaxSize(),
                    onBars = { bars += it },
                )
            }
        }

        waitTag("pdf-list")
        waitTag("pdf-page-0")
        rule.waitForIdle()

        rule.onNodeWithTag("pdf-viewport").performTouchInput {
            swipeUp(startY = bottom * 0.8f, endY = top + (bottom - top) * 0.2f, durationMillis = 300)
        }
        rule.waitUntil(5_000) { bars.lastOrNull() == true }

        rule.onNodeWithTag("pdf-viewport").performTouchInput {
            swipeDown(startY = top + (bottom - top) * 0.2f, endY = bottom * 0.8f, durationMillis = 300)
        }
        rule.waitUntil(5_000) { bars.lastOrNull() == false }

        assertEquals(listOf(true, false), bars.toList())
    }
}
