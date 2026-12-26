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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UnfoldLess
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.agdroid.R
import dev.agdroid.core.AnsiText
import dev.agdroid.core.DelimitedText
import dev.agdroid.core.DiffPage
import dev.agdroid.core.JsonLines
import dev.agdroid.core.LineMap
import dev.agdroid.core.LogReport
import dev.agdroid.core.LogTracker
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.core.TextPage
import dev.agdroid.core.TextSeed
import dev.agdroid.core.TextState
import dev.agdroid.ssh.PageServeClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Текстовая и лог-страница (04 §5.7): поиск, перенос строк, у лога — слежение за концом файла.
 * Те же действия приходят с мака (`agtermctl session overlay search|wrap|follow`) и отвечаются `page.result` (§3.3.7).
 * Все вызовы — с главного потока.
 */
class TextController(log: Boolean, follow: Boolean, seed: TextSeed? = null, private val path: String = "") {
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
    internal val logTracker = LogTracker()
    private var raw: String? = null
    private var records: List<Int>? = null
    private var shownLines: Int = 0
    private var targetLine: Int = 0
    internal var desiredExpand: Boolean = _state.value.expand == true
        private set
    private var expandGen: Int = 0
    private data class ExpandWaiter(val source: Int, val gen: Int, val expected: Boolean, val done: CompletableDeferred<Boolean>)
    private val expandWaiters = mutableListOf<ExpandWaiter>()
    private var sourceSeq: Int = 0
    private var renderSeq: Int = 0
    private var renderInstanceSeq: Int = 0
    private var activeRenderId: Int = 0
    private var activeRenderSource: Int? = null
    private var timedOutIdleRenderId: Int? = null
    private var renderScope: CoroutineScope? = null
    private var fallbackScope: CoroutineScope? = null
    private var idleRenderJob: Job? = null

    internal fun attachRenderScope(scope: CoroutineScope) {
        renderScope = scope
    }

    internal fun detachRenderScope(scope: CoroutineScope) {
        if (renderScope === scope) renderScope = null
        activeRenderId = ++renderInstanceSeq
        activeRenderSource = null
        timedOutIdleRenderId = null
        idleRenderJob?.cancel()
        idleRenderJob = null
        failExpandWaitersUpTo(expandGen)
    }

    private fun failExpandWaitersUpTo(maxGen: Int) {
        val it = expandWaiters.iterator()
        while (it.hasNext()) {
            val w = it.next()
            if (w.gen <= maxGen) {
                w.done.complete(false)
                it.remove()
            }
        }
    }

    private fun failExpandWaitersForOldSources(currentSource: Int) {
        var failedLatest = false
        val it = expandWaiters.iterator()
        while (it.hasNext()) {
            val w = it.next()
            if (w.source != currentSource) {
                if (w.gen == expandGen) failedLatest = true
                w.done.complete(false)
                it.remove()
            }
        }
        if (failedLatest) {
            desiredExpand = _state.value.expand == true
            expandGen += 1
        }
    }

    private fun settleExpandWaiters(source: Int, appliedGen: Int, appliedExpand: Boolean) {
        val it = expandWaiters.iterator()
        while (it.hasNext()) {
            val w = it.next()
            if (w.source == source && w.gen <= appliedGen) {
                w.done.complete(w.gen == appliedGen && appliedGen == expandGen && w.expected == appliedExpand)
                it.remove()
            }
        }
    }
    private var sections: List<DiffPage.Section> = emptyList()
    internal var web: WebView? = null
    internal var evalJs: (suspend (String) -> String?)? = null
    internal var beforeRenderResult: (suspend () -> Unit)? = null
    internal var prepareHook: (suspend () -> Unit)? = null
    internal var ready = CompletableDeferred<Unit>()
    /** Пользователь или мак сменил состояние — экран сообщает маку `page.state`. */
    var onChange: (TextState) -> Unit = {}
    /** Мак открыл поиск — экрану показать поле. */
    val searchOpen = MutableStateFlow(_state.value.query != null)

    private fun set(f: (TextState) -> TextState) { val n = f(_state.value); if (n != _state.value) { _state.value = n; onChange(n) } }

