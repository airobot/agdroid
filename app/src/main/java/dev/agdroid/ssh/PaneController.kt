package dev.agdroid.ssh

import com.termux.terminal.RemotePty
import com.trilead.ssh2.ChannelCondition
import dev.agdroid.R
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.LeadTracker
import dev.agdroid.core.Remote
import dev.agdroid.core.UiText
import dev.agdroid.core.ZmxLead
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** Открытый канал attach: вывод, ввод, смена размера, код выхода и закрытие. */
interface PaneChannel : AutoCloseable {
    val stdout: InputStream
    fun write(bytes: ByteArray)
    fun resize(columns: Int, rows: Int)
    fun awaitExit(timeoutMs: Long): Int?
}

/** Соединение панели с хостом: в приложении — [HostConnection], в device-тестах — управляемый транспорт. */
interface PaneLink : AutoCloseable {
    fun openAttach(command: String, pty: HostConnection.Pty): PaneChannel
    fun questionPresence(paneId: String, viewer: String, close: Boolean = false): Boolean
    fun run(command: String, stdin: String? = null, timeoutMs: Long = 15_000): HostConnection.Result
}

private class SshPaneLink(private val conn: HostConnection) : PaneLink {
    override fun openAttach(command: String, pty: HostConnection.Pty): PaneChannel {
        val s = conn.open(command, pty)
        return object : PaneChannel {
            override val stdout: InputStream get() = s.stdout
            override fun write(bytes: ByteArray) = synchronized(s) { s.stdin.write(bytes); s.stdin.flush() }
            override fun resize(columns: Int, rows: Int) = s.resizePTY(columns, rows, 0, 0)
            override fun awaitExit(timeoutMs: Long): Int? {
                s.waitForCondition(ChannelCondition.EXIT_STATUS, timeoutMs)
                return s.exitStatus
            }
            override fun close() = s.close()
        }
    }

    override fun questionPresence(paneId: String, viewer: String, close: Boolean): Boolean =
        conn.questionPresence(paneId, viewer, close)

    override fun run(command: String, stdin: String?, timeoutMs: Long): HostConnection.Result =
        conn.run(command, stdin, timeoutMs)

    override fun close() = conn.close()
}

/**
 * Терминал одной панели zmx по ssh (docs/protocol/01 §3): attach с захватом лидерства, отчёты о роли,
 * переподключение после обрыва с возвратом лидерства, Ctrl+L агенту после смены размера.
 * Аренда `question presence` (docs/protocol/02 §3.4, §4 п.1): до attach и каждые 10 с, снимается при уходе.
 * Пока мак её не подтвердил, ввод не уходит: иначе Esc попал бы агенту, чей вопрос мак держит для списка.
 * Для эмулятора это [RemotePty]; состояние для экрана — [state].
 */
