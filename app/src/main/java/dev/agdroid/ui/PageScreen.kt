package dev.agdroid.ui

import androidx.compose.runtime.rememberUpdatedState

import android.annotation.SuppressLint
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.agdroid.core.PageBridge
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.agdroid.R
import dev.agdroid.core.MarkdownPage
import dev.agdroid.core.PageOrigin
import dev.agdroid.core.PageSource
import dev.agdroid.core.PageTheme
import dev.agdroid.core.PresentationPage
import dev.agdroid.ssh.PageLink
import dev.agdroid.ssh.PageServeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import dev.agdroid.core.PdfPage
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/** Цвета страницы из темы приложения (04 §5.1). */
data class PageColors(val background: String, val foreground: String, val dark: Boolean) {
    fun css(styled: Boolean) = PageTheme.css(background, foreground, dark, PageTheme.palette(dark), styled)
}

private fun Color.hex() = "#%06x".format(toArgb() and 0xffffff)

@Composable
fun pageColors(): PageColors {
    val mode by Appearance.theme
    val dark = resolveTheme(mode, isSystemInDarkTheme()) != ThemeMode.LIGHT
    return PageColors(MaterialTheme.colorScheme.background.hex(), MaterialTheme.colorScheme.onBackground.hex(), dark)
}

/**
 * Страница не получает файлы (как iOS `fileGuardScript`, 04 §5.8): клик по `<input type=file>`, брошенный и вставленный
 * файл гасятся. Поэтому `page.accept` телефон объявляет, а файлы в страницу не идут. Выбора файла у WebView и так нет
 * (нет `onShowFileChooser`), скрипт — второй слой; перетаскивание файлов снаружи режет ещё и `OnDragListener`.
 */
const val FILE_GUARD = """(()=>{const stop=e=>{e.preventDefault();e.stopImmediatePropagation()};
const files=e=>!!e.dataTransfer&&Array.from(e.dataTransfer.types||[]).includes('Files');
addEventListener('click',e=>{if(e.composedPath().some(n=>n instanceof HTMLInputElement&&n.type==='file'))stop(e)},true);
for(const t of['dragenter','dragover'])addEventListener(t,e=>{if(files(e))e.stopImmediatePropagation()},true);
addEventListener('drop',e=>{if(files(e))stop(e)},true);
addEventListener('paste',e=>{const i=e.clipboardData?Array.from(e.clipboardData.items):[];if(i.some(x=>x.kind==='file'))stop(e)},true)})();"""

/** Вставка темы и viewport в HTML-файл страницы: `<style id="agterm-theme">` первым в документе. */
fun injectTheme(html: String, css: String, nonce: String? = null, script: String = "", noScript: Boolean = false): String {
    val viewport = if (Regex("<meta[^>]+name\\s*=\\s*[\"']?viewport", RegexOption.IGNORE_CASE).containsMatchIn(html)) ""
        else "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
    val n = nonce?.let { " nonce=\"$it\"" }.orEmpty()
    // без --js страница получает политику и первым же тегом: заголовок ответа WebView применяет не во всех версиях
    val policy = if (nonce != null && noScript)
        "<meta http-equiv=\"Content-Security-Policy\" content=\"${dev.agdroid.core.PageBridge.noScriptPolicy(nonce)}\">" else ""
    val tag = "$policy$viewport<style id=\"agterm-theme\">$css</style><script$n>$FILE_GUARD</script>" +
        if (script.isNotEmpty()) "<script$n>$script</script>" else ""
    val head = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
    return if (head != null) html.substring(0, head.range.last + 1) + tag + html.substring(head.range.last + 1) else tag + html
}

/** Markdown-страница целиком: `.md` и картинки по каналу, HTML из ассетов (04 §5.4). */
suspend fun buildMarkdown(fetch: (String) -> PageServeClient.Response, path: String, assets: (String) -> String, css: String, links: Boolean = false): String =
    withContext(Dispatchers.IO) {
        val md = fetch(path).body
        require(md.size <= MarkdownPage.MAX_BYTES) { "markdown is over 4 MiB" }
        val text = md.toString(Charsets.UTF_8)
        var total = 0
        val images = MarkdownPage.imageReferences(text, MarkdownPage.folderOf(path)).mapNotNull { img ->
            val r = runCatching { fetch(img.path) }.getOrNull() ?: return@mapNotNull null
            if (!r.mimeType.startsWith("image/") || total + r.body.size > MarkdownPage.MAX_IMAGE_BYTES) return@mapNotNull null
            total += r.body.size
            img.reference to "data:${r.mimeType};base64," + Base64.getEncoder().encodeToString(r.body)
        }
        MarkdownPage.html(text, images, assets("markdown/page.css"),
            listOf(assets("markdown/markdown-it-14.1.0.min.js"), assets("markdown/highlight-11.11.1.min.js"), assets("markdown/render.js")),
            UUID.randomUUID().toString().replace("-", ""), css, links)
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageScreen(title: String, subtitle: String?, link: PageLink, onBack: () -> Unit, actions: @Composable (live: Boolean) -> Unit = {}) {
    val phase by link.state.collectAsState()
    DisposableEffect(link) { link.start(); onDispose { link.close() } }
    val page = when (val p = phase) {
        is PageLink.Phase.Live -> p.page
        is PageLink.Phase.Reconnecting -> p.page
        else -> null
    }
    // прокрутили страницу вниз — панели уходят, вверх — возвращаются; для удержанного PDF живёт по тому же пути
    var barsHidden by remember((page?.source as? PageSource.Pdf) ?: page?.page) { mutableStateOf(false) }
    Scaffold(
        topBar = { if (!barsHidden || page == null) {
            TopAppBar(
                title = {
                    Column {
                        Text(dev.agdroid.core.TextSymbols.plain(title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(subtitle, page?.identity).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } },
                // свои команды мака, как в iOS PageView; пока страница не на связи, запуск только заменил бы её ошибкой
                actions = { actions(phase is PageLink.Phase.Live) },
            )
        } },
    ) { inner ->
        Column(Modifier.padding(inner).fillMaxSize()) {
            val ctx = LocalContext.current
            when (val p = phase) {
                is PageLink.Phase.Reconnecting -> Banner(stringResource(R.string.phase_reconnecting, p.reason.get(ctx)))
                PageLink.Phase.Gone -> {
                    Message(stringResource(R.string.page_gone, title, subtitle.orEmpty()), action = stringResource(R.string.back), onAction = onBack)
                    return@Column
                }
                is PageLink.Phase.Failed -> {
                    Message(p.reason.get(ctx), action = stringResource(R.string.back), onAction = onBack)
                    return@Column
                }
                else -> {}
            }
            if (page == null) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }; return@Column }
            if (page.source is PageSource.Other) {
                Message(stringResource(R.string.page_unsupported, page.source.kind), action = stringResource(R.string.back), onAction = onBack)
                return@Column
            }
            PageWeb(page, link::fetch, bridge = link::bridge, ownSession = link.session, onBars = { barsHidden = it }, barsHidden = barsHidden)
        }
    }
}

@Composable
private fun Banner(text: String) = Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).testTag("page-banner"),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
    Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Message(text: String, action: String, onAction: () -> Unit) =
    Column(Modifier.fillMaxSize().padding(24.dp).testTag("page-message"), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        Button(onClick = onAction, Modifier.padding(top = 16.dp)) { Text(action) }
    }

