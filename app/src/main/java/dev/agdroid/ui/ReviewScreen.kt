package dev.agdroid.ui

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.agdroid.R
import dev.agdroid.core.FolderAnswer
import dev.agdroid.core.FolderModel
import dev.agdroid.core.FolderReview
import dev.agdroid.core.PageOrigin
import dev.agdroid.core.ReviewAnchor
import dev.agdroid.core.ReviewContent
import dev.agdroid.core.ReviewDiff
import dev.agdroid.core.ReviewFailure
import dev.agdroid.core.ReviewModel
import dev.agdroid.core.ReviewPage
import dev.agdroid.core.ReviewPictures
import dev.agdroid.core.UiText
import dev.agdroid.ssh.ReviewReplica
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Проверка на странице из assets/review (agterm `ReviewPageBridge`): отдаёт ей текст и каждое изменение черновика, а
 * сделанное там несёт в [ReviewModel]. WebView принадлежит ей, а не композиции: после ухода с экрана страница ещё
 * отдаёт последнее набранное. Всё — на главном потоке.
 */
class ReviewScreen(private val ctx: Context, private val pageId: String, private val replica: ReviewReplica, private var colors: PageColors) : FolderReview {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** null — загружать нечего или процесс страницы убит. */
    var web by mutableStateOf<WebView?>(null); private set
    var loading by mutableStateOf(true); private set
    var failure by mutableStateOf<UiText?>(null); private set
    /** Что спрашивает или говорит проверка, когда страницы, где это видно, нет. */
    var notice by mutableStateOf<UiText?>(null); private set
    /** На странице открыт список или редактор: «назад» сначала закрывает его. */
    var inner by mutableStateOf(false); private set
    var link by mutableStateOf<Uri?>(null)
    var onLoad: (WebLoad) -> Unit = {}
    var onLeave: () -> Unit = {}
    /** Страница файлов, которые здесь проверяют. */
    var folder: FolderModel? = null
    /** Сколько места нужно кнопкам и карточкам, в dp: остальное — списку или файлу под ними. */
    var height by mutableStateOf(0f); private set

    private var model: ReviewModel? = null
    private var page: ReviewPage? = null
    private var loads = 0
    /** Страница держит текст: ей можно отдавать черновик. */
    private var filled = false
    /** Страница показывала текст с последней загрузки: в её редакторе может быть набранное. */
    private var showing = false
    private var pushing = false
    private var flushes = 0
    private var flushed = 0
    private var closed = false
    /** В [replica] лежат файлы diff целиком: строки вокруг правок выбираем сами. */
    private var holdsWhole = false
    private var layingOut = false
    /** Вокруг чего diff раскладывали в последний раз: место, которого в нём нет, пробуем один раз. */
    private var widened: Set<ReviewAnchor> = emptySet()
    /** Раскладка, которую странице уже отдали, но она её ещё не нарисовала. */
    private var given: ReviewDiff? = null
    /** Файл папки, который держит страница. */
    private var file: Pair<ReviewPage.File, FolderReview.Text?> = ReviewPage.File() to null
    private var filling: CompletableDeferred<Boolean>? = null
    private val waits = mutableListOf<CompletableDeferred<Unit>>()
    private var shows = 0
    private val turns = Mutex()
    override var isMoving = false
    override val hasFailed get() = failure != null
    /** Последняя сдача набранного: экран закрыт. */
    private var parting: Deferred<ReviewFailure?>? = null

    init { replica.saveScreen = { parting?.await() ?: saveEditor() } }

    // ---- загрузка

