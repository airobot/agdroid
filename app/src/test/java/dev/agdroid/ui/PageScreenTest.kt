package dev.agdroid.ui

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.CatalogSession
import dev.agdroid.ssh.CatalogStream
import dev.agdroid.core.SessionRow
import dev.agdroid.ssh.FakeMac
import dev.agdroid.ssh.HostCheck
import dev.agdroid.ssh.HostConnection
import dev.agdroid.ssh.PageLink
import dev.agdroid.ssh.ecKeyPair
import dev.agdroid.ssh.ecOpenSsh
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Экран страницы против FakeMac (WebView в Robolectric ничего не рисует: проверяем обвязку). */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "ru")
class PageScreenTest {
    @get:Rule val rule = createComposeRule()
    private val mac = FakeMac()
    private val phone = ecKeyPair().also { mac.allowed += ecOpenSsh(it) }
    private var backs = 0

    @After fun tearDown() { mac.close() }

    private fun show() {
        val link = PageLink({ HostConnection.open("127.0.0.1", mac.port, "me", HostCheck.Pinned(mac.hostKeyLine), HostConnection.Auth.Key(phone)) }, "S", retryBaseMs = 50)
        rule.setContent { MaterialTheme(colorScheme = darkColorScheme()) { PageScreen("Отчёт", "mac", link, onBack = { backs++ }) } }
    }

    private fun page(source: String, nav: Boolean = true) =
        """{"ok":true,"result":{"companionPage":{"identity":"report.html","javascript":false,"navigation":$nav,"page":"P","source":$source,"token":"T"}}}"""

    private fun waitTag(tag: String) = rule.waitUntil(5000) { rule.onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }

    @Test fun urlPageShowsWebWithNavigationAndIdentity() {
        mac.pageAttachReply = page("""{"url":{"_0":"https://example.com/"}}""")
        show()
        waitTag("page-web")
        rule.onNodeWithTag("page-nav").assertExists()
        rule.onNodeWithText("mac · report.html").assertExists()
        rule.onNodeWithText("Отчёт").assertExists()
    }

    @Test fun noNavigationBarWhenPageHasNone() {
        mac.pageAttachReply = page("""{"url":{"_0":"https://example.com/"}}""", nav = false)
        show()
        waitTag("page-web")
        rule.onNodeWithTag("page-nav").assertDoesNotExist()
    }

    @Test fun refusalShowsReasonAndBack() {
        mac.pageAttachReply = """{"ok":false,"error":"a page on this Mac's loopback cannot be shown on another Mac"}"""
        show()
        waitTag("page-message")
        rule.onNodeWithText("Эта страница на localhost мака: открывается только там").assertExists()
        rule.onNodeWithText("Назад").performClick()
        assertEquals(1, backs)
    }

    @Test fun closedOnMacSaysSo() {
        mac.pageAttachReply = """{"ok":false,"error":"no such session: S"}"""
        show()
        waitTag("page-message")
        rule.onNodeWithText("«Отчёт» закрыта на mac").assertExists()
    }

    @Test fun unsupportedKindSaysOpenOnMac() {
        mac.pageAttachReply = page("""{"forwarded":{"port":5173}}""")
        show()
        waitTag("page-message")
        rule.onNodeWithText("Такую страницу телефон пока показать не может (forwarded). Откройте её на маке.").assertExists()
    }

    @Test fun silentMacShowsReconnectingBanner() {
        mac.pageAttachReply = ""
        show()
        waitTag("page-banner")
        rule.onNodeWithText("Переподключаюсь: мак не ответил", substring = true).assertExists()
    }

