package dev.agdroid.ssh

import com.trilead.ssh2.Session
import dev.agdroid.core.AskForm
import dev.agdroid.core.PageSource
import dev.agdroid.core.Presentation
import dev.agdroid.core.Presentation.Frame
import dev.agdroid.core.PresentationPage
import dev.agdroid.core.Remote
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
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
    private val backoffMs: (Int) -> Long = { n -> (1000L shl (n - 1).coerceIn(0, 5)).coerceAtMost(30_000) },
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
    /** Причины `status.clear`, уже отправленные за это открытие; новый статус снова разрешает все, кроме select. */
    private val cleared = mutableSetOf<String>()
    /** Атомарный снимок видимого перекрытия (вопрос или не скрытая страница) и его монотонного поколения. */
    data class Coverage(val covered: Boolean, val epoch: Long)

    private val coverLock = Any()
    private val _coverage = java.util.concurrent.atomic.AtomicReference(Coverage(false, 0L))
    /** Тестовый хук внутри критической секции сразу после публикации видимого ask/page; в приложении всегда null. */
    @Volatile internal var onVisiblePublishedForTest: (() -> Unit)? = null

    /** Один согласованный снимок `(covered, epoch)` под [coverLock] — без гонки между видимостью и поколением. */
    fun coverage(): Coverage = synchronized(coverLock) { _coverage.get() }

    /** Есть ли прямо сейчас видимый вопрос или не скрытая страница (без ожидания рекомпозиции). */
    fun isCovered(): Boolean = coverage().covered

    private fun setCoverageLocked(visible: Boolean, enteredVisible: Boolean) {
        val prev = _coverage.get()
        val nextEpoch = if (enteredVisible || (!prev.covered && visible)) prev.epoch + 1 else prev.epoch
        _coverage.set(Coverage(visible, nextEpoch))
    }

    private fun updatePagesCoverageLocked(pagesVisible: Boolean, enteredVisible: Boolean) {
        setCoverageLocked(visible = _ask.value != null || pagesVisible, enteredVisible = enteredVisible)
    }

    /** Страницы панели: слоты, состояние для мака, команды мака. */
    val pages = PanePages(
        connect,
        ::send,
        stateLock = coverLock,
        onCoverageChanged = ::updatePagesCoverageLocked,
        onVisiblePublished = { onVisiblePublishedForTest?.invoke() },
    )

    private val lock = Object()
    @Volatile private var closing = false
    @Volatile private var out: OutputStream? = null
    @Volatile private var channel: Session? = null
    @Volatile private var conn: HostConnection? = null
    @Volatile var gen: Int? = null
        private set
    @Volatile private var leading = false
    private var reported: List<String>? = null
    @Volatile private var lastFrame = System.currentTimeMillis()

    fun start() { thread(name = "present", isDaemon = true) { run(0) } }

    private fun run(failures: Int) {
        var fails = failures
        while (!closing) {
            val gate = Presentation.Gate()
            var watchdog: Thread? = null
            try {
                val c = synchronized(lock) { conn?.takeIf { it.isAlive() } ?: connect().also { conn = it } }
                val s = c.open(Remote.agtermctl(Presentation.cmd(session)))
                channel = s; out = s.stdin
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
            } catch (_: Exception) {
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
            fails++
            try { Thread.sleep(backoffMs(fails)) } catch (_: InterruptedException) { return }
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
                _link.value = Link.LIVE
                report()
            }
            is Frame.Ping -> write(Presentation.ack(f.gen))
            is Frame.Ended -> { _link.value = Link.ENDED; pages.takeDown(); dropAsk(refuse = false); _hud.value = null; return true }
            // remaining 0 — время мака уже вышло; свой таймер на остаток держит экран
            is Frame.HudShown -> _hud.value = f.hud?.takeIf { it.over(pane) && it.remaining != 0.0 }
            is Frame.Snapshot -> { _hud.value = f.hud?.takeIf { it.over(pane) && it.remaining != 0.0 }; status(f.status); _look.value = f.look }
            is Frame.LookChanged -> _look.value = f.look
            is Frame.StatusShown -> status(f.status)
            is Frame.AskRequest -> {
                val a = f.ask
                if (!leading || (a.pane != null && !a.pane.equals(pane, true)) || a.buttons.isEmpty()) {
                    gen?.let { write(Presentation.askRejected(it, a)) }
                } else {
                    synchronized(coverLock) {
                        _sent.value = false
                        // Публикуем входящее покрытие ДО показа _ask, под тем же coverLock, который берёт coverage().
                        setCoverageLocked(visible = true, enteredVisible = true)
                        _ask.value = a
                        onVisiblePublishedForTest?.invoke()
                    }
                } // новый вопрос заменяет показанный
            }
            is Frame.AskDismiss -> synchronized(coverLock) {
                _ask.value?.let { a ->
                    if (a.id == f.id && a.owner == f.owner && (f.offer == null || f.offer == a.offer)) {
                        _ask.value = null
                        _sent.value = false
                        setCoverageLocked(visible = pages.shown.value.any { !it.state.hidden }, enteredVisible = false)
                    }
                }
            }
            is Frame.PageRequest -> pages.request(f, leading, pane)
            is Frame.PageClose -> pages.closeFromOrigin(f.page, f.reason)
            is Frame.Command -> pages.command(f.command)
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

    /** Телефон стал (или перестал быть) ведущим панели: отчёт маку; потеря лида — отказ от вопроса и снятие страниц. */
    fun setLeading(value: Boolean) {
        if (leading == value) return
        leading = value
        if (!value) {
            report() // сначала отзыв, потом отказ: иначе мак отдал бы вопрос обратно нам же
            dropAsk(refuse = true)
            pages.takeDown()
        } else report()
    }

    private fun report() {
        val g = gen ?: return
        val leaders = if (leading) listOf(pane) else emptyList()
        synchronized(lock) {
            if (reported == leaders) return
            reported = leaders
        }
        write(Presentation.leadReport(g, leaders))
        // панель готова к вводу с телефона: как iPhone на becameReady
        if (leading) clearStatus("select")
    }

    /** Ответ (кнопка и форма, уже проверенные по правилам хоста); после него карточка ждёт ask.dismiss. */
    fun answer(ask: Presentation.Ask, answer: AskForm.Answer) {
        if (_ask.value != ask || _sent.value) return
        val g = gen ?: return
        write(Presentation.askResolve(g, ask, answer))
        _sent.value = true
    }

    /** HUD истёк по `remaining`: мак снимает его у себя сам и кадра может не прислать. */
    fun expireHud(hud: dev.agdroid.core.Hud) { _hud.compareAndSet(hud, null) }

    /** Вопрос истёк по `remaining`: снимаем без отказа (02 §2.7). */
    fun expire(ask: Presentation.Ask) {
        synchronized(coverLock) {
            if (_ask.value == ask) {
                _ask.value = null
                _sent.value = false
                setCoverageLocked(visible = pages.shown.value.any { !it.state.hidden }, enteredVisible = false)
            }
        }
    }

    private fun dropAsk(refuse: Boolean) {
        val toRefuse = synchronized(coverLock) {
            val a = _ask.value ?: return
            val answered = _sent.value
            _ask.value = null
            _sent.value = false
            setCoverageLocked(visible = pages.shown.value.any { !it.state.hidden }, enteredVisible = false)
            // отвеченный вопрос не отдаём обратно: мак уже получил ответ
            if (refuse && !answered) a else null
        }
        if (toRefuse != null) gen?.let { write(Presentation.askRejected(it, toRefuse)) }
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
        closing = true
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
            synchronized(coverLock) {
                _ask.value = null
                setCoverageLocked(visible = pages.shown.value.any { !it.state.hidden }, enteredVisible = false)
            }
            pages.takeDown()
            runCatching { channel?.close() }
            runCatching { conn?.close() }
        }
    }

    companion object {
        fun isUuid(s: String) = runCatching { UUID.fromString(s) }.isSuccess && s.length == 36
    }
}

