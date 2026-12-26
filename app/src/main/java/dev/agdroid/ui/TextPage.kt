package dev.agdroid.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.agdroid.R
import dev.agdroid.core.DiffPage
import dev.agdroid.core.JsonLines
import dev.agdroid.core.LogReport
import dev.agdroid.core.LogTail
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.core.TextPage
import dev.agdroid.core.TextState
import dev.agdroid.ssh.PageServeClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlin.coroutines.resume

/**
 * Текстовая и лог-страница (04 §5.7): поиск, перенос строк, у лога — слежение за концом файла.
 * Те же действия приходят с мака (`agtermctl session overlay search|wrap|follow`) и отвечаются `page.result` (§3.3.7).
 * Все вызовы — с главного потока.
 */
class TextController(log: Boolean, follow: Boolean, seed: dev.agdroid.core.TextSeed? = null, path: String = "") {
    /** diff — шаги по изменениям и файлам; JSON Lines — раскладка записей. Только у статичной страницы, лог всегда как есть. */
    val isDiff = !log && TextPage.isDiff(path)
    val isJsonLines = !log && TextPage.isJsonLines(path)
    /** CSV или TSV открывается колонками, как у мака; состояние, присланное маком, главнее. */
    val isTable = !log && TextPage.isTable(path)
    private val tsv = TextPage.isTsv(path)
    val expandable = isJsonLines || isTable
    private val _state = MutableStateFlow(TextState(following = if (log) follow else null, log = if (log) LogReport() else null,
        expand = when { isTable -> true; isJsonLines -> false; else -> null })
        .let { seed?.state(it) ?: it })
    val state: StateFlow<TextState> = _state
    val isLog = log
    private var raw: String? = null
    private var sections: List<DiffPage.Section> = emptyList()
    internal var web: WebView? = null
    internal var ready = CompletableDeferred<Unit>()
    /** Пользователь или мак сменил состояние — экран сообщает маку `page.state`. */
    var onChange: (TextState) -> Unit = {}
    /** Мак открыл поиск — экрану показать поле. */
    val searchOpen = MutableStateFlow(_state.value.query != null)

    private fun set(f: (TextState) -> TextState) { val n = f(_state.value); if (n != _state.value) { _state.value = n; onChange(n) } }

    internal suspend fun js(expr: String): String? {
        ready.await()
        val w = web ?: return null
        return suspendCancellableCoroutine { c -> w.evaluateJavascript(expr) { c.resume(it) } }
    }

    private fun pair(r: String?): Pair<Int, Int> {
        val a = r?.let { runCatching { Json.parseToJsonElement(it) as JsonArray }.getOrNull() }
        return ((a?.getOrNull(0) as? JsonPrimitive)?.intOrNull ?: 0) to ((a?.getOrNull(1) as? JsonPrimitive)?.intOrNull ?: 0)
    }

    suspend fun search(query: String) {
        val q = query.take(TextState.MAX_QUERY)
        if (q.isEmpty()) { closeSearch(); return }
        searchOpen.value = true
        val (cur, n) = pair(js("agSearch(${Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(q))})"))
        set { it.copy(query = q, revision = if (it.query == q) it.revision else it.revision + 1, matches = n, current = cur.takeIf { n > 0 }) }
    }

    suspend fun closeSearch() {
        searchOpen.value = false
        js("agSearch('')")
        set { if (it.query == null) it else it.copy(query = null, revision = it.revision + 1, matches = null, current = null) }
    }

    /** Следующее/предыдущее совпадение; null — запроса нет. */
    suspend fun step(forward: Boolean): Pair<Int, Int>? {
        if (_state.value.query == null) return null
        val (cur, n) = pair(js("agStep($forward)"))
        set { it.copy(matches = n, current = cur.takeIf { n > 0 }) }
        return cur to n
    }

    suspend fun setWrap(value: Boolean) { js("agWrap($value)"); set { it.copy(wrap = value) } }

    suspend fun setFollowing(value: Boolean) {
        if (!isLog) return
        set { it.copy(following = value) }
        js("agFollow($value)")
    }

    internal fun scrolled(atBottom: Boolean) { if (isLog && _state.value.following != atBottom) set { it.copy(following = atBottom) } }
    internal fun report(r: LogReport) = set { it.copy(log = r) }

