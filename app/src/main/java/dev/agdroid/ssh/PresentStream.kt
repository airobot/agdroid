package dev.agdroid.ssh

import com.trilead.ssh2.Session
import dev.agdroid.core.AskForm
import dev.agdroid.core.PageSource
import dev.agdroid.core.Presentation
import dev.agdroid.core.Presentation.Frame
import dev.agdroid.core.PresentationPage
import dev.agdroid.core.Remote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.OutputStream
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Поток презентации одной сессии (docs/protocol/02, 04 §3): телефон — активное зеркало. Сообщает маку, какую
 * панель ведёт (`lead.report`), получает вопросы с кнопками и страницы поверх панели.
 * Порядок при уходе (02 §4 п.3): отзыв лида → отказ от неотвеченного вопроса → закрыть поток.
 */
class PresentStream(
    private val connect: () -> HostConnection,
    private val session: String,
    private val pane: String,
    private val silenceMs: Long = 30_000,
    private val backoffMs: (Int) -> Long = { dev.agdroid.core.Backoff.ms(it) },
) : AutoCloseable {
    enum class Link { CONNECTING, LIVE, NEEDS_UPDATE, ENDED }

    private val _link = MutableStateFlow(Link.CONNECTING)
    val link: StateFlow<Link> = _link
    /** Вопрос на экране (только пока ведём панель). */
    private val _ask = MutableStateFlow<Presentation.Ask?>(null)
    val ask: StateFlow<Presentation.Ask?> = _ask
    /** Ответ отправлен: карточка пишет «Ответ отправлен» и ждёт, пока мак её снимет (ask.dismiss). */
    private val _sent = MutableStateFlow(false)
    val sent: StateFlow<Boolean> = _sent
    /** Панель HUD мака над этой панелью (как iPhone, `PaneSession.hud`): пока поток жив, ведёт телефон или нет. */
    private val _hud = MutableStateFlow<dev.agdroid.core.Hud?>(null)
    val hud: StateFlow<dev.agdroid.core.Hud?> = _hud
    /** Статус агента сессии, как его шлёт мак (iOS `PaneSession.status`). */
    /** Тема терминала мака; переживает переподключение, как в iOS (`appearance` хранится между attach). */
    private val _look = MutableStateFlow<dev.agdroid.core.HostLook?>(null)
    val look: StateFlow<dev.agdroid.core.HostLook?> = _look
    private val _status = MutableStateFlow<Presentation.Status?>(null)
    val status: StateFlow<Presentation.Status?> = _status
    /** Мак умеет показать папку панели на телефоне. */
    private val _opensFolder = MutableStateFlow(false)
    val opensFolder: StateFlow<Boolean> = _opensFolder
    /** Почему мак не открыл папку; null — отказа нет или его уже прочли. */
    private val _folderRefusal = MutableStateFlow<dev.agdroid.core.UiText?>(null)
    val folderRefusal: StateFlow<dev.agdroid.core.UiText?> = _folderRefusal
    /** Причины `status.clear`, уже отправленные за это открытие; новый статус снова разрешает все, кроме select. */
    private val cleared = mutableSetOf<String>()
    /** Страницы панели: слоты, состояние для мака, команды мака. */
    val pages = PanePages(connect, ::send)

    private val lock = Object()
    @Volatile private var closing = false
    @Volatile private var out: OutputStream? = null
    @Volatile private var channel: Session? = null
    @Volatile private var conn: HostConnection? = null
    @Volatile var gen: Int? = null
        private set
    @Volatile private var leading = false
    /** Ведёт ли телефон панель по словам терминала; в фоне мак всё равно слышит «нет». */
    private var wanted = false
    private var paused = false
    private val front = Object()
    private var reported: List<String>? = null
    @Volatile private var lastFrame = System.currentTimeMillis()

    fun start() { thread(name = "present", isDaemon = true) { run(0) } }

    private fun run(failures: Int) {
        var fails = failures
        while (!closing) {
            synchronized(front) { while (paused && !closing) front.wait() }
            if (closing) return
            val gate = Presentation.Gate()
            var watchdog: Thread? = null
            var refused = false
            try {
                val c = synchronized(lock) { conn?.takeIf { it.isAlive() } ?: connect().also { conn = it } }
                val s = c.open(Remote.agtermctl(Presentation.cmd(session)))
                channel = s; out = s.stdin
                if (synchronized(front) { paused }) s.close()
                synchronized(lock) { reported = null; gen = null }
                write(Presentation.hello())
                lastFrame = System.currentTimeMillis()
                // сторож тишины; его будят (interrupt) на выходе из потока — это не ошибка
                watchdog = thread(name = "present-silence", isDaemon = true) {
                    try {
                        while (channel === s && !closing) {
                            Thread.sleep(minOf(1000, silenceMs))
                            if (System.currentTimeMillis() - lastFrame > silenceMs) { runCatching { s.close() }; break }
                        }
                    } catch (_: InterruptedException) {
                    }
                }
                s.stdout.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        lastFrame = System.currentTimeMillis()
                        val f = Presentation.parse(line) ?: continue
                        if (!gate.accept(f)) continue
                        if (handle(f)) return // ended
                    }
                }
            } catch (e: Exception) {
                refused = e.waitsForUser
            } finally {
                watchdog?.interrupt() // при любом выходе, и после ended тоже
            }
            channel = null; out = null; gen = null
            pages.takeDown() // мак сам разберётся по уходу зрителя
            dropAsk(refuse = false)
            _hud.value = null
            _status.value = null
            if (closing || _link.value == Link.NEEDS_UPDATE || _link.value == Link.ENDED) return
            if (_link.value == Link.LIVE) fails = 0
            _link.value = Link.CONNECTING
            if (synchronized(front) { paused }) {
                synchronized(lock) { runCatching { conn?.close() }; conn = null }
                fails = 0
                continue
            }
            fails++
            try { Thread.sleep(if (refused) REFUSED_PAUSE_MS else backoffMs(fails)) } catch (_: InterruptedException) { return }
            synchronized(lock) { conn?.takeIf { !it.isAlive() }?.let { runCatching { it.close() }; conn = null } }
        }
    }

    /** true — поток окончен навсегда. */
    private val batch = Presentation.PendingBatch()

    private fun handle(f: Frame): Boolean {
        when (f) {
            is Frame.Hello -> {
                gen = f.gen
                if ("asks.only" !in f.kinds) {
                    // старый мак маршрутизировал бы телефону overlay и pick, которые мы обязаны отклонять (02 §1.6)
                    _link.value = Link.NEEDS_UPDATE
                    runCatching { channel?.close() }
                    return true
                }
                pages.enabled = Presentation.PAGE_KINDS.all { it in f.kinds }
                pages.gen = f.gen
                _opensFolder.value = pages.enabled && "page.folder" in f.kinds
                _link.value = Link.LIVE
                report()
                if (leading) pages.reopenLink()
            }
            is Frame.Ping -> write(Presentation.ack(f.gen))
            is Frame.Ended -> { _link.value = Link.ENDED; pages.dropLink(); pages.takeDown(); dropAsk(refuse = false); _hud.value = null; return true }
            // remaining 0 — время мака уже вышло; свой таймер на остаток держит экран
            is Frame.HudShown -> _hud.value = f.hud?.takeIf { it.over(pane) && it.remaining != 0.0 }
            is Frame.Snapshot -> { _hud.value = f.hud?.takeIf { it.over(pane) && it.remaining != 0.0 }; status(f.status); _look.value = f.look }
            is Frame.LookChanged -> _look.value = f.look
            is Frame.StatusShown -> status(f.status)
            is Frame.AskRequest -> {
                val a = f.ask
                if (!leading || (a.pane != null && !a.pane.equals(pane, true)) || a.buttons.isEmpty()) {
                    gen?.let { write(Presentation.askRejected(it, a)) }
                } else { _sent.value = false; _ask.value = a } // новый вопрос заменяет показанный
            }
            is Frame.AskDismiss -> _ask.value?.let { a ->
                if (a.id == f.id && a.owner == f.owner && (f.offer == null || f.offer == a.offer)) { _ask.value = null; _sent.value = false }
            }
            // без лида страницу тоже берём: отказ закончил бы её на маке, а так он сам перенесёт её к ведущему (iOS `pageRequest`)
            is Frame.PageRequest -> if (!paused && !closing) pages.request(f, pane)
            is Frame.PageClose -> pages.closeFromOrigin(f.page, f.reason)
            is Frame.Command -> pages.command(f.command)
            is Frame.FolderRefused -> _folderRefusal.value = dev.agdroid.core.UiText.of(when (f.reason) {
                "folderTooBroad" -> dev.agdroid.R.string.files_too_broad
                "notPresenter", "paneNotAttached" -> dev.agdroid.R.string.files_not_leading
                else -> dev.agdroid.R.string.files_not_opened
            })
            is Frame.PendingChunk -> batch.add(f)
            is Frame.PendingCommit -> batch.commit()?.forEach { if (handle(it)) return true }
            is Frame.Other -> {}
        }
        return false
    }

    private fun status(next: Presentation.Status?) {
        if (next != _status.value) synchronized(cleared) { cleared.retainAll(setOf("select")) }
        _status.value = next
    }

    /**
     * Ввод с телефона (iOS `PaneSession.typed`): Ctrl+C — interrupt каждый раз, Enter — submit, остальное — key,
     * каждая причина один раз на открытие. Мак сам решает по своему правилу, гаснет ли метка.
     */
    fun typed(bytes: ByteArray) = clearStatus(when {
        bytes.size == 1 && bytes[0] == 0x03.toByte() -> "interrupt"
        bytes.size == 1 && bytes[0] == 0x0D.toByte() -> "submit"
        else -> "key"
    })

    private fun clearStatus(reason: String) {
        if (!leading) return
        val g = gen ?: return
        if (reason != "interrupt" && !synchronized(cleared) { cleared.add(reason) }) return
        // select — про всю сессию, остальное — про эту панель
        write(Presentation.statusClear(g, reason, pane.takeIf { reason != "select" }))
    }

    /** Телефон стал (или перестал быть) ведущим панели: отчёт маку; потеря лида — отказ от вопроса. Страницы остаются без ввода, пока мак их не переложит (iOS `lostLead`): снятую молча он считал бы показанной здесь. */
    fun setLeading(value: Boolean) { wanted = value; lead(value && !paused) }

    /** Лид вернулся без смены роли (iOS `PaneSession.title`, `.regained`): прежний отзываем вместе с вопросом, страницы остаются. */
    fun regained() {
        if (!leading) return
        leading = false
        report()
        dropAsk(refuse = true)
        leading = true
        report()
    }

    /** Приложение ушло в фон: мак слышит, что панель не наша, и вопрос возвращается ему; поток ждёт [resume]. */
    fun pause() {
        if (paused || closing) return
        synchronized(front) { paused = true }
        lead(false)
        pages.takeDown()
        // после отзыва лида: он уже в очереди
        runCatching { writer.execute { runCatching { channel?.close() }; pages.rest() } }
    }

    fun resume() {
        if (!paused) return
        synchronized(front) { paused = false; front.notifyAll() }
        lead(wanted)
    }

    private fun lead(value: Boolean) {
        if (leading == value) return
        leading = value
        if (!value) {
            report() // сначала отзыв, потом отказ: иначе мак отдал бы вопрос обратно нам же
            dropAsk(refuse = true)
        } else {
            report()
            if (_link.value == Link.LIVE) pages.reopenLink()
        }
    }

    private fun report() {
        val g = gen ?: return
        // всё под замком: hello и терминал отчитываются из разных потоков, и устаревшее «не ведём» уходило маку последним
        synchronized(lock) {
            val leaders = if (leading) listOf(pane) else emptyList()
            if (reported == leaders) return
            reported = leaders
            write(Presentation.leadReport(g, leaders))
            // панель готова к вводу с телефона: как iPhone на becameReady; раньше отчёта мак это отбросит
            if (leaders.isNotEmpty()) clearStatus("select")
        }
    }

    /** Ответ (кнопка и форма, уже проверенные по правилам хоста); после него карточка ждёт ask.dismiss. */
    fun answer(ask: Presentation.Ask, answer: AskForm.Answer) {
        if (_ask.value != ask || _sent.value) return
        val g = gen ?: return
        write(Presentation.askResolve(g, ask, answer))
        _sent.value = true
    }

    /** «Файлы»: папку панели мак покажет на этом телефоне обычной страницей. */
    fun openFolder() { if (leading) gen?.let { write(Presentation.folderOpen(it, pane)) } }
    fun folderRefusalSeen() { _folderRefusal.value = null }

    /** HUD истёк по `remaining`: мак снимает его у себя сам и кадра может не прислать. */
    fun expireHud(hud: dev.agdroid.core.Hud) { _hud.compareAndSet(hud, null) }

    /** Вопрос истёк по `remaining`: снимаем без отказа (02 §2.7). */
    fun expire(ask: Presentation.Ask) { if (_ask.value == ask) { _ask.value = null; _sent.value = false } }

    private fun dropAsk(refuse: Boolean) {
        val a = _ask.value ?: return
        val answered = _sent.value
        _ask.value = null; _sent.value = false
        // отвеченный вопрос не отдаём обратно: мак уже получил ответ
        if (refuse && !answered) gen?.let { write(Presentation.askRejected(it, a)) }
    }

    private fun send(line: String) = write(line)

    // один поток на все кадры: мак принимает status.clear только после lead.report, ask.rejected — после отзыва лида
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "present-write").apply { isDaemon = true } }

    private fun write(line: String) {
        val o = out ?: return
        runCatching { writer.execute { runCatching { synchronized(o) { o.write((line + "\n").toByteArray()); o.flush() } } } }
    }

    override fun close() {
        if (closing) return
        synchronized(front) { closing = true; front.notifyAll() }
        writer.shutdown() // уже поставленные кадры уйдут, новые — нет
        thread(name = "present-close", isDaemon = true) {
            leading = false
            val g = gen
            val o = out
            if (g != null && o != null) runCatching {
                synchronized(o) {
                    o.write((Presentation.leadReport(g, emptyList()) + "\n").toByteArray())
                    _ask.value?.takeIf { !_sent.value }?.let { o.write((Presentation.askRejected(g, it) + "\n").toByteArray()) }
                    o.flush()
                }
            }
            _ask.value = null
            pages.close()
            runCatching { channel?.close() }
            runCatching { conn?.close() }
        }
    }

    companion object {
        private const val REFUSED_PAUSE_MS = 300_000L
        fun isUuid(s: String) = runCatching { UUID.fromString(s) }.isSuccess && s.length == 36
    }
}