/** Что WebView сообщает о загрузке: маку уходит в `page.state` страницы панели. */
data class WebLoad(val load: String, val title: String? = null, val error: String? = null, val canGoBack: Boolean = false, val canGoForward: Boolean = false)

/** Управление WebView снаружи (команды мака для страницы панели). */
class PageControl {
    internal var web: WebView? = null
    internal var reloadOriginal: (() -> Unit)? = null
    fun back() = web?.goBack()
    fun forward() = web?.goForward()
    fun reload() { web?.reload() ?: reloadOriginal?.invoke() }
    fun reloadOriginal() = reloadOriginal?.invoke()
}

/** Текстовая страница: экранированный текст, строки с якорями, прокрутка к [line]. */
fun textHtml(text: String, line: Int?, css: String): String {
    val body = text.split('\n').mapIndexed { i, l -> "<span id=\"L${i + 1}\">${MarkdownPage.escaped(l)}</span>" }.joinToString("\n")
    val jump = line?.let { "<script>document.getElementById('L$it')?.scrollIntoView({block:'center'});var e=document.getElementById('L$it');if(e)e.style.background='color-mix(in srgb, var(--agterm-color-3) 30%, transparent)';</script>" } ?: ""
    return "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<style id=\"agterm-theme\">$css</style><style>html{background-color:var(--agterm-background)}body{margin:0;padding:12px}" +
        "pre{margin:0;font:13px/1.45 ui-monospace,monospace;white-space:pre-wrap;overflow-wrap:anywhere}</style></head>" +
        "<body><pre>$body</pre>$jump</body></html>"
}

/** Картинка во всю ширину на фоне темы, по высоте — по центру окна; [src] — data-URI. */
fun imageHtml(src: String, css: String) =
    "<!doctype html><html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><style id=\"agterm-theme\">$css</style>" +
        "<style>html,body{margin:0;background-color:var(--agterm-background)}img{display:block;width:100%;height:auto}</style></head><body><img src=\"${MarkdownPage.escaped(src)}\">" +
        "<script>function c(){var i=document.images[0];document.body.style.paddingTop=Math.max(0,(innerHeight-i.offsetHeight)/2)+'px'}" +
        "addEventListener('resize',c);document.images[0].addEventListener('load',c);c()</script></body></html>"