    /** Прочитать проверку, если её ещё нет, и начать страницу заново. */
    override fun load() {
        val load = ++loads
        filling?.complete(false)
        filled = false
        showing = false
        layingOut = false
        given = null
        loading = true
        failure = null
        onLoad(WebLoad("loading"))
        scope.launch {
            val why = read()
            if (load != loads || closed) return@launch
            if (why != null) return@launch fail(why)
            val shell = withContext(Dispatchers.IO) { shell() }
            if (load != loads || closed) return@launch
            (web ?: newWeb().also { web = it }).loadDataWithBaseURL("https://${PageOrigin.host(pageId)}/", shell, "text/html", "utf-8", null)
        }
    }

    private fun fail(why: UiText) {
        failure = why
        loading = false
        filling?.complete(false)
        endWaits()
        changed()
        onLoad(WebLoad("failed", error = why.get(ctx)))
    }

    /** null — прочитана. У проверки без текста всё равно есть заметки: их можно отменить. */
    private suspend fun read(): UiText? {
        if (page != null) return null
        try { replica.load() } catch (e: java.io.IOException) { return UiText.from(e) } catch (_: IllegalArgumentException) { return UiText.of(R.string.review_unreadable) }
        val state = replica.state ?: return UiText.of(R.string.review_unreadable)
        if (closed) return null
        val model = this.model ?: ReviewModel(state.review, replica, scope).also {
            this.model = it
            it.onChange = ::changed
            it.onEnd = { exit -> hideKeyboard(); replica.exit(exit) }
            it.onLeave = { onLeave() }
            folder?.reviewRead(it, replica)
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return UiText.of(R.string.review_old_webview)
        val content = replica.source?.content ?: return UiText.of(R.string.review_unreadable)
        page = ReviewPage(model, wholeFits = content is ReviewContent.Diff && state.wholeFits).also {
            it.canWrite = { at -> folder?.canWrite(at) != false }
            it.hides = { path -> folder?.hidesNotes(path) == true }
        }
        return null
    }

    private fun shell(): String {
        fun asset(name: String) = ctx.assets.open(name).bufferedReader().use { it.readText() }
        return ReviewPage.shell(asset("markdown/page.css") + "\n" + asset("review/review.css"), css(),
            listOf("markdown/markdown-it-14.1.0.min.js", "markdown/highlight-11.11.1.min.js", "review/shared.js", "review/document.js", "review/diff.js", "review/render.js").map(::asset),
            WORDS.mapValues { (_, id) -> ctx.getString(id) }, nonce = java.util.UUID.randomUUID().toString().replace("-", ""))
    }

    private fun css() = colors.css(styled = true)

    @SuppressLint("SetJavaScriptEnabled")
    private fun newWeb() = WebView(android.view.ContextThemeWrapper(ctx, webTheme(colors.dark))).apply {
        layoutParams = fillParent()
        settings.javaScriptEnabled = true
        settings.blockNetworkLoads = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        runCatching { settings.isAlgorithmicDarkeningAllowed = false }
        setBackgroundColor(android.graphics.Color.parseColor(colors.background))
        webViewClient = object : WebViewClient() {
            // со страницы никуда не уходят: ссылки она отдаёт сообщением
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = if (request.url.scheme == "data") null else forbidden()
            // без ответа true система закрывает всё приложение
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
                if (web !== view) return true
                web = null
                view.destroy()
                // показанная начинается заново: всё, кроме последних букв, уже в черновике
                if (showing) load() else fail(UiText.of(R.string.page_stopped))
                return true
            }
        }
        WebViewCompat.addWebMessageListener(this, LISTENER, setOf("https://${PageOrigin.host(pageId)}")) { view, message, _, mainFrame, _ ->
            if (mainFrame && view === web) ReviewPage.message(message.data)?.let(::take)
        }
    }

    // ---- на страницу