/**
 * Страницы поверх панели (04 §3.4–3.5): слот «вся сессия» и слот панели, по одной странице. Принятие —
 * сразу `page.state` и канал `page-serve` по токену; закрытие — `page.closed`; команды мака применяет экран и
 * подтверждает [applied]. Уход с панели снимает страницы молча.
 */
class PanePages(private val connect: () -> HostConnection, private val send: (String) -> Unit) {
    data class Shown(
        val page: PresentationPage, val offer: Int?, val slot: String, val client: PageServeClient?,
        val state: Presentation.PageState,
        /** Проброс dev-сервера: WebView грузит [PhoneForward.url], маку уходит адрес с его портом. */
        val forward: PhoneForward? = null,
        /** Мак не дал проброс и после обновления ключа. */
        val forwardRefused: Boolean = false,
        /** Проверка документа: её экран читает и пишет через неё, а не через [client]. */
        val review: ReviewReplica? = null,
    )

    @Volatile var enabled = false
    @Volatile var gen: Int = 0
    private val _shown = MutableStateFlow<List<Shown>>(emptyList())
    /** Открытые страницы, последняя — сверху. */
    val shown: StateFlow<List<Shown>> = _shown
    private val _commands = MutableSharedFlow<Presentation.PageCommand>(extraBufferCapacity = 16)
    val commands: SharedFlow<Presentation.PageCommand> = _commands
    /** Только состояние: под этим замком не ждут сети — его берёт и главный поток. */
    private val lock = Object()
    private val connLock = Object()
    @Volatile private var conn: HostConnection? = null
    @Volatile private var closed = false
    /** Поток проверок; переживает экран: по нему досылается последнее набранное. */
    private val reviews by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private val saves = java.util.concurrent.CopyOnWriteArraySet<java.util.concurrent.CountDownLatch>()