/** Своя команда page-строки (iOS `PanePages.ownCommand`): null — выполнена, иначе отказ, как его дал бы мак. */
private fun ownCommand(view: WebView, control: PageControl, own: PageBridge.Own): String? = when (own) {
    is PageBridge.Own.Reload -> { if (own.current) view.reload() else control.reloadOriginal(); null }
    is PageBridge.Own.Navigate -> when (own.to) {
        "back" -> if (view.canGoBack()) { view.goBack(); null } else PageBridge.noHistory("back")
        "forward" -> if (view.canGoForward()) { view.goForward(); null } else PageBridge.noHistory("forward")
        "browser", "finder" -> PageBridge.REMOTE_FILE
        else -> PageBridge.NAVIGATION
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PageWeb(
    page: PresentationPage,
    fetch: (String) -> PageServeClient.Response,
    modifier: Modifier = Modifier,
    showNavigation: Boolean = page.navigation,
    control: PageControl = remember { PageControl() },
    onLoad: (WebLoad, String?) -> Unit = { _, _ -> },
    /** Страница ещё открыта (только скрыта): её куки и вход оставляем до закрытия. */
    stillOpen: () -> Boolean = { false },
    /** Запрос страницы к маку (`bridge`): у `file`-страниц кнопки `data-agterm` и `agterm.request`; null — моста нет. */
    bridge: ((String) -> String)? = null,
    /** Page-строка: свою перезагрузку и навигацию без адреса страница делает здесь (iOS `ownCommandsLocal`), ответ — с этим id. */
    ownSession: String? = null,
    /** Отказ мака на запрос страницы: панель показывает причину поверх страницы ([dev.agdroid.core.Panels.phoneRefusals]). */
    onRefused: ((String) -> Unit)? = null,
    /** Поля не берут клавиатуру, как у панели мака ([dev.agdroid.core.Panels.TEXT_GUARD]). */
    refusesText: Boolean = false,
    /** Страница сама закрылась (`window.close()`): панель закрывают на маке. */
    onClose: (() -> Unit)? = null,
    /** Прятать ли панели вокруг страницы ([dev.agdroid.core.ScrollBars]): по прокрутке, у картинки — по нажатию. */
    onBars: ((Boolean) -> Unit)? = null,
    barsHidden: Boolean = false,
    /** Системное «назад» сначала листает историю страницы (iOS #1399); у страницы панели и скрытой — нет: список и терминал над ней. */
    takesBack: Boolean = true,
) {
    if (page.source is PageSource.Pdf) return PdfPages(page.source.path, "${page.page}:${page.token}", fetch, modifier, control, onLoad, onBars, barsHidden)
    if (page.source is PageSource.Text) {
        val t = remember(page.page) { TextController(log = false, follow = false, path = page.source.path) }
        return TextPageView(page, fetch, null, t, modifier, onLoad = onLoad)
    }
    val ctx = LocalContext.current
    val colors = pageColors()
    var web by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var outside by remember { mutableStateOf<Uri?>(null) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    // включён только пока есть куда листать: иначе predictive back показал бы уход со страницы, а не случилось бы ничего
    androidx.activity.compose.BackHandler(enabled = takesBack && canBack) { web?.goBack() }
    val origin = PageOrigin.host(page.page)
    val firstHost = (page.source as? PageSource.Url)?.let { Uri.parse(it.url).host }
    val assets = remember { { name: String -> ctx.assets.open(name).bufferedReader().use { it.readText() } } }
    val document = page.source is PageSource.Document
    val links = page.markdownLinks?.takeIf { page.source is PageSource.Markdown }
    val styled = colors.css(styled = true)
    val bridged = bridge != null && PageBridge.bridged(page.source) && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
    val nonce = remember(page.page) { java.util.UUID.randomUUID().toString().replace("-", "") }
    val bridgeScript = remember(page.page) { PageBridge.script(page.javascript) + if (refusesText) dev.agdroid.core.Panels.TEXT_GUARD else "" }
    val noScript = bridged && !page.javascript
    /** Документ по ссылке markdown-страницы: только `.md` внутри `root`, собранный как первый; всё прочее — 404. */
    fun linkedMarkdown(path: String, mainFrame: Boolean): WebResourceResponse {
        fun refuse(why: String) = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(why.toByteArray()))
        val src = (page.source as PageSource.Markdown).path
        val file = if (MarkdownPage.normalize(path) == MarkdownPage.normalize(src)) src else MarkdownPage.linkedDocument(path, links!!.root)
        if (!mainFrame || file == null) return refuse("not a linked markdown file")
        return try {
            val html = kotlinx.coroutines.runBlocking { buildMarkdown(fetch, file, assets, styled, links = true) }
            WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(html.toByteArray()))
        } catch (e: Exception) { refuse(e.message ?: e.toString()) }
    }
    // адрес для мака — логический (путь на маке или URL), не наш выдуманный origin
    fun address(url: String?): String? = when {
        url == null -> null
        Uri.parse(url).host == origin -> Uri.parse(url).path?.takeIf { it.length > 1 } ?: when (val s = page.source) {
            is PageSource.Markdown -> s.path; is PageSource.Text -> s.path; is PageSource.Image -> s.path; is PageSource.Document -> s.path; else -> null }
        else -> url
    }

    val bars = rememberUpdatedState(onBars)
    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().background(Color(android.graphics.Color.parseColor(colors.background)))) {
            AndroidView(modifier = Modifier.fillMaxSize().testTag("page-web"), factory = { c ->
                WebView(c).apply {
                    PageProfiles.attach(this, page.page, page.persistent)
                    val scroll = dev.agdroid.core.ScrollBars((24 * c.resources.displayMetrics.density).toInt())
                    var told = false
                    fun tell(hidden: Boolean) { if (hidden != told) { told = hidden; bars.value?.invoke(hidden) } }
                    // считается только прокрутка пальцем и её инерция: загрузка, якорь и смена размера страницы тоже двигают её.
                    // Панели меняются, когда палец отпущен: WebView, которому меняют размер под пальцем, сбрасывает прокрутку,
                    // и панели прыгали бы туда-сюда
                    var touching = false
                    var lifted = Long.MIN_VALUE / 2
                    var lastHeight = -1
                    fun byUser() = touching || android.os.SystemClock.uptimeMillis() - lifted < 1500
                    setOnScrollChangeListener { v, _, y, _, oldY ->
                        val resized = v.height != lastHeight
                        lastHeight = v.height
                        if (bars.value != null && byUser() && !resized) scroll.scrolled(y, y - oldY).let { if (!touching) tell(it) }
                    }
                    // картинку обычно не прокрутить: панели прячет и возвращает нажатие
                    val taps = if (page.source !is PageSource.Image) null else android.view.GestureDetector(c, object : android.view.GestureDetector.SimpleOnGestureListener() {
                        override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean { if (bars.value != null) tell(scroll.toggle()); return false }
                    })
                    setOnTouchListener { _, e ->
                        when (e.actionMasked) {
                            android.view.MotionEvent.ACTION_DOWN -> touching = true
                            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                                touching = false; lifted = android.os.SystemClock.uptimeMillis()
                                if (bars.value != null) tell(scroll.hidden)
                            }
                        }
                        taps?.onTouchEvent(e); false
                    }
                    // свой JS у markdown и текста (рендер и прокрутка), у HTML и ссылки — по флагу страницы, у документа — никогда
                    // мосту нужен JavaScript и у страницы без --js: её собственные скрипты держит политика (PageBridge.noScriptPolicy)
                    settings.javaScriptEnabled = !document && (page.javascript || bridged || page.source is PageSource.Markdown || page.source is PageSource.Text || page.source is PageSource.Image)
                    settings.domStorageEnabled = page.javascript && !document
                    settings.blockNetworkLoads = document
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    runCatching { settings.isAlgorithmicDarkeningAllowed = false }
                    setBackgroundColor(android.graphics.Color.parseColor(colors.background))
                    // снаружи в страницу тащат только текст: файл (uri, картинка) не принимаем
                    setOnDragListener { _, e ->
                        e.action == android.view.DragEvent.ACTION_DRAG_STARTED && e.clipDescription?.let { d ->
                            (0 until d.mimeTypeCount).any { !d.getMimeType(it).startsWith("text/") }
                        } == true
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            if (document) return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                            if (request.url.host != origin) return null
                            val path = request.url.path ?: return null
                            if (links != null) return linkedMarkdown(path, request.isForMainFrame)
                            return try {
                                val r = fetch(path)
                                val (mime, charset) = r.mimeType.split(";").let { it[0].trim() to it.getOrNull(1)?.substringAfter("charset=")?.trim() }
                                val body = if (mime == "text/html" && request.isForMainFrame)
                                    injectTheme(r.body.toString(Charsets.UTF_8), colors.css(styled = true), nonce.takeIf { bridged },
                                        if (bridged) bridgeScript else "", noScript).toByteArray() else r.body
                                val headers = mapOf("Cache-Control" to "no-store") +
                                    if (noScript) mapOf("Content-Security-Policy" to PageBridge.noScriptPolicy(nonce)) else emptyMap()
                                WebResourceResponse(mime, charset ?: if (mime.startsWith("text/")) "utf-8" else null, 200, "OK",
                                    headers, ByteArrayInputStream(body))
                            } catch (e: Exception) {
                                WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream((e.message ?: "").toByteArray()))
                            }
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val u = request.url
                            if (u.host == origin && links != null) {
                                // чужая или не-.md ссылка под своим хостом: не переходим вовсе
                                val p = u.path.orEmpty()
                                return MarkdownPage.normalize(p) != MarkdownPage.normalize((page.source as PageSource.Markdown).path) &&
                                    MarkdownPage.linkedDocument(p, links.root) == null
                            }
                            if (u.host == origin && !document) return false
                            val isWeb = u.scheme == "http" || u.scheme == "https"
                            if (page.source is PageSource.Url && isWeb && (page.browse || u.host == firstHost)) return false
                            if (isWeb) outside = u
                            return true
                        }

                        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                            loading = true; error = null
                            onLoad(WebLoad("loading", canGoBack = view.canGoBack(), canGoForward = view.canGoForward()), address(url))
                        }
                        // и pushState одностраничного приложения: страница со списком и карточкой не перезагружается
                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                            canBack = view.canGoBack(); canForward = view.canGoForward()
                        }
                        override fun onPageFinished(view: WebView, url: String?) {
                            loading = false; canBack = view.canGoBack(); canForward = view.canGoForward()
                            // у документа из loadData WebView подставляет в заголовок адрес («about:blank»): это не заголовок
                            // без <title> WebView отдаёт адрес (у своего хоста — без схемы): это не заголовок.
                            // Markdown со ссылками называем текущим файлом, как строку в полосе.
                            val title = view.title?.takeIf { it.isNotBlank() && it != "about:blank" && it != url && !it.startsWith("https://$origin") && !it.startsWith(origin) }
                                ?: if (links != null) address(url)?.substringAfterLast('/') else null
                            if (error == null) onLoad(WebLoad("loaded", title, canGoBack = canBack, canGoForward = canForward), address(url))
                        }
                        override fun onReceivedError(view: WebView, request: WebResourceRequest, e: WebResourceError) {
                            if (request.isForMainFrame) {
                                error = e.description?.toString(); loading = false
                                onLoad(WebLoad("failed", error = error, canGoBack = view.canGoBack(), canGoForward = view.canGoForward()), address(request.url.toString()))
                            }
                        }
                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, r: WebResourceResponse) {
                            if (request.isForMainFrame && request.url.host == origin) {
                                error = "${r.statusCode} ${r.reasonPhrase}"; loading = false
                                onLoad(WebLoad("failed", error = error), address(request.url.toString()))
                            }
                        }
                    }
                    if (bridged) WebViewCompat.addWebMessageListener(this, PageBridge.LISTENER, setOf("https://$origin")) { view, message, _, mainFrame, reply ->
                        val o = runCatching { Json.parseToJsonElement(message.data ?: "").jsonObject }.getOrNull() ?: return@addWebMessageListener
                        val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: return@addWebMessageListener
                        // не view.post: у WebView вне окна (страница скрыта) он ждал бы, пока её покажут
                        fun answer(result: JsonElement?, error: String?) = android.os.Handler(android.os.Looper.getMainLooper()).post { reply.postMessage(PageBridge.answer(id, result, error)) }
                        val body = o["body"] as? JsonObject
                        when {
                            !mainFrame -> answer(null, "requests from frames are refused")
                            body == null -> answer(null, "invalid request")
                            ownSession != null && PageBridge.addressesOwnPage(body) -> {
                                val refusal = ownCommand(view, control, PageBridge.own(body))
                                answer(if (refusal == null) buildJsonObject { put("id", ownSession) } else null, refusal)
                            }
                            // запрос уходит как есть: умолчания (окно, сессия) подставляет мак по месту страницы
                            else -> thread(name = "page-bridge", isDaemon = true) {
                                val (result, error) = try { PageBridge.reply(bridge!!(body.toString())) }
                                    catch (e: PageServeClient.Failed) {
                                        val why = e.message ?: "request failed"
                                        onRefused?.let { tell -> android.os.Handler(android.os.Looper.getMainLooper()).post { tell(why) } }
                                        null to why
                                    }
                                    catch (e: Exception) { null to (e.message ?: "request failed") }
                                answer(result, error)
                            }
                        }
                    }
                    if (onClose != null) webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onCloseWindow(window: WebView?) { onClose() }
                    }
                    web = this
                    control.web = this
                }
            }, onRelease = { it.destroy(); if (!page.persistent && !stillOpen()) PageProfiles.drop(page.page) })
            if (error != null) {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(24.dp).testTag("page-error"),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.page_load_failed), style = MaterialTheme.typography.titleMedium)
                    Text(error.orEmpty(), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { error = null; control.reloadOriginal() }, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.page_reload)) }
                }
            } else if (loading) {
                CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("page-loading"))
            }
        }
        if (showNavigation && (page.source !is PageSource.Markdown || links != null) && !barsHidden) {
            BottomAppBar(Modifier.testTag("page-nav")) {
                IconButton(onClick = { web?.goBack() }, enabled = canBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.page_back)) }
                IconButton(onClick = { web?.goForward() }, enabled = canForward) { Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.page_forward)) }
                IconButton(onClick = { web?.reload() }) { Icon(Icons.Filled.Refresh, stringResource(R.string.page_reload)) }
            }
        }
    }

    // Загрузка: заново только при смене страницы или темы. WebView — только из главного потока:
    // после IO корутина не обязана на него вернуться (E2E это поймал).
    var generation by remember { mutableStateOf(0) }
    control.reloadOriginal = { error = null; generation++ }
    LaunchedEffect(web, page.source, colors, generation) {
        val w = web ?: return@LaunchedEffect
        val base = "https://$origin/"
        try {
            when (val s = page.source) {
                is PageSource.Url -> withContext(Dispatchers.Main) { w.loadUrl(s.url) }
                is PageSource.File -> withContext(Dispatchers.Main) { w.loadUrl(PageOrigin.url(page.page, s.path)) }
                is PageSource.Markdown -> if (links != null) {
                    // со ссылками — настоящая навигация: каждый .md собирает перехват, история и «назад» у WebView
                    withContext(Dispatchers.Main) { w.loadUrl(PageOrigin.url(page.page, s.path)) }
                } else {
                    loading = true
                    val html = buildMarkdown(fetch, s.path, assets, colors.css(styled = true))
                    withContext(Dispatchers.Main) { w.loadDataWithBaseURL(base, html, "text/html", "utf-8", null) }
                }
                is PageSource.Image -> {
                    loading = true
                    val r = withContext(Dispatchers.IO) { fetch(s.path) }
                    require(r.body.size <= MarkdownPage.MAX_IMAGE_BYTES) { "image is over 32 MiB" }
                    val mime = r.mimeType.substringBefore(';').trim().takeIf { it.startsWith("image/") } ?: "image/png"
                    val uri = "data:$mime;base64," + java.util.Base64.getEncoder().encodeToString(r.body)
                    withContext(Dispatchers.Main) { w.loadDataWithBaseURL(base, imageHtml(uri, colors.css(styled = false)), "text/html", "utf-8", null) }
                }
                is PageSource.Text -> {
                    loading = true
                    val text = withContext(Dispatchers.IO) { fetch(s.path).body }
                    require(text.size <= MarkdownPage.MAX_BYTES) { "text is over 4 MiB" }
                    val html = textHtml(text.toString(Charsets.UTF_8), s.line, colors.css(styled = true))
                    withContext(Dispatchers.Main) { w.loadDataWithBaseURL(base, html, "text/html", "utf-8", null) }
                }
                is PageSource.Document -> {
                    loading = true
                    val html = withContext(Dispatchers.IO) { fetch(s.path).body }
                    require(html.size <= MarkdownPage.MAX_BYTES) { "document is over 4 MiB" }
                    withContext(Dispatchers.Main) {
                        w.loadDataWithBaseURL(base, injectTheme(html.toString(Charsets.UTF_8), colors.css(styled = true)), "text/html", "utf-8", null)
                    }
                }
                is PageSource.Pdf, is PageSource.Other, is PageSource.Forwarded -> {} // проброс приходит сюда уже ссылкой (PaneOverlay)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e // экран ушёл или загрузка перезапущена: не ошибка страницы
        } catch (e: Exception) {
            error = e.message ?: e.toString(); loading = false
            onLoad(WebLoad("failed", error = error), null)
        }
    }

    outside?.let { u ->
        AlertDialog(onDismissRequest = { outside = null },
            title = { Text(stringResource(R.string.page_open_browser)) }, text = { Text(u.toString()) },
            confirmButton = { TextButton(onClick = { outside = null; runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, u)) } }) { Text(stringResource(R.string.open)) } },
            dismissButton = { TextButton(onClick = { outside = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
}

internal interface PdfBackend {
    val count: Int
    fun renderPage(index: Int, width: Int): android.graphics.Bitmap
    fun close()
}

private class AndroidPdfBackend(file: java.io.File) : PdfBackend {
    private val fd: android.os.ParcelFileDescriptor
    private val renderer: android.graphics.pdf.PdfRenderer
    override val count: Int

    init {
        val openedFd = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            renderer = android.graphics.pdf.PdfRenderer(openedFd)
            fd = openedFd
            count = renderer.pageCount
        } catch (t: Throwable) {
            runCatching { openedFd.close() }
            throw t
        }
    }

    override fun renderPage(index: Int, width: Int): android.graphics.Bitmap =
        renderer.openPage(index).use { p ->
            val h = (p.height.toFloat() * width / p.width).toInt().coerceIn(1, 8192)
            android.graphics.Bitmap.createBitmap(width, h, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
                b.eraseColor(android.graphics.Color.WHITE)
                p.render(b, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { fd.close() }
    }
}

/** Открытый PDF: рендерер не потокобезопасен и держит одну страницу — рендер и закрытие сериализованы под замком в IO. */
class PdfDoc internal constructor(
    private val file: java.io.File,
    private val backend: PdfBackend,
) : AutoCloseable {
    constructor(file: java.io.File) : this(file, AndroidPdfBackend(file))

    private val lock = kotlinx.coroutines.sync.Mutex()
    @Volatile private var closed = false
    private var resourcesClosed = false
    val count: Int = backend.count

    /** Страница [i] шириной [width] пикселей, на белом листе. */
    suspend fun render(i: Int, width: Int): android.graphics.Bitmap {
        if (closed) throw kotlinx.coroutines.CancellationException("PDF document closed")
        return lock.withLock {
            if (closed) throw kotlinx.coroutines.CancellationException("PDF document closed")
            withContext(Dispatchers.IO) { backend.renderPage(i, width) }
        }
    }

    suspend fun closeAsync() {
        closed = true
        withContext(NonCancellable + Dispatchers.IO) {
            lock.withLock { closeResources() }
        }
    }

    fun closeInBackground() {
        closed = true
        CoroutineScope(Dispatchers.IO).launch {
            lock.withLock { closeResources() }
        }
    }

    override fun close() {
        closed = true
        runBlocking(Dispatchers.IO) {
            lock.withLock { closeResources() }
        }
    }

    private fun closeResources() {
        if (resourcesClosed) return
        resourcesClosed = true
        runCatching { backend.close() }
        file.delete()
    }
}

private fun pdfErrorMessage(ctx: android.content.Context, error: Throwable): String = when (error) {
    is PdfPage.Invalid -> when (error.reason) {
        PdfPage.Check.TooLarge -> ctx.getString(R.string.pdf_too_large, PdfPage.MAX_BYTES / (1024 * 1024))
        PdfPage.Check.NotPdf, PdfPage.Check.Ok -> ctx.getString(R.string.pdf_not_a_pdf)
    }
    is PageServeClient.Failed -> when (error.code) {
        PageServeClient.FailureCode.TOO_LARGE -> ctx.getString(R.string.pdf_too_large, PdfPage.MAX_BYTES / (1024 * 1024))
        PageServeClient.FailureCode.TIMEOUT -> ctx.getString(R.string.mac_no_answer)
        PageServeClient.FailureCode.CHANNEL_CLOSED -> ctx.getString(R.string.link_dropped)
        PageServeClient.FailureCode.REMOTE -> error.message?.takeIf { it.isNotBlank() } ?: ctx.getString(R.string.pdf_unreadable)
        PageServeClient.FailureCode.REQUEST_TOO_LARGE, PageServeClient.FailureCode.CANCELLED -> ctx.getString(R.string.pdf_unreadable)
    }
    else -> ctx.getString(R.string.pdf_unreadable)
}

/** PDF без WebView (он PDF не показывает): байты по каналу → PdfRenderer; страницы рисуются по мере прокрутки. */
@Composable
internal fun PdfPages(
    path: String,
    rejoinKey: String,
    fetch: (String) -> PageServeClient.Response,
    modifier: Modifier,
    control: PageControl,
    onLoad: (WebLoad, String?) -> Unit,
    onBars: ((Boolean) -> Unit)?,
    barsHidden: Boolean = false,
    openDoc: (java.io.File) -> PdfDoc = ::PdfDoc,
) {
    val ctx = LocalContext.current
    var doc by remember(path) { mutableStateOf<PdfDoc?>(null) }
    var error by remember(path) { mutableStateOf<String?>(null) }
    var loaded by remember(path) { mutableStateOf(false) }
    var displayGeneration by remember(path) { mutableIntStateOf(0) }
    val reloads = remember(path) { MutableStateFlow(0) }
    val activeFetch = remember(path) { java.util.concurrent.atomic.AtomicReference<Job?>(null) }
    val reload: () -> Unit = remember(path) {
        {
            val previous = activeFetch.getAndSet(null)
            reloads.value = reloads.value + 1
            previous?.cancel()
        }
    }
    control.web = null
    control.reloadOriginal = reload
    DisposableEffect(control, reload) {
        onDispose { if (control.reloadOriginal === reload) control.reloadOriginal = null }
    }
    DisposableEffect(path) {
        onDispose {
            activeFetch.getAndSet(null)?.cancel()
            val toClose = doc
            doc = null
            toClose?.closeInBackground()
        }
    }

    // как iOS PanePages.rejoin: уже загруженный PDF на том же пути сохраняем при смене токена/перезапуске мака,
    // а упавшую или оборванную загрузку повторяем на новом канале
    var lastRejoin by remember(path) { mutableStateOf(rejoinKey) }
    LaunchedEffect(path, rejoinKey) {
        if (rejoinKey != lastRejoin) {
            lastRejoin = rejoinKey
            if (!loaded) reload()
        }
    }

    val bars = rememberUpdatedState(onBars)
    var toldBars by remember(path) { mutableStateOf(barsHidden) }
    var lastBarsHidden by remember(path) { mutableStateOf(barsHidden) }
    if (barsHidden != lastBarsHidden) {
        lastBarsHidden = barsHidden
        toldBars = barsHidden
    }
    fun tellBars(hidden: Boolean) {
        if (hidden != toldBars) {
            toldBars = hidden
            bars.value?.invoke(hidden)
        }
    }

    // один последовательный загрузчик на просмотрщик: повтор отменяет текущий fetch и схлопывает частые перезагрузки
    LaunchedEffect(path) {
        var started = -1
        while (isActive) {
            val target = reloads.value
            if (target == started) {
                reloads.first { it != started }
                continue
            }
            val previous = doc
            doc = null
            loaded = false
            previous?.closeAsync()
            // если за время закрытия пришёл новый reload или экран ушёл, устаревшее поколение не грузим
            if (!isActive) break
            if (reloads.value != target) continue
            started = target
            error = null
            tellBars(false)
            onLoad(WebLoad("loading"), path)

            val job = launch {
                var opened: PdfDoc? = null
                var staged: java.io.File? = null
                var published = false
                try {
                    val ready = withContext(Dispatchers.IO) {
                        val bytes = runInterruptible { fetch(path).body }
                        ensureActive()
                        PdfPage.requireValid(bytes)
                        ensureActive()
                        val file = java.io.File.createTempFile("page", ".pdf", ctx.cacheDir)
                        staged = file
                        file.writeBytes(bytes)
                        ensureActive()
                        openDoc(file).also { d ->
                            opened = d
                            staged = null
                            if (d.count <= 0) throw PdfPage.Invalid(PdfPage.Check.NotPdf)
                        }
                    }
                    if (!isActive || reloads.value != target) return@launch
                    doc = ready
                    published = true
                    displayGeneration++
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!isActive || reloads.value != target) return@launch
                    error = pdfErrorMessage(ctx, e)
                    onLoad(WebLoad("failed", error = error), path)
                } finally {
                    if (!published && (opened != null || staged != null)) {
                        // один неперебиваемый блок: без возврата в отменённый контекст между удалением и закрытием
                        withContext(NonCancellable + Dispatchers.IO) {
                            opened?.closeAsync()
                            staged?.delete()
                        }
                    }
                }
            }
            activeFetch.set(job)
            try {
                job.join()
            } finally {
                activeFetch.compareAndSet(job, null)
            }
        }
    }

    val width = ctx.resources.displayMetrics.widthPixels.coerceAtLeast(1)
    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer).testTag("page-pdf")) {
        val d = doc
        when {
            error != null -> Column(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(24.dp).testTag("page-error"),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.page_load_failed), style = MaterialTheme.typography.titleMedium)
                Text(error.orEmpty(), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = reload, Modifier.padding(top = 16.dp).testTag("pdf-retry")) {
                    Text(stringResource(R.string.retry))
                }
            }
            d == null -> CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("page-loading"))
            else -> androidx.compose.runtime.key(path, displayGeneration) {
                var reportedLoaded by remember(d) { mutableStateOf(false) }
                PdfPageList(
                    count = d.count,
                    onBars = onBars?.let { { hidden -> tellBars(hidden) } },
                    barsHidden = barsHidden,
                    modifier = Modifier.fillMaxSize(),
                ) { i ->
                    val bmp by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, d, i) {
                        value = try {
                            d.render(i, width).also {
                                if (doc === d && !reportedLoaded) {
                                    reportedLoaded = true
                                    loaded = true
                                    onLoad(WebLoad("loaded", path.substringAfterLast('/')), path)
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (doc === d) {
                                doc = null
                                loaded = false
                                d.closeInBackground()
                                tellBars(false)
                                error = pdfErrorMessage(ctx, e)
                                onLoad(WebLoad("failed", error = error), path)
                            }
                            null
                        }
                    }
                    val b = bmp
                    if (b == null) Box(Modifier.fillMaxWidth().aspectRatio(0.707f).background(Color.White).testTag("pdf-page-$i-loading"))
                    else androidx.compose.foundation.Image(
                        b.asImageBitmap(), null,
                        Modifier.fillMaxWidth().testTag("pdf-page-$i"),
                        contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
                    )
                }
            }
        }
    }
}