    internal suspend fun js(expr: String): String? {
        evalJs?.let { return it(expr) }
        ready.await()
        val w = web ?: return null
        return suspendCancellableCoroutine { c -> w.evaluateJavascript(expr) { if (c.isActive) c.resume(it) } }
    }

    private fun parsePair(r: String?): Pair<Int, Int>? {
        val a = r?.let { runCatching { Json.parseToJsonElement(it) as? JsonArray }.getOrNull() } ?: return null
        if (a.size != 2) return null
        val p0 = a[0] as? JsonPrimitive ?: return null
        val p1 = a[1] as? JsonPrimitive ?: return null
        if (p0.isString || p1.isString) return null
        val cur = p0.intOrNull ?: return null
        val total = p1.intOrNull ?: return null
        val valid = (total == 0 && cur == 0) || (total > 0 && cur in 1..total)
        return if (valid) cur to total else null
    }

    private fun pair(r: String?): Pair<Int, Int> = parsePair(r) ?: (0 to 0)

    suspend fun search(query: String) {
        val q = query.take(TextState.MAX_QUERY)
        if (q.isEmpty()) { closeSearch(); return }
        searchOpen.value = true
        val (cur, n) = pair(js("agSearch(${str(q)})"))
        set { it.copy(query = q, revision = if (it.query == q) it.revision else it.revision + 1, matches = n, current = cur.takeIf { n > 0 }) }
    }

    suspend fun closeSearch() {
        searchOpen.value = false
        js("agSearch('')")
        set { if (it.query == null) it else it.copy(query = null, revision = it.revision + 1, matches = null, current = null) }
    }

    /** Следующее/предыдущее совпадение; null — запроса нет. Ставит лог на паузу только при найденном шаге. */
    suspend fun step(forward: Boolean): Pair<Int, Int>? {
        if (_state.value.query == null) return null
        val (cur, n) = pair(js("agStep($forward)"))
        val pause = isLog && n > 0 && _state.value.following == true
        if (pause) logTracker.invalidateInFlight()
        set { it.copy(following = if (pause) false else it.following, matches = n, current = cur.takeIf { n > 0 }) }
        return cur to n
    }

    suspend fun setWrap(value: Boolean) { js("agWrap($value)"); set { it.copy(wrap = value) } }

    suspend fun setFollowing(value: Boolean) {
        if (!isLog) return
        if (!value) logTracker.invalidateInFlight()
        set { it.copy(following = value) }
        js("agFollow($value)")
    }

    internal suspend fun setTheme(css: String) { js("agTheme(${str(css)})") }

    internal fun scrolled(atBottom: Boolean) {
        if (!isLog || _state.value.following == atBottom) return
        if (!atBottom) logTracker.invalidateInFlight()
        set { it.copy(following = atBottom) }
    }

    internal fun fileChanged(n: Int) {
        if (!isDiff) return
        val f = fileState(n) ?: return
        if (_state.value.files != f) set { it.copy(files = f) }
    }

    internal fun report(r: LogReport) = set { it.copy(log = r) }

    private class PreparedRender(
        val payloadJson: String,
        val records: List<Int>?,
        val shownLines: Int,
        val sections: List<DiffPage.Section>,
        val diffBlocksCount: Int,
    )