    private fun host(): HostConnection = synchronized(connLock) {
        if (closed) throw java.io.IOException("closed")
        conn?.takeIf { it.isAlive() } ?: connect().also {
            conn = it
            if (closed) { it.close(); throw java.io.IOException("closed") } // ушли, пока соединялись
        }
    }

    private val upgradeLock = Object()
    /** Соединение, на котором мак уже ответил, что обновлять ключ нечем: второй раз не спрашиваем. */
    @Volatile private var notUpgraded: HostConnection? = null
    /** Соединения с прежними правами: на них ещё могут жить каналы других страниц. */
    private val retired = java.util.concurrent.CopyOnWriteArrayList<HostConnection>()

    /** Канал к dev-серверу. Отказ мака один раз обновляет ключ телефона, и канал открывается на новом соединении (iOS `PanePages.refused`). */
    private fun tunnel(page: String, host: String, port: Int): PhoneForward.Tunnel {
        val c = host()
        return try { c.tunnel(host, port) } catch (e: ForwardRefused) {
            try { if (upgraded(c)) host().tunnel(host, port) else throw e } catch (e: ForwardRefused) {
                update(page) { it.copy(forwardRefused = true) }
                throw e
            }
        }
    }

    /** Страница открывает несколько соединений сразу, и отказ получает каждое: мак просим один раз. */
    private fun upgraded(refused: HostConnection): Boolean = synchronized(upgradeLock) {
        if (notUpgraded === refused) return false
        if (conn !== refused) return true
        val ok = runCatching { refused.upgradeKey() }.getOrDefault(false)
        if (ok) { retired += refused; synchronized(connLock) { if (conn === refused) conn = null } } else notUpgraded = refused
        ok
    }

