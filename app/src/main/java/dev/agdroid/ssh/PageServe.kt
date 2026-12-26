package dev.agdroid.ssh

import com.trilead.ssh2.Session
import dev.agdroid.core.PageAttach
import dev.agdroid.core.PageServeFrame
import dev.agdroid.core.PdfPage
import dev.agdroid.core.Remote
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Открыть page-строку на телефоне: страница с одноразовым токеном (04 §2.2). */
fun HostConnection.pageAttach(session: String): PageAttach.Result = pageClaim(PageAttach.args(session))

/** Захват страницы по разовой команде [args] (`page-attach` строки или `sidebar panel attach` окна). */
fun HostConnection.pageClaim(args: String): PageAttach.Result = try {
    val r = run(Remote.agtermctl(args))
    PageAttach.parse(r.status, r.stdout)
} catch (e: Exception) {
    PageAttach.Result.NoAnswer
}

/** Канал файлов страницы по токену: `exec agtermctl session overlay page-serve <token>`, без pty (04 §4.1). */
fun HostConnection.pageServe(token: String, onClosed: () -> Unit = {}): PageServeClient =
    PageServeClient(open(Remote.agtermctl("session overlay page-serve ${Remote.shQuote(token)}")), onClosed)

/** Читает одну UTF-8 NDJSON-строку длиной не больше [maxBytes] байт; null — EOF или строка длиннее предела. */
internal fun readBoundedLine(input: InputStream, maxBytes: Int = PageServeFrame.MAX_LINE): String? {
    var buf = ByteArray(4096.coerceAtMost(maxBytes.coerceAtLeast(1)))
    var len = 0
    while (true) {
        val b = input.read()
        if (b < 0) return if (len == 0) null else String(buf, 0, len, Charsets.UTF_8)
        if (b == '\n'.code) {
            val trimmed = if (len > 0 && buf[len - 1] == '\r'.code.toByte()) len - 1 else len
            return String(buf, 0, trimmed, Charsets.UTF_8)
        }
        if (len >= maxBytes) return null
        if (len == buf.size) buf = buf.copyOf((buf.size * 2).coerceAtMost(maxBytes))
        buf[len++] = b.toByte()
    }
}

/**
 * Клиент канала `page-serve`: [fetch] просит файл по абсолютному пути на маке и ждёт ответ целиком.
 * Не больше 8 запросов в полёте, как у мака: лишние ждут своей очереди, а не получают отказ.
 * При отмене или превышении [maxBytes] вызывающий получает ошибку сразу, буфер освобождается, а слот держится
 * до terminal-кадра мака (`end`/`failure`) или закрытия канала — как в `PageServeClient.swift`.
 */
class PageServeClient(private val session: Session, private val onClosed: () -> Unit) : AutoCloseable {
    class Response(val mimeType: String, val body: ByteArray)

    enum class FailureCode { TOO_LARGE, REQUEST_TOO_LARGE, TIMEOUT, CHANNEL_CLOSED, CANCELLED, REMOTE }

    class Failed(message: String, val code: FailureCode = FailureCode.REMOTE) : IOException(message)

    private class Pending(val maxBytes: Int, private val slots: Semaphore) {
        val done = CountDownLatch(1)
        var mime = "application/octet-stream"
        private val chunks = ArrayList<ByteArray>()
        private var totalBytes = 0
        @Volatile var error: String? = null
        @Volatile var failureCode: FailureCode = FailureCode.REMOTE
        var stamp: kotlinx.serialization.json.JsonObject? = null
        var offset = 0L
        var unchanged = false
        var reply: String? = null
        @Volatile var cancelled = false
            private set
        private val slotReleased = AtomicBoolean(false)

        fun releaseSlotOnce() {
            if (slotReleased.compareAndSet(false, true)) slots.release()
        }

        /** Отменяет запрос для вызывающего, сбрасывая буфер, но не освобождая слот до terminal-кадра мака. */
        @Synchronized
        fun cancelForCaller(reason: String, code: FailureCode): Boolean {
            if (cancelled || done.count == 0L) return false
            cancelled = true
            chunks.clear()
            totalBytes = 0
            if (error == null) {
                error = reason
                failureCode = code
            }
            done.countDown()
            return true
        }