    private fun prepare(
        text: String,
        laid: Boolean,
        shift: LogTracker.Shift?,
        fromLogKey: String?,
        toLogKey: String?,
        logMeta: kotlinx.serialization.json.JsonObject?,
        topFileLine: Int?,
        jumpLine: Int,
    ): PreparedRender {
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        var shown = normalized
        var rec: List<Int>? = null
        if (isJsonLines && laid) {
            val f = JsonLines.format(normalized, TextPage.MAX_BYTES)
            shown = f.text; rec = f.starts
        } else if (isTable && laid) {
            val f = DelimitedText.format(normalized, tsv, TextPage.MAX_TABLE_BYTES)
            shown = f.text; rec = f.starts
        }

        val parsed = AnsiText.parse(shown)
        val plain = parsed.plain
        val highlight = TextPage.shouldHighlight(plain)
        val lineCount = countShownLines(plain)

        var diffHasHunk = false
        var diffKinds: CharArray? = null
        var diffBlocks: List<IntArray> = emptyList()
        var diffFiles: Map<String, String> = emptyMap()
        var diffSections: List<DiffPage.Section> = emptyList()
        if (isDiff) {
            val lines = plain.split('\n').let { if (it.size > 1 && plain.endsWith('\n')) it.dropLast(1) else it }
            val kinds = DiffPage.kinds(lines)
            diffHasHunk = DiffPage.hasHunk(kinds)
            diffKinds = kinds
            diffBlocks = if (diffHasHunk) DiffPage.blocks(kinds) else emptyList()
            diffSections = DiffPage.sections(plain)
            if (diffHasHunk && highlight) diffFiles = DiffPage.languages(plain)
        }

        val ansiHtml = if (parsed.styled && !diffHasHunk) AnsiText.toHtml(parsed.runs!!) else null
        val lang = if (!diffHasHunk && !parsed.styled && highlight) TextPage.grammar(path) else null
        val tableHeader = isTable && laid && (rec?.lastOrNull() ?: 0) > 1
        val topShown = topFileLine?.let { LineMap.shownLine(rec, it) }
        val targetRange = if (jumpLine > 0 && !isLog) LineMap.shownRange(rec, jumpLine, lineCount) else null

        val payload = buildJsonObject {
            put("text", plain)
            if (ansiHtml != null) put("ansiHtml", ansiHtml)
            if (lang != null) put("lang", lang)
            if (rec != null) putJsonArray("records") { rec.forEach { add(JsonPrimitive(it)) } }
            put("tableHeader", tableHeader)
            if (isDiff && (diffHasHunk || diffSections.isNotEmpty())) {
                putJsonObject("diff") {
                    put("hasHunk", diffHasHunk)
                    put("kinds", String(diffKinds ?: CharArray(0)))
                    putJsonArray("blocks") {
                        diffBlocks.forEach { b -> add(buildJsonArray { add(JsonPrimitive(b[0])); add(JsonPrimitive(b[1])) }) }
                    }
                    putJsonArray("sections") { diffSections.forEach { add(JsonPrimitive(it.line)) } }
                    if (diffFiles.isNotEmpty()) putJsonObject("files") { diffFiles.forEach { (k, v) -> put(k, v) } }
                }
            }
            if (shift != null) {
                putJsonObject("shift") {
                    put("dropped", shift.dropped); put("cut", shift.cut); put("replaced", shift.replaced)
                }
            }
            if (toLogKey != null) {
                put("logKey", toLogKey)
                put("fromLogKey", fromLogKey ?: "")
            }
            if (logMeta != null) put("logMeta", logMeta)
            if (topShown != null) put("topShown", topShown)
            if (targetRange != null) putJsonArray("targetRange") { add(JsonPrimitive(targetRange.first)); add(JsonPrimitive(targetRange.last)) }
            else if (jumpLine == 0) put("clearTarget", true)
            put("preserveScroll", topShown == null && shift != null)
        }
        return PreparedRender(payload.toString(), rec, lineCount, diffSections, diffBlocks.size)
    }

    private fun countShownLines(plain: String): Int {
        var count = 1
        var i = plain.indexOf('\n')
        while (i >= 0) { count += 1; i = plain.indexOf('\n', i + 1) }
        return if (count > 1 && plain.endsWith('\n')) count - 1 else count
    }

    /** Начало новой загрузки/перезагрузки: сбрасывает устаревший `raw`, чтобы Expand не перерисовал старый файл. */
    internal fun beginSourceLoad() {
        sourceSeq += 1
        raw = null
        activeRenderId = ++renderInstanceSeq
        activeRenderSource = null
        timedOutIdleRenderId = null
        idleRenderJob?.cancel()
        idleRenderJob = null
        failExpandWaitersForOldSources(sourceSeq)
    }