    fun request(f: Frame.PageRequest, pane: String) {
        fun reject(reason: String) = send(Presentation.pageRejected(gen, f.pageId, f.offer, reason))
        val page = f.page
        val slot = f.pane ?: "session"
        when {
            f.pane != null && !f.pane.equals(pane, true) -> return reject("the pane is not shown on the phone")
            !PresentStream.isUuid(f.pageId) -> return reject("invalid page id")
            page == null -> return reject("malformed page")
            page.source is PageSource.Other -> return reject("the phone cannot show a ${(page.source as PageSource.Other).kind} page")
            (page.source as? PageSource.Url)?.url?.let { runCatching { java.net.URI(it).host }.getOrNull()?.lowercase()?.endsWith(".localhost") } == true ->
                return reject("a localhost name needs a forward")
            _shown.value.any { it.slot == slot } -> return reject("a page is already open there")
        }
        page!!
        val forward = (page.source as? PageSource.Forwarded)?.let { src ->
            PhoneForward.start(src.url) { host, port ->
                tunnel(page.page, host, port)
            } ?: return reject(if (dev.agdroid.core.ForwardedPage.of(src.url) == null) "invalid url" else "no free local port for the page's forward")
        }
        val first = Presentation.PageState(page.page, f.offer)
        synchronized(lock) { _shown.value = _shown.value + Shown(page, f.offer, slot, null, first, forward) }
        send(Presentation.pageState(gen, first)) // первый page.state — сразу, ещё до загрузки (04 §3.3.3)
        if (page.source.usesChannel) thread(name = "page-serve", isDaemon = true) {
            val client = try {
                host().pageServe(page.token) { lost(page.page) }
            } catch (_: Exception) { null }
            if (client == null) return@thread lost(page.page)
            val review = if (page.source is PageSource.Review) ReviewReplica(client, reviews) else null
            update(page.page) { it.copy(client = client, review = review) }
            // закрыли, пока канал открывался
            if (_shown.value.none { it.page.page == page.page }) client.close()
        }
    }