    /** Черновик уходит на страницу в конце оборота: несколько изменений рисуются один раз. */
    private fun push() {
        if (!filled || pushing) return
        pushing = true
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            pushing = false
            val state = if (filled) page?.state(flushed) { it.get(ctx) } else null
            if (state != null) tell("agtermReview.state($state)")
        }
    }

    private fun tell(script: String) { if (filled) web?.evaluateJavascript(script, null) }

    private fun changed() {
        inner = model?.editor != null || page?.listing == true
        notice = model?.let { it.alert?.label ?: it.problem }
        height = page?.height?.toFloat() ?: 0f
        folder?.reviewChanged()
        push()
        if (page?.let { it.isNarrow && it.anchors != widened } == true) layOut()
    }

    fun wear(next: PageColors) {
        if (next == colors) return
        colors = next
        val w = web ?: return
        w.setBackgroundColor(android.graphics.Color.parseColor(next.background))
        w.evaluateJavascript("document.getElementById('agterm-theme').textContent = ${JsonPrimitive(css())}", null)
        tell("agtermReview.theme()")
    }

    // ---- со страницы

    private fun take(message: JsonObject) {
        when (val what = (message["do"] as? JsonPrimitive)?.contentOrNull) {
            "ready" -> scope.launch { if (folder == null) fill() else if (fill(file)) page?.show(file.first) }
            "filled" -> {
                given?.let { page?.show(it, widened) }
                given = null
                layingOut = false
                filled = true
                showing = true
                loading = false
                if (folder == null) onLoad(WebLoad("loaded"))
                filling?.complete(true)
                endWaits()
                changed()
            }
            "failed" -> fail(UiText.raw((message["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()))
            else -> {
                val page = page ?: return
                if (parting != null || isMoving && what == "write") return
                val step = page.take(message)
                // набранное страница уже показывает
                if (what != "typed") changed() else inner = model?.editor != null
                when (step) {
                    ReviewPage.Step.None -> {}
                    is ReviewPage.Step.Unanswered -> android.os.Handler(android.os.Looper.getMainLooper()).post {
                        tell("agtermReview.unanswered(${kotlinx.serialization.json.JsonArray(step.keys.map(::JsonPrimitive))})")
                    }
                    is ReviewPage.Step.Open -> link = Uri.parse(step.url)
                    ReviewPage.Step.Whole -> layOut()
                    is ReviewPage.Step.Go -> folder?.jump(step.target, step.writes)
                }
            }
        }
    }

    /** Отдать странице текст; diff — как сейчас просят: целиком или вокруг правок и заметок. */
    private suspend fun fill() {
        val source = replica.source ?: return
        val page = page ?: return
        val load = loads
        val review = page.model.review
        val whole = page.whole
        val around = page.anchors
        val (diff, content) = withContext(Dispatchers.Default) {
            when (val c = source.content) {
                ReviewContent.Folder -> return@withContext null to null
                is ReviewContent.Document -> null to ReviewPage.content(review, c, source.pictures)
                is ReviewContent.Diff -> ReviewDiff(if (whole) c.patch else c.patch.view(around)).let { it to ReviewPage.content(review, it, source.pictures) { t -> t.get(ctx) } }
            }
        }
        if (content == null || load != loads || closed) return
        widened = around
        given = diff
        filled = false
        web?.evaluateJavascript("agdroidLoad($content)", null)
    }

    // ---- файлы папки

    private fun endWaits() { waits.forEach { it.complete(Unit) }; waits.clear() }

    override suspend fun ready(): Boolean {
        while (!filled && !closed && !hasFailed) CompletableDeferred<Unit>().also { waits += it }.await()
        return filled && !closed
    }

    override suspend fun read(copied: FolderAnswer.Copied) = replica.fileText(copied)

    /** false — страница упала или началась заново. */
    private suspend fun fill(next: Pair<ReviewPage.File, FolderReview.Text?>): Boolean {
        val source = replica.source ?: return false
        val review = page?.model?.review ?: return false
        val load = loads
        // нажатие, которое ещё в пути, говорит о прежней раскладке
        filled = false
        val content = withContext(Dispatchers.Default) {
            ReviewPage.content(review, next.first, next.second?.document, ReviewPictures(next.second?.pictures.orEmpty(), source.pictures.cards))
        }
        if (load != loads || closed) return false
        val done = CompletableDeferred<Boolean>().also { filling = it }
        web?.evaluateJavascript("agdroidLoad($content)", null) ?: return false
        return done.await() && load == loads && !closed
    }

    // в своём scope: снятый вопрос о файле не должен бросить страницу на полпути
    override suspend fun show(file: ReviewPage.File, text: FolderReview.Text?, isWanted: () -> Boolean, shown: () -> Unit): Boolean {
        val turn = ++shows
        return scope.async {
            turns.withLock {
                while (turn == shows && ready() && turn == shows && isWanted()) {
                    if (!fill(file to text)) continue
                    this@ReviewScreen.file = file to text
                    page?.show(file)
                    shown()
                    changed()
                    return@withLock true
                }
                false
            }
        }.await()
    }

    override fun go(target: ReviewModel.Target, writes: Boolean) = tell("agtermReview.show(${JsonPrimitive(ReviewPage.key(target))}, $writes)")

    override suspend fun leaveFile(): Boolean {
        if (catchUp()) return model?.leave() != false
        model?.report(UiText.of(R.string.review_may_be_lost))
        return false
    }

    /** Показать diff с другими строками; набранное и место на странице остаются. */
    private fun layOut() {
        val page = page ?: return
        if (layingOut || !filled) return
        layingOut = true
        val load = loads
        scope.launch {
            // целиком файлы лежат у ведущего, там же и строки вокруг новых заметок
            if (!holdsWhole) try {
                replica.loadText(page.whole)
                holdsWhole = page.whole
            } catch (_: java.io.IOException) {
                page.whole = false
                if (load != loads) return@launch
                layingOut = false
                widened = page.anchors
                page.model.report(UiText.of(R.string.review_diff_unread))
                return@launch
            }
            if (load == loads && !closed) fill()
        }
    }

    // ---- из приложения

    /** Отменить проверку; false — её здесь нет, закрывать надо саму страницу. */
    fun cancel(): Boolean {
        val m = model ?: return false
        m.cancel()
        changed()
        return true
    }

    /** «Назад»: закрыть список или редактор; набранное остаётся в черновике. */
    fun back() {
        if (page?.listing == true) return tell("agtermReview.back()")
        scope.launch { if (saveEditor() == null) changed() }
    }

    // иначе клавиатура осталась бы поднятой над терминалом
    private fun hideKeyboard() {
        val token = web?.takeIf { it.hasFocus() }?.windowToken ?: return
        ctx.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(token, 0)
    }

    // ---- уход

    /**
     * Забрать текст открытого редактора, какой он на странице сейчас: сообщение о нём ещё может быть в пути. Ввод на
     * странице стоит, пока это не кончится. false — страница не ответила.
     */
    private suspend fun catchUp(): Boolean {
        val w = web
        if (!showing || w == null) return true
        val flush = ++flushes
        val answer = CompletableDeferred<String?>()
        w.evaluateJavascript("agtermReview.last($flush)") { answer.complete(it) }
        val last = withTimeoutOrNull(ANSWER_MS) { answer.await() }?.let(ReviewPage::message)
        last?.let { page?.hear((it["editor"] as? JsonPrimitive)?.intOrNull, (it["text"] as? JsonPrimitive)?.contentOrNull) }
        flushed = maxOf(flushed, flush)
        push()
        return last != null
    }

    private suspend fun saveEditor(): ReviewFailure? = if (!catchUp()) ReviewFailure.Local(ReviewFailure.Why.NO_ANSWER) else model?.handOver()

    /** Экран закрыт: забрать последнее набранное, потом отпустить WebView. */
    fun close() {
        if (closed) return
        closed = true
        filling?.complete(false)
        endWaits()
        val last = scope.async { saveEditor() }
        parting = last
        scope.launch {
            last.await()
            model?.close()
            web?.destroy()
            web = null
        }
    }

    private companion object {
        const val LISTENER = "agdroidReview"
        const val ANSWER_MS = 3_000L
        /** Строки страницы по-английски и их перевод. */
        val WORDS = mapOf(
            "recommended" to R.string.review_js_recommended, "none of these" to R.string.review_js_none,
            "select all" to R.string.review_js_all, "unselect all" to R.string.review_js_no_all,
            "Save" to R.string.review_js_save, "Cancel" to R.string.review_cancel, "Delete" to R.string.review_js_delete,
            "Ctrl+↵ save · esc cancel" to R.string.review_js_keys, "Submit" to R.string.review_submit,
            "Filter the inbox" to R.string.review_js_filter_inbox, "Filter the notes" to R.string.review_js_filter_notes, "Filter" to R.string.review_js_filter,
            "Show notes" to R.string.review_js_show_notes, "Hide notes" to R.string.review_js_hide_notes,
            "Not saved, try again" to R.string.review_js_again, "Saving" to R.string.review_js_saving,
            "Files" to R.string.review_js_files, "Contents" to R.string.review_js_contents, "Inbox" to R.string.review_js_inbox,
            "Notes" to R.string.review_js_notes, "File note" to R.string.review_js_file_note, "Changes" to R.string.review_js_changes, "Later" to R.string.review_js_later,
            "file note" to R.string.review_js_file_note, "line %1\$s" to R.string.review_line, "lines %1\$s" to R.string.review_lines,
            "no content changes" to R.string.review_js_no_changes, "⋯ 1 unchanged line" to R.string.review_js_gap_one, "⋯ {n} unchanged lines" to R.string.review_js_gap,
        )
    }
}

/** Проверка на месте страницы панели. [review] — null, пока канал поднимается. */
@Composable
fun ReviewPane(page: String, title: String, review: ReviewReplica?, control: PageControl, active: Boolean, onLoad: (WebLoad) -> Unit, onLeave: () -> Unit,
               onScreen: (ReviewScreen?) -> Unit, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val colors = pageColors()
    val screen = remember(review) { review?.let { ReviewScreen(ctx, page, it, colors) } }
    DisposableEffect(screen) {
        onScreen(screen)
        screen?.onLoad = { onLoad(it.copy(title = title.takeIf { _ -> it.load == "loaded" })) }
        screen?.onLeave = onLeave
        control.reloadOriginal = { screen?.load() }
        screen?.load()
        onDispose { onScreen(null); screen?.close() }
    }
    LaunchedEffect(screen, colors) { screen?.wear(colors) }
    BackHandler(enabled = active && screen?.inner == true) { screen?.back() }
    Box(modifier.fillMaxWidth().background(Color(android.graphics.Color.parseColor(colors.background))), contentAlignment = Alignment.Center) {
        ReviewWeb(screen, screen?.let { it::load })
    }
    screen?.link?.let { OutsideLink(it) { screen.link = null } }
}

/** Страница проверки или почему её нет. */
@Composable
internal fun BoxScope.ReviewWeb(screen: ReviewScreen?, reload: (() -> Unit)?, showsLoading: Boolean = true) {
    val web = screen?.web
    if (web != null) key(web) { AndroidView({ web }, Modifier.fillMaxSize().testTag("review-web")) }
    val failure = screen?.failure
    if (failure != null) Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(24.dp).testTag("review-error"),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        val ctx = LocalContext.current
        Text(stringResource(R.string.page_load_failed), style = MaterialTheme.typography.titleMedium)
        Text(failure.get(ctx), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        // вопрос «удалить заметки?» обычно показывает страница, а её нет
        screen.notice?.let { Text(it.get(ctx), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
        Button(onClick = { reload?.invoke() }, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.page_reload)) }
    } else if (showsLoading && screen?.loading != false) CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("page-loading"))
}
