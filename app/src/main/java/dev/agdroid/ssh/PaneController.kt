package dev.agdroid.ssh

import dev.agdroid.core.UiText
import dev.agdroid.R
import com.termux.terminal.RemotePty
import com.trilead.ssh2.ChannelCondition
import com.trilead.ssh2.Session
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.LeadTracker
import dev.agdroid.core.Remote
import dev.agdroid.core.ZmxLead
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.concurrent.thread

/**
 * Терминал одной панели zmx по ssh (docs/protocol/01 §3): attach с захватом лидерства, отчёты о роли,
 * переподключение после обрыва с возвратом лидерства, Ctrl+L агенту после смены размера.
 * Аренда `question presence` (docs/protocol/02 §3.4, §4 п.1): до attach и каждые 10 с, снимается при уходе.
 * Пока мак её не подтвердил, ввод не уходит: иначе Esc попал бы агенту, чей вопрос мак держит для списка.
 * Для эмулятора это [RemotePty]; состояние для экрана — [state].
 */
class PaneController(
    private val connect: () -> HostConnection,
    private val pane: CatalogPane,
    private val agent: Boolean,
    private val openDeadlineMs: Long = 10_000,
    private val redrawDelayMs: Long = 800,
    private val presenceEveryMs: Long = 10_000,
    private val backoffMs: (Int) -> Long = { n -> (1000L shl (n - 1).coerceIn(0, 5)).coerceAtMost(30_000) },
    /** «Сохранять размер мака» (iOS `keepsHostSize`): читается перед каждым attach. */
    private val keepHostSize: () -> Boolean = { false },
) : RemotePty {

    sealed interface Phase {
        data object Opening : Phase
        /** Телефон ведёт: ввод и размер наши. */
        data object Live : Phase
        /** Ведёт мак (или другой клиент): смотрим, ввод не уходит. */
        data object TakenBack : Phase
        data class Reconnecting(val reason: UiText) : Phase
        data class Gone(val reason: UiText) : Phase
        data class Failed(val reason: UiText) : Phase
        /** Размер панели на хосте не прочитался: ждём «Повторить» или «Открыть по размеру телефона»; захват не сделан. */
        data object SizeUnread : Phase
    }

    private val _state = MutableStateFlow<Phase>(Phase.Opening)
    val state: StateFlow<Phase> = _state

    private val lock = Object()
    @Volatile private var conn: HostConnection? = null
    @Volatile private var session: Session? = null
    @Volatile private var tracker: LeadTracker? = null
    @Volatile private var closing = false
    @Volatile private var cols = 80
    @Volatile private var rows = 24
    private var sink: RemotePty.Sink? = null
    private var attachSerial = 0
    private val viewer = java.util.UUID.randomUUID().toString()
    @Volatile var presenceOk = false
        private set
    /** Сетка хоста, которую держит терминал; null — терминал по размеру телефона. */
    @Volatile private var fixed: Pair<Int, Int>? = null
    @Volatile private var phoneSize = false
    @Volatile private var pending: Pair<Boolean, String?>? = null

    override fun start(columns: Int, rows: Int, sink: RemotePty.Sink) {
        cols = columns; this.rows = rows; this.sink = sink
        thread(name = "pane-open") {
            renewPresence() // сначала аренда, потом attach
            thread(name = "pane-presence", isDaemon = true) {
                while (!closing) {
                    Thread.sleep(if (presenceOk) presenceEveryMs else minOf(2000, presenceEveryMs))
                    if (!closing) renewPresence()
                }
            }
            attach(claim = true, reclaim = null, failures = 0)
        }
    }

    /** Отчёт о роли из эмулятора (OSC 2 `zmx-role;…` без префикса). */
    fun onRoleReport(text: String) {
        val report = ZmxLead.parse(text) ?: return
        val t = tracker ?: return
        val accepted: ZmxLead.Role
        val nextEpoch: Long
        synchronized(coverLock) {
            accepted = t.accept(report) ?: return
            nextEpoch = ++sessionGen
        }
        _sessionEpoch.value = nextEpoch
        when (accepted) {
            ZmxLead.Role.LEADER -> {
                _state.value = Phase.Live
                thread(isDaemon = true) {
                    Thread.sleep(redrawDelayMs)
                    if (agentNow(conn)) { onRedraw?.invoke(); writeRaw(byteArrayOf(0x0c)) }
                }
            }
            else -> _state.value = Phase.TakenBack
        }
    }

    /** «Забрать»: новый attach с захватом. */
    fun takeBack() {
        val old = session
        thread(name = "pane-take") {
            synchronized(lock) { attachSerial++ }
            runCatching { old?.close() }
            attach(claim = true, reclaim = null, failures = 0)
        }
    }

    /** Ввод, ушедший маку: поток презентации говорит маку, что метку, может быть, пора снять. */
    @Volatile var onTyped: ((ByteArray) -> Unit)? = null

    /** Перед Ctrl+L агенту: он может напечатать весь разговор заново. Не из главного потока. */
    @Volatile var onRedraw: (() -> Unit)? = null

    /** Opaque snapshot of live leadership/coverage generation for follow-up writes (e.g. delayed Return). */
    data class WriteToken(val coverGen: Long, val sessionGen: Long)

    /** Result of a gated user write: [written] is whether bytes went out; [followUp] is non-null only if a later Return is still eligible. */
    data class WriteResult(val written: Boolean, val followUp: WriteToken? = null)

    private val coverLock = Object()
    @Volatile private var _inputCovered = false
    @Volatile private var coverGen = 0L
    @Volatile private var sessionGen = 0L
    private val _sessionEpoch = MutableStateFlow(0L)
    /** Monotonic epoch bumped on every attach, EOF retirement, close, or accepted leadership role transition. */
    val sessionEpoch: StateFlow<Long> = _sessionEpoch

    /** Терминал перекрыт видимой страницей или вопросом: пользовательский ввод закрыт, VT-ответы эмулятора идут. */
    var inputCovered: Boolean
        get() = _inputCovered
        set(value) {
            synchronized(coverLock) {
                if (_inputCovered != value) {
                    _inputCovered = value
                    coverGen++
                }
            }
        }

    fun canFollowUp(token: WriteToken): Boolean {
        if (_state.value != Phase.Live || !presenceOk) return false
        return synchronized(coverLock) {
            session != null && !_inputCovered && coverGen == token.coverGen && sessionGen == token.sessionGen
        }
    }

    override fun write(data: ByteArray, offset: Int, count: Int) {
        writeWithResult(data.copyOfRange(offset, offset + count)) {}
    }

    /** Enqueues a single user payload and reports delivery + whether a follow-up Return remains eligible. */
    fun writeWithResult(bytes: ByteArray, onResult: (WriteResult) -> Unit) {
        if (_state.value != Phase.Live || !presenceOk) {
            onResult(WriteResult(written = false))
            return
        }
        val token: WriteToken
        val s: Session
        synchronized(coverLock) {
            val cur = session
            if (_inputCovered || cur == null) {
                onResult(WriteResult(written = false))
                return
            }
            token = WriteToken(coverGen, sessionGen)
            s = cur
        }
        writer.execute {
            if (!canFollowUp(token) || session !== s) {
                onResult(WriteResult(written = false))
                return@execute
            }
            val ok = runCatching { synchronized(s) { s.stdin.write(bytes); s.stdin.flush() } }
                .onFailure { System.err.println("agdroid: ввод не ушёл: $it") } // без android.util.Log: класс гоняется в JVM-тестах
                .isSuccess
            if (ok) onTyped?.invoke(bytes)
            val eligible = ok && canFollowUp(token) && session === s
            onResult(WriteResult(written = ok, followUp = if (eligible) token else null))
        }
    }

    /** Writes a delayed follow-up payload (Return) only if the original write's coverage and session generations still match. */
    fun writeFollowUp(bytes: ByteArray, token: WriteToken) {
        val s = synchronized(coverLock) {
            if (_state.value != Phase.Live || !presenceOk || _inputCovered || coverGen != token.coverGen || sessionGen != token.sessionGen) null
            else session
        } ?: return
        writer.execute {
            if (!canFollowUp(token) || session !== s) return@execute
            val ok = runCatching { synchronized(s) { s.stdin.write(bytes); s.stdin.flush() } }
                .onFailure { System.err.println("agdroid: ввод не ушёл: $it") }
                .isSuccess
            if (ok) onTyped?.invoke(bytes)
        }
    }

    override fun writeReply(data: ByteArray, offset: Int, count: Int) {
        if (_state.value != Phase.Live || !presenceOk) return
        writeRaw(data.copyOfRange(offset, offset + count))
    }

    /** Сеть только не из главного потока (Android запрещает): ввод идёт через свою очередь. */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "pane-writer").apply { isDaemon = true } }

    internal fun enqueueWriterBarrier(action: () -> Unit) = writer.execute(action)
    internal var onBeforeRetireSession: ((Int) -> Unit)? = null
    internal var onAfterRetireSession: ((Int) -> Unit)? = null

    private fun retireSession(s: Session) {
        val retired = synchronized(coverLock) {
            if (session === s) {
                session = null
                ++sessionGen
            } else {
                null
            }
        }
        if (retired != null) _sessionEpoch.value = retired
    }

    private fun writeRaw(bytes: ByteArray) {
        val s = session ?: return
        writer.execute {
            runCatching { synchronized(s) { s.stdin.write(bytes); s.stdin.flush() } }
                .onFailure { System.err.println("agdroid: ввод не ушёл: $it") } // без android.util.Log: класс гоняется в JVM-тестах
        }
    }

    override fun resize(columns: Int, rows: Int) {
        // у панели в размере хоста размер вида на хост не уходит
        if (fixed != null) return
        cols = columns; this.rows = rows
        if (_state.value != Phase.Live) return
        val s = session ?: return
        writer.execute { runCatching { s.resizePTY(columns, rows, 0, 0) } }
    }

    /** Отпустить сессию: мак вернёт себе размер; агенту на маке — Ctrl+L, чтобы перерисовался. */
    override fun close() {
        if (closing) return
        closing = true
        val s: Session?
        val nextEpoch: Long
        synchronized(coverLock) {
            s = session
            session = null
            nextEpoch = ++sessionGen
        }
        _sessionEpoch.value = nextEpoch
        thread(name = "pane-close") {
            runCatching { s?.close() }
            val c = conn
            if (c != null && pane.endpoint != null && agentNow(c)) {
                Thread.sleep(1500)
                runCatching { c.run(ZmxLead.typeCommand(pane), stdin = "\u000c", timeoutMs = 5000) }
            }
            // снять аренду и дождаться ответа до закрытия соединения (§4 п.4)
            runCatching { c?.questionPresence(pane.identity, viewer, close = true) }
            runCatching { c?.close() }
        }
    }

    private fun renewPresence() {
        // как iOS (QuestionPresence/PaneSession.acknowledged): ввод открыт, пока последний ответ мака держит метку
        presenceOk = runCatching { connection().questionPresence(pane.identity, viewer) }.getOrDefault(false)
    }

    /** Агент в панели сейчас: подсказка из каталога или первая программа переднего плана на маке. */
    private fun agentNow(c: HostConnection?): Boolean {
        if (agent) return true
        c ?: return false
        val tree = runCatching { c.run(Remote.agtermctl("zmx tree --json"), timeoutMs = 5000).stdout }.getOrNull() ?: return false
        return ZmxLead.agentInForeground(tree, pane.daemon)
    }

    private fun connection(): HostConnection = synchronized(lock) {
        conn?.takeIf { it.isAlive() } ?: connect().also { runCatching { conn?.close() }; conn = it }
    }

    private fun attach(claim: Boolean, reclaim: String?, failures: Int) {
        if (closing) return
        val serial = synchronized(lock) { ++attachSerial }
        val nonce = ZmxLead.newNonce()
        val t = LeadTracker(nonce)
        tracker = t
        if (_state.value !is Phase.Reconnecting) _state.value = Phase.Opening
        if (!grid(claim, reclaim)) return
        val s = try {
            connection().open(ZmxLead.attachCommand(pane, nonce, claim, reclaim), HostConnection.Pty(cols, rows))
        } catch (e: Exception) {
            // attach даже не открылся: повторяем с теми же параметрами
            return retry(UiText.from(e), claim, reclaim, failures)
        }
        val publishedEpoch = synchronized(coverLock) {
            if (closing) null else {
                session = s
                ++sessionGen
            }
        }
        if (publishedEpoch == null) { runCatching { s.close() }; return }
        _sessionEpoch.value = publishedEpoch
        // дедлайн открытия: без отчёта о роли за 10 с считаем, что не открылось
        thread(isDaemon = true) {
            Thread.sleep(openDeadlineMs)
            if (t.role == null && session === s && !closing) {
                _state.value = Phase.Failed(UiText.of(R.string.open_timeout))
                runCatching { s.close() }
            }
        }
        val tail = StringBuilder()
        try {
            val buf = ByteArray(16 * 1024)
            val input = s.stdout
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                sink?.onBytes(buf.copyOf(n), n)
                tail.append(String(buf, maxOf(0, n - 256), minOf(n, 256), Charsets.UTF_8))
                if (tail.length > 512) tail.delete(0, tail.length - 256)
            }
        } catch (_: Exception) {}
        onBeforeRetireSession?.invoke(serial)
        retireSession(s)
        onAfterRetireSession?.invoke(serial)
        s.waitForCondition(ChannelCondition.EXIT_STATUS, 1000)
        val exit = s.exitStatus
        runCatching { s.close() }
        if (closing) { sink?.onExit(0); return }
        if (serial != synchronized(lock) { attachSerial }) return // этот attach заменили («Забрать»)
        if (_state.value is Phase.Failed) return
        when {
            tail.contains("agterm: remote session is gone") -> finish(Phase.Gone(UiText.of(R.string.session_gone)))
            exit != null -> finish(Phase.Gone(if (exit == 0) UiText.of(R.string.session_ended) else UiText.of(R.string.session_ended_code, exit)))
            // переподключение не делает claim, только reclaim (docs §3.4)
            else -> retry(UiText.of(R.string.link_dropped), claim = false, reclaim = t.reclaimAfterDrop(claim, reclaim), failures = failures)
        }
    }

    /**
     * Сетка этого attach (iOS PaneSession.startAttach): с «Сохранять размер мака» — размер панели на хосте, иначе
     * телефона. Не прочитался — [Phase.SizeUnread] с отложенным захватом, false.
     */
    private fun grid(claim: Boolean, reclaim: String?): Boolean {
        if (!keepHostSize() || phoneSize || pane.endpoint == null) {
            if (fixed != null) { fixed = null; sink?.onGrid(0, 0) }
            return true
        }
        val host = runCatching { ZmxLead.screenGrid(connection().run(ZmxLead.screenCommand(pane), timeoutMs = 5000).stdout) }.getOrNull()
        if (host == null) {
            pending = claim to reclaim
            _state.value = Phase.SizeUnread
            return false
        }
        fixed = host
        cols = host.first; rows = host.second
        sink?.onGrid(host.first, host.second)
        return true
    }

    /** «Повторить»: снова прочитать размер, с тем же отложенным захватом. */
    fun retrySize() {
        if (_state.value != Phase.SizeUnread) return
        val (claim, reclaim) = pending ?: (true to null)
        pending = null
        _state.value = Phase.Opening
        thread(name = "pane-open") { attach(claim = claim, reclaim = reclaim, failures = 0) }
    }

    /** «Открыть по размеру телефона» до конца этого открытия. */
    fun openAtPhoneSize() {
        phoneSize = true
        retrySize()
    }

    private fun retry(reason: UiText, claim: Boolean, reclaim: String?, failures: Int) {
        if (closing) return
        _state.value = Phase.Reconnecting(reason)
        runCatching { conn?.close() }; conn = null
        Thread.sleep(backoffMs(failures + 1))
        attach(claim = claim, reclaim = reclaim, failures = failures + 1)
    }

    private fun finish(phase: Phase) {
        _state.value = phase
        sink?.onExit(0)
    }
}

fun HostConnection.isAlive(): Boolean = runCatching { run(Remote.agtermctl("version --json"), timeoutMs = 3000); true }.getOrDefault(false)