    /**
     * Отрисовка текста (статического, diff, JSONL/CSV или очередного хвоста лога):
     * тяжёлый разбор/ANSI/JSONL/diff готовится вне главного потока, требует валидный ответ `agRender`,
     * и коммитит состояние/карту строк только после подтверждения рендера.
     */
    internal suspend fun show(
        text: String,
        shift: LogTracker.Shift? = null,
        fromLogKey: String? = null,
        toLogKey: String? = null,
        logMeta: kotlinx.serialization.json.JsonObject? = null,
        topFileLine: Int? = null,
        stillCurrent: () -> Boolean = { true },
    ): Boolean {
        val mySource = ++sourceSeq
        raw = text
        val myRenderId = ++renderInstanceSeq
        activeRenderId = myRenderId
        activeRenderSource = mySource
        timedOutIdleRenderId = null
        idleRenderJob?.cancel()
        idleRenderJob = null
        failExpandWaitersForOldSources(mySource)
        return renderSource(mySource, text, shift, fromLogKey, toLogKey, logMeta, topFileLine, myRenderId, stillCurrent)
    }

    private suspend fun renderSource(
        mySource: Int,
        text: String,
        shift: LogTracker.Shift?,
        fromLogKey: String?,
        toLogKey: String?,
        logMeta: kotlinx.serialization.json.JsonObject?,
        initialTopFileLine: Int?,
        myRenderId: Int,
        stillCurrent: () -> Boolean,
    ): Boolean {
        var topFile = initialTopFileLine
        try {
            while (true) {
                val mine = ++renderSeq
                val laid = desiredExpand
                val gen = expandGen
                val jumpLine = targetLine
                val hook = prepareHook
                val prepared = withContext(Dispatchers.Default) {
                    hook?.invoke()
                    prepare(text, laid, shift, fromLogKey, toLogKey, logMeta, topFile, jumpLine)
                }
                if (activeRenderId != myRenderId) return false
                if (mySource != sourceSeq || !stillCurrent()) {
                    failExpandWaitersUpTo(gen)
                    return false
                }
                if (expandable && (desiredExpand != laid || expandGen != gen)) {
                    failExpandWaitersUpTo(gen)
                    continue
                }
                if (mine != renderSeq) {
                    failExpandWaitersUpTo(gen)
                    return false
                }

                val rawJs = js("agRender(${prepared.payloadJson})")
                beforeRenderResult?.invoke()
                if (activeRenderId != myRenderId) return false
                if (mySource != sourceSeq || !stillCurrent()) {
                    failExpandWaitersUpTo(gen)
                    return false
                }
                val parsed = parsePair(rawJs)
                if (parsed == null) {
                    if (expandable && expandGen == gen) desiredExpand = _state.value.expand == true
                    failExpandWaitersUpTo(gen)
                    return false
                }
                if (expandable && (desiredExpand != laid || expandGen != gen)) {
                    failExpandWaitersUpTo(gen)
                    topFile = js("agTopShown()")?.trim()?.toIntOrNull()?.let { LineMap.fileLine(prepared.records, it) }
                    continue
                }
                if (mine != renderSeq) {
                    failExpandWaitersUpTo(gen)
                    return false
                }

                records = prepared.records
                shownLines = prepared.shownLines
                if (isDiff) sections = prepared.sections
                set { st ->
                    st.copy(
                        expand = if (expandable) laid else st.expand,
                        changes = if (isDiff) TextState.Changes(prepared.diffBlocksCount, 0) else st.changes,
                        files = if (isDiff) sections.firstOrNull()?.let { TextState.Files(sections.size, 1, it.path) } else st.files,
                        matches = if (st.query != null) parsed.second else st.matches,
                        current = if (st.query != null) parsed.first.takeIf { parsed.second > 0 } else st.current,
                    )
                }
                settleExpandWaiters(mySource, gen, laid)
                return true
            }
        } finally {
            if (activeRenderId == myRenderId) {
                if (activeRenderSource == mySource) activeRenderSource = null
                if (timedOutIdleRenderId == myRenderId) timedOutIdleRenderId = null
                failExpandWaitersUpTo(expandGen)
            }
        }
    }

