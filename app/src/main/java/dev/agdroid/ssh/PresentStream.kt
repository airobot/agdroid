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
    /** Страницы панели: слоты, состояние для мака, команды мака. */
    val pages = PanePages(connect, ::send, canRestoreLink = { leading && !closing && gen != null && _link.value == Link.LIVE })

    // connLock guards SSH connect/isAlive/close on background threads; leadStateLock is short and UI-safe.
    private val connLock = Object()
    private val leadStateLock = Object()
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
                val c = synchronized(connLock) { conn?.takeIf { it.isAlive() } ?: connect().also { conn = it } }
                val s = c.open(Remote.agtermctl(Presentation.cmd(session)))
                channel = s; out = s.stdin
                synchronized(leadStateLock) { reported = null; gen = null }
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
            channel = null; out = null
            synchronized(leadStateLock) { gen = null }
            pages.takeDown() // мак сам разберётся по уходу зрителя
            dropAsk(refuse = false)
            _hud.value = null
            _status.value = null
            if (closing || _link.value == Link.NEEDS_UPDATE || _link.value == Link.ENDED) return
            if (_link.value == Link.LIVE) fails = 0
            synchronized(leadStateLock) { _link.value = Link.CONNECTING }
            fails++
            try { Thread.sleep(backoffMs(fails)) } catch (_: InterruptedException) { return }
            synchronized(connLock) { conn?.takeIf { !it.isAlive() }?.let { runCatching { it.close() }; conn = null } }
        }
    }

    /** true — поток окончен навсегда. */
    private val batch = Presentation.PendingBatch()

    private fun handle(f: Frame): Boolean {
        when (f) {
            is Frame.Hello -> {
                synchronized(leadStateLock) { gen = f.gen }
                if ("asks.only" !in f.kinds) {
                    // старый мак маршрутизировал бы телефону overlay и pick, которые мы обязаны отклонять (02 §1.6)
                    synchronized(leadStateLock) { _link.value = Link.NEEDS_UPDATE }
                    runCatching { channel?.close() }
                    return true
                }
                pages.enabled = Presentation.PAGE_KINDS.all { it in f.kinds }
                pages.gen = f.gen
                report()
                val shouldRestore = synchronized(leadStateLock) {
                    _link.value = Link.LIVE
                    leading && !closing
                }
                if (shouldRestore) pages.reopenLink()
            }
            is Frame.Ping -> write(Presentation.ack(f.gen))
            is Frame.Ended -> { pages.dropLink(); pages.takeDown(); dropAsk(refuse = false); _hud.value = null; synchronized(leadStateLock) { _link.value = Link.ENDED }; return true }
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
        val shouldRestore = synchronized(leadStateLock) {
            if (leading == value) return
            leading = value
            value && !closing && _link.value == Link.LIVE
        }
        if (!value) {
            report() // сначала отзыв, потом отказ: иначе мак отдал бы вопрос обратно нам же
            dropAsk(refuse = true)
            pages.takeDown()
        } else {
            report()
            if (shouldRestore) pages.reopenLink()
        }
    }

    private fun report() {
        val (g, leaders) = synchronized(leadStateLock) {
            val g = gen ?: return
            val leaders = if (leading) listOf(pane) else emptyList()
            if (reported == leaders) return
            reported = leaders
            g to leaders
        }
        write(Presentation.leadReport(g, leaders))
        // панель готова к вводу с телефона: как iPhone на becameReady
        if (leaders.isNotEmpty()) clearStatus("select")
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
        closing = true
        pages.markClosing()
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
    private val canRestoreLink: () -> Boolean = { true },
    internal var startForward: (String, (String, Int) -> PhoneForward.Tunnel) -> PhoneForward? = PhoneForward::start,
    internal var onChannelClosed: ((() -> Unit) -> Unit) = { it() },
) {
    data class Shown(
        val page: PresentationPage, val offer: Int?, val slot: String, val client: PageServeClient?,
        val state: Presentation.PageState,
        /** Проброс dev-сервера: WebView грузит [PhoneForward.url], маку уходит адрес с его портом. */
        val forward: PhoneForward? = null,
        /** Монотонный идентификатор принятия: старый канал не сможет снять повторное предложение с тем же UUID. */
        val admissionId: Long = 0L,
    )

    @Volatile var enabled = false
    @Volatile var gen: Int = 0
    private val _shown = MutableStateFlow<List<Shown>>(emptyList())
    /** Открытые страницы, последняя — сверху. */
    val shown: StateFlow<List<Shown>> = _shown
    private val _commands = MutableSharedFlow<Presentation.PageCommand>(extraBufferCapacity = 16)
    val commands: SharedFlow<Presentation.PageCommand> = _commands
    private data class SavedLink(val url: String, var hidden: Boolean = false)

    // stateLock guards _shown, savedLink, epochs, admission ids and closed; never hold it across SSH/socket I/O.
    private val stateLock = Object()
    private val connLock = Object()
    private var conn: HostConnection? = null
    private var savedLink: SavedLink? = null
    private var teardownEpoch = 0L
    private var linkEpoch = 0L
    private var nextAdmissionId = 1L
    @Volatile private var closed = false

    /** Верхняя видимая страница поверх терминала; null, если все скрыты или их нет (iOS `PanePages.covering`). */
    val covering: Shown? get() = _shown.value.lastOrNull { !it.state.hidden }

    private fun connection(): HostConnection = synchronized(connLock) {
        if (closed) throw java.io.IOException("pages closed")
        conn?.takeIf { it.isAlive() } ?: connect().also { opened ->
            if (closed) {
                runCatching { opened.close() }
                throw java.io.IOException("pages closed")
            }
            runCatching { conn?.close() }
            conn = opened
        }
    }

    internal fun markClosing() {
        synchronized(stateLock) {
            closed = true
            teardownEpoch++
            linkEpoch++
            savedLink = null
        }
    }

    fun request(f: Frame.PageRequest, leading: Boolean, pane: String) {
        fun reject(reason: String) = send(Presentation.pageRejected(gen, f.pageId, f.offer, reason))
        val page = f.page
        val slot = f.pane ?: "session"
        val epoch = synchronized(stateLock) {
            when {
                closed || !leading -> return reject("the phone left this pane")
                f.pane != null && !f.pane.equals(pane, true) -> return reject("the pane is not shown on the phone")
                !PresentStream.isUuid(f.pageId) -> return reject("invalid page id")
                page == null -> return reject("malformed page")
                page.source is PageSource.Other -> return reject("the phone cannot show a ${(page.source as PageSource.Other).kind} page")
                (page.source as? PageSource.Url)?.url?.let { runCatching { java.net.URI(it).host }.getOrNull()?.lowercase()?.endsWith(".localhost") } == true ->
                    return reject("a localhost name needs a forward")
                _shown.value.any { it.slot == slot } -> return reject("a page is already open there")
            }
            teardownEpoch
        }
        page!!
        val forward = (page.source as? PageSource.Forwarded)?.let { src ->
            startForward(src.url) { host, port -> connection().tunnel(host, port) }
                ?: return reject(if (dev.agdroid.core.ForwardedPage.of(src.url) == null) "invalid url" else NO_FORWARD)
        }
        val first = Presentation.PageState(page.page, f.offer)
        var admissionId = 0L
        val rejection = synchronized(stateLock) {
            when {
                closed || teardownEpoch != epoch -> "the phone left this pane"
                _shown.value.any { it.slot == slot } -> "a page is already open there"
                else -> {
                    admissionId = nextAdmissionId++
                    _shown.value = _shown.value + Shown(page, f.offer, slot, null, first, forward, admissionId)
                    null
                }
            }
        }
        if (rejection != null) {
            forward?.stop()
            return reject(rejection)
        }
        send(Presentation.pageState(gen, first)) // первый page.state — сразу, ещё до загрузки (04 §3.3.3)
        if (page.source.usesChannel) thread(name = "page-serve", isDaemon = true) {
            val client = try {
                connection().pageServe(page.token) { onChannelClosed { lost(page.page, admissionId) } }
            } catch (_: Exception) { null }
            if (client == null) return@thread lost(page.page, admissionId)
            val attached = synchronized(stateLock) {
                val present = _shown.value.any { it.page.page == page.page && it.admissionId == admissionId }
                if (present) _shown.value = _shown.value.map {
                    if (it.page.page == page.page && it.admissionId == admissionId) it.copy(client = client) else it
                }
                present
            }
            if (!attached) runCatching { client.close() }
        }
    }

    /**
     * Ссылка на loopback мака из терминала (iOS `PanePages.open`, #1327): страница поверх панели через проброс, как мак
     * открывает такую ссылку у себя. Браузер телефона искал бы адрес на самом телефоне. Мак о ней не знает: ни
     * `page.state`, ни `page.closed`. Новая ссылка сменяет прошлую. false — адрес не на loopback или порт не открылся.
     */
    fun openLink(url: String): Boolean {
        if (closed || dev.agdroid.core.ForwardedPage.of(url) == null) return false
        val epoch = synchronized(stateLock) {
            if (closed) return false
            linkEpoch
        }
        val forward = startForward(url) { host, port -> connection().tunnel(host, port) } ?: return false
        val id = UUID.randomUUID().toString()
        val page = linkPage(id, url)
        val state = Presentation.PageState(id, null, hidden = false)
        val old = synchronized(stateLock) {
            if (closed || linkEpoch != epoch) {
                return@synchronized null
            }
            savedLink = SavedLink(url, hidden = false)
            val last = _shown.value.filter { it.slot == LINK }
            val admissionId = nextAdmissionId++
            _shown.value = _shown.value - last.toSet() + Shown(page, null, LINK, null, state, forward, admissionId)
            last
        }
        if (old == null) {
            forward.stop()
            return false
        }
        old.forEach { it.forward?.stop() }
        return true
    }

    /** Возвращает открытую ссылкой страницу после переподключения или возврата лида (iOS `PanePages.reopenLink`). */
    fun reopenLink() {
        val (link, epoch) = synchronized(stateLock) {
            if (closed || !canRestoreLink() || _shown.value.any { it.slot == LINK }) return
            val saved = savedLink?.copy() ?: return
            saved to linkEpoch
        }
        val forward = startForward(link.url) { host, port -> connection().tunnel(host, port) }
        val id = UUID.randomUUID().toString()
        val page = linkPage(id, link.url)
        val state = if (forward != null) Presentation.PageState(id, null, hidden = link.hidden)
        else Presentation.PageState(id, null, load = "failed", error = NO_FORWARD, hidden = link.hidden)
        val committed = synchronized(stateLock) {
            if (closed || linkEpoch != epoch || !canRestoreLink() || savedLink?.url != link.url || _shown.value.any { it.slot == LINK }) {
                false
            } else {
                val hidden = savedLink?.hidden ?: link.hidden
                val admissionId = nextAdmissionId++
                _shown.value = _shown.value + Shown(page, null, LINK, null, state.copy(hidden = hidden), forward, admissionId)
                true
            }
        }
        if (!committed) forward?.stop()
    }

    /** Повторно поднять проброс для восстановленной ссылки, чей локальный порт не открылся. */
    fun retryLink(pageId: String): Boolean {
        val (link, epoch) = synchronized(stateLock) {
            val existing = _shown.value.firstOrNull { it.page.page == pageId && it.slot == LINK } ?: return false
            if (closed || !canRestoreLink()) return false
            val saved = savedLink?.copy() ?: SavedLink(
                (existing.page.source as? PageSource.Forwarded)?.url ?: return false,
                existing.state.hidden,
            )
            saved to linkEpoch
        }
        val forward = startForward(link.url) { host, port -> connection().tunnel(host, port) }
        val newId = UUID.randomUUID().toString()
        val page = linkPage(newId, link.url)
        val old = synchronized(stateLock) {
            val cur = _shown.value.firstOrNull { it.page.page == pageId && it.slot == LINK }
            if (closed || linkEpoch != epoch || !canRestoreLink() || cur == null) return@synchronized null
            if (forward == null) {
                _shown.value = _shown.value.map {
                    if (it.page.page == pageId) it.copy(state = it.state.copy(load = "failed", error = NO_FORWARD)) else it
                }
                return@synchronized emptyList<Shown>()
            }
            val admissionId = nextAdmissionId++
            val next = Shown(page, null, LINK, null, Presentation.PageState(newId, null, hidden = cur.state.hidden), forward, admissionId)
            _shown.value = _shown.value.map { if (it.page.page == pageId) next else it }
            listOf(cur)
        }
        if (old == null) {
            forward?.stop()
            return false
        }
        old.forEach { it.forward?.stop() }
        return forward != null
    }

    private fun linkPage(id: String, url: String) = PresentationPage(
        id,
        "",
        PresentationPage.webOrigin(url) ?: url,
        PageSource.Forwarded(url),
        javascript = true,
        navigation = true,
        browse = true,
        persistent = true,
    )

    /** Забывает открытую ссылкой страницу и снимает её (сессия закончилась, iOS `PanePages.dropLink`). */
    fun dropLink() {
        val old = synchronized(stateLock) {
            linkEpoch++
            savedLink = null
            val links = _shown.value.filter { it.slot == LINK }
            _shown.value = _shown.value - links.toSet()
            links
        }
        old.forEach { it.forward?.stop() }
    }

    private fun remove(page: String, expectedAdmissionId: Long? = null): Shown? {
        val removed = synchronized(stateLock) {
            val s = _shown.value.firstOrNull {
                it.page.page == page && (expectedAdmissionId == null || it.admissionId == expectedAdmissionId)
            } ?: return null
            _shown.value = _shown.value - s
            if (s.slot == LINK) {
                linkEpoch++
                savedLink = null
            }
            s
        }
        runCatching { removed.client?.close() }
        removed.forward?.stop()
        return removed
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
            _shown.value = _shown.value.map { s ->
                if (s.page.page != page) return@map s
                val n = change(s.state)
                if (n != s.state) out = n
                link = s.slot == LINK
                if (link) savedLink?.hidden = n.hidden
                s.copy(state = n)
            }
        }
        if (!link) out?.let { send(Presentation.pageState(gen, it)) }
    }

    fun setHidden(page: String, hidden: Boolean) = report(page) { it.copy(hidden = hidden) }

    /** Скрывает все видимые страницы одним касанием, чтобы кнопка терминала сразу открывала его (iOS `PanePages.hideAll`). */
    fun hideAll() {
        val reports = mutableListOf<Presentation.PageState>()
        synchronized(stateLock) {
            _shown.value = _shown.value.map { s ->
                if (s.state.hidden) return@map s
                val n = s.state.copy(hidden = true)
                if (s.slot == LINK) savedLink?.hidden = true else reports += n
                s.copy(state = n)
            }
        }
        reports.forEach { send(Presentation.pageState(gen, it)) }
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
    private fun lost(page: String, admissionId: Long) {
        remove(page, expectedAdmissionId = admissionId)?.let { send(Presentation.pageClosed(gen, page, it.offer, "channel-lost")) }
    }

    /** Уход с панели или обрыв потока: снять всё молча, запомнив скрытость открытой ссылки для возврата. */
    fun takeDown() {
        val all = synchronized(stateLock) {
            teardownEpoch++
            linkEpoch++
            _shown.value.firstOrNull { it.slot == LINK }?.let { savedLink?.hidden = it.state.hidden }
            _shown.value.also { _shown.value = emptyList() }
        }
        all.forEach { s -> runCatching { s.client?.close() }; s.forward?.stop() }
    }

    fun close() {
        val all = synchronized(stateLock) {
            closed = true
            teardownEpoch++
            linkEpoch++
            savedLink = null
            _shown.value.also { _shown.value = emptyList() }
        }
        all.forEach { s -> runCatching { s.client?.close() }; s.forward?.stop() }
        synchronized(connLock) { runCatching { conn?.close() }; conn = null }
    }

    companion object {
        /** Слот страницы, открытой ссылкой на телефоне. */
        const val LINK = "link"
        const val NO_FORWARD = "no free local port for the page's forward"
    }
}