/** Список страниц PDF с щипком (1x..4x), двойным нажатием, панорамой и скрытием панелей при прокрутке. */
@Composable
internal fun PdfPageList(
    count: Int,
    onBars: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    barsHidden: Boolean = false,
    pageContent: @Composable (Int) -> Unit,
) {
    val ctx = LocalContext.current
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }

    val bars = rememberUpdatedState(onBars)
    val scrollBars = remember { dev.agdroid.core.ScrollBars((24 * ctx.resources.displayMetrics.density).toInt()) }
    var toldBars by remember { mutableStateOf(barsHidden) }
    var lastBarsHidden by remember { mutableStateOf(barsHidden) }
    if (barsHidden != lastBarsHidden) {
        lastBarsHidden = barsHidden
        toldBars = barsHidden
        if (!barsHidden) scrollBars.show()
    }
    fun tellBars(hidden: Boolean) {
        if (hidden != toldBars) {
            toldBars = hidden
            bars.value?.invoke(hidden)
        }
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val nestedScroll = remember(listState, scrollBars) {
        object : NestedScrollConnection {
            private fun atTop() = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (bars.value == null) return Offset.Zero
                val hidden = scrollBars.scrolled(if (atTop()) 0 else 1, (-consumed.y).roundToInt())
                // как в WebView: пока палец на экране, панели не меняют высоту списка под пальцем
                if (source != NestedScrollSource.UserInput) tellBars(hidden)
                return Offset.Zero
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (bars.value != null) {
                    if (atTop()) scrollBars.show()
                    tellBars(scrollBars.hidden)
                }
                return Velocity.Zero
            }
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (bars.value != null && atTop()) {
                    scrollBars.show()
                    tellBars(false)
                }
                return Velocity.Zero
            }
        }
    }

    fun verticalBounds(h: Float, targetScale: Float): ClosedFloatingPointRange<Float> {
        val info = listState.layoutInfo
        val fits = !listState.canScrollForward && !listState.canScrollBackward && info.visibleItemsInfo.isNotEmpty()
        val contentTop = if (fits) info.visibleItemsInfo.first().offset.toFloat() else 0f
        val contentBottom = if (fits) (info.visibleItemsInfo.last().offset + info.visibleItemsInfo.last().size).toFloat().coerceAtMost(h) else h
        return PdfPage.verticalTranslationBounds(h, contentTop, contentBottom, targetScale)
    }

    fun clampOffsets() {
        val w = viewport.width.toFloat()
        val h = viewport.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val maxX = (w * (scale - 1f)) / 2f
        offsetX = offsetX.coerceIn(-maxX, maxX)
        offsetY = offsetY.coerceIn(verticalBounds(h, scale))
    }

    // при замене заглушки коротким листом или смене размера экрана пережимаем сдвиг под реальные границы контента
    LaunchedEffect(listState) {
        androidx.compose.runtime.snapshotFlow {
            val info = listState.layoutInfo
            val fits = !listState.canScrollForward && !listState.canScrollBackward && info.visibleItemsInfo.isNotEmpty()
            val top = if (fits) info.visibleItemsInfo.first().offset else 0
            val bottom = if (fits) info.visibleItemsInfo.last().let { it.offset + it.size } else viewport.height
            Triple(viewport, fits, top to bottom)
        }.collect {
            clampOffsets()
        }
    }

    fun applyTransform(zoomChange: Float, panChange: Offset, centroid: Offset) {
        val w = viewport.width.toFloat()
        val h = viewport.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val oldScale = scale
        val newScale = (oldScale * zoomChange).coerceIn(1f, 4f)
        val maxX = (w * (newScale - 1f)) / 2f
        val yBounds = verticalBounds(h, newScale)
        val factor = newScale / oldScale
        val cx = if (centroid.isSpecified) centroid.x - w / 2f else 0f
        val cy = if (centroid.isSpecified) centroid.y - h / 2f else 0f
        val nextX = (offsetX - cx) * factor + cx + panChange.x
        val desiredY = (offsetY - cy) * factor + cy + panChange.y
        offsetX = nextX.coerceIn(-maxX, maxX)
        val clampedY = desiredY.coerceIn(yBounds)
        val leftoverY = desiredY - clampedY
        offsetY = clampedY
        scale = newScale
        if (newScale > 1f && leftoverY != 0f) {
            val scrolled = listState.dispatchRawDelta(-leftoverY / newScale)
            if (bars.value != null && scrolled != 0f) {
                val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
                scrollBars.scrolled(if (atTop) 0 else 1, scrolled.roundToInt())
            }
        }
    }

    fun onDoubleTap(tap: Offset) {
        if (scale > 1.05f) {
            scale = 1f
            offsetX = 0f
            offsetY = 0f
        } else {
            applyTransform(zoomChange = 2f, panChange = Offset.Zero, centroid = tap)
        }
    }

    Box(
        modifier
            .testTag("pdf-viewport")
            .clipToBounds()
            .onSizeChanged { viewport = it; clampOffsets() }
            .nestedScroll(nestedScroll)
            .pointerInput(listState) { detectTapGestures(onDoubleTap = { onDoubleTap(it) }) }
            .pointerInput(listState) {
                // на Initial перехватываем щипок и панорамирование в увеличении, а при 1x одним пальцем не трогаем — скроллит LazyColumn
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var zoom = 1f
                    var pan = Offset.Zero
                    var pastTouchSlop = false
                    val touchSlop = viewConfiguration.touchSlop
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pointerCount = event.changes.count { it.pressed }
                        if (pointerCount == 0) break
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        if (!pastTouchSlop) {
                            zoom *= zoomChange
                            pan += panChange
                            val centroidSize = event.calculateCentroidSize(useCurrent = false)
                            val zoomMotion = abs(1f - zoom) * centroidSize
                            val panMotion = pan.getDistance()
                            if (zoomMotion > touchSlop || (scale > 1f && panMotion > touchSlop) || (pointerCount > 1 && panMotion > touchSlop)) {
                                pastTouchSlop = true
                                applyTransform(zoom, pan, event.calculateCentroid(useCurrent = false))
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } else if (zoomChange != 1f || (scale > 1f && panChange != Offset.Zero) || (pointerCount > 1 && panChange != Offset.Zero)) {
                            applyTransform(zoomChange, panChange, event.calculateCentroid(useCurrent = false))
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                    if (pastTouchSlop && bars.value != null) {
                        if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) scrollBars.show()
                        tellBars(scrollBars.hidden)
                    }
                }
            }
    ) {
        androidx.compose.foundation.lazy.LazyColumn(
            state = listState,
            userScrollEnabled = scale <= 1f,
            // graphicsLayer до testTag, чтобы координаты узла и дочерних страниц отражали масштаб и сдвиг
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offsetX
                    translationY = offsetY
                }
                .testTag("pdf-list"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(count) { i -> pageContent(i) }
        }
    }
}