    private fun str(v: String) = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(v))

    /** Перейти к исходной строке файла [line] (с 1), используя `LineMap` для разложенных записей. */
    suspend fun goLine(line: Int) {
        targetLine = line
        if (isLog) return
        val range = LineMap.shownRange(records, line, shownLines) ?: return
        js("agLineRange(${range.first},${range.last})")
    }

    /**
     * Разложить или собрать записи JSON Lines / CSV-TSV с сохранением исходной строки через `LineMap`.
     * Один общий дедлайн [timeoutMs] (< 5 с на `page.result` мака) ограничивает ожидание ответа,
     * а сам рендер живёт в скоупе страницы — если таймаут наступил уже после отправки `agRender`,
     * цикл рендера сам вернёт DOM к подтверждённому режиму, а повторный запрос может заменить зависший
     * холостой рендер без порчи состояния.
     */
    suspend fun setExpand(value: Boolean, timeoutMs: Long = 4_000L): Boolean {
        if (!expandable) return false
        val capturedSource = sourceSeq
        val stalledIdle = idleRenderJob?.isActive == true && timedOutIdleRenderId != null && timedOutIdleRenderId == activeRenderId
        val active = activeRenderSource == capturedSource && !stalledIdle
        val currentRaw = raw
        if (!active && currentRaw == null) return false

        val gen = ++expandGen
        desiredExpand = value
        failExpandWaitersUpTo(gen - 1)

        val done = CompletableDeferred<Boolean>()
        expandWaiters += ExpandWaiter(capturedSource, gen, value, done)

        if (!active) {
            val launcher = renderScope ?: fallbackScope
                ?: CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob()).also { fallbackScope = it }
            val claimedRenderId = ++renderInstanceSeq
            activeRenderId = claimedRenderId
            activeRenderSource = capturedSource
            timedOutIdleRenderId = null
            idleRenderJob?.cancel()
            idleRenderJob = launcher.launch {
                try {
                    val topShown = js("agTopShown()")?.trim()?.toIntOrNull()
                    if (activeRenderId != claimedRenderId) return@launch
                    if (sourceSeq != capturedSource || expandGen != gen) {
                        failExpandWaitersUpTo(gen)
                        return@launch
                    }
                    val origFileLine = topShown?.let { LineMap.fileLine(records, it) }
                    renderSource(capturedSource, currentRaw!!, null, null, null, null, origFileLine, claimedRenderId) { true }
                } finally {
                    if (activeRenderId == claimedRenderId) {
                        if (activeRenderSource == capturedSource) activeRenderSource = null
                        if (timedOutIdleRenderId == claimedRenderId) timedOutIdleRenderId = null
                        failExpandWaitersUpTo(expandGen)
                    }
                }
            }
        }

        var ok = false
        try {
            ok = withTimeoutOrNull(timeoutMs) { done.await() } == true
        } finally {
            expandWaiters.removeAll { it.done === done }
            if (!ok && expandGen == gen) {
                desiredExpand = _state.value.expand == true
                expandGen += 1
                if (idleRenderJob?.isActive == true && activeRenderSource == capturedSource) {
                    timedOutIdleRenderId = activeRenderId
                }
            }
        }
        return ok && _state.value.expand == value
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
        val r = js("agFile($index)")
        val curChange = r?.let { runCatching { (Json.parseToJsonElement(it) as? JsonArray)?.getOrNull(0) as? JsonPrimitive }.getOrNull()?.intOrNull }
        val f = fileState(index + 1)
        set { st ->
            val ch = if (curChange != null && st.changes != null) st.changes.copy(current = curChange) else st.changes
            st.copy(files = f, changes = ch)
        }
        return f
    }

    private fun fileState(n: Int) = sections.getOrNull(n - 1)?.let { TextState.Files(sections.size, n, it.path) }
    val fileList: List<String> get() = sections.map { it.path }
}