    /**
     * Ссылка на loopback мака из терминала (iOS `PanePages.open`, #1327): страница поверх панели через проброс, как мак
     * открывает такую ссылку у себя. Браузер телефона искал бы адрес на самом телефоне. Мак о ней не знает: ни
     * `page.state`, ни `page.closed`. Новая ссылка сменяет прошлую. false — адрес не на loopback или порт не открылся.
     */
    fun openLink(url: String): Boolean = showLink(url, hidden = false).also { if (it) link = OpenLink(url) }

    /** Открытая ссылка: мак о ней не знает и после обрыва или возврата панели сам её не вернёт (iOS `PanePages.reopenLink`). */
    private data class OpenLink(val url: String, val hidden: Boolean = false)
    @Volatile private var link: OpenLink? = null

    /** Панель снова наша: страница по ссылке возвращается, скрытая — скрытой. */
    fun reopenLink() {
        val l = link ?: return
        if (_shown.value.none { it.slot == LINK }) showLink(l.url, l.hidden)
    }

    fun dropLink() { link = null }

    private fun showLink(url: String, hidden: Boolean): Boolean {
        val id = java.util.UUID.randomUUID().toString()
        val forward = PhoneForward.start(url) { host, port ->
            tunnel(id, host, port)
        } ?: return false
        val page = PresentationPage(id, "", url, PageSource.Forwarded(url), javascript = true, navigation = true, browse = true, persistent = true)
        val old = synchronized(lock) {
            val last = _shown.value.filter { it.slot == LINK }
            _shown.value = _shown.value - last.toSet() + Shown(page, null, LINK, null, Presentation.PageState(id, null, hidden = hidden), forward)
            last
        }
        old.forEach { it.forward?.stop() }
        return true
    }

