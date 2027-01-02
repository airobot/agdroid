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
    private val backoffMs: (Int) -> Long = { dev.agdroid.core.Backoff.ms(it) },
    /** «Сохранять размер мака» (iOS `keepsHostSize`): читается перед каждым attach. */
    private val keepHostSize: () -> Boolean = { false },
    private val probeMs: Long = 8_000,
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

    // меняем только здесь: ввод, закрывшийся и открытый снова, считается
    private var phase: Phase
        get() = _state.value
        set(v) { _state.value = v; if (v != Phase.Live) closings.incrementAndGet() }
    private var present: Boolean
        get() = _presence.value
        set(v) { _presence.value = v; if (!v) closings.incrementAndGet() }
    private val closings = java.util.concurrent.atomic.AtomicInteger()
    /** Сколько раз ввод закрывался: [state] и [presence] промежуточное могли не показать. */
    val timesClosed: Int get() = closings.get()

    private val lock = Object()
    @Volatile private var conn: HostConnection? = null
    @Volatile private var session: Session? = null
    @Volatile private var tracker: LeadTracker? = null
    @Volatile private var closing = false
    @Volatile private var cols = 80
    @Volatile private var rows = 24
    private var sink: RemotePty.Sink? = null
    private var attachSerial = 0
    /** Id аренды: снятый мак больше не принимает, на каждое открытие — новый (`ControlArgs.viewer`). */
    @Volatile private var viewer = java.util.UUID.randomUUID().toString()
    private val _presence = MutableStateFlow(false)
    /** Мак подтвердил аренду: до этого [write] ввод не пропускает. */
    val presence: StateFlow<Boolean> = _presence
    val presenceOk get() = _presence.value
    /** Ввод сейчас дойдёт до панели, а не пропадёт в [write]. */
    val typable get() = _state.value == Phase.Live && presenceOk
    /** Сетка хоста, которую держит терминал; null — терминал по размеру телефона. */
    @Volatile private var fixed: Pair<Int, Int>? = null
    @Volatile private var phoneSize = false
    /** Мак отказал ключу: сами больше не стучимся, пока человек не нажмёт «Забрать». */
    @Volatile private var refusal: UiText? = null
    @Volatile private var pending: Pair<Boolean, String?>? = null
    /** Терминал сейчас читает из [conn]. */
    @Volatile private var attached = false
    private var misses = 0
    /** Приложение в фоне: панель отпущена, соединений не открываем. Меняется только на [life]. */
    @Volatile private var paused = false
    /** Уход в фон и возврат по очереди: вернуться можно, лишь когда уход закончен. */
    private val life = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "pane-life").apply { isDaemon = true } }
    /** С чем шёл последний attach: claim и reclaim. */
    @Volatile private var asked: Pair<Boolean, String?> = true to null

    override fun start(columns: Int, rows: Int, sink: RemotePty.Sink) {
        cols = columns; this.rows = rows; this.sink = sink
        thread(name = "pane-open") {
            thread(name = "pane-presence", isDaemon = true) {
                while (!closing) {
                    Thread.sleep(if (presenceOk) presenceEveryMs else minOf(2000, presenceEveryMs))
                    if (!closing && !paused && refusal == null) renewPresence()
                }
            }
            begin(claim = true, reclaim = null)
        }
    }

    /** Сначала аренда, потом attach. */
    private fun begin(claim: Boolean, reclaim: String?) {
        renewPresence()
        val refused = refusal
        if (refused != null) phase = Phase.Failed(refused) else attach(claim, reclaim, failures = 0)
    }

    /**
     * Приложение ушло в фон (iOS `PaneSession.leaveForBackground`): отпускаем панель, иначе телефон в кармане держал бы
     * её размер и вопросы. Маку ничего не передаём: он заберёт её сам, если ей там займутся.
     */
    fun pause() = later {
        if (paused || closing) return@later
        paused = true
        val s = synchronized(lock) {
            attachSerial++; attached = false
            tracker?.takeIf { it.role != null }?.let { asked = false to it.reclaimAfterDrop(asked.first, asked.second) }
            session.also { session = null }
        }
        if (_state.value == Phase.Live || _state.value == Phase.TakenBack) phase = Phase.Reconnecting(UiText.of(R.string.link_dropped))
        release(s, conn)
        synchronized(lock) { runCatching { conn?.close() }; conn = null }
        present = false
    }

    /** Приложение снова на экране: панель возвращается, если на маке ею не занялись (`reclaim`). */
    fun resume() = later {
        if (!paused || closing) return@later
        viewer = java.util.UUID.randomUUID().toString()
        paused = false
        if (_state.value != Phase.Opening && _state.value !is Phase.Reconnecting) return@later
        val (claim, reclaim) = asked
        thread(name = "pane-open") { begin(claim, reclaim) }
    }

    private fun later(what: () -> Unit) { runCatching { life.execute(what) } } // после close() очередь закрыта

    /** Отчёт о роли из эмулятора (OSC 2 `zmx-role;…` без префикса). */
    fun onRoleReport(text: String) {
        val report = ZmxLead.parse(text) ?: return
        val t = tracker ?: return
        val change = t.accept(report) ?: return
        if (paused) return
        // размер прежний, перерисовывать нечего: Ctrl+L заново напечатал бы агенту весь разговор
        if (change == LeadTracker.Change.REGAINED) { closings.incrementAndGet(); onRegained?.invoke(); return }
        when (report.role) {
            ZmxLead.Role.LEADER -> {
                phase = Phase.Live
                thread(isDaemon = true) {
                    Thread.sleep(redrawDelayMs)
                    if (agentNow(conn)) { onRedraw?.invoke(); writeRaw(byteArrayOf(0x0c)) }
                }
            }
            else -> phase = Phase.TakenBack
        }
    }

    /** «Забрать»: новый attach с захватом. */
    fun takeBack() {
        val old = session
        thread(name = "pane-take") {
            synchronized(lock) { attachSerial++; attached = false }
            refusal = null
            runCatching { old?.close() }
            attach(claim = true, reclaim = null, failures = 0)
        }
    }

    /**
     * Программа вышла с альтернативного экрана, на котором панель открылась: основного мак тогда не прислал. Новый attach
     * принесёт его; без захвата, чтобы не отнять панель у мака (iOS `PaneSession.repairIfNeeded`).
     */
    fun repair() {
        if (_state.value != Phase.Live) return
        val old = session
        thread(name = "pane-repair") {
            val reclaim = synchronized(lock) { attachSerial++; attached = false; tracker?.reclaimAfterDrop(false, null) }
            runCatching { old?.close() }
            attach(claim = false, reclaim = reclaim, failures = 0)
        }
    }

    /** «Повторить»: не ждать паузы, с тем же захватом, что шёл. */
    fun retryNow() {
        thread(name = "pane-open") {
            val (claim, reclaim) = synchronized(lock) { attachSerial++; attached = false; asked }
            begin(claim, reclaim)
        }
    }

    /** Ввод, ушедший маку: поток презентации говорит маку, что метку, может быть, пора снять. */
    @Volatile var onTyped: ((ByteArray) -> Unit)? = null

    /** Панель побывала у мака и вернулась, а роль не менялась ([LeadTracker.Change.REGAINED]). */
    @Volatile var onRegained: (() -> Unit)? = null

    /** Перед Ctrl+L агенту: он может напечатать весь разговор заново. Не из главного потока. */
    @Volatile var onRedraw: (() -> Unit)? = null

    override fun write(data: ByteArray, offset: Int, count: Int) {
        if (!typable) return // ввод не-лидера демон всё равно выбросит
        val bytes = data.copyOfRange(offset, offset + count)
        writeRaw(bytes)
        onTyped?.invoke(bytes)
    }

    /** Сеть только не из главного потока (Android запрещает): ввод идёт через свою очередь. */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "pane-writer").apply { isDaemon = true } }

    private fun writeRaw(bytes: ByteArray) {
        val s = session ?: return
        writer.execute {
            runCatching { synchronized(s) { s.stdin.write(bytes); s.stdin.flush() } }
                .onFailure { System.err.println("agdroid: ввод не ушёл: $it") } // без android.util.Log: класс гоняется в JVM-тестах
        }
    }

    /** Картинка на хост по соединению панели; ответ — её путь там. Отмена корутины обрывает и передачу. */
    suspend fun stage(image: dev.agdroid.core.PastedImage): dev.agdroid.core.PasteReply {
        fun refused(reason: UiText) = dev.agdroid.core.PasteReply.Refused(reason)
        val c = conn ?: return refused(UiText.of(R.string.paste_interrupted))
        val channel = java.util.concurrent.atomic.AtomicReference<AutoCloseable>()
        return kotlinx.coroutines.suspendCancellableCoroutine { done ->
            fun stop() { channel.get()?.let { thread(name = "paste-stop", isDaemon = true) { runCatching { it.close() } } } }
            done.invokeOnCancellation { stop() }
            thread(name = "paste", isDaemon = true) {
                val reply = try {
                    val parts = listOf(image.header(), image.data)
                    // хватит мобильной сети с отдачей около 1 Мбит/с (iOS `HostSessions`)
                    val r = c.send(Remote.agtermctl("paste receive"), parts, 15_000L + image.data.size / 100) { channel.set(it); if (!done.isActive) stop() }
                    dev.agdroid.core.PasteReply.of(r.status, r.stdout)
                } catch (_: NoAnswer) { refused(UiText.of(R.string.paste_too_slow)) } catch (e: Exception) { refused(UiText.from(e)) }
                done.resumeWith(Result.success(reply))
            }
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
        life.shutdown() // начатый уход в фон закончится
        val s = session
        thread(name = "pane-close") { release(s, conn) }
    }

    private fun release(s: Session?, c: HostConnection?) {
        runCatching { s?.close() }
        if (c != null && s != null && pane.endpoint != null && agentNow(c)) {
            Thread.sleep(1500)
            runCatching { c.run(ZmxLead.typeCommand(pane), stdin = "\u000c", timeoutMs = 5000) }
        }
        // снять аренду и дождаться ответа до закрытия соединения (§4 п.4)
        runCatching { c?.questionPresence(pane.identity, viewer, close = true) }
        runCatching { c?.close() }
    }

    private fun renewPresence() {
        // как iOS (QuestionPresence/PaneSession.acknowledged): ввод открыт, пока последний ответ мака держит метку
        present = runCatching { connection().questionPresence(pane.identity, viewer) }
            .getOrElse { if (it.waitsForUser) refusal = UiText.from(it); false }
    }

    /** Агент в панели сейчас: подсказка из каталога или первая программа переднего плана на маке. */
    private fun agentNow(c: HostConnection?): Boolean {
        if (agent) return true
        c ?: return false
        val tree = runCatching { c.run(Remote.agtermctl("zmx tree --json"), timeoutMs = 5000).stdout }.getOrNull() ?: return false
        return ZmxLead.agentInForeground(tree, pane.daemon)
    }

    private fun connection(): HostConnection = synchronized(lock) {
        if (paused || closing) throw java.io.IOException("closed")
        // мёртвое закрываем до нового: терминал читает из него и иначе показывал бы «на связи», пока сети нет
        conn?.takeIf { it.isAlive(probeMs) }?.also { misses = 0 } ?: run {
            // одна проверка без ответа — ещё не обрыв: занятый мак или заминка сети; ввод до следующей всё равно закрыт
            if (attached && ++misses < 2) throw java.io.IOException("no answer")
            misses = 0
            runCatching { conn?.close() }; conn = null; connect().also { conn = it }
        }.also { if (closing) { it.close(); throw java.io.IOException("closed") } } // ушли, пока соединялись
    }

    private fun attach(claim: Boolean, reclaim: String?, failures: Int) {
        if (closing) return
        val serial = synchronized(lock) {
            asked = claim to reclaim
            if (paused) return // продолжит [resume]
            ++attachSerial
        }
        val nonce = ZmxLead.newNonce()
        val t = LeadTracker(nonce)
        tracker = t
        if (_state.value !is Phase.Reconnecting) phase = Phase.Opening
        if (!grid(claim, reclaim)) return
        val s = try {
            connection().open(ZmxLead.attachCommand(pane, nonce, claim, reclaim), HostConnection.Pty(cols, rows))
        } catch (e: Exception) {
            if (e.waitsForUser) { refusal = UiText.from(e); phase = Phase.Failed(UiText.from(e)); return }
            // attach даже не открылся: повторяем с теми же параметрами
            return retry(serial, UiText.from(e), claim, reclaim, failures)
        }
        var out: RemotePty.Sink? = null
        if (!synchronized(lock) { (serial == attachSerial).also { if (it) { session = s; out = sink?.onAttach() } } }) { runCatching { s.close() }; return }
        // дедлайн открытия: без отчёта о роли за 10 с считаем, что не открылось
        thread(isDaemon = true) {
            Thread.sleep(openDeadlineMs)
            if (t.role == null && session === s && !closing) {
                phase = Phase.Failed(UiText.of(R.string.open_timeout))
                runCatching { s.close() }
            }
        }
        val tail = StringBuilder()
        try {
            val buf = ByteArray(16 * 1024)
            val input = s.stdout
            attached = true
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out?.onBytes(buf.copyOf(n), n)
                tail.append(String(buf, maxOf(0, n - 256), minOf(n, 256), Charsets.UTF_8))
                if (tail.length > 512) tail.delete(0, tail.length - 256)
            }
        } catch (_: Exception) {}
        if (serial == synchronized(lock) { attachSerial }) attached = false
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
            else -> retry(serial, UiText.of(R.string.link_dropped), claim = false, reclaim = t.reclaimAfterDrop(claim, reclaim), failures = if (t.role != null) 0 else failures)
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
            phase = Phase.SizeUnread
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
        phase = Phase.Opening
        thread(name = "pane-open") { attach(claim = claim, reclaim = reclaim, failures = 0) }
    }

    /** «Открыть по размеру телефона» до конца этого открытия. */
    fun openAtPhoneSize() {
        phoneSize = true
        retrySize()
    }

    private fun retry(serial: Int, reason: UiText, claim: Boolean, reclaim: String?, failures: Int) {
        fun replaced() = closing || serial != synchronized(lock) { attachSerial }
        if (replaced()) return
        phase = Phase.Reconnecting(reason)
        runCatching { conn?.close() }; conn = null
        Thread.sleep(backoffMs(failures + 1))
        if (replaced()) return // «Забрать» или уход в фон
        attach(claim = claim, reclaim = reclaim, failures = failures + 1)
    }

    private fun finish(phase: Phase) {
        this.phase = phase
        sink?.onExit(0)
    }
}

fun HostConnection.isAlive(timeoutMs: Long = 8000): Boolean = runCatching { run(Remote.agtermctl("version --json"), timeoutMs = timeoutMs); true }.getOrDefault(false)