        @Synchronized
        fun append(data: ByteArray): Boolean {
            if (cancelled) return true
            if (totalBytes.toLong() + data.size.toLong() > maxBytes.toLong()) {
                chunks.clear()
                totalBytes = 0
                return false
            }
            if (data.isNotEmpty()) {
                chunks.add(data)
                totalBytes += data.size
            }
            return true
        }

        @Synchronized
        fun dropChunks() {
            chunks.clear()
            totalBytes = 0
        }

        @Synchronized
        fun takeBody(): ByteArray = when (chunks.size) {
            0 -> EMPTY
            1 -> chunks.removeAt(0).also { totalBytes = 0 }
            else -> {
                val out = ByteArray(totalBytes)
                var pos = 0
                for (i in chunks.indices) {
                    val c = chunks[i]
                    chunks[i] = EMPTY
                    System.arraycopy(c, 0, out, pos, c.size)
                    pos += c.size
                }
                chunks.clear()
                totalBytes = 0
                out
            }
        }
    }

    /** Ответ на `log.tail`: null — файл не менялся с [stamp]. */
    class LogRead(val stamp: kotlinx.serialization.json.JsonObject, val offset: Long, val bytes: ByteArray)

    private val out: OutputStream = session.stdin
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val inFlight = Semaphore(MAX_IN_FLIGHT)
    // у мака у bridge свои 8 мест: запрос, который ждёт человека на маке, не держит загрузку файлов
    private val bridges = Semaphore(MAX_IN_FLIGHT)
    @Volatile var closed = false
        private set