    /** Текст после замены (новый хвост): совпадения пересчитаны страницей. */
    internal suspend fun show(text: String) {
        raw = text
        var shown = text
        val laid = _state.value.expand == true
        if (isJsonLines && laid) shown = JsonLines.format(text, TextPage.MAX_BYTES).text
        if (isTable && laid) shown = dev.agdroid.core.DelimitedText.format(text, tsv, TextPage.MAX_TABLE_BYTES).text
        if (isTable) js("agTable($laid)")
        if (isDiff) {
            shown = shown.replace("\r\n", "\n").replace('\r', '\n')
            val lines = shown.split('\n')
            val kinds = DiffPage.kinds(lines)
            val blocks = DiffPage.blocks(kinds)
            sections = DiffPage.sections(shown)
            js("agDiff(${str(String(kinds))},${Json.encodeToString(blocks.map { listOf(it[0], it[1]) })},${Json.encodeToString(sections.map { it.line })})")
            set { st -> st.copy(changes = TextState.Changes(blocks.size, 0),
                files = sections.firstOrNull()?.let { TextState.Files(sections.size, 1, it.path) }) }
        }
        val (cur, n) = pair(js("agUpdate(${str(shown)})"))
        if (_state.value.query != null) set { it.copy(matches = n, current = cur.takeIf { n > 0 }) }
    }

    private fun str(v: String) = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(v))

    /** Разложить или собрать записи JSON Lines: страница перерисовывается, поиск пересчитывается. */
    suspend fun setExpand(value: Boolean) {
        if (!expandable) return
        set { it.copy(expand = value) }
        raw?.let { show(it) }
        _state.value.query?.let { search(it) }
    }

    /** Следующее/предыдущее изменение diff: (текущее с 1, всего); null — изменений нет. */
    suspend fun stepChange(forward: Boolean): TextState.Changes? {
        val total = _state.value.changes?.count ?: 0
        if (!isDiff || total == 0) return null
        val r = js("agChange($forward)")
        val a = r?.let { runCatching { Json.parseToJsonElement(it) as JsonArray }.getOrNull() }
        val cur = (a?.getOrNull(0) as? JsonPrimitive)?.intOrNull ?: return null
        val file = (a.getOrNull(1) as? JsonPrimitive)?.intOrNull ?: 0
        val ch = TextState.Changes(total, cur)
        set { it.copy(changes = ch, files = fileState(file) ?: it.files) }
        return ch
    }

    /** Перейти к файлу патча: номер с 1 или путь, как в списке; null — такого нет. */
    suspend fun goFile(target: String): TextState.Files? {
        val index = if (target.isNotEmpty() && target.all { it.isDigit() }) target.toIntOrNull()?.minus(1) ?: -1
            else sections.indexOfFirst { it.path == target }
        if (index !in sections.indices) return null
        js("agFile($index)")
        val f = fileState(index + 1)
        set { it.copy(files = f) }
        return f
    }

    private fun fileState(n: Int) = sections.getOrNull(n - 1)?.let { TextState.Files(sections.size, n, it.path) }
    val fileList: List<String> get() = sections.map { it.path }
}

