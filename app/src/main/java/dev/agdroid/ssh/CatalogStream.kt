package dev.agdroid.ssh

import dev.agdroid.core.UiText
import dev.agdroid.R
import dev.agdroid.core.CatalogFeed
import dev.agdroid.core.CatalogSnapshot
import dev.agdroid.core.MacFeed
import dev.agdroid.core.Remote
import dev.agdroid.core.ServerFeed
import dev.agdroid.core.SessionList
import dev.agdroid.core.SessionRow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Живой список сессий мака: `agtermctl catalog subscribe` по ssh, переподключение с паузой,
 * сторож тишины 35 с (docs/protocol/01 §2.1, §2.10). Работает в своём потоке.
 */
class CatalogStream(
    private val connect: () -> HostConnection,
    private val silenceMs: Long = 35_000,
    private val backoffMs: (Int) -> Long = { n -> (1000L shl (n - 1).coerceIn(0, 5)).coerceAtMost(30_000) },
) {
    sealed interface Status {
        data object Connecting : Status
        data object Live : Status
        /** Связь потеряна, показываем последний список; повтор через паузу. */
        data class Retrying(val reason: UiText) : Status
        /** Мак не может отдать сессии; повтор только по кнопке. [keyChanged] — хост показал другой ключ (его отпечаток). */
        data class Refused(val reason: UiText, val keyChanged: String? = null) : Status
    }

    /**
     * [windows] — каталоги окон, из которых собраны строки (папки для новой сессии, группы для закрытия);
     * [refused] — окна, которые мак не отдаёт, и почему; [loading] — каталог какого-то окна ещё в пути;
     * [checkedClose] — мак умеет закрывать с проверкой компаньонов, только тогда телефон предлагает «Закрыть».
     */
    data class State(
        val status: Status = Status.Connecting, val rows: List<SessionRow> = emptyList(), val fresh: Boolean = false,
        val windows: List<Pair<MacFeed.Window, CatalogSnapshot>> = emptyList(), val checkedClose: Boolean = false,
        val refused: List<Pair<MacFeed.Window, UiText>> = emptyList(), val loading: Boolean = false,
        /** Что фактически ответил хост на `version --json` (`"mac"` / `"server"`), пока не известен — null. */
        val hostKind: String? = null,
    ) {
        val server: Boolean get() = hostKind == "server"
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    @Volatile private var running = false
    @Volatile private var conn: HostConnection? = null
    private var worker: Thread? = null
    private val wake = Object()

    fun start() {
        if (running) return
        running = true
        worker = thread(name = "catalog") { loop() }
    }

    fun stop() {
        running = false
        runCatching { conn?.close() }
        synchronized(wake) { wake.notifyAll() }
        worker?.interrupt()
    }

    /** Повтор сразу (кнопка «Обновить», возврат в приложение). */
    fun retryNow() {
        if (!running) { start(); return }
        synchronized(wake) { wake.notifyAll() }
    }

    private fun loop() {
        var failures = 0
        while (running) {
            _state.value = _state.value.copy(status = if (_state.value.rows.isEmpty()) Status.Connecting else _state.value.status)
            // чужой ключ хоста повтором не исправить: ждём человека, как iOS `waitsForUser`
            val outcome = try { session { failures = 0 } } catch (e: HostKeyMismatch) { Outcome.Refused(e.text, e.presented) }
                catch (e: Exception) { Outcome.Retry(UiText.from(e)) }
            runCatching { conn?.close() }; conn = null
            if (!running) break
            when (outcome) {
                is Outcome.Retry -> {
                    failures++
                    _state.value = _state.value.copy(status = Status.Retrying(outcome.reason), fresh = false)
                    pause(backoffMs(failures))
                }
                is Outcome.Silent -> { _state.value = _state.value.copy(fresh = false) } // переоткрыть сразу
                is Outcome.Refused -> {
                    _state.value = _state.value.copy(status = Status.Refused(outcome.reason, outcome.keyChanged), fresh = false)
                    pause(Long.MAX_VALUE)
                }
            }
        }
    }

    private fun pause(ms: Long) = synchronized(wake) { runCatching { if (ms == Long.MAX_VALUE) wake.wait() else wake.wait(ms) } }

    private sealed interface Outcome {
        data class Retry(val reason: UiText) : Outcome
        data object Silent : Outcome
        data class Refused(val reason: UiText, val keyChanged: String? = null) : Outcome
    }

    private fun session(onSnapshot: () -> Unit): Outcome {
        val c = connect().also { conn = it }
        val probed = c.run(Remote.agtermctl("version --json"))
        val feed: CatalogFeed = when (val p = probeVersion(probed.status, probed.stdout)) {
            VersionProbe.Mac -> MacFeed()
            VersionProbe.Server -> ServerFeed()
            is VersionProbe.Retry -> return Outcome.Retry(p.reason)
            is VersionProbe.Refused -> return Outcome.Refused(p.reason)
        }
        val hostKind = if (feed is ServerFeed) "server" else "mac"
        if (_state.value.hostKind != hostKind) _state.value = _state.value.copy(hostKind = hostKind)
        val s = c.open(Remote.agtermctl("catalog subscribe"))
        val out = s.stdin
        send(out, listOf(feed.hello()))
        val lastLine = AtomicLong(System.currentTimeMillis())
        val silent = AtomicBoolean(false)
        val watchdog = thread(name = "catalog-watchdog", isDaemon = true) {
            try {
                while (true) {
                    Thread.sleep(minOf(1000, silenceMs))
                    if (System.currentTimeMillis() - lastLine.get() > silenceMs) { silent.set(true); s.close(); break }
                }
            } catch (_: InterruptedException) {}
        }
        try {
            val reader = s.stdout.bufferedReader()
            while (running) {
                val line = reader.readLine() ?: break
                lastLine.set(System.currentTimeMillis())
                val r = feed.onLine(line)
                send(out, r.send)
                r.hostRefused?.let { return Outcome.Refused(it) }
                if (r.restart) return Outcome.Retry(r.restartReason ?: UiText.of(R.string.mac_bad_frame))
                if (r.changed) {
                    val ready = feed.windows.mapNotNull { w -> feed.snapshot(w.id)?.let { w to it } }
                    if (ready.isNotEmpty()) onSnapshot()
                    val checked = if (ready.any { it.second.versions != null }) ready.any { it.second.versions?.checkedClose == true }
                        else feed.versions?.checkedClose == true
                    _state.value = State(Status.Live, SessionList.build(ready), fresh = true, windows = ready,
                        checkedClose = checked,
                        refused = feed.windows.mapNotNull { w -> feed.refusals[w.id]?.let { w to it } },
                        loading = feed.windows.any { feed.snapshot(it.id) == null && it.id !in feed.refusals },
                        hostKind = hostKind)
                }
            }
        } finally {
            watchdog.interrupt()
            runCatching { s.close() }
        }
        if (silent.get()) return Outcome.Silent
        val err = runCatching { s.stderr.readBytes().toString(Charsets.UTF_8).trim() }.getOrDefault("")
        return Outcome.Retry(if (err.isEmpty()) UiText.of(R.string.mac_closed_stream) else UiText.raw(err))
    }

    private fun send(out: OutputStream, lines: List<String>) {
        if (lines.isEmpty()) return
        synchronized(out) { lines.forEach { out.write((it + "\n").toByteArray()) }; out.flush() }
    }

    sealed interface VersionProbe {
        data object Mac : VersionProbe
        data object Server : VersionProbe
        data class Retry(val reason: UiText) : VersionProbe
        data class Refused(val reason: UiText) : VersionProbe
    }

    companion object {
        /**
         * Что отдаёт хост по `version --json` (ios/App/Hosts/HostStore.swift `Host.Kind.probe`, docs/protocol/01 §2.1):
         * ненулевой статус, `ok:false` и нечитаемый ответ — временный сбой (повтор), `versions` важнее `macCatalog`.
         */
        fun probeVersion(status: Int?, out: String): VersionProbe {
            val obj = runCatching { Json.parseToJsonElement(out).jsonObject }.getOrNull()
            val ok = (obj?.get("ok") as? JsonPrimitive)?.booleanOrNull
            if (ok == false) {
                val err = (obj["error"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                return VersionProbe.Retry(err?.let(UiText::raw) ?: UiText.of(R.string.agterm_no_answer))
            }
            if (status != 0 || ok != true) return VersionProbe.Retry(UiText.of(R.string.agterm_no_answer))
            val result = obj["result"] as? JsonObject ?: return VersionProbe.Retry(UiText.of(R.string.agterm_no_answer))
            val server = result["versions"] as? JsonObject
            if (server != null) return VersionProbe.Server
            val mac = result["macCatalog"] as? JsonObject
            return when {
                mac != null && (mac["windows"] as? JsonPrimitive)?.booleanOrNull == true -> VersionProbe.Mac
                mac != null -> VersionProbe.Refused(UiText.of(R.string.agterm_update))
                else -> VersionProbe.Refused(UiText.of(R.string.agterm_cannot))
            }
        }
    }
}