    @Test fun pageRowInListOpens() {
        val pageRow = CatalogSession("PG", "Отчёт", page = Json.parseToJsonElement("""{"kind":"file","identity":"report.html"}""").jsonObject)
        val opened = mutableListOf<String>()
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                SessionsScreen("mac", CatalogStream.State(CatalogStream.Status.Live, listOf(SessionRow.Header("W"), SessionRow.Item(pageRow, "W", "W", 0)), fresh = true),
                    onOpen = { opened += it.session.id }, onRetry = {}, onForget = {})
            }
        }
        rule.onNodeWithTag("session:PG").assertIsEnabled().performClick()
        assertEquals(listOf("PG"), opened)
        assertTrue(pageRow.isPage && !pageRow.openable)
    }

    @Test fun themeIsInjectedFirstAndViewportAdded() {
        val out = injectTheme("<html><head><title>x</title></head><body/></html>", ":where(html){}")
        assertTrue(out.startsWith("<html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><style id=\"agterm-theme\">:where(html){}</style><script>$FILE_GUARD</script><title>"))
        val withViewport = injectTheme("<meta name=viewport content=x><p>hi", "c")
        assertEquals("<style id=\"agterm-theme\">c</style><script>$FILE_GUARD</script><meta name=viewport content=x><p>hi", withViewport)
        // page.accept: страница не получает файлы ни кликом по input, ни броском, ни вставкой
        listOf("type==='file'", "'drop'", "'paste'").forEach { assertTrue(it, it in FILE_GUARD) }
    }

    // страница двигается и сама — загрузкой, якорем, сменой своего размера, когда панели уходят; панели слушают только палец,
    // иначе картинка открывалась без панелей, а длинная страница дёргала их туда-сюда
    @Test fun onlyAScrollByTheFingerHidesTheBarsAndOnlyOnceItIsLifted() {
        val bars = mutableListOf<Boolean>()
        var root: android.view.View? = null
        val page = dev.agdroid.core.PresentationPage("P", "T", "report.html", dev.agdroid.core.PageSource.Url("https://example.com/"))
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            MaterialTheme(colorScheme = darkColorScheme()) { PageWeb(page, { error("no fetch") }, onBars = { bars += it }) }
        }
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        rule.waitForIdle()
        val w: android.webkit.WebView = find(root!!.rootView)!!
        rule.runOnIdle { w.scrollTo(0, 400) }
        assertEquals(emptyList<Boolean>(), bars)
        rule.runOnIdle {
            val t = android.os.SystemClock.uptimeMillis()
            w.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 10f, 300f, 0))
            w.scrollTo(0, 800)
        }
        // под пальцем страница размер не меняет: WebView сбросил бы прокрутку, и панели прыгали бы туда-сюда
        assertEquals(emptyList<Boolean>(), bars)
        rule.runOnIdle {
            val t = android.os.SystemClock.uptimeMillis()
            w.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_UP, 10f, 100f, 0))
        }
        assertEquals(listOf(true), bars)
    }

    // системное «назад» над страницей с историей листает её, а не уходит к списку (iOS #1399); пустая история
    // и страница панели «назад» не берут: у панели оно ушло бы невидимой странице под списком
    @Test fun backGoesBackInAPageWithHistory() {
        var left = 0
        var root: android.view.View? = null
        var dispatcher: androidx.activity.OnBackPressedDispatcher? = null
        val page = dev.agdroid.core.PresentationPage("P", "T", "report.html", dev.agdroid.core.PageSource.Url("https://example.com/"))
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            androidx.activity.compose.BackHandler { left++ }
            MaterialTheme(colorScheme = darkColorScheme()) { PageWeb(page, { error("no fetch") }, takesBack = true) }
        }
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        rule.waitForIdle()
        val w = find(root!!.rootView)!!
        val shadow = org.robolectric.Shadows.shadowOf(w)
        rule.runOnIdle { dispatcher!!.onBackPressed() }
        assertEquals("без истории «назад» уходит со страницы", 1, left)
        rule.runOnIdle { shadow.setCanGoBack(true); shadow.webViewClient.doUpdateVisitedHistory(w, "https://example.com/#card", false) }
        rule.runOnIdle { dispatcher!!.onBackPressed() }
        assertEquals("с историей — листает её", 1 to 1, left to shadow.goBackInvocations)
    }

    @Test fun aPanelPageLeavesBackToTheList() {
        var left = 0
        var root: android.view.View? = null
        var dispatcher: androidx.activity.OnBackPressedDispatcher? = null
        val page = dev.agdroid.core.PresentationPage("P", "T", "report.html", dev.agdroid.core.PageSource.Url("https://example.com/"))
        rule.setContent {
            root = androidx.compose.ui.platform.LocalView.current
            dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            androidx.activity.compose.BackHandler { left++ }
            MaterialTheme(colorScheme = darkColorScheme()) { PageWeb(page, { error("no fetch") }, takesBack = false) }
        }
        fun find(v: android.view.View): android.webkit.WebView? = v as? android.webkit.WebView
            ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        rule.waitForIdle()
        val w = find(root!!.rootView)!!
        val shadow = org.robolectric.Shadows.shadowOf(w)
        rule.runOnIdle { shadow.setCanGoBack(true); shadow.webViewClient.doUpdateVisitedHistory(w, "https://example.com/#card", false) }
        rule.runOnIdle { dispatcher!!.onBackPressed() }
        assertEquals(1 to 0, left to shadow.goBackInvocations)
    }

    @Test fun pdfErrorOffersRetryAndWiresPageControlReload() {
        val fetches = java.util.concurrent.atomic.AtomicInteger(0)
        val loads = java.util.concurrent.CopyOnWriteArrayList<String>()
        val bars = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val ctl = PageControl()
        val page = dev.agdroid.core.PresentationPage("P", "T", "report.pdf", dev.agdroid.core.PageSource.Pdf("/p/report.pdf"))
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PageWeb(
                    page,
                    fetch = {
                        fetches.incrementAndGet()
                        // 4-byte "%PDF" without '-' must fail PdfPage validation
                        dev.agdroid.ssh.PageServeClient.Response("application/pdf", "%PDF".toByteArray())
                    },
                    control = ctl,
                    onLoad = { l, _ -> loads += l.load },
                    onBars = { bars += it },
                )
            }
        }
        waitTag("page-error")
        rule.onNodeWithTag("pdf-retry").assertExists().performClick()
        rule.waitUntil(5000) { fetches.get() >= 2 }
        waitTag("pdf-retry")
        rule.runOnUiThread { ctl.reloadOriginal() }
        rule.waitForIdle()
        rule.waitUntil(5000) { fetches.get() >= 3 }
        rule.runOnUiThread { ctl.reload() }
        rule.waitForIdle()
        rule.waitUntil(5000) { fetches.get() >= 4 }
        assertTrue("expected failed load callback", "failed" in loads)
        assertEquals(emptyList<Boolean>(), bars.toList())
    }

    @Test fun pdfPageListPinchZoomPanDoubleTapAndScrollBars() {
        val bars = mutableListOf<Boolean>()
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PdfPageList(count = 6, onBars = { bars += it }, modifier = androidx.compose.ui.Modifier.fillMaxSize()) { i ->
                    androidx.compose.foundation.layout.Box(
                        androidx.compose.ui.Modifier
                            .fillMaxWidth()
                            .aspectRatio(0.707f)
                            .testTag("pdf-page-$i")
                    )
                }
            }
        }
        rule.waitForIdle()

        fun pageSpan(): Pair<Float, Float> {
            val coords = rule.onNodeWithTag("pdf-page-0").fetchSemanticsNode().layoutInfo.coordinates
            val left = coords.localToRoot(androidx.compose.ui.geometry.Offset.Zero).x
            val right = coords.localToRoot(androidx.compose.ui.geometry.Offset(coords.size.width.toFloat(), 0f)).x
            return left to (right - left)
        }

        val (baseLeft, baseWidth) = pageSpan()
        assertTrue("base width > 0", baseWidth > 0f)

        rule.onNodeWithTag("pdf-viewport").performTouchInput {
            pinch(
                start0 = androidx.compose.ui.geometry.Offset(centerX - 40f, centerY),
                end0 = androidx.compose.ui.geometry.Offset(centerX - 140f, centerY),
                start1 = androidx.compose.ui.geometry.Offset(centerX + 40f, centerY),
                end1 = androidx.compose.ui.geometry.Offset(centerX + 140f, centerY),
            )
        }
        rule.waitForIdle()

        val (leftBeforePan, zoomedWidth) = pageSpan()
        assertTrue("expected pinch to scale up (base=$baseWidth, zoomed=$zoomedWidth)", zoomedWidth > baseWidth * 1.3f)

        rule.onNodeWithTag("pdf-viewport").performTouchInput {
            swipe(
                start = androidx.compose.ui.geometry.Offset(centerX + 80f, centerY),
                end = androidx.compose.ui.geometry.Offset(centerX - 80f, centerY),
                durationMillis = 200,
            )
        }
        rule.waitForIdle()
        val (leftAfterPan, _) = pageSpan()
        assertTrue("expected horizontal pan while zoomed (before=$leftBeforePan, after=$leftAfterPan)", leftAfterPan < leftBeforePan - 5f)

        rule.onNodeWithTag("pdf-viewport").performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        val (resetLeft, resetWidth) = pageSpan()
        assertEquals(baseWidth, resetWidth, 2f)
        assertEquals(baseLeft, resetLeft, 2f)

        rule.onNodeWithTag("pdf-viewport").performTouchInput {
            swipeUp(startY = bottom * 0.8f, endY = top + (bottom - top) * 0.2f, durationMillis = 300)
        }
        rule.waitUntil(5000) { bars.lastOrNull() == true }
        rule.onNodeWithTag("pdf-viewport").performTouchInput {
            swipeDown(startY = top + (bottom - top) * 0.2f, endY = bottom * 0.8f, durationMillis = 300)
        }
        rule.waitUntil(5000) { bars.lastOrNull() == false }
        assertEquals(listOf(true, false), bars)
    }

    @Test fun pdfRapidReloadsCoalesceAndLeaveNoOrphanTempFiles() {
        val cacheDir = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        cacheDir.listFiles { _, name -> name.startsWith("page") && name.endsWith(".pdf") }?.forEach { it.delete() }

        val activeFetches = java.util.concurrent.atomic.AtomicInteger(0)
        val maxConcurrent = java.util.concurrent.atomic.AtomicInteger(0)
        val fetchCount = java.util.concurrent.atomic.AtomicInteger(0)
        val firstEntered = java.util.concurrent.CountDownLatch(1)
        val firstInterrupted = java.util.concurrent.atomic.AtomicBoolean(false)
        val firstHold = java.util.concurrent.CountDownLatch(1)
        val openedColors = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val ctl = PageControl()
        var shown by androidx.compose.runtime.mutableStateOf(true)

        fun fakeDoc(file: java.io.File, color: Int): PdfDoc = PdfDoc(file, object : PdfBackend {
            override val count = 1
            override fun renderPage(index: Int, width: Int): android.graphics.Bitmap =
                android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            override fun close() {}
        })

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                if (shown) {
                    PdfPages(
                        path = "/p/doc.pdf",
                        rejoinKey = "P-COALESCE:T1",
                        fetch = {
                            val now = activeFetches.incrementAndGet()
                            maxConcurrent.accumulateAndGet(now, ::maxOf)
                            val n = fetchCount.incrementAndGet()
                            try {
                                if (n == 1) {
                                    firstEntered.countDown()
                                    try {
                                        firstHold.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                    } catch (e: InterruptedException) {
                                        firstInterrupted.set(true)
                                        throw e
                                    }
                                }
                                dev.agdroid.ssh.PageServeClient.Response("application/pdf", "%PDF-1.7\n$n".toByteArray())
                            } finally {
                                activeFetches.decrementAndGet()
                            }
                        },
                        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                        control = ctl,
                        onLoad = { _, _ -> },
                        onBars = null,
                        openDoc = { f ->
                            val n = f.readText().substringAfter('\n').toInt()
                            val color = if (n == 1) android.graphics.Color.RED else android.graphics.Color.BLUE
                            openedColors += color
                            fakeDoc(f, color)
                        },
                    )
                }
            }
        }

        assertTrue(firstEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        rule.runOnUiThread {
            ctl.reload()
            ctl.reloadOriginal()
        }
        waitTag("pdf-page-0")
        assertTrue("first blocked fetch was interrupted on reload", firstInterrupted.get())
        assertEquals("at most one fetch active per viewer", 1, maxConcurrent.get())
        assertEquals("rapid reload + reloadOriginal coalesced into one latest fetch", 2, fetchCount.get())
        assertEquals(listOf(android.graphics.Color.BLUE), openedColors.toList())

        rule.runOnUiThread { shown = false }
        rule.waitForIdle()
        rule.waitUntil(5000) {
            cacheDir.listFiles { _, name -> name.startsWith("page") && name.endsWith(".pdf") }.orEmpty().isEmpty()
        }
    }

    @Test fun pdfCancellationDuringOpenDocClosesOnceAndDeletesTempFileOnReloadAndDispose() {
        val openEntered = java.util.concurrent.CountDownLatch(1)
        val allowFirstOpen = java.util.concurrent.CountDownLatch(1)
        val firstCloseCount = java.util.concurrent.atomic.AtomicInteger(0)
        val firstClosed = java.util.concurrent.CountDownLatch(1)
        val firstFile = java.util.concurrent.atomic.AtomicReference<java.io.File>()
        val openIndex = java.util.concurrent.atomic.AtomicInteger(0)
        val secondEntered = java.util.concurrent.CountDownLatch(1)
        val allowSecondOpen = java.util.concurrent.CountDownLatch(1)
        val secondCloseCount = java.util.concurrent.atomic.AtomicInteger(0)
        val secondClosed = java.util.concurrent.CountDownLatch(1)
        val secondFile = java.util.concurrent.atomic.AtomicReference<java.io.File>()
        val renderedIds = java.util.concurrent.CopyOnWriteArrayList<Int>()
        val ctl = PageControl()
        var shown by androidx.compose.runtime.mutableStateOf(true)

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                if (shown) {
                    PdfPages(
                        path = "/p/open-cancel.pdf",
                        rejoinKey = "P-OPEN:T1",
                        fetch = { dev.agdroid.ssh.PageServeClient.Response("application/pdf", "%PDF-1.7\nbody".toByteArray()) },
                        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                        control = ctl,
                        onLoad = { _, _ -> },
                        onBars = null,
                        openDoc = { f ->
                            when (val idx = openIndex.incrementAndGet()) {
                                1 -> {
                                    firstFile.set(f)
                                    openEntered.countDown()
                                    allowFirstOpen.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                    PdfDoc(f, object : PdfBackend {
                                        override val count = 1
                                        override fun renderPage(index: Int, width: Int): android.graphics.Bitmap {
                                            renderedIds += 1
                                            return android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
                                        }
                                        override fun close() {
                                            firstCloseCount.incrementAndGet()
                                            firstClosed.countDown()
                                        }
                                    })
                                }
                                2 -> {
                                    secondFile.set(f)
                                    secondEntered.countDown()
                                    allowSecondOpen.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                    PdfDoc(f, object : PdfBackend {
                                        override val count = 1
                                        override fun renderPage(index: Int, width: Int): android.graphics.Bitmap {
                                            renderedIds += 2
                                            return android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
                                        }
                                        override fun close() {
                                            secondCloseCount.incrementAndGet()
                                            secondClosed.countDown()
                                        }
                                    })
                                }
                                else -> PdfDoc(f, object : PdfBackend {
                                    override val count = 1
                                    override fun renderPage(index: Int, width: Int): android.graphics.Bitmap {
                                        renderedIds += idx
                                        return android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
                                    }
                                    override fun close() {}
                                })
                            }
                        },
                    )
                }
            }
        }

        // Case 1: reload while openDoc(file1) is held -> doc1 closes exactly once, file1 deleted, never rendered
        assertTrue(openEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        rule.runOnUiThread { ctl.reloadOriginal() }
        allowFirstOpen.countDown()
        assertTrue("first cancelled doc closed", firstClosed.await(5, java.util.concurrent.TimeUnit.SECONDS))
        rule.waitUntil(5000) { !firstFile.get().exists() }
        assertEquals("first doc closed exactly once", 1, firstCloseCount.get())
        assertTrue("first cancelled doc never rendered", 1 !in renderedIds)

        // Case 2: dispose while openDoc(file2) is held -> doc2 closes exactly once, file2 deleted, never rendered
        assertTrue(secondEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        rule.runOnUiThread { shown = false }
        rule.waitForIdle()
        allowSecondOpen.countDown()
        assertTrue("disposed doc closed", secondClosed.await(5, java.util.concurrent.TimeUnit.SECONDS))
        rule.waitUntil(5000) { !secondFile.get().exists() }
        assertEquals("disposed doc closed exactly once", 1, secondCloseCount.get())
        assertTrue("disposed doc never rendered", 2 !in renderedIds)
    }

    @Test fun pdfReloadDuringActiveRenderSerializesCloseAndCoalescesSecondReloadDuringClose() {
        val renderEntered = java.util.concurrent.CountDownLatch(1)
        val allowRenderFinish = java.util.concurrent.CountDownLatch(1)
        val renderFinished = java.util.concurrent.atomic.AtomicBoolean(false)
        val closedWhileRendering = java.util.concurrent.atomic.AtomicBoolean(false)
        val firstClosed = java.util.concurrent.CountDownLatch(1)
        val firstCloseCount = java.util.concurrent.atomic.AtomicInteger(0)
        val fetchCount = java.util.concurrent.atomic.AtomicInteger(0)
        val openIndex = java.util.concurrent.atomic.AtomicInteger(0)
        val ctl = PageControl()

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PdfPages(
                    path = "/p/race.pdf",
                    rejoinKey = "P-RACE:T1",
                    fetch = {
                        fetchCount.incrementAndGet()
                        dev.agdroid.ssh.PageServeClient.Response("application/pdf", "%PDF-1.7\nok".toByteArray())
                    },
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                    control = ctl,
                    onLoad = { _, _ -> },
                    onBars = null,
                    openDoc = { f ->
                        val idx = openIndex.incrementAndGet()
                        // uses real PdfDoc production Mutex without any mutex in the fake backend
                        PdfDoc(f, object : PdfBackend {
                            override val count = 1
                            override fun renderPage(index: Int, width: Int): android.graphics.Bitmap {
                                if (idx == 1) {
                                    renderEntered.countDown()
                                    allowRenderFinish.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                    renderFinished.set(true)
                                }
                                return android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
                            }
                            override fun close() {
                                if (idx == 1) {
                                    if (!renderFinished.get()) closedWhileRendering.set(true)
                                    firstCloseCount.incrementAndGet()
                                    firstClosed.countDown()
                                }
                            }
                        })
                    },
                )
            }
        }

        assertTrue(renderEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        // first reload replaces the list with page-loading and suspends in previous.closeAsync() waiting on PdfDoc lock
        rule.runOnUiThread { ctl.reloadOriginal() }
        waitTag("page-loading")
        // second reload arrives strictly while closeAsync() is suspended, exercising the post-close target recheck
        rule.runOnUiThread { ctl.reload() }
        rule.waitForIdle()
        assertTrue("close must not run while active render holds PdfDoc lock", !closedWhileRendering.get() && firstClosed.count == 1L)
        allowRenderFinish.countDown()
        assertTrue(firstClosed.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue("close waited for active render", !closedWhileRendering.get())
        assertEquals(1, firstCloseCount.get())
        waitTag("pdf-page-0")
        assertEquals("second reload during close coalesced into one replacement fetch", 2, fetchCount.get())
        assertEquals(2, openIndex.get())
    }

    @Test fun pdfRenderFailureSurfacesRetryUiInsteadOfBlankPlaceholder() {
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        val loads = java.util.concurrent.CopyOnWriteArrayList<String>()
        val ctl = PageControl()

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PdfPages(
                    path = "/p/corrupt.pdf",
                    rejoinKey = "P-FAIL-RENDER:T1",
                    fetch = { dev.agdroid.ssh.PageServeClient.Response("application/pdf", "%PDF-1.7\nbody".toByteArray()) },
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                    control = ctl,
                    onLoad = { l, _ -> loads += l.load },
                    onBars = null,
                    openDoc = { f ->
                        val n = attempts.incrementAndGet()
                        PdfDoc(f, object : PdfBackend {
                            override val count = 1
                            override fun renderPage(index: Int, width: Int): android.graphics.Bitmap {
                                if (n == 1) throw java.io.IOException("corrupt page")
                                return android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
                            }
                            override fun close() {}
                        })
                    },
                )
            }
        }

        waitTag("page-error")
        rule.onNodeWithTag("pdf-retry").assertExists()
        assertTrue("failed callback sent on render error", "failed" in loads)
        assertTrue("loaded must NOT be sent when page failed to render", "loaded" !in loads)

        rule.onNodeWithTag("pdf-retry").performClick()
        waitTag("pdf-page-0")
        rule.onNodeWithTag("page-error").assertDoesNotExist()
        assertTrue("loaded sent after successful render", "loaded" in loads)
    }

    @Test fun pdfStandaloneRejoinPreservesLoadedDocumentAndRetriesFailedDocument() {
        // 1. Loaded PDF stays preserved on token renewal and Mac-restart new page ID for the same path
        val loadedFetches = java.util.concurrent.atomic.AtomicInteger(0)
        var loadedRejoin by androidx.compose.runtime.mutableStateOf("P-1:T-1")
        val failedFetches = java.util.concurrent.atomic.AtomicInteger(0)
        var failedRejoin by androidx.compose.runtime.mutableStateOf("P-2:T-1")
        var showLoaded by androidx.compose.runtime.mutableStateOf(true)
        val ctl = PageControl()

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                if (showLoaded) {
                    PdfPages(
                        path = "/p/loaded.pdf",
                        rejoinKey = loadedRejoin,
                        fetch = {
                            loadedFetches.incrementAndGet()
                            dev.agdroid.ssh.PageServeClient.Response("application/pdf", "%PDF-1.7\nok".toByteArray())
                        },
                        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                        control = ctl,
                        onLoad = { _, _ -> },
                        onBars = null,
                        openDoc = { f ->
                            PdfDoc(f, object : PdfBackend {
                                override val count = 1
                                override fun renderPage(index: Int, width: Int): android.graphics.Bitmap =
                                    android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
                                override fun close() {}
                            })
                        },
                    )
                } else {
                    PdfPages(
                        path = "/p/failed.pdf",
                        rejoinKey = failedRejoin,
                        fetch = {
                            val n = failedFetches.incrementAndGet()
                            val body = if (n == 1) "%PDF".toByteArray() else "%PDF-1.7\nok".toByteArray()
                            dev.agdroid.ssh.PageServeClient.Response("application/pdf", body)
                        },
                        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                        control = ctl,
                        onLoad = { _, _ -> },
                        onBars = null,
                        openDoc = { f ->
                            PdfDoc(f, object : PdfBackend {
                                override val count = 1
                                override fun renderPage(index: Int, width: Int): android.graphics.Bitmap =
                                    android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
                                override fun close() {}
                            })
                        },
                    )
                }
            }
        }

        waitTag("pdf-page-0")
        assertEquals(1, loadedFetches.get())
        rule.runOnUiThread { loadedRejoin = "P-1:T-2" }
        rule.waitForIdle()
        rule.runOnUiThread { loadedRejoin = "P-RESTARTED:T-3" }
        rule.waitForIdle()
        assertEquals("loaded standalone PDF must stay without refetching on rejoin", 1, loadedFetches.get())

        // 2. Failed PDF automatically retries when a renewed attachment/token arrives
        rule.runOnUiThread { showLoaded = false }
        waitTag("page-error")
        assertEquals(1, failedFetches.get())
        rule.runOnUiThread { failedRejoin = "P-2:T-2" }
        rule.waitForIdle()
        waitTag("pdf-page-0")
        assertEquals("failed PDF must retry on renewed token", 2, failedFetches.get())
    }

    @Test fun pdfZoomDuringPlaceholderReclampsWhenShortLandscapeBitmapArrives() {
        val renderEntered = java.util.concurrent.CountDownLatch(1)
        val allowRender = java.util.concurrent.CountDownLatch(1)
        val ctl = PageControl()

        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PdfPages(
                    path = "/p/short.pdf",
                    rejoinKey = "P-SHORT:T1",
                    fetch = { dev.agdroid.ssh.PageServeClient.Response("application/pdf", "%PDF-1.7\nok".toByteArray()) },
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                    control = ctl,
                    onLoad = { _, _ -> },
                    onBars = null,
                    openDoc = { f ->
                        PdfDoc(f, object : PdfBackend {
                            override val count = 1
                            override fun renderPage(index: Int, width: Int): android.graphics.Bitmap {
                                renderEntered.countDown()
                                allowRender.await(5, java.util.concurrent.TimeUnit.SECONDS)
                                // short landscape bitmap (800x220 ratio) replacing much taller 0.707 placeholder
                                return android.graphics.Bitmap.createBitmap(800, 220, android.graphics.Bitmap.Config.ARGB_8888)
                            }
                            override fun close() {}
                        })
                    },
                )
            }
        }

        assertTrue(renderEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        waitTag("pdf-page-0-loading")
        // double-tap zoom while tall placeholder is still displayed
        rule.onNodeWithTag("pdf-viewport").performTouchInput { doubleClick(center) }
        rule.waitForIdle()

        // now release short landscape bitmap without any further gesture
        allowRender.countDown()
        waitTag("pdf-page-0")
        rule.waitForIdle()

        val viewportH = rule.onNodeWithTag("pdf-viewport").fetchSemanticsNode().layoutInfo.coordinates.size.height.toFloat()
        val c = rule.onNodeWithTag("pdf-page-0").fetchSemanticsNode().layoutInfo.coordinates
        val topY = c.localToRoot(androidx.compose.ui.geometry.Offset.Zero).y
        val bottomY = c.localToRoot(androidx.compose.ui.geometry.Offset(0f, c.size.height.toFloat())).y
        assertTrue("short bitmap top $topY must stay inside viewport [0, $viewportH] without another gesture", topY >= -2f && topY < viewportH)
        assertTrue("short bitmap bottom $bottomY must stay inside viewport [0, $viewportH] without another gesture", bottomY > 0f && bottomY <= viewportH + 2f)
    }

    @Test fun shortLandscapePdfPageStaysInViewportWhenZoomedAndPanned() {
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PdfPageList(count = 1, onBars = null, modifier = androidx.compose.ui.Modifier.fillMaxSize()) { i ->
                    androidx.compose.foundation.layout.Box(
                        androidx.compose.ui.Modifier
                            .fillMaxWidth()
                            .aspectRatio(3.5f)
                            .testTag("pdf-page-$i")
                    )
                }
            }
        }
        rule.waitForIdle()

        val viewportCoords = rule.onNodeWithTag("pdf-viewport").fetchSemanticsNode().layoutInfo.coordinates
        val viewportH = viewportCoords.size.height.toFloat()

        rule.onNodeWithTag("pdf-viewport").performTouchInput { doubleClick(center) }
        rule.waitForIdle()

        for (dir in listOf(-1f, 1f)) {
            rule.onNodeWithTag("pdf-viewport").performTouchInput {
                swipe(
                    start = androidx.compose.ui.geometry.Offset(centerX, centerY),
                    end = androidx.compose.ui.geometry.Offset(centerX, centerY + dir * viewportH * 0.45f),
                    durationMillis = 200,
                )
            }
            rule.waitForIdle()
            val c = rule.onNodeWithTag("pdf-page-0").fetchSemanticsNode().layoutInfo.coordinates
            val topY = c.localToRoot(androidx.compose.ui.geometry.Offset.Zero).y
            val bottomY = c.localToRoot(androidx.compose.ui.geometry.Offset(0f, c.size.height.toFloat())).y
            assertTrue("short landscape page top $topY must stay visible (viewportH=$viewportH)", topY >= -2f && topY < viewportH)
            assertTrue("short landscape page bottom $bottomY must stay visible (viewportH=$viewportH)", bottomY > 0f && bottomY <= viewportH + 2f)
        }
    }

    @Test fun pdfToolbarStateResyncsWhenParentResetsBarsHiddenOnRejoin() {
        var barsHidden by androidx.compose.runtime.mutableStateOf(false)
        rule.setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                PdfPageList(
                    count = 20,
                    onBars = { barsHidden = it },
                    barsHidden = barsHidden,
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                ) { i ->
                    androidx.compose.foundation.layout.Box(
                        androidx.compose.ui.Modifier
                            .fillMaxWidth()
                            .aspectRatio(0.707f)
                            .testTag("pdf-page-$i")
                    )
                }
            }
        }
        rule.waitForIdle()

        // slow drag down (no fling to end) hides the toolbar
        rule.onNodeWithTag("pdf-viewport").performTouchInput {
            swipe(
                start = androidx.compose.ui.geometry.Offset(centerX, bottom * 0.7f),
                end = androidx.compose.ui.geometry.Offset(centerX, bottom * 0.3f),
                durationMillis = 500,
            )
        }
        rule.waitUntil(5000) { barsHidden }
        rule.waitForIdle()

        // parent resets barsHidden to false externally
        rule.runOnUiThread { barsHidden = false }
        rule.waitForIdle()

        // continuing to scroll down immediately hides the toolbar again without needing to scroll up first
        rule.onNodeWithTag("pdf-viewport").performTouchInput {
            swipe(
                start = androidx.compose.ui.geometry.Offset(centerX, bottom * 0.7f),
                end = androidx.compose.ui.geometry.Offset(centerX, bottom * 0.3f),
                durationMillis = 500,
            )
        }
        rule.waitUntil(5000) { barsHidden }
    }
}