/**
 * Страницы поверх панели (04 §3.4–3.5): слот «вся сессия» и слот панели, по одной странице. Принятие —
 * сразу `page.state` и канал `page-serve` по токену; закрытие — `page.closed`; команды мака применяет экран и
 * подтверждает [applied]. Уход с панели снимает страницы молча.
 */
class PanePages(
    private val connect: () -> HostConnection,
    private val send: (String) -> Unit,
    private val stateLock: Any = Any(),
    private val onCoverageChanged: (pagesVisible: Boolean, enteredVisible: Boolean) -> Unit = { _, _ -> },
    private val onVisiblePublished: () -> Unit = {},
) {
    data class Shown(
        val page: PresentationPage, val offer: Int?, val slot: String, val client: PageServeClient?,
        val state: Presentation.PageState,
        /** Проброс dev-сервера: WebView грузит [PhoneForward.url], маку уходит адрес с его портом. */
        val forward: PhoneForward? = null,
        /** Монотонный номер приёма: привязывает фоновый `page-serve` и его `lost` именно к этому открытию. */
        val admission: Long = 0L,
    )

    @Volatile var enabled = false
    @Volatile var gen: Int = 0
    private val _shown = MutableStateFlow<List<Shown>>(emptyList())
    /** Открытые страницы, последняя — сверху. */
    val shown: StateFlow<List<Shown>> = _shown
    private val _commands = MutableSharedFlow<Presentation.PageCommand>(extraBufferCapacity = 16)
    val commands: SharedFlow<Presentation.PageCommand> = _commands
    private val connLock = Any()
    private var conn: HostConnection? = null
    private var nextAdmission = 0L

    private fun hasAdmission(admission: Long): Boolean = synchronized(stateLock) {
        _shown.value.any { it.admission == admission }
    }

    fun request(f: Frame.PageRequest, leading: Boolean, pane: String) {
        fun reject(reason: String) = send(Presentation.pageRejected(gen, f.pageId, f.offer, reason))
        val page = f.page
        val slot = f.pane ?: "session"
        when {
            !leading -> return reject("the phone left this pane")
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
                synchronized(connLock) { conn?.takeIf { it.isAlive() } ?: connect().also { conn = it } }.tunnel(host, port)
            } ?: return reject(if (dev.agdroid.core.ForwardedPage.of(src.url) == null) "invalid url" else "no free local port for the page's forward")
        }
        val first = Presentation.PageState(page.page, f.offer)
        val admission = synchronized(stateLock) {
            if (_shown.value.any { it.slot == slot }) null else {
                val id = ++nextAdmission
                val next = _shown.value + Shown(page, f.offer, slot, null, first, forward, admission = id)
                if (!first.hidden) onCoverageChanged(true, true)
                _shown.value = next
                if (!first.hidden) onVisiblePublished()
                else onCoverageChanged(next.any { !it.state.hidden }, false)
                id
            }
        }
        if (admission == null) {
            forward?.stop()
            return reject("a page is already open there")
        }
        send(Presentation.pageState(gen, first)) // первый page.state — сразу, ещё до загрузки (04 §3.3.3)
        if (page.source.usesChannel) thread(name = "page-serve", isDaemon = true) {
            if (!hasAdmission(admission)) return@thread
            val client = try {
                val c = synchronized(connLock) { conn?.takeIf { it.isAlive() } ?: connect().also { conn = it } }
                if (!hasAdmission(admission)) null
                else c.pageServe(page.token) { lost(page.page, admission) }
            } catch (_: Exception) { null }
            if (client == null) {
                if (hasAdmission(admission)) lost(page.page, admission)
                return@thread
            }
            val adopted = synchronized(stateLock) {
                val cur = _shown.value
                if (cur.none { it.admission == admission }) false else {
                    _shown.value = cur.map { if (it.admission == admission) it.copy(client = client) else it }
                    true
                }
            }
            // Страницу уже закрыли или заменили, пока шёл dial/open: сразу закрываем канал вне stateLock.
            if (!adopted) runCatching { client.close() }
        }
    }

    /**
     * Ссылка на loopback мака из терминала (iOS `PanePages.open`, #1327): страница поверх панели через проброс, как мак
     * открывает такую ссылку у себя. Браузер телефона искал бы адрес на самом телефоне. Мак о ней не знает: ни
     * `page.state`, ни `page.closed`. Новая ссылка сменяет прошлую. false — адрес не на loopback или порт не открылся.
     */
    fun openLink(url: String): Boolean {
        val forward = PhoneForward.start(url) { host, port ->
            synchronized(connLock) { conn?.takeIf { it.isAlive() } ?: connect().also { conn = it } }.tunnel(host, port)
        } ?: return false
        val id = java.util.UUID.randomUUID().toString()
        val page = PresentationPage(id, "", url, PageSource.Forwarded(url), javascript = true, navigation = true, browse = true, persistent = true)
        val old = synchronized(stateLock) {
            val last = _shown.value.filter { it.slot == LINK }
            val next = _shown.value - last.toSet() + Shown(page, null, LINK, null, Presentation.PageState(id, null), forward, admission = ++nextAdmission)
            onCoverageChanged(true, true)
            _shown.value = next
            onVisiblePublished()
            last
        }
        old.forEach { it.forward?.stop() }
        return true
    }

    private fun remove(page: String): Shown? {
        val s = synchronized(stateLock) {
            val found = _shown.value.firstOrNull { it.page.page == page } ?: return null
            val next = _shown.value - found
            _shown.value = next
            onCoverageChanged(next.any { !it.state.hidden }, false)
            found
        }
        runCatching { s.client?.close() }
        s.forward?.stop()
        return s
    }

    private fun removeByAdmission(admission: Long): Shown? {
        val s = synchronized(stateLock) {
            val found = _shown.value.firstOrNull { it.admission == admission } ?: return null
            val next = _shown.value - found
            _shown.value = next
            onCoverageChanged(next.any { !it.state.hidden }, false)
            found
        }
        runCatching { s.client?.close() }
        s.forward?.stop()
        return s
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
        send(Presentation.pageResult(gen, page, s?.offer, seq, ok, text, error, state))
    }

    /** Экран сообщает изменения (загрузка, заголовок, навигация, скрытие): маку уходит последнее состояние. */
    fun report(page: String, change: (Presentation.PageState) -> Presentation.PageState) {
        var out: Presentation.PageState? = null
        var link = false
        synchronized(stateLock) {
            var becameVisible = false
            var changed = false
            val next = _shown.value.map { s ->
                if (s.page.page != page) s else {
                    val n = change(s.state)
                    if (n != s.state) {
                        out = n
                        changed = true
                        if (s.state.hidden && !n.hidden) becameVisible = true
                    }
                    link = s.slot == LINK
                    s.copy(state = n)
                }
            }
            if (changed) {
                val hasVisible = next.any { !it.state.hidden }
                if (becameVisible) onCoverageChanged(true, true)
                _shown.value = next
                if (becameVisible) onVisiblePublished()
                else onCoverageChanged(hasVisible, false)
            }
        }
        if (!link) out?.let { send(Presentation.pageState(gen, it)) }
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
    fun closeByUser(page: String) { remove(page)?.takeIf { it.slot != LINK }?.let { send(Presentation.pageClosed(gen, page, it.offer)) } }

    fun closeFromOrigin(page: String, reason: String?) {
        remove(page)?.let { send(Presentation.pageClosed(gen, page, it.offer, reason)) }
    }

    /** Канал оборвался: мак один раз переоткроет страницу новым запросом. */
    private fun lost(page: String, admission: Long) {
        removeByAdmission(admission)?.let { send(Presentation.pageClosed(gen, page, it.offer, "channel-lost")) }
    }

    /** Уход с панели или конец потока: снять всё молча. */
    fun takeDown() {
        val all = synchronized(stateLock) {
            val prev = _shown.value
            if (prev.isNotEmpty()) {
                _shown.value = emptyList()
                onCoverageChanged(false, false)
            }
            prev
        }
        all.forEach { s -> runCatching { s.client?.close() }; s.forward?.stop() }
    }

    fun close() {
        takeDown()
        val c = synchronized(connLock) { conn.also { conn = null } }
        runCatching { c?.close() }
    }

    companion object {
        /** Слот страницы, открытой ссылкой на телефоне. */
        const val LINK = "link"
    }
}
