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

    private val _presence = MutableStateFlow(false)
    val presence: StateFlow<Boolean> = _presence
    val presenceOk: Boolean get() = _presence.value

    private val writeLock = Any()
    private val _sessionReady = MutableStateFlow(false)
    /** Есть живая SSH-сессия для записи (становится false сразу при EOF, до ожидания EXIT_STATUS). */
    val sessionReady: StateFlow<Boolean> = _sessionReady
    private val _inputGeneration = MutableStateFlow(0L)
    /** Поколение ввода и лидерства: растёт при потере ввода, замене сессии и повторном захвате лидерства. */
    val inputGeneration: StateFlow<Long> = _inputGeneration

    /** Поверх терминала страница или вопрос: пользовательский ввод не уходит, VT-ответы эмулятора проходят. */
    @Volatile var covered: Boolean = false
        set(value) {
            synchronized(writeLock) {
                if (field != value) {
                    field = value
                    _inputGeneration.value = _inputGeneration.value + 1
                }
            }
        }

    private fun bumpInputGeneration() {
        synchronized(writeLock) {
            _inputGeneration.value = _inputGeneration.value + 1
        }
    }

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
        when (t.accept(report) ?: return) {
            ZmxLead.Role.LEADER -> {
                synchronized(writeLock) {
                    _state.value = Phase.Live
                    _inputGeneration.value = _inputGeneration.value + 1
                }
                thread(isDaemon = true) {
                    Thread.sleep(redrawDelayMs)
                    if (agentNow(conn)) { onRedraw?.invoke(); session?.let { writeRaw(it, byteArrayOf(0x0c)) } }
                }
            }
            else -> synchronized(writeLock) {
                _state.value = Phase.TakenBack
                _inputGeneration.value = _inputGeneration.value + 1
            }
        }
    }

    /** «Забрать»: новый attach с захватом. */
    fun takeBack() {
        val old = session
        bumpInputGeneration()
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

    override fun write(data: ByteArray, offset: Int, count: Int) {
        writeAccepted(data, offset, count)
    }

    override fun writeAccepted(data: ByteArray, offset: Int, count: Int): Boolean =
        enqueueUserWrite(expectedGeneration = null, data = data, offset = offset, count = count, callback = null)

    override fun writeAccepted(data: ByteArray, offset: Int, count: Int, callback: RemotePty.WriteCallback?): Boolean =
        enqueueUserWrite(expectedGeneration = null, data = data, offset = offset, count = count, callback = callback)

    /** Запись пользовательского ввода, только если поколение лидерства/сессии не сменилось с [generation]. */
    fun writeIfGeneration(generation: Long, data: ByteArray, offset: Int = 0, count: Int = data.size, callback: RemotePty.WriteCallback? = null): Boolean =
        enqueueUserWrite(expectedGeneration = generation, data = data, offset = offset, count = count, callback = callback)

    private fun enqueueUserWrite(
        expectedGeneration: Long?,
        data: ByteArray,
        offset: Int,
        count: Int,
        callback: RemotePty.WriteCallback?,
    ): Boolean {
        val (s, gen, copy) = synchronized(writeLock) {
            val currentGen = _inputGeneration.value
            if (expectedGeneration != null && currentGen != expectedGeneration) return false
            if (count <= 0 || closing || _state.value != Phase.Live || !presenceOk || covered) return false
            val current = session ?: return false
            Triple(current, currentGen, data.copyOfRange(offset, offset + count))
        }
        writer.execute {
            val stillValid = synchronized(writeLock) {
                !closing && _state.value == Phase.Live && presenceOk && !covered &&
                    session === s && _inputGeneration.value == gen
            }
            if (!stillValid) {
                callback?.onResult(RemotePty.WriteResult.DISCARDED)
                return@execute
            }
            if (writeRawNow(s, copy)) {
                onTyped?.invoke(copy)
                callback?.onResult(RemotePty.WriteResult.WRITTEN)
            } else {
                callback?.onResult(RemotePty.WriteResult.FAILED)
            }
        }
        return true
    }

    override fun writeReply(data: ByteArray, offset: Int, count: Int) {
        synchronized(writeLock) {
            if (count <= 0 || closing || _state.value != Phase.Live) return
            val s = session ?: return
            writeRaw(s, data.copyOfRange(offset, offset + count))
        }
    }

    /** Сеть только не из главного потока (Android запрещает): ввод идёт через свою очередь. */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "pane-writer").apply { isDaemon = true } }

    internal fun submitWriterBarrier(task: () -> Unit) {
        writer.execute(task)
    }

    internal val currentSessionForTest: Session?
        get() = synchronized(writeLock) { session }

    internal fun releaseSession(s: Session) {
        synchronized(writeLock) {
            if (session === s) {
                session = null
                _sessionReady.value = false
                _inputGeneration.value = _inputGeneration.value + 1
            }
        }
    }

    private fun writeRaw(s: Session, bytes: ByteArray) {
        writer.execute { writeRawNow(s, bytes) }
    }

    private fun writeRawNow(s: Session, bytes: ByteArray): Boolean =
        runCatching { synchronized(s) { s.stdin.write(bytes); s.stdin.flush() } }
            .onFailure { System.err.println("agdroid: ввод не ушёл: $it") } // без android.util.Log: класс гоняется в JVM-тестах
            .isSuccess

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
        val s = synchronized(writeLock) {
            if (closing) return
            closing = true
            _presence.value = false
            _sessionReady.value = false
            _inputGeneration.value = _inputGeneration.value + 1
            session.also { session = null }
        }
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
        val ok = runCatching { connection().questionPresence(pane.identity, viewer) }.getOrDefault(false)
        synchronized(writeLock) {
            if (_presence.value != ok) {
                _presence.value = ok
                _inputGeneration.value = _inputGeneration.value + 1
            }
        }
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
        synchronized(writeLock) {
            if (_state.value !is Phase.Reconnecting) _state.value = Phase.Opening
            _inputGeneration.value = _inputGeneration.value + 1
        }
        if (!grid(claim, reclaim)) return
        val s = try {
            connection().open(ZmxLead.attachCommand(pane, nonce, claim, reclaim), HostConnection.Pty(cols, rows))
        } catch (e: Exception) {
            // attach даже не открылся: повторяем с теми же параметрами
            return retry(UiText.from(e), claim, reclaim, failures)
        }
        synchronized(writeLock) {
            session = s
            _sessionReady.value = true
            _inputGeneration.value = _inputGeneration.value + 1
        }
        // дедлайн открытия: без отчёта о роли за 10 с считаем, что не открылось
        thread(isDaemon = true) {
            Thread.sleep(openDeadlineMs)
            val timedOut = synchronized(writeLock) {
                if (t.role == null && session === s && !closing) {
                    _state.value = Phase.Failed(UiText.of(R.string.open_timeout))
                    _inputGeneration.value = _inputGeneration.value + 1
                    true
                } else false
            }
            if (timedOut) runCatching { s.close() }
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
        // сразу после EOF снимаем текущую сессию, не дожидаясь EXIT_STATUS; устаревший attach чужое поколение не трогает
        releaseSession(s)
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
        synchronized(writeLock) {
            _state.value = Phase.Reconnecting(reason)
            _inputGeneration.value = _inputGeneration.value + 1
        }
        runCatching { conn?.close() }; conn = null
        Thread.sleep(backoffMs(failures + 1))
        attach(claim = claim, reclaim = reclaim, failures = failures + 1)
    }

    private fun finish(phase: Phase) {
        synchronized(writeLock) {
            _state.value = phase
            _inputGeneration.value = _inputGeneration.value + 1
        }
        sink?.onExit(0)
    }
}

fun HostConnection.isAlive(): Boolean = runCatching { run(Remote.agtermctl("version --json"), timeoutMs = 3000); true }.getOrDefault(false)