    /** «Показать терминал»: одно нажатие открывает терминал, сколько бы страниц ни лежало поверх (iOS `hideAll`). */
    fun hideAll() = _shown.value.forEach { s -> report(s.page.page) { it.copy(hidden = true) } }

    private fun update(page: String, f: (Shown) -> Shown) = synchronized(lock) {
        _shown.value = _shown.value.map { if (it.page.page == page) f(it) else it }
    }

    private fun remove(page: String): Shown? {
        val s = synchronized(lock) {
            _shown.value.firstOrNull { it.page.page == page }?.also { _shown.value = _shown.value - it }
        } ?: return null
        release(s)
        return s
    }

    private fun release(s: Shown) {
        s.forward?.stop()
        val review = s.review
        if (review == null) { runCatching { s.client?.close() }; return }
        // канал проверки живёт, пока мак не подтвердит всё набранное (iOS `PanePages.finish`)
        val saved = java.util.concurrent.CountDownLatch(1)
        saves += saved
        reviews.launch { try { review.finish() } finally { saves -= saved; saved.countDown() } }
    }

    /** Дождаться, пока набранное в снятых проверках дойдёт, но не дольше [SAVE_MS]. Не с главного потока: на нём идёт сама запись. */
    private fun awaitSaves() {
        val until = System.currentTimeMillis() + SAVE_MS
        saves.forEach { it.await((until - System.currentTimeMillis()).coerceAtLeast(0), java.util.concurrent.TimeUnit.MILLISECONDS) }
    }

    /** Файл страницы с мака; ждёт канал, пока он поднимается. */
    fun fetch(page: String, path: String, timeoutMs: Long = 30_000): PageServeClient.Response =
        withClient(page, timeoutMs) { c, left -> c.fetch(path, left) }

    /** Запрос страницы к маку ([PageServeClient.bridge]). */
    fun bridge(page: String, request: String): String =
        withClient(page, 30_000) { c, _ -> c.bridge(request) }

    /** Хвост лога страницы; null — файл не менялся. */
    fun tail(page: String, stamp: kotlinx.serialization.json.JsonObject?, timeoutMs: Long = 30_000): PageServeClient.LogRead? =
        withClient(page, timeoutMs) { c, left -> c.tail(stamp, left) }

    /** Страницы файлов, снятые со списком на экране: мак, вернув такую, сам откроет выбранный файл (iOS `lists`). */
    val folderLeftOff = java.util.concurrent.ConcurrentHashMap<String, dev.agdroid.core.FolderModel.LeftOff>()

    /** Вопрос о папке страницы; отмена корутины снимает его и на маке. */
    suspend fun folder(page: String, request: dev.agdroid.core.FolderRequest): dev.agdroid.core.FolderAnswer {
        val call = PageServeClient.Call()
        fun ask(): dev.agdroid.core.FolderAnswer {
            fun failed(reason: dev.agdroid.core.UiText) = dev.agdroid.core.FolderAnswer.Failed(reason)
            val unread = dev.agdroid.core.UiText.of(dev.agdroid.R.string.files_unread)
            return try {
                dev.agdroid.core.FolderAnswer.parse(withClient(page, 30_000) { c, left -> c.folder(request.json(), call, left) }) ?: failed(unread)
            } catch (e: PageServeClient.Lost) { failed(unread) } catch (e: Exception) { failed(e.message?.let(dev.agdroid.core.UiText::raw) ?: unread) }
        }
        return kotlinx.coroutines.suspendCancellableCoroutine { c ->
            c.invokeOnCancellation { thread(name = "folder-cancel", isDaemon = true) { call.cancel() } }
            Dispatchers.IO.dispatch(c.context, Runnable { c.resumeWith(Result.success(ask())) })
        }
    }