/** HTML текстовой страницы: строки — span#L<n>, поиск подсвечивает mark, перенос — класс на body. */
fun textPageHtml(css: String): String = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<style id="agterm-theme">$css</style><style>
html{background-color:var(--agterm-background)}body{margin:0;padding:8px 10px 24px}
pre{margin:0;font:12px/1.45 ui-monospace,monospace;white-space:pre}
body.wrap pre{white-space:pre-wrap;overflow-wrap:anywhere}
mark{background:color-mix(in srgb, var(--agterm-color-3) 45%, transparent);color:inherit;border-radius:2px}
mark.cur{background:var(--agterm-color-3);color:var(--agterm-background)}
.jump{background:color-mix(in srgb, var(--agterm-color-3) 30%, transparent)}
.empty{opacity:.6;font:13px sans-serif}
.da{color:var(--agterm-color-2)}.dd{color:var(--agterm-color-1)}.dh{color:var(--agterm-color-4)}
.chg{background:color-mix(in srgb, var(--agterm-color-3) 22%, transparent)}
body.table #L1{font-weight:bold;position:sticky;top:0;display:inline-block;min-width:100%;background:var(--agterm-background);border-bottom:1px solid color-mix(in srgb, currentColor 25%, transparent)}
</style></head><body><pre id="t"></pre><script>
var T='',Q='',cur=0,n=0,follow=false,touch=0,K='',B=[],S=[],bc=-1;
var CLS={'+':'da','-':'dd','h':'dh'};
function cls(i){var c=CLS[K.charAt(i)]||'';if(bc>=0&&i>=B[bc][0]&&i<=B[bc][1])c+=(c?' ':'')+'chg';return c?' class="'+c+'"':''}
function esc(s){return s.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;')}
function rx(q){return new RegExp(q.replace(/[.*+?^${'$'}{}()|[\]\\]/g,'\\${'$'}&'),'gi')}
function render(){var lines=T.split('\n');if(T.endsWith('\n'))lines.pop();var r=Q?rx(Q):null;n=0;
 document.getElementById('t').innerHTML=lines.map(function(l,i){var h;if(r){var o='',p=0,m;r.lastIndex=0;
  while((m=r.exec(l))){if(!m[0].length){r.lastIndex++;continue}o+=esc(l.slice(p,m.index))+'<mark id="m'+(++n)+'">'+esc(m[0])+'</mark>';p=m.index+m[0].length}
  h=o+esc(l.slice(p))}else h=esc(l);return '<span id="L'+(i+1)+'"'+cls(i)+'>'+h+'</span>'}).join('\n');
 if(cur>n)cur=n;if(n&&!cur)cur=1;mark(false)}
function mark(scroll){var o=document.querySelector('mark.cur');if(o)o.className='';if(!cur)return;var e=document.getElementById('m'+cur);if(!e)return;e.className='cur';
 if(scroll)e.scrollIntoView({block:'center',inline:'center'})}
function bottom(){window.scrollTo(0,document.documentElement.scrollHeight)}
function agUpdate(t){var y=window.scrollY;T=t;render();if(follow)bottom();else window.scrollTo(window.scrollX,y);return [cur,n]}
function agSearch(q){Q=q;cur=q?1:0;render();if(n){follow=false;mark(true)}return [cur,n]}
function agStep(f){if(!n)return [0,0];cur=f?cur%n+1:(cur-2+n)%n+1;follow=false;mark(true);return [cur,n]}
function agWrap(w){document.body.classList.toggle('wrap',w);if(follow)bottom()}
function agFollow(f){follow=f;if(f)bottom()}
function agTable(t){document.body.classList.toggle('table',t)}
function agDiff(k,b,s){K=k;B=b;S=s;bc=-1}
function top0(i){var e=document.getElementById('L'+(i+1));return e?e.getBoundingClientRect().top+scrollY:0}
function shown(b){var t=top0(b[0]),e=top0(b[1])+20;return e>scrollY&&t<scrollY+innerHeight}
function fileOf(i){var f=0;for(var j=0;j<S.length;j++)if(S[j]<=i)f=j+1;return f}
function paint(){for(var i=0;i<B.length;i++)for(var l=B[i][0];l<=B[i][1];l++){var e=document.getElementById('L'+(l+1));if(!e)continue;
 var c=(CLS[K.charAt(l)]||'')+(i===bc?' chg':'');e.className=c.trim()}}
function agChange(f){var c=B.length;if(!c)return [0,0];
 if(bc>=0&&shown(B[bc]))bc=(bc+(f?1:c-1))%c;else{var below=-1;for(var i=0;i<c;i++)if(top0(B[i][0])>=scrollY){below=i;break}
  if(f)bc=below<0?0:below;else{bc=(below<0?c:below)-1;if(bc<0)bc=c-1}}
 paint();follow=false;var t=top0(B[bc][0]);if(t<scrollY||t+20>scrollY+innerHeight)window.scrollTo(scrollX,t-innerHeight/3);
 return [bc+1,fileOf(B[bc][0])]}
function agFile(i){var t=top0(S[i]);follow=false;window.scrollTo(0,t-4)}
function agLine(l){var e=document.getElementById('L'+l);if(e){e.className='jump';e.scrollIntoView({block:'center'})}}
addEventListener('touchstart',function(){touch=Date.now()+1e9},{passive:true});
addEventListener('touchend',function(){touch=Date.now()+700},{passive:true});
addEventListener('scroll',function(){if(Date.now()>touch)return;var at=innerHeight+scrollY>=document.documentElement.scrollHeight-4;
 if(at!==follow){follow=at;Agdroid.scrolled(at)}},{passive:true});
</script></body></html>"""

/**
 * Текстовая страница: файл целиком или, у лога, хвост раз в секунду, пока страница следит за концом и видна ([active]).
 * [tail] — чтение хвоста через канал (null — не лог).
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun TextPageView(
    page: PresentationPage,
    fetch: (String) -> PageServeClient.Response,
    tail: ((kotlinx.serialization.json.JsonObject?) -> PageServeClient.LogRead?)?,
    controller: TextController,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    onLoad: (WebLoad, String?) -> Unit = { _, _ -> },
    onRetry: (() -> Unit)? = null,
) {
    val src = page.source as PageSource.Text
    val colors = pageColors()
    val state by controller.state.collectAsState()
    val searchOpen by controller.searchOpen.collectAsState()
    val scope = rememberCoroutineScope()
    var loadedOnce by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(active) {
        if (!active) controller.web?.clearFocus()
    }

    Column(modifier.fillMaxSize()) {
        TextTools(controller, state, searchOpen, active = active, onSearch = { scope.launch { controller.search(it) } },
            onOpenSearch = { if (active) controller.searchOpen.value = true })
        Box(Modifier.weight(1f).fillMaxWidth().background(Color(android.graphics.Color.parseColor(colors.background)))) {
            AndroidView(modifier = Modifier.fillMaxSize().testTag("page-text"), factory = { c ->
                WebView(c).apply {
                    settings.javaScriptEnabled = true
                    settings.blockNetworkLoads = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    runCatching { settings.isAlgorithmicDarkeningAllowed = false }
                    setBackgroundColor(android.graphics.Color.parseColor(colors.background))
                    val main = Handler(Looper.getMainLooper())
                    addJavascriptInterface(object {
                        @JavascriptInterface fun scrolled(at: Boolean) { main.post { controller.scrolled(at) } }
                    }, "Agdroid")
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String?) { controller.ready.complete(Unit) }
                    }
                    controller.ready = CompletableDeferred()
                    controller.web = this
                    loadDataWithBaseURL("https://text.agterm-page.invalid/", textPageHtml(colors.css(styled = true)), "text/html", "utf-8", null)
                }
            }, onRelease = { controller.web = null; it.destroy() })
            error?.let {
                Column(
                    Modifier.align(Alignment.Center).padding(24.dp).testTag("page-error"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(it, color = MaterialTheme.colorScheme.error)
                    if (onRetry != null) {
                        androidx.compose.material3.Button(onClick = { if (active) onRetry() }, Modifier.padding(top = 16.dp), enabled = active) {
                            Text(stringResource(R.string.page_reload))
                        }
                    }
                }
            }
        }
    }

    // начальные перенос и слежение
    LaunchedEffect(controller) {
        controller.js("agWrap(${state.wrap})")
        if (controller.isLog) controller.js("agFollow(${state.following == true})")
    }
    // после перезагрузки страница новая: вернуть поиск
    LaunchedEffect(controller, loadedOnce) { state.query?.let { if (loadedOnce || tail == null) controller.search(it) } }

    if (tail == null) LaunchedEffect(page.page) {
        try {
            val body = withContext(Dispatchers.IO) { fetch(src.path).body }
            require(body.size <= TextPage.MAX_BYTES) { "text is over 4 MiB" }
            controller.show(body.toString(Charsets.UTF_8))
            src.line?.let { controller.js("agLine($it)") }
            onLoad(WebLoad("loaded", title = null), src.path)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            error = e.message ?: e.toString(); onLoad(WebLoad("failed", error = error), src.path)
        }
    } else {
        val following = state.following == true
        val maxLines = page.textLog?.tail ?: TextPage.DEFAULT_TAIL
        LaunchedEffect(page.page, following && active) {
            var stamp: kotlinx.serialization.json.JsonObject? = null
            var report = state.log ?: LogReport()
            // первый раз читаем всегда; дальше — раз в секунду, пока следим и страница видна
            if (loadedOnce && !(following && active)) return@LaunchedEffect
            while (true) {
                try {
                    val read = withContext(Dispatchers.IO) { tail(stamp) }
                    if (read != null) {
                        stamp = read.stamp
                        val snap = LogTail.snapshot(read.bytes, read.offset, maxLines)
                        report = if (snap == null) report.copy(unreadable = true, waiting = false)
                        else { controller.show(snap.text); LogReport(snap.lines, snap.clipped) }
                        controller.report(report)
                    }
                    if (!loadedOnce) { loadedOnce = true; onLoad(WebLoad("loaded", title = null), src.path) }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) {
                    stamp = null
                    report = report.copy(waiting = true, unreadable = false); controller.report(report)
                    if (!loadedOnce) { loadedOnce = true; onLoad(WebLoad("loaded", title = null), src.path) }
                }
                if (!(following && active)) break
                delay(1000)
            }
        }
    }
}

@Composable
internal fun TextTools(
    c: TextController,
    s: TextState,
    searchOpen: Boolean,
    onSearch: (String) -> Unit,
    onOpenSearch: () -> Unit,
    active: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(s.query.orEmpty()) }
    // эхо своих же запросов приходит с опозданием и затирало бы набранное: из состояния берём только чужой запрос (мака)
    val sent = remember { mutableSetOf<String>() }
    LaunchedEffect(s.query) { val q = s.query; if (q != null && q != query && q !in sent) query = q }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { if (active) onOpenSearch() }, Modifier.testTag("text-search"), enabled = active) { Icon(Icons.Filled.Search, stringResource(R.string.text_search)) }
            IconToggleButton(s.wrap, { v -> if (active) scope.launch { c.setWrap(v) } }, Modifier.testTag("text-wrap"), enabled = active) {
                Icon(Icons.AutoMirrored.Filled.WrapText, stringResource(R.string.text_wrap),
                    tint = if (s.wrap) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (c.expandable) {
                IconToggleButton(s.expand == true, { v -> if (active) scope.launch { c.setExpand(v) } }, Modifier.testTag("text-expand"), enabled = active) {
                    Icon(when { c.isTable -> Icons.Filled.ViewColumn; s.expand == true -> Icons.Filled.UnfoldLess; else -> Icons.Filled.UnfoldMore },
                        stringResource(if (c.isTable) R.string.text_columns else R.string.text_expand),
                        tint = if (s.expand == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val ch = s.changes
            if (c.isDiff && ch != null && ch.count > 0) {
                IconButton(onClick = { if (active) scope.launch { c.stepChange(false) } }, Modifier.testTag("text-change-prev"), enabled = active) {
                    Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.text_change_prev)) }
                IconButton(onClick = { if (active) scope.launch { c.stepChange(true) } }, Modifier.testTag("text-change-next"), enabled = active) {
                    Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.text_change_next)) }
                Text(if (ch.current == 0) pluralStringResource(R.plurals.text_changes, ch.count, ch.count)
                    else stringResource(R.string.text_change_of, ch.current, ch.count),
                    Modifier.testTag("text-changes"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val log = s.log
            Text(
                when {
                    log == null -> ""
                    log.unreadable -> stringResource(R.string.log_unreadable)
                    log.waiting -> stringResource(R.string.log_waiting)
                    else -> stringResource(R.string.log_lines, log.lines)
                },
                Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val files = s.files
            if (c.isDiff && files != null && files.count > 1) {
                var menu by remember { mutableStateOf(false) }
                LaunchedEffect(active) { if (!active) menu = false }
                Box {
                    TextButton(onClick = { if (active) menu = true }, Modifier.widthIn(max = 280.dp).testTag("text-files"), enabled = active) {
                        Icon(Icons.Filled.Description, null, Modifier.size(18.dp))
                        Text(" ${files.current}/${files.count} " + files.path.substringAfterLast('/'), maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                    }
                    DropdownMenu(menu && active, { menu = false }) {
                        c.fileList.forEachIndexed { i, path ->
                            DropdownMenuItem(text = { Text("${i + 1}. $path", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                fontWeight = if (i + 1 == files.current) androidx.compose.ui.text.font.FontWeight.Bold else null) },
                                onClick = { menu = false; if (active) scope.launch { c.goFile("${i + 1}") } })
                        }
                    }
                }
            }
            if (c.isLog) {
                FilledTonalIconToggleButton(s.following == true, { v -> if (active) scope.launch { c.setFollowing(v) } }, Modifier.testTag("text-follow"), enabled = active) {
                    Icon(Icons.Filled.VerticalAlignBottom, stringResource(if (s.following == true) R.string.log_following else R.string.log_paused))
                }
            }
        }
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        // открыли поиск — ввод сразу в поле, а не в терминал под страницей
        // поиск, пришедший с переноса страницы, клавиатуру не поднимает: только открытый сейчас
        val openedAtStart = remember { searchOpen }
        LaunchedEffect(searchOpen, active) { if (searchOpen && active && !openedAtStart) runCatching { focus.requestFocus() } }
        if (searchOpen) Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { if (active) { query = it; sent += it; onSearch(it) } }, Modifier.weight(1f).focusRequester(focus).testTag("text-query"),
                enabled = active, singleLine = true,
                placeholder = { Text(stringResource(R.string.text_search)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSearch = { if (active) scope.launch { c.step(true) } }),
                suffix = { s.matches?.let { m -> Text(if (m == 0) "0" else "${s.current ?: 0}/$m", Modifier.testTag("text-matches")) } })
            IconButton(onClick = { if (active) scope.launch { c.step(false) } }, enabled = active && (s.matches ?: 0) > 0) { Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.text_prev)) }
            IconButton(onClick = { if (active) scope.launch { c.step(true) } }, enabled = active && (s.matches ?: 0) > 0) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.text_next)) }
            IconButton(onClick = { if (active) { query = ""; scope.launch { c.closeSearch() } } }, enabled = active) { Icon(Icons.Filled.Close, stringResource(R.string.text_search_close)) }
        }
    }
}

/** Текстовая команда мака (04 §3.3.6) над текстовой страницей; ответ — `page.result`. */
suspend fun TextController?.run(c: dev.agdroid.core.Presentation.PageCommand, isText: Boolean): Triple<Boolean, String?, String?> {
    val t = this
    fun fail(e: String) = Triple(false, null, e)
    if (t == null || !isText) return when (c.action) {
        "follow" -> fail("no log page"); "changes", "files" -> fail("no diff page"); "expand" -> fail("no JSON Lines page")
        else -> fail("no text page")
    }
    return when (c.action) {
        "follow" -> if (!t.isLog) fail("no log page") else {
            val v = TextPage.desired(c.toggle, t.state.value.following == true); t.setFollowing(v)
            Triple(true, if (v) "following" else "paused", null)
        }
        "wrap" -> { val v = TextPage.desired(c.toggle, t.state.value.wrap); t.setWrap(v); Triple(true, if (v) "wrapped" else "unwrapped", null) }
        "search" -> when {
            c.query != null -> { t.search(c.query); Triple(true, null, null) }
            c.step == "close" -> { t.closeSearch(); Triple(true, null, null) }
            c.step == "next" || c.step == "prev" -> t.step(c.step == "next")?.let { (cur, n) -> Triple(true, "$cur of $n", null) }
                ?: fail("no search query: set one first")
            else -> fail("invalid search")
        }
        "expand" -> when {
            t.isLog -> fail("log page: expand works on a static page")
            !t.expandable -> fail("no JSON Lines page")
            else -> { val v = TextPage.desired(c.toggle, t.state.value.expand == true); t.setExpand(v); Triple(true, if (v) "expanded" else "collapsed", null) }
        }
        "changes" -> when {
            !t.isDiff -> fail("no diff page")
            else -> t.stepChange(c.step != "prev")?.let { Triple(true, "${it.current} of ${it.count}", null) } ?: fail("no changes")
        }
        "files" -> when {
            !t.isDiff -> fail("no diff page")
            else -> { val target = c.file.orEmpty(); t.goFile(target)?.let { Triple(true, "${it.current} of ${it.count}: ${it.path}", null) } ?: fail("no file $target") }
        }
        else -> fail("no diff page")
    }
}