/** HTML текстовой страницы: политика без сети и посторонних скриптов, highlight.js и рендерер с nonce. */
fun textPageHtml(
    css: String,
    highlightJs: String = "",
    textCss: String = "",
    textJs: String = "",
    nonce: String = "",
    isLog: Boolean = false,
    wrap: Boolean = false,
    follow: Boolean = false,
): String {
    val n = nonce.ifEmpty { UUID.randomUUID().toString().replace("-", "") }
    val classes = buildList {
        if (isLog) add("agterm-log")
        if (wrap) add("agterm-wrapped")
    }.joinToString(" ")
    val bodyClass = if (classes.isNotEmpty()) " class=\"$classes\"" else ""
    val bodyData = " data-log=\"$isLog\" data-wrap=\"$wrap\" data-follow=\"$follow\""
    val scripts = buildString {
        if (highlightJs.isNotEmpty()) append("<script nonce=\"$n\">$highlightJs</script>")
        if (textJs.isNotEmpty()) append("<script nonce=\"$n\">$textJs</script>")
    }
    return "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">" +
        "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-$n'\">" +
        "<style id=\"agterm-theme\">$css</style><style>$textCss</style></head>" +
        "<body$bodyClass$bodyData><main id=\"agterm-page\"><div id=\"agterm-gutter\" class=\"agterm-gutter\" aria-hidden=\"true\"></div>" +
        "<pre id=\"agterm-pre\"><code id=\"agterm-code\"></code></pre></main>$scripts</body></html>"
}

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
) {
    val src = page.source as PageSource.Text
    val ctx = LocalContext.current
    val assets = remember(ctx) { { name: String -> ctx.assets.open(name).bufferedReader().use { it.readText() } } }
    val colors = pageColors()
    val state by controller.state.collectAsState()
    val searchOpen by controller.searchOpen.collectAsState()
    val scope = rememberCoroutineScope()
    var loadedOnce by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    DisposableEffect(controller, scope) {
        controller.attachRenderScope(scope)
        onDispose { controller.detachRenderScope(scope) }
    }

    Column(modifier.fillMaxSize()) {
        TextTools(controller, state, searchOpen, onSearch = { scope.launch { controller.search(it) } },
            onOpenSearch = { controller.searchOpen.value = true })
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
                        @JavascriptInterface fun fileChanged(n: Int) { main.post { controller.fileChanged(n) } }
                    }, "Agdroid")
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String?) { controller.ready.complete(Unit) }
                    }
                    controller.ready = CompletableDeferred()
                    controller.web = this
                    val html = textPageHtml(
                        css = colors.css(styled = true),
                        highlightJs = assets("markdown/highlight-11.11.1.min.js"),
                        textCss = assets("text/page.css"),
                        textJs = assets("text/page.js"),
                        isLog = controller.isLog,
                        wrap = state.wrap,
                        follow = state.following == true,
                    )
                    loadDataWithBaseURL("https://text.agterm-page.invalid/", html, "text/html", "utf-8", null)
                }
            }, onRelease = { controller.web = null; it.destroy() })
            error?.let { Text(it, Modifier.align(Alignment.Center).padding(24.dp), color = MaterialTheme.colorScheme.error) }
        }
    }

    // Реакция на смену темы без перезагрузки страницы
    LaunchedEffect(controller, colors) {
        controller.web?.setBackgroundColor(android.graphics.Color.parseColor(colors.background))
        controller.setTheme(colors.css(styled = true))
    }

    // Начальные режим, перенос и слежение
    LaunchedEffect(controller) {
        controller.js("agConfig(${controller.isLog})")
        controller.js("agWrap(${state.wrap})")
        if (controller.isLog) controller.js("agFollow(${state.following == true})")
    }
    // После перезагрузки страница новая: вернуть поиск
    LaunchedEffect(controller, loadedOnce) { state.query?.let { if (loadedOnce || tail == null) controller.search(it) } }

    if (tail == null) LaunchedEffect(page.page) {
        controller.beginSourceLoad()
        try {
            val body = withContext(Dispatchers.IO) { fetch(src.path).body }
            require(body.size <= TextPage.MAX_BYTES) { "text is over 4 MiB" }
            val text = TextPage.validate(body) ?: throw IllegalArgumentException(ctx.getString(R.string.log_unreadable))
            if (!controller.show(text)) {
                error = ctx.getString(R.string.page_load_failed)
                onLoad(WebLoad("failed", error = error), src.path)
                return@LaunchedEffect
            }
            error = null
            src.line?.let { controller.goLine(it) }
            onLoad(WebLoad("loaded", title = null), src.path)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            error = e.message ?: e.toString(); onLoad(WebLoad("failed", error = error), src.path)
        }
    } else {
        val following = state.following == true
        val live = following && active
        val isLive = rememberUpdatedState(live)
        val maxLines = page.textLog?.tail ?: TextPage.DEFAULT_TAIL
        // Синхронно закрыть чтения в полёте, когда страница уходит на паузу, скрывается или пересоздаётся
        DisposableEffect(controller, live) {
            onDispose { if (live) controller.logTracker.invalidateInFlight() }
        }
        LaunchedEffect(page.page, live) {
            if (loadedOnce && !live) return@LaunchedEffect
            while (true) {
                val initial = !loadedOnce
                val ticket = controller.logTracker.beginRead(initial = initial)
                try {
                    val read = withContext(Dispatchers.IO) { tail(ticket.stamp) }
                    if (!initial && !isLive.value) break
                    val staged = controller.logTracker.stageRead(
                        ticket = ticket,
                        stamp = read?.stamp,
                        offset = read?.offset ?: 0L,
                        bytes = read?.bytes,
                        maxLines = maxLines,
                        initial = initial,
                    )
                    if (staged != null) {
                        val meta = staged.snapshot?.let { snap ->
                            staged.stamp?.let { st ->
                                val dev = (st["device"] as? JsonPrimitive)?.content
                                val ino = (st["inode"] as? JsonPrimitive)?.content
                                val sz = (st["size"] as? JsonPrimitive)?.content?.toLongOrNull()
                                if (dev != null && ino != null && sz != null) buildJsonObject {
                                    put("device", dev); put("inode", ino); put("size", sz); put("startOffset", snap.startOffset)
                                    putJsonArray("lineBytes") { LogTracker.rawLineBytes(snap.text).forEach { add(JsonPrimitive(it)) } }
                                } else null
                            }
                        }
                        val rendered = if (staged.snapshot != null) {
                            controller.show(
                                text = staged.snapshot.text,
                                shift = staged.shift,
                                fromLogKey = staged.fromKey,
                                toLogKey = staged.toKey,
                                logMeta = meta,
                            ) {
                                controller.logTracker.isCurrent(staged.ticket, staged.initial) && (staged.initial || isLive.value)
                            }
                        } else true
                        if (rendered && (staged.initial || isLive.value)) {
                            error = null
                            controller.logTracker.commitRead(staged)?.let { controller.report(it) }
                            if (!loadedOnce) { loadedOnce = true; onLoad(WebLoad("loaded", title = null), src.path) }
                        } else if (!live && !loadedOnce) {
                            error = ctx.getString(R.string.page_load_failed)
                            onLoad(WebLoad("failed", error = error), src.path)
                        }
                    } else if (!loadedOnce) {
                        loadedOnce = true; onLoad(WebLoad("loaded", title = null), src.path)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    val outcome = controller.logTracker.applyFailure(ticket, initial = initial)
                    if (outcome != null) controller.report(outcome.report)
                    if (!loadedOnce) { loadedOnce = true; onLoad(WebLoad("loaded", title = null), src.path) }
                }
                if (!live) break
                delay(1000)
            }
        }
    }
}