    init {
        thread(name = "page-serve", isDaemon = true) {
            try {
                BufferedInputStream(session.stdout).use { input ->
                    while (true) {
                        val line = readBoundedLine(input, PageServeFrame.MAX_LINE) ?: break
                        val f = PageServeFrame.parse(line) ?: break
                        val p = pending[f.id] ?: continue
                        when (f) {
                            is PageServeFrame.Head -> if (!p.cancelled) p.mime = f.mimeType
                            is PageServeFrame.Chunk -> if (!p.cancelled && !p.append(f.data)) {
                                if (p.cancelForCaller("file too large", FailureCode.TOO_LARGE)) {
                                    sendCancelOrClose(f.id)
                                }
                            }
                            is PageServeFrame.End -> complete(f.id)
                            is PageServeFrame.Failure -> complete(f.id, f.error, FailureCode.REMOTE)
                            is PageServeFrame.LogHead -> if (!p.cancelled) { p.stamp = f.stamp; p.offset = f.offset }
                            is PageServeFrame.LogUnchanged -> {
                                if (!p.cancelled) p.unchanged = true
                                complete(f.id)
                            }
                            is PageServeFrame.Reply -> {
                                if (!p.cancelled) p.reply = f.response
                                complete(f.id)
                            }
                            is PageServeFrame.Other -> {}
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                closed = true
                pending.keys.toList().forEach { id ->
                    pending.remove(id)?.let { p ->
                        p.dropChunks()
                        if (p.error == null) {
                            p.error = "channel closed"
                            p.failureCode = FailureCode.CHANNEL_CLOSED
                        }
                        p.done.countDown()
                        p.releaseSlotOnce()
                    }
                }
                runCatching { session.close() }
                onClosed()
            }
        }
    }

    private fun complete(id: Int, error: String? = null, code: FailureCode = FailureCode.REMOTE) {
        val p = pending.remove(id) ?: return
        if (error != null && p.error == null) {
            p.error = error
            p.failureCode = code
        }
        p.done.countDown()
        p.releaseSlotOnce()
    }

    private fun sendCancelOrClose(id: Int) {
        if (runCatching { send(PageServeFrame.cancel(id)) }.isFailure) close()
    }

    /** Хвост лог-файла страницы (`log.tail`); null — не менялся с [stamp]. [Failed] — файла нет, отказ или обрыв. */
    fun tail(stamp: kotlinx.serialization.json.JsonObject?, timeoutMs: Long = 30_000, maxBytes: Int = MAX_BODY_BYTES): LogRead? {
        val p = request(timeoutMs, maxBytes = maxBytes) { id -> PageServeFrame.logTail(id, stamp) }
        if (p.unchanged) return null
        return LogRead(p.stamp ?: throw Failed("no log head"), p.offset, p.takeBody())
    }

    /** Файл с мака; [Failed] — отказ мака (вне папки страницы, нет файла), превышение [maxBytes] или обрыв канала. */
    fun fetch(path: String, timeoutMs: Long = 30_000, maxBytes: Int = MAX_BODY_BYTES): Response {
        val p = request(timeoutMs, maxBytes = maxBytes) { id -> PageServeFrame.resource(id, path) }
        return Response(p.mime, p.takeBody())
    }

    /**
     * Запрос страницы к маку (`bridge`): ответ мака строкой JSON; [Failed] — отказ мака (`failure`), кадр ≥ 256 KiB или обрыв.
     * Ответ может ждать человека на маке (`ask.open`), поэтому срок долгий; отмены у bridge нет.
     */
    fun bridge(request: String, timeoutMs: Long = BRIDGE_TIMEOUT_MS): String =
        request(timeoutMs, bridges, cancel = false) { id -> PageServeFrame.bridge(id, request) }.reply ?: throw Failed("no reply")

    private fun request(
        timeoutMs: Long,
        slots: Semaphore = inFlight,
        cancel: Boolean = true,
        maxBytes: Int = MAX_BODY_BYTES,
        frame: (Int) -> String,
    ): Pending {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        if (closed) throw Failed("channel closed", FailureCode.CHANNEL_CLOSED)
        if (!slots.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) throw Failed("timeout", FailureCode.TIMEOUT)
        val id = nextId.getAndIncrement()
        val p = Pending(maxBytes, slots)
        val payload = frame(id).toByteArray(Charsets.UTF_8)
        // строгий < MAX_LINE с учётом '\n', как в PageServeCodec.encode: ошибка одного вызова, канал остаётся жив
        if (payload.size >= PageServeFrame.MAX_LINE) {
            p.releaseSlotOnce()
            throw Failed("request too large", FailureCode.REQUEST_TOO_LARGE)
        }
        pending[id] = p
        if (closed) {
            pending.remove(id)?.releaseSlotOnce()
            throw Failed("channel closed", FailureCode.CHANNEL_CLOSED)
        }
        try {
            sendBytes(payload)
        } catch (e: Exception) {
            pending.remove(id)?.releaseSlotOnce()
            throw if (e is Failed) e else Failed(e.message ?: "send failed", FailureCode.CHANNEL_CLOSED)
        }
        val finished = try {
            p.done.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            if (p.cancelForCaller("cancelled", FailureCode.CANCELLED) && cancel) sendCancelOrClose(id)
            Thread.currentThread().interrupt()
            throw e
        }
        if (!finished) {
            if (p.cancelForCaller("timeout", FailureCode.TIMEOUT) && cancel) sendCancelOrClose(id)
            throw Failed("timeout", FailureCode.TIMEOUT)
        }
        p.error?.let { throw Failed(it, p.failureCode) }
        return p
    }

    private fun send(line: String) {
        val payload = line.toByteArray(Charsets.UTF_8)
        if (payload.size >= PageServeFrame.MAX_LINE) throw Failed("request too large", FailureCode.REQUEST_TOO_LARGE)
        sendBytes(payload)
    }

    private fun sendBytes(payload: ByteArray) = synchronized(out) {
        out.write(payload)
        out.write('\n'.code)
        out.flush()
    }

    override fun close() { closed = true; runCatching { session.close() } }

    companion object {
        private val EMPTY = ByteArray(0)
        const val MAX_IN_FLIGHT = 8
        const val MAX_BODY_BYTES = PdfPage.MAX_BYTES
        const val BRIDGE_TIMEOUT_MS = 15 * 60_000L
    }
}
