package dev.agdroid.ui

import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

import android.annotation.SuppressLint
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.agdroid.core.ExternalPromptGate
import dev.agdroid.core.HtmlOrigin
import dev.agdroid.core.PageBridge
import dev.agdroid.core.PageNavigationAction
import dev.agdroid.core.PageNavigationDecision
import dev.agdroid.core.PageNavigationPolicy
import dev.agdroid.core.PageNavigationTarget
import dev.agdroid.core.PageWebConfigKey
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
import androidx.compose.foundation.verticalScroll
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import androidx.compose.foundation.layout.aspectRatio
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.UUID

/** Цвета страницы из темы приложения (04 §5.1). */
data class PageColors(val background: String, val foreground: String, val dark: Boolean) {
    fun css(styled: Boolean) = PageTheme.css(background, foreground, dark, PageTheme.palette(dark), styled)
}

private fun Color.hex() = "#%06x".format(toArgb() and 0xffffff)

@Composable
fun pageColors(backgroundColor: String? = null): PageColors {
    val mode by Appearance.theme
    val dark = resolveTheme(mode, isSystemInDarkTheme()) != ThemeMode.LIGHT
    val resolved = PageTheme.resolve(
        backgroundColor = backgroundColor,
        defaultBackground = MaterialTheme.colorScheme.background.hex(),
        defaultForeground = MaterialTheme.colorScheme.onBackground.hex(),
        defaultDark = dark,
        darkForeground = Palettes.dark.onBackground.hex(),
        lightForeground = Palettes.light.onBackground.hex(),
    )
    return PageColors(resolved.background, resolved.foreground, resolved.dark)
}