class PaneController private constructor(
    private val openLink: () -> PaneLink,
    private val pane: CatalogPane,
    private val agent: Boolean,
    private val openDeadlineMs: Long,
    private val redrawDelayMs: Long,
    private val presenceEveryMs: Long,
    private val backoffMs: (Int) -> Long,
    /** «Сохранять размер мака» (iOS `keepsHostSize`): читается перед каждым attach. */
    private val keepHostSize: () -> Boolean,
    writerExecutor: Executor?,
    @Suppress("UNUSED_PARAMETER") marker: Unit,
) : RemotePty {

    constructor(
        connect: () -> HostConnection,
        pane: CatalogPane,
        agent: Boolean,
        openDeadlineMs: Long = 10_000,
        redrawDelayMs: Long = 800,
        presenceEveryMs: Long = 10_000,
        backoffMs: (Int) -> Long = { n -> (1000L shl (n - 1).coerceIn(0, 5)).coerceAtMost(30_000) },
        keepHostSize: () -> Boolean = { false },
    ) : this({ SshPaneLink(connect()) }, pane, agent, openDeadlineMs, redrawDelayMs, presenceEveryMs, backoffMs, keepHostSize, null, Unit)

    companion object {
        fun withLink(
            openLink: () -> PaneLink,
            pane: CatalogPane,
            agent: Boolean,
            openDeadlineMs: Long = 10_000,
            redrawDelayMs: Long = 800,
            presenceEveryMs: Long = 10_000,
            backoffMs: (Int) -> Long = { n -> (1000L shl (n - 1).coerceIn(0, 5)).coerceAtMost(30_000) },
            keepHostSize: () -> Boolean = { false },
            writer: Executor? = null,
        ): PaneController = PaneController(openLink, pane, agent, openDeadlineMs, redrawDelayMs, presenceEveryMs, backoffMs, keepHostSize, writer, Unit)
    }

    /** Привязка пользовательского ввода к конкретному attach-каналу и поколению ввода. */
    class InputToken internal constructor(
        internal val channel: PaneChannel,
        internal val generation: Long,
    )

    /** Итог поставленной в очередь записи после проверки на потоке записи и фактического write+flush. */
    sealed interface WriteOutcome {
        data class Written(val token: InputToken) : WriteOutcome
        data object Discarded : WriteOutcome
        data object Failed : WriteOutcome
    }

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
    /** Подтвердил ли мак последнюю аренду `question presence` для этого зрителя (iOS `PaneSession.acknowledged`). */
    val presence: StateFlow<Boolean> = _presence
    val presenceOk: Boolean get() = _presence.value

    private val lock = Any()
    private val presenceLock = ReentrantLock()
    private val presenceChanged = presenceLock.newCondition()
    private var presenceWake = false
    private var presenceLoopStarted = false
    @Volatile private var presenceThread: Thread? = null
    /** Растёт при закрытии и сбросе соединения: запоздавший ответ старого продления не может вернуть [presenceOk]. */
    private var presenceGeneration = 0L
    /** Растёт при любой потере права на ввод (потеря presence, смена роли, новый attach, retry, close). */
    private var inputGeneration = 0L
    @Volatile private var conn: PaneLink? = null
    @Volatile private var session: PaneChannel? = null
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

    /** Сеть только не из главного потока (Android запрещает): ввод идёт через свою очередь. */
    private val writer: Executor = writerExecutor
        ?: Executors.newSingleThreadExecutor { r -> Thread(r, "pane-writer").apply { isDaemon = true } }

    private fun invalidateInputLocked() {
        inputGeneration++
    }

    private fun isTokenCurrentLocked(token: InputToken): Boolean =
        !closing &&
            _state.value == Phase.Live &&
            _presence.value &&
            session === token.channel &&
            inputGeneration == token.generation

    override fun start(columns: Int, rows: Int, sink: RemotePty.Sink) {
        cols = columns; this.rows = rows; this.sink = sink
        thread(name = "pane-open") {
            runCatching { attachConnection() }
            renewPresence() // сначала аренда, потом attach
            if (closing) return@thread
            presenceLock.withLock { presenceLoopStarted = true }
            presenceThread = thread(name = "pane-presence", isDaemon = true) {
                while (!closing) {
                    val waitMs = (if (presenceOk) presenceEveryMs else minOf(2000L, presenceEveryMs)).coerceAtLeast(1L)
                    presenceLock.withLock {
                        if (!closing && !presenceWake) {
                            runCatching { presenceChanged.await(waitMs, TimeUnit.MILLISECONDS) }
                        }
                        presenceWake = false
                    }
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
        val accepted = synchronized(lock) {
            val prevRole = t.role
            val next = t.accept(report) ?: return
            when (next) {
                ZmxLead.Role.LEADER -> {
                    // Возврат лидерства с большей generation (LEADER -> LEADER) аннулирует старые токены ввода;
                    // повторяющийся отчёт той же generation выше уже отфильтрован LeadTracker.accept().
                    if (prevRole == ZmxLead.Role.LEADER) invalidateInputLocked()
                    _state.value = Phase.Live
                    session
                }
                else -> {
                    invalidateInputLocked()
                    _state.value = Phase.TakenBack
                    null
                }
            }
        }
        if (accepted != null) {
            thread(isDaemon = true) {
                Thread.sleep(redrawDelayMs)
                if (!closing && session === accepted && agentNow(conn)) {
                    onRedraw?.invoke()
                    writeRedraw(accepted, byteArrayOf(0x0c))
                }
            }
        }
    }

    /** «Забрать»: новый attach с захватом. */
    fun takeBack() {
        val old = synchronized(lock) {
            attachSerial++
            invalidateInputLocked()
            session.also { session = null }
        }
        thread(name = "pane-take") {
            runCatching { old?.close() }
            attach(claim = true, reclaim = null, failures = 0)
        }
    }

    /** Ввод, ушедший маку: поток презентации говорит маку, что метку, может быть, пора снять. */
    @Volatile var onTyped: ((ByteArray) -> Unit)? = null

    /** Перед Ctrl+L агенту: он может напечатать весь разговор заново. Не из главного потока. */
    @Volatile var onRedraw: (() -> Unit)? = null

    override fun write(data: ByteArray, offset: Int, count: Int) {
        writeUser(data, offset, count)
    }

    /**
     * Поставить пользовательский ввод в очередь. Возвращает [InputToken], если запись принята в очередь
     * (тогда [onComplete] гарантированно вызывается ровно один раз на потоке записи с итогом [WriteOutcome]),
     * либо null при немедленном отказе (тогда в очередь ничего не ставится и [onComplete] не вызывается).
     * [beforeWrite], если задан, проверяется и при постановке в очередь, и прямо перед I/O на потоке записи.
     */
    fun writeUser(
        data: ByteArray,
        offset: Int = 0,
        count: Int = data.size,
        expected: InputToken? = null,
        beforeWrite: (() -> Boolean)? = null,
        onComplete: ((WriteOutcome) -> Unit)? = null,
    ): InputToken? {
        if (count <= 0) return null
        if (beforeWrite != null && !beforeWrite()) return null
        val token = synchronized(lock) {
            if (expected != null) {
                if (!isTokenCurrentLocked(expected)) return null
                expected
            } else {
                if (closing || _state.value != Phase.Live || !_presence.value) return null
                val s = session ?: return null
                InputToken(s, inputGeneration)
            }
        }
        val bytes = data.copyOfRange(offset, offset + count)
        writer.execute {
            // Повторная проверка прямо перед I/O: ввод из очереди не пересечёт потерю presence, смену поколения или перекрытие.
            val ok = synchronized(lock) { isTokenCurrentLocked(token) } && (beforeWrite?.invoke() ?: true)
            if (!ok) {
                onComplete?.invoke(WriteOutcome.Discarded)
                return@execute
            }
            val written = runCatching { token.channel.write(bytes); true }
                .onFailure { System.err.println("agdroid: ввод не ушёл: $it") } // без android.util.Log: класс гоняется в JVM-тестах
                .getOrDefault(false)
            if (written) {
                onTyped?.invoke(bytes)
                onComplete?.invoke(WriteOutcome.Written(token))
            } else {
                onComplete?.invoke(WriteOutcome.Failed)
            }
        }
        return token
    }

    /** Служебная перерисовка (Ctrl+L агенту): идёт отдельно от пользовательского ввода и не зовёт [onTyped]. */
    private fun writeRedraw(channel: PaneChannel, bytes: ByteArray) {
        if (closing) return
        writer.execute {
            if (closing || session !== channel) return@execute
            runCatching { channel.write(bytes) }
                .onFailure { System.err.println("agdroid: ввод не ушёл: $it") }
        }
    }

    /** Дождаться завершения уже поставленных задач очереди записи (барьер вместо sleep в тестах). */
    fun awaitWriterIdle(timeoutMs: Long = 5_000): Boolean {
        val latch = CountDownLatch(1)
        writer.execute { latch.countDown() }
        return latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    /** Дождаться выхода фонового цикла продления после [close] (барьер вместо sleep в тестах). */
    fun awaitPresenceStopped(timeoutMs: Long = 5_000): Boolean {
        val t = presenceThread ?: return true
        t.join(timeoutMs)
        return !t.isAlive
    }

    override fun resize(columns: Int, rows: Int) {
        // у панели в размере хоста размер вида на хост не уходит
        if (fixed != null) return
        cols = columns; this.rows = rows
        if (_state.value != Phase.Live) return
        val s = session ?: return
        writer.execute { runCatching { s.resize(columns, rows) } }
    }

    /** Отпустить сессию: мак вернёт себе размер; агенту на маке — Ctrl+L, чтобы перерисовался. */
    override fun close() {
        val s = synchronized(lock) {
            if (closing) return
            closing = true
            presenceGeneration++
            invalidateInputLocked()
            _presence.value = false
            session.also { session = null }
        }
        wakePresence()
        thread(name = "pane-close") {
            runCatching { s?.close() }
            val c = synchronized(lock) { conn }
            if (c != null && pane.endpoint != null && agentNow(c)) {
                Thread.sleep(1500)
                runCatching { c.run(ZmxLead.typeCommand(pane), stdin = "\u000c", timeoutMs = 5000) }
            }
            // снять аренду и дождаться ответа до закрытия соединения (§4 п.4)
            runCatching { c?.questionPresence(pane.identity, viewer, close = true) }
            synchronized(lock) { if (conn === c) conn = null }
            runCatching { c?.close() }
        }
    }

    private fun wakePresence() {
        presenceLock.withLock {
            presenceWake = true
            presenceChanged.signalAll()
        }
    }

    private fun renewPresence() {
        // Соединением владеет цикл attach: сбой продления никогда не закрывает и не подменяет живой attach.
        val current: PaneLink
        val generation: Long
        val token: String
        synchronized(lock) {
            if (closing) return
            val c = conn
            if (c == null) {
                invalidateInputLocked()
                _presence.value = false
                return
            }
            current = c
            generation = presenceGeneration
            token = viewer
        }
        val ok = runCatching { current.questionPresence(pane.identity, token) }.getOrDefault(false)
        synchronized(lock) {
            if (closing || generation != presenceGeneration || conn !== current || token != viewer) return
            if (!ok) invalidateInputLocked()
            _presence.value = ok
        }
    }

    /** Агент в панели сейчас: подсказка из каталога или первая программа переднего плана на маке. */
    private fun agentNow(c: PaneLink?): Boolean {
        if (agent) return true
        c ?: return false
        val tree = runCatching { c.run(Remote.agtermctl("zmx tree --json"), timeoutMs = 5000).stdout }.getOrNull() ?: return false
        return ZmxLead.agentInForeground(tree, pane.daemon)
    }

    /** Владение соединением — только у attach: без `isAlive()` и закрытия чужого живого канала. */
    private fun attachConnection(): PaneLink {
        synchronized(lock) {
            if (closing) throw IOException("pane closed")
            conn?.let { return it }
        }
        val fresh = openLink()
        var created = false
        val chosen = synchronized(lock) {
            if (closing) {
                runCatching { fresh.close() }
                throw IOException("pane closed")
            }
            val existing = conn
            if (existing != null) {
                runCatching { fresh.close() }
                existing
            } else {
                conn = fresh
                created = true
                fresh
            }
        }
        if (created && presenceLock.withLock { presenceLoopStarted }) wakePresence()
        return chosen
    }

    /** Сбросить упавшее до-attach соединение (по ссылке), аннулировав аренду и ввод; закрыть вне блокировки. */
    private fun retirePreAttachLink(failed: PaneLink) {
        val retired = synchronized(lock) {
            if (conn !== failed) return
            presenceGeneration++
            invalidateInputLocked()
            _presence.value = false
            conn = null
            failed
        }
        runCatching { retired.close() }
    }

    private fun attach(claim: Boolean, reclaim: String?, failures: Int) {
        if (closing) return
        val serial = synchronized(lock) {
            invalidateInputLocked()
            ++attachSerial
        }
        val nonce = ZmxLead.newNonce()
        val t = LeadTracker(nonce)
        tracker = t
        if (_state.value !is Phase.Reconnecting) _state.value = Phase.Opening
        if (!grid(claim, reclaim)) return
        val s = try {
            attachConnection().openAttach(ZmxLead.attachCommand(pane, nonce, claim, reclaim), HostConnection.Pty(cols, rows))
        } catch (e: Exception) {
            // attach даже не открылся: повторяем с теми же параметрами
            return retry(UiText.from(e), claim, reclaim, failures)
        }
        val kept = synchronized(lock) {
            if (closing) false else {
                invalidateInputLocked()
                session = s
                true
            }
        }
        if (!kept) {
            runCatching { s.close() }
            return
        }
        // дедлайн открытия: без отчёта о роли за 10 с считаем, что не открылось
        thread(isDaemon = true) {
            Thread.sleep(openDeadlineMs)
            val timedOut = synchronized(lock) {
                if (t.role == null && session === s && !closing) {
                    invalidateInputLocked()
                    _state.value = Phase.Failed(UiText.of(R.string.open_timeout))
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
        // EOF получен: закрываем ввод и отвязываем этот канал до ожидания exit-status (до 1 с).
        synchronized(lock) {
            if (session === s) {
                invalidateInputLocked()
                session = null
            }
        }
        val exit = runCatching { s.awaitExit(1000) }.getOrNull()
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
     * Сбой транспорта при чтении размера сбрасывает только упавшее до-attach соединение, чтобы «Повторить» открыло новое.
     */
    private fun grid(claim: Boolean, reclaim: String?): Boolean {
        if (!keepHostSize() || phoneSize || pane.endpoint == null) {
            if (fixed != null) { fixed = null; sink?.onGrid(0, 0) }
            return true
        }
        val link = try {
            attachConnection()
        } catch (_: Exception) {
            pending = claim to reclaim
            _state.value = Phase.SizeUnread
            return false
        }
        val stdout = try {
            link.run(ZmxLead.screenCommand(pane), timeoutMs = 5000).stdout
        } catch (_: Exception) {
            retirePreAttachLink(link)
            pending = claim to reclaim
            _state.value = Phase.SizeUnread
            return false
        }
        val host = ZmxLead.screenGrid(stdout)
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
        val old = synchronized(lock) {
            if (closing) return
            _state.value = Phase.Reconnecting(reason)
            presenceGeneration++
            invalidateInputLocked()
            _presence.value = false
            conn.also { conn = null }
        }
        runCatching { old?.close() }
        Thread.sleep(backoffMs(failures + 1))
        attach(claim = claim, reclaim = reclaim, failures = failures + 1)
    }

    private fun finish(phase: Phase) {
        synchronized(lock) {
            invalidateInputLocked()
            _state.value = phase
        }
        sink?.onExit(0)
    }
}

fun HostConnection.isAlive(): Boolean = runCatching { run(Remote.agtermctl("version --json"), timeoutMs = 3000); true }.getOrDefault(false)