@Composable
internal fun TextTools(c: TextController, s: TextState, searchOpen: Boolean, onSearch: (String) -> Unit, onOpenSearch: () -> Unit) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(s.query.orEmpty()) }
    // эхо своих же запросов приходит с опозданием и затирало бы набранное: из состояния берём только чужой запрос (мака)
    val sent = remember { mutableSetOf<String>() }
    LaunchedEffect(s.query) { val q = s.query; if (q != null && q != query && q !in sent) query = q }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onOpenSearch, Modifier.testTag("text-search")) { Icon(Icons.Filled.Search, stringResource(R.string.text_search)) }
            IconToggleButton(s.wrap, { v -> scope.launch { c.setWrap(v) } }, Modifier.testTag("text-wrap")) {
                Icon(Icons.AutoMirrored.Filled.WrapText, stringResource(R.string.text_wrap),
                    tint = if (s.wrap) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (c.expandable) {
                IconToggleButton(s.expand == true, { v -> scope.launch { c.setExpand(v) } }, Modifier.testTag("text-expand")) {
                    Icon(when { c.isTable -> Icons.Filled.ViewColumn; s.expand == true -> Icons.Filled.UnfoldLess; else -> Icons.Filled.UnfoldMore },
                        stringResource(if (c.isTable) R.string.text_columns else R.string.text_expand),
                        tint = if (s.expand == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val ch = s.changes
            if (c.isDiff && ch != null && ch.count > 0) {
                IconButton(onClick = { scope.launch { c.stepChange(false) } }, Modifier.testTag("text-change-prev")) {
                    Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.text_change_prev)) }
                IconButton(onClick = { scope.launch { c.stepChange(true) } }, Modifier.testTag("text-change-next")) {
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
                    log.clipped -> stringResource(R.string.log_lines, log.lines) + " · " + stringResource(R.string.log_clipped)
                    else -> stringResource(R.string.log_lines, log.lines)
                },
                Modifier.weight(1f).padding(start = 4.dp).testTag("log-status"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val files = s.files
            if (c.isDiff && files != null && files.count > 1) {
                var menu by remember { mutableStateOf(false) }
                var filter by remember { mutableStateOf("") }
                Box {
                    TextButton(onClick = { filter = ""; menu = true }, Modifier.widthIn(max = 280.dp).testTag("text-files")) {
                        Icon(Icons.Filled.Description, null, Modifier.size(18.dp))
                        Text(" ${files.current}/${files.count} " + files.path.substringAfterLast('/'), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                    }
                    DropdownMenu(menu, { menu = false; filter = "" }) {
                        OutlinedTextField(
                            value = filter,
                            onValueChange = { filter = it },
                            modifier = Modifier.widthIn(min = 240.dp, max = 320.dp).padding(horizontal = 8.dp, vertical = 4.dp).testTag("text-files-filter"),
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.text_files_filter)) },
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        )
                        val q = filter.trim()
                        val shown = c.fileList.mapIndexedNotNull { i, path ->
                            if (q.isEmpty() || path.contains(q, ignoreCase = true)) i to path else null
                        }
                        if (shown.isEmpty()) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.text_files_empty), color = MaterialTheme.colorScheme.onSurfaceVariant) },
                                onClick = {},
                                enabled = false,
                            )
                        } else {
                            shown.forEach { (i, path) ->
                                DropdownMenuItem(
                                    text = {
                                        Text("${i + 1}. $path", maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            fontWeight = if (i + 1 == files.current) FontWeight.Bold else null)
                                    },
                                    onClick = { menu = false; filter = ""; scope.launch { c.goFile("${i + 1}") } },
                                )
                            }
                        }
                    }
                }
            }
            if (c.isLog) {
                FilledTonalIconToggleButton(s.following == true, { v -> scope.launch { c.setFollowing(v) } }, Modifier.testTag("text-follow")) {
                    Icon(Icons.Filled.VerticalAlignBottom, stringResource(if (s.following == true) R.string.log_following else R.string.log_paused))
                }
            }
        }
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        // открыли поиск — ввод сразу в поле, а не в терминал под страницей
        // поиск, пришедший с переноса страницы, клавиатуру не поднимает: только открытый сейчас
        val openedAtStart = remember { searchOpen }
        LaunchedEffect(searchOpen) { if (searchOpen && !openedAtStart) runCatching { focus.requestFocus() } }
        if (searchOpen) Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it; sent += it; onSearch(it) }, Modifier.weight(1f).focusRequester(focus).testTag("text-query"), singleLine = true,
                placeholder = { Text(stringResource(R.string.text_search)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSearch = { scope.launch { c.step(true) } }),
                suffix = { s.matches?.let { m -> Text(if (m == 0) "0" else "${s.current ?: 0}/$m", Modifier.testTag("text-matches")) } })
            IconButton(onClick = { scope.launch { c.step(false) } }, enabled = (s.matches ?: 0) > 0) { Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.text_prev)) }
            IconButton(onClick = { scope.launch { c.step(true) } }, enabled = (s.matches ?: 0) > 0) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.text_next)) }
            IconButton(onClick = { query = ""; scope.launch { c.closeSearch() } }) { Icon(Icons.Filled.Close, stringResource(R.string.text_search_close)) }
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
            else -> {
                val v = TextPage.desired(c.toggle, t.desiredExpand)
                if (t.setExpand(v)) Triple(true, if (v) "expanded" else "collapsed", null) else fail("render failed")
            }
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