/**
 * Страница не получает файлы (как iOS `fileGuardScript`, 04 §5.8): клик по `<input type=file>`, брошенный и вставленный
 * файл гасятся. Поэтому `page.accept` телефон объявляет, а файлы в страницу не идут. `WebChromeClient.onShowFileChooser`
 * явно возвращает `false`, скрипт — второй слой; перетаскивание файлов снаружи режет ещё и `OnDragListener`.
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
    // прокрутили страницу вниз — панели уходят, вверх — возвращаются
    var barsHidden by remember(page?.page) { mutableStateOf(false) }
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
            PageWeb(
                page,
                link::fetch,
                bridge = link::bridge,
                ownSession = link.session,
                onClose = onBack,
                onBars = { barsHidden = it },
                barsHidden = barsHidden,
                interactive = phase is PageLink.Phase.Live || phase is PageLink.Phase.Reconnecting,
            )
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
    /** Страница сейчас видна и активна на экране; скрытая или перекрытая не показывает диалог внешней ссылки. */
    interactive: Boolean = true,
) {
    if (page.source is PageSource.Pdf) return PdfPages(page.source.path, fetch, modifier, onLoad)
    if (page.source is PageSource.Text) {
        val t = remember(page.page) { TextController(log = false, follow = false, path = page.source.path) }
        return TextPageView(page, fetch, null, t, modifier, onLoad = onLoad)
    }
    val links = page.markdownLinks?.takeIf { page.source is PageSource.Markdown }
    val bridged = bridge != null && PageBridge.bridged(page.source) && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
    val configKey = PageWebConfigKey(
        page = page.page,
        source = page.source,
        javascript = page.javascript,
        persistent = page.persistent,
        chromeless = page.chromeless,
        browse = page.browse,
        markdownLinks = links,
        refusesText = refusesText,
        bridged = bridged,
        ownSession = ownSession != null,
    )
    androidx.compose.runtime.key(configKey) {
        PageWebContent(
            page = page,
            fetch = fetch,
            modifier = modifier,
            showNavigation = showNavigation,
            control = control,
            onLoad = onLoad,
            stillOpen = stillOpen,
            bridge = bridge,
            ownSession = ownSession,
            onRefused = onRefused,
            refusesText = refusesText,
            onClose = onClose,
            onBars = onBars,
            barsHidden = barsHidden,
            takesBack = takesBack,
            interactive = interactive,
            links = links,
            bridged = bridged,
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PageWebContent(
    page: PresentationPage,
    fetch: (String) -> PageServeClient.Response,
    modifier: Modifier,
    showNavigation: Boolean,
    control: PageControl,
    onLoad: (WebLoad, String?) -> Unit,
    stillOpen: () -> Boolean,
    bridge: ((String) -> String)?,
    ownSession: String?,
    onRefused: ((String) -> Unit)?,
    refusesText: Boolean,
    onClose: (() -> Unit)?,
    onBars: ((Boolean) -> Unit)?,
    barsHidden: Boolean,
    takesBack: Boolean,
    interactive: Boolean,
    links: dev.agdroid.core.MarkdownLinks?,
    bridged: Boolean,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val colors = pageColors(page.backgroundColor)
    var web by remember { mutableStateOf<WebView?>(null) }
    var themeScript by remember { mutableStateOf<ScriptHandler?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var outside by remember { mutableStateOf<Uri?>(null) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    val promptGate = remember { ExternalPromptGate() }
    var resumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    val currentInteractive = rememberUpdatedState(interactive)
    val promptActive = interactive && resumed
    androidx.compose.runtime.SideEffect {
        promptGate.setOnScreen(promptActive)
    }
    LaunchedEffect(promptGate, promptActive) {
        promptGate.setOnScreen(promptActive)
        if (!promptActive) outside = null
    }
    DisposableEffect(lifecycleOwner, promptGate) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    resumed = true
                    promptGate.setOnScreen(currentInteractive.value)
                }
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    resumed = false
                    promptGate.setOnScreen(false)
                    outside = null
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            promptGate.setOnScreen(false)
            outside = null
        }
    }
    // включён только пока есть куда листать: иначе predictive back показал бы уход со страницы, а не случилось бы ничего
    androidx.activity.compose.BackHandler(enabled = takesBack && canBack) { web?.goBack() }
    val origin = PageOrigin.host(page.page)
    val ownOrigin = remember(origin) { HtmlOrigin("https", origin, 443) }
    val assets = remember { { name: String -> ctx.assets.open(name).bufferedReader().use { it.readText() } } }
    val document = page.source is PageSource.Document
    val docStart = remember { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }
    val nonce = remember { java.util.UUID.randomUUID().toString().replace("-", "") }
    val injectedScript = remember {
        buildString {
            if (bridged) append(PageBridge.script(page.javascript))
            if (refusesText && !docStart) append(dev.agdroid.core.Panels.TEXT_GUARD)
        }
    }
    val noScript = bridged && !page.javascript
    val currentColors = rememberUpdatedState(colors)
    val currentPage = rememberUpdatedState(page)
    val currentFetch = rememberUpdatedState(fetch)
    val currentBridge = rememberUpdatedState(bridge)
    val currentOnLoad = rememberUpdatedState(onLoad)
    val currentStillOpen = rememberUpdatedState(stillOpen)
    val currentOnRefused = rememberUpdatedState(onRefused)
    val closeCallback = rememberUpdatedState(onClose)
    /** Документ по ссылке markdown-страницы: только `.md` внутри `root`, собранный как первый; всё прочее — 404. */
    fun linkedMarkdown(path: String, mainFrame: Boolean): WebResourceResponse {
        fun refuse(why: String) = WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(why.toByteArray()))
        val src = (currentPage.value.source as PageSource.Markdown).path
        val file = if (MarkdownPage.normalize(path) == MarkdownPage.normalize(src)) src else MarkdownPage.linkedDocument(path, links!!.root)
        if (!mainFrame || file == null) return refuse("not a linked markdown file")
        return try {
            val html = kotlinx.coroutines.runBlocking { buildMarkdown(currentFetch.value, file, assets, currentColors.value.css(styled = true), links = true) }
            WebResourceResponse("text/html", "utf-8", 200, "OK", mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(html.toByteArray()))
        } catch (e: Exception) { refuse(e.message ?: e.toString()) }
    }
    fun handleNavigation(url: String, target: PageNavigationTarget, userActivated: Boolean): Boolean {
        val decision = PageNavigationPolicy.decide(PageNavigationAction(url, target, userActivated), currentPage.value)
        return when (decision) {
            PageNavigationDecision.ALLOW -> false
            PageNavigationDecision.OPEN_EXTERNAL -> {
                if (promptGate.request(url)) outside = Uri.parse(url)
                true
            }
            PageNavigationDecision.CANCEL -> true
        }
    }
    // адрес для мака — логический (путь на маке или URL), не наш выдуманный origin
    fun address(url: String?): String? = when {
        url == null -> null
        Uri.parse(url).host == origin -> Uri.parse(url).path?.takeIf { it.length > 1 } ?: when (val s = page.source) {
            is PageSource.Markdown -> s.path; is PageSource.Text -> s.path; is PageSource.Image -> s.path; is PageSource.Document -> s.path; else -> null }
        else -> url
    }

    val bars = rememberUpdatedState(onBars)
    val pendingPopups = remember { mutableListOf<() -> Unit>() }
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
                            android.view.MotionEvent.ACTION_DOWN -> {
                                touching = true
                                promptGate.onTouch()
                            }
                            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                                touching = false; lifted = android.os.SystemClock.uptimeMillis()
                                if (bars.value != null) tell(scroll.hidden)
                            }
                        }
                        taps?.onTouchEvent(e); false
                    }
                    setOnKeyListener { _, _, e ->
                        if (e.action == android.view.KeyEvent.ACTION_DOWN) promptGate.onTouch()
                        false
                    }
                    // свой JS у markdown и текста (рендер и прокрутка), у HTML и ссылки — по флагу страницы, у документа — никогда
                    // мосту нужен JavaScript и у страницы без --js: её собственные скрипты держит политика (PageBridge.noScriptPolicy)
                    val jsEnabled = !document && (page.javascript || bridged || page.source is PageSource.Markdown || page.source is PageSource.Text || page.source is PageSource.Image)
                    settings.javaScriptEnabled = jsEnabled
                    settings.domStorageEnabled = page.javascript && !document
                    settings.blockNetworkLoads = document
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    settings.setSupportZoom(true)
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.setSupportMultipleWindows(true)
                    runCatching { settings.isAlgorithmicDarkeningAllowed = false }
                    setBackgroundColor(android.graphics.Color.parseColor(colors.background))
                    // document-start guards for all frames without ever enabling JS on a --js off page
                    if (docStart && jsEnabled) {
                        WebViewCompat.addDocumentStartJavaScript(this, FILE_GUARD, setOf("*"))
                        if (refusesText) WebViewCompat.addDocumentStartJavaScript(this, dev.agdroid.core.Panels.TEXT_GUARD, setOf("*"))
                    }
                    // снаружи в страницу тащат только текст: файл (uri, картинка) не принимаем
                    setOnDragListener { _, e ->
                        e.action == android.view.DragEvent.ACTION_DRAG_STARTED && e.clipDescription?.let { d ->
                            (0 until d.mimeTypeCount).any { !d.getMimeType(it).startsWith("text/") }
                        } == true
                    }
                    val blockedMainUrls = java.util.Collections.synchronizedSet(mutableSetOf<String>())
                    val blockedMessage = c.getString(R.string.page_navigation_blocked)
                    webViewClient = object : WebViewClient() {
                        private fun blockedResponse(url: String, isForMainFrame: Boolean): WebResourceResponse {
                            if (isForMainFrame) blockedMainUrls.add(url)
                            return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                        }

                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                            val reqUrl = request.url.toString()
                            fun forbidden() = blockedResponse(reqUrl, request.isForMainFrame)
                            val p = currentPage.value
                            if (p.source is PageSource.Document) return forbidden()
                            val reqOrigin = HtmlOrigin.parse(reqUrl)
                            if (request.url.host.equals(origin, ignoreCase = true)) {
                                if (reqOrigin != ownOrigin) return forbidden()
                                val path = request.url.path ?: return forbidden()
                                if (p.source is PageSource.Markdown) {
                                    return if (links != null) linkedMarkdown(path, request.isForMainFrame) else forbidden()
                                }
                                if (p.source !is PageSource.File) return forbidden()
                                return try {
                                    val r = currentFetch.value(path)
                                    val (mime, charset) = r.mimeType.split(";").let { it[0].trim() to it.getOrNull(1)?.substringAfter("charset=")?.trim() }
                                    val body = if (mime == "text/html" && request.isForMainFrame)
                                        injectTheme(r.body.toString(Charsets.UTF_8), currentColors.value.css(styled = true), nonce.takeIf { bridged },
                                            injectedScript, noScript).toByteArray() else r.body
                                    val csp = if (noScript) PageBridge.noScriptPolicy(nonce) else "frame-src 'self'"
                                    val headers = mapOf("Cache-Control" to "no-store", "Content-Security-Policy" to csp)
                                    WebResourceResponse(mime, charset ?: if (mime.startsWith("text/")) "utf-8" else null, 200, "OK",
                                        headers, ByteArrayInputStream(body))
                                } catch (e: Exception) {
                                    WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream((e.message ?: "").toByteArray()))
                                }
                            }
                            if (PageNavigationPolicy.shouldBlockIntercepted(reqUrl, request.isForMainFrame, request.requestHeaders.orEmpty(), p)) {
                                return forbidden()
                            }
                            return null
                        }

                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            val target = if (request.isForMainFrame) PageNavigationTarget.MAIN_FRAME else PageNavigationTarget.SUBFRAME
                            return handleNavigation(request.url.toString(), target, request.hasGesture())
                        }

                        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                            if (url != null && blockedMainUrls.contains(url)) {
                                error = blockedMessage; loading = false
                                currentOnLoad.value(WebLoad("failed", error = error, canGoBack = view.canGoBack(), canGoForward = view.canGoForward()), address(url))
                                return
                            }
                            loading = true; error = null
                            currentOnLoad.value(WebLoad("loading", canGoBack = view.canGoBack(), canGoForward = view.canGoForward()), address(url))
                        }
                        // и pushState одностраничного приложения: страница со списком и карточкой не перезагружается
                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                            canBack = view.canGoBack(); canForward = view.canGoForward()
                        }
                        override fun onPageFinished(view: WebView, url: String?) {
                            loading = false; canBack = view.canGoBack(); canForward = view.canGoForward()
                            if (url != null && blockedMainUrls.remove(url)) {
                                if (error == null) {
                                    error = blockedMessage
                                    currentOnLoad.value(WebLoad("failed", error = error, canGoBack = canBack, canGoForward = canForward), address(url))
                                }
                                return
                            }
                            // у документа из loadData WebView подставляет в заголовок адрес («about:blank»): это не заголовок
                            // без <title> WebView отдаёт адрес (у своего хоста — без схемы): это не заголовок.
                            // Markdown со ссылками называем текущим файлом, как строку в полосе.
                            val title = view.title?.takeIf { it.isNotBlank() && it != "about:blank" && it != url && !it.startsWith("https://$origin") && !it.startsWith(origin) }
                                ?: if (links != null) address(url)?.substringAfterLast('/') else null
                            if (error == null) currentOnLoad.value(WebLoad("loaded", title, canGoBack = canBack, canGoForward = canForward), address(url))
                        }
                        override fun onReceivedError(view: WebView, request: WebResourceRequest, e: WebResourceError) {
                            if (request.isForMainFrame) {
                                error = e.description?.toString(); loading = false
                                currentOnLoad.value(WebLoad("failed", error = error, canGoBack = view.canGoBack(), canGoForward = view.canGoForward()), address(request.url.toString()))
                            }
                        }
                        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, r: WebResourceResponse) {
                            if (!request.isForMainFrame) return
                            val reqUrl = request.url.toString()
                            if (blockedMainUrls.contains(reqUrl)) {
                                if (error == null) {
                                    error = blockedMessage; loading = false
                                    currentOnLoad.value(WebLoad("failed", error = error, canGoBack = view.canGoBack(), canGoForward = view.canGoForward()), address(reqUrl))
                                }
                                return
                            }
                            if (request.url.host == origin) {
                                error = "${r.statusCode} ${r.reasonPhrase}"; loading = false
                                currentOnLoad.value(WebLoad("failed", error = error), address(reqUrl))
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
                                val (result, error) = try { PageBridge.reply(currentBridge.value!!(body.toString())) }
                                    catch (e: PageServeClient.Failed) {
                                        val why = e.message ?: "request failed"
                                        currentOnRefused.value?.let { tell -> android.os.Handler(android.os.Looper.getMainLooper()).post { tell(why) } }
                                        null to why
                                    }
                                    catch (e: Exception) { null to (e.message ?: "request failed") }
                                answer(result, error)
                            }
                        }
                    }
                    webChromeClient = object : android.webkit.WebChromeClient() {
                        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult): Boolean {
                            result.cancel()
                            return true
                        }
                        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult): Boolean {
                            result.cancel()
                            return true
                        }
                        override fun onJsPrompt(view: WebView?, url: String?, message: String?, defaultValue: String?, result: android.webkit.JsPromptResult): Boolean {
                            result.cancel()
                            return true
                        }
                        override fun onShowFileChooser(
                            webView: WebView?,
                            filePathCallback: android.webkit.ValueCallback<Array<Uri>>?,
                            fileChooserParams: FileChooserParams?,
                        ): Boolean = false
                        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                            if (!isUserGesture) return false
                            val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                            val popup = WebView(view.context)
                            var disposed = false
                            lateinit var dispose: () -> Unit
                            dispose = {
                                if (!disposed) {
                                    disposed = true
                                    pendingPopups.remove(dispose)
                                    popup.stopLoading()
                                    popup.destroy()
                                }
                            }
                            pendingPopups += dispose
                            popup.settings.javaScriptEnabled = false
                            popup.settings.blockNetworkLoads = true
                            popup.settings.allowFileAccess = false
                            popup.settings.allowContentAccess = false
                            popup.webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse =
                                    WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                                override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                                    handleNavigation(request.url.toString(), PageNavigationTarget.NEW_WINDOW, userActivated = true)
                                    dispose()
                                    return true
                                }
                                override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                                    if (url != null && url != "about:blank") {
                                        handleNavigation(url, PageNavigationTarget.NEW_WINDOW, userActivated = true)
                                        dispose()
                                    }
                                }
                            }
                            transport.webView = popup
                            resultMsg.sendToTarget()
                            view.postDelayed({ dispose() }, 2000)
                            return true
                        }
                        override fun onCloseWindow(window: WebView?) {
                            android.os.Handler(android.os.Looper.getMainLooper()).post { closeCallback.value?.invoke() }
                        }
                    }
                    web = this
                    control.web = this
                }
            }, update = {
                it.setBackgroundColor(android.graphics.Color.parseColor(colors.background))
            }, onRelease = {
                pendingPopups.toList().forEach { dispose -> dispose() }
                themeScript?.remove(); themeScript = null
                if (control.web === it) control.web = null
                it.destroy()
                if (!page.persistent && !currentStillOpen.value()) PageProfiles.drop(page.page)
            })
            if (error != null) {
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(16.dp).testTag("page-error"),
                    verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.page_load_failed), style = MaterialTheme.typography.titleMedium)
                        Text(error.orEmpty(), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(onClick = { error = null; control.reloadOriginal() }, Modifier.padding(top = 12.dp).testTag("page-reload")) { Text(stringResource(R.string.page_reload)) }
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
                is PageSource.Url -> withContext(Dispatchers.Main) {
                    if (docStart && page.javascript) {
                        themeScript?.remove()
                        themeScript = WebViewCompat.addDocumentStartJavaScript(w, PageTheme.script(colors.css(styled = false)), setOf("*"))
                    }
                    w.loadUrl(s.url)
                }
                is PageSource.File -> withContext(Dispatchers.Main) { w.loadUrl(PageOrigin.url(page.page, s.path)) }
                is PageSource.Markdown -> if (links != null) {
                    // со ссылками — настоящая навигация: каждый .md собирает перехват, история и «назад» у WebView
                    withContext(Dispatchers.Main) { w.loadUrl(PageOrigin.url(page.page, s.path)) }
                } else {
                    loading = true
                    val html = buildMarkdown(currentFetch.value, s.path, assets, colors.css(styled = true))
                    withContext(Dispatchers.Main) { w.loadDataWithBaseURL(base, html, "text/html", "utf-8", null) }
                }
                is PageSource.Image -> {
                    loading = true
                    val r = withContext(Dispatchers.IO) { currentFetch.value(s.path) }
                    require(r.body.size <= MarkdownPage.MAX_IMAGE_BYTES) { "image is over 32 MiB" }
                    val mime = r.mimeType.substringBefore(';').trim().takeIf { it.startsWith("image/") } ?: "image/png"
                    val uri = "data:$mime;base64," + java.util.Base64.getEncoder().encodeToString(r.body)
                    withContext(Dispatchers.Main) { w.loadDataWithBaseURL(base, imageHtml(uri, colors.css(styled = false)), "text/html", "utf-8", null) }
                }
                is PageSource.Text -> {
                    loading = true
                    val text = withContext(Dispatchers.IO) { currentFetch.value(s.path).body }
                    require(text.size <= MarkdownPage.MAX_BYTES) { "text is over 4 MiB" }
                    val html = textHtml(text.toString(Charsets.UTF_8), s.line, colors.css(styled = true))
                    withContext(Dispatchers.Main) { w.loadDataWithBaseURL(base, html, "text/html", "utf-8", null) }
                }
                is PageSource.Document -> {
                    loading = true
                    val html = withContext(Dispatchers.IO) { currentFetch.value(s.path).body }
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
            currentOnLoad.value(WebLoad("failed", error = error), null)
        }
    }

    outside.takeIf { promptActive }?.let { u ->
        AlertDialog(
            onDismissRequest = { promptGate.answer(false); outside = null },
            title = { Text(stringResource(R.string.page_open_browser)) },
            text = { Text(u.toString()) },
            confirmButton = {
                TextButton(onClick = {
                    val approved = if (promptGate.onScreen) promptGate.answer(true) else { promptGate.answer(false); null }
                    outside = null
                    approved?.let { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it))) } }
                }) { Text(stringResource(R.string.open)) }
            },
            dismissButton = {
                TextButton(onClick = { promptGate.answer(false); outside = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

/** Открытый PDF: рендерер не потокобезопасен и держит одну страницу — доступ под замком. */
class PdfDoc(private val file: java.io.File) : AutoCloseable {
    private val fd = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = android.graphics.pdf.PdfRenderer(fd)
    private val lock = kotlinx.coroutines.sync.Mutex()
    val count get() = renderer.pageCount

    /** Страница [i] шириной [width] пикселей, на белом листе. */
    suspend fun render(i: Int, width: Int): android.graphics.Bitmap = lock.withLock {
        withContext(Dispatchers.IO) {
            renderer.openPage(i).use { p ->
                val h = (p.height.toFloat() * width / p.width).toInt().coerceIn(1, 8192)
                android.graphics.Bitmap.createBitmap(width, h, android.graphics.Bitmap.Config.ARGB_8888).also { b ->
                    b.eraseColor(android.graphics.Color.WHITE)
                    p.render(b, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        }
    }

    override fun close() { runCatching { renderer.close() }; runCatching { fd.close() }; file.delete() }
}

/** PDF без WebView (он PDF не показывает): байты по каналу → PdfRenderer; страницы рисуются по мере прокрутки. */
@Composable
private fun PdfPages(path: String, fetch: (String) -> PageServeClient.Response, modifier: Modifier, onLoad: (WebLoad, String?) -> Unit) {
    val ctx = LocalContext.current
    var doc by remember { mutableStateOf<PdfDoc?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    DisposableEffect(path) { onDispose { doc?.close(); doc = null } }
    LaunchedEffect(path) {
        onLoad(WebLoad("loading"), path)
        try {
            doc = withContext(Dispatchers.IO) {
                val bytes = fetch(path).body
                require(bytes.size >= 4 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "%PDF") { "not a PDF" }
                PdfDoc(java.io.File.createTempFile("page", ".pdf", ctx.cacheDir).apply { writeBytes(bytes) })
            }
            onLoad(WebLoad("loaded", path.substringAfterLast('/')), path)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.toString()
            onLoad(WebLoad("failed", error = error), path)
        }
    }
    val width = ctx.resources.displayMetrics.widthPixels
    Box(modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainer).testTag("page-pdf")) {
        val d = doc
        when {
            error != null -> Text(stringResource(R.string.page_load_failed) + "\n" + error, Modifier.align(Alignment.Center).padding(24.dp))
            d == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            else -> androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(d.count) { i ->
                    val bmp by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(null, d, i) { value = runCatching { d.render(i, width) }.getOrNull() }
                    val b = bmp
                    if (b == null) Box(Modifier.fillMaxWidth().aspectRatio(0.707f).background(Color.White))
                    else androidx.compose.foundation.Image(b.asImageBitmap(), null, Modifier.fillMaxWidth(), contentScale = androidx.compose.ui.layout.ContentScale.FillWidth)
                }
            }
        }
    }
}