    private fun <T> withClient(page: String, timeoutMs: Long, call: (PageServeClient, Long) -> T): T {
        val until = System.currentTimeMillis() + timeoutMs
        while (true) {
            val s = _shown.value.firstOrNull { it.page.page == page } ?: throw PageServeClient.Failed("page closed")
            val c = s.client
            if (c != null && !c.closed) return call(c, (until - System.currentTimeMillis()).coerceAtLeast(1000))
            if (System.currentTimeMillis() > until) throw PageServeClient.Failed("no channel")
            Thread.sleep(100)
        }
    }

    /** Ответ на текстовую команду: итог и состояние текста после неё. */
    fun result(page: String, seq: Int, ok: Boolean, text: String? = null, error: String? = null, state: dev.agdroid.core.TextState? = null) {
        val s = _shown.value.firstOrNull { it.page.page == page }
        send(Presentation.pageResult(gen, page, s?.offer, seq, ok, text, error, state, s?.state?.folder))
    }

    /** Экран сообщает изменения (загрузка, заголовок, навигация, скрытие): маку уходит последнее состояние. */
    fun report(page: String, folderChange: dev.agdroid.core.FolderChange? = null, change: (Presentation.PageState) -> Presentation.PageState) {
        var out: Presentation.PageState? = null
        var own = false
        update(page) { s ->
            val n = change(s.state).let { if (s.forwardRefused && it.load == "failed") it.copy(error = "the host does not let this phone forward to the page") else it }
            if (n != s.state || folderChange != null) out = n; own = s.slot == LINK; s.copy(state = n)
        }
        if (own) out?.let { n -> link = link?.copy(hidden = n.hidden) } else out?.let { send(Presentation.pageState(gen, it, folderChange)) }
    }

    fun command(c: Presentation.PageCommand) {
        if (_shown.value.none { it.page.page == c.page }) {
            // текстовую команду мак ждёт 5 с: без страницы отвечаем сразу (04 §3.3.6)
            if (c.isText) send(Presentation.pageResult(gen, c.page, null, c.seq, false, error = "page not shown"))
            return
        }
        _commands.tryEmit(c)
    }

    /** Команда применена экраном (или проигнорирована, как resize): эхо seq в `appliedSeq`. */
    fun applied(page: String, seq: Int) = report(page) { it.copy(appliedSeq = maxOf(it.appliedSeq, seq)) }

    /** Пользователь закрыл страницу «×». */
    fun closeByUser(page: String) {
        val s = remove(page) ?: return
        if (s.slot == LINK) dropLink() else send(Presentation.pageClosed(gen, page, s.offer))
    }

    fun closeFromOrigin(page: String, reason: String?) {
        remove(page)?.let { send(Presentation.pageClosed(gen, page, it.offer, reason)) }
    }

    /** Канал оборвался: мак один раз переоткроет страницу новым запросом. */
    private fun lost(page: String) { remove(page)?.let { send(Presentation.pageClosed(gen, page, it.offer, "channel-lost")) } }

    /** Уход с панели или конец потока: снять всё молча. */
    fun takeDown() {
        val all = synchronized(lock) { _shown.value.also { _shown.value = emptyList() } }
        all.forEach(::release)
    }

    /** Приложение в фоне: соединение отпускаем, следующая страница откроет своё. */
    fun rest() { dropConnections() }

    private fun dropConnections() {
        awaitSaves()
        runCatching { conn?.close() }
        retired.forEach { c -> runCatching { c.close() }; retired -= c }
    }

    /** Без [connLock]: закрытый сокет и прерывает того, кто под ним ждёт. */
    fun close() { closed = true; takeDown(); dropConnections() }

    companion object {
        /** Слот страницы, открытой ссылкой на телефоне. */
        const val LINK = "link"
        private const val SAVE_MS = 3_000L
    }
}
