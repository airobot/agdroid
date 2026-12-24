package dev.agdroid.ssh

import com.trilead.ssh2.Session
import dev.agdroid.core.PageAttach
import dev.agdroid.core.PageServeFrame
import dev.agdroid.core.Remote
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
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

/**
 * Клиент канала `page-serve`: [fetch] просит файл по абсолютному пути на маке и ждёт ответ целиком.
 * Не больше 8 запросов в полёте, как у мака: лишние ждут своей очереди, а не получают отказ.
 */
class PageServeClient(private val session: Session, private val onClosed: () -> Unit) : AutoCloseable {
    class Response(val mimeType: String, val body: ByteArray)
    class Failed(message: String) : IOException(message)

    private class Pending {
        val done = CountDownLatch(1)
        var mime = "application/octet-stream"
        val body = ByteArrayOutputStream()
        var error: String? = null
        var stamp: kotlinx.serialization.json.JsonObject? = null
        var offset = 0L
        var unchanged = false
        var reply: String? = null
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
                session.stdout.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (line.length > PageServeFrame.MAX_LINE) break
                        val f = PageServeFrame.parse(line) ?: break
                        val p = pending[f.id] ?: continue
                        when (f) {
                            is PageServeFrame.Head -> p.mime = f.mimeType
                            is PageServeFrame.Chunk -> p.body.write(f.data)
                            is PageServeFrame.End -> finish(f.id)
                            is PageServeFrame.Failure -> { p.error = f.error; finish(f.id) }
                            is PageServeFrame.LogHead -> { p.stamp = f.stamp; p.offset = f.offset }
                            is PageServeFrame.LogUnchanged -> { p.unchanged = true; finish(f.id) }
                            is PageServeFrame.Reply -> { p.reply = f.response; finish(f.id) }
                            is PageServeFrame.Other -> {}
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                closed = true
                pending.keys.toList().forEach { id -> pending[id]?.error = "channel closed"; finish(id) }
                runCatching { session.close() }
                onClosed()
            }
        }
    }

    private fun finish(id: Int) { pending.remove(id)?.done?.countDown() }

    /** Хвост лог-файла страницы (`log.tail`); null — не менялся с [stamp]. [Failed] — файла нет, отказ или обрыв. */
    fun tail(stamp: kotlinx.serialization.json.JsonObject?, timeoutMs: Long = 30_000): LogRead? {
        val p = request(timeoutMs) { id -> PageServeFrame.logTail(id, stamp) }
        if (p.unchanged) return null
        return LogRead(p.stamp ?: throw Failed("no log head"), p.offset, p.body.toByteArray())
    }

    /** Файл с мака; [Failed] — отказ мака (вне папки страницы, нет файла) или обрыв канала. */
    fun fetch(path: String, timeoutMs: Long = 30_000): Response {
        val p = request(timeoutMs) { id -> PageServeFrame.resource(id, path) }
        return Response(p.mime, p.body.toByteArray())
    }

    /**
     * Запрос страницы к маку (`bridge`): ответ мака строкой JSON; [Failed] — отказ мака (`failure`) или обрыв.
     * Ответ может ждать человека на маке (`ask.open`), поэтому срок долгий; отмены у bridge нет.
     */
    fun bridge(request: String, timeoutMs: Long = BRIDGE_TIMEOUT_MS): String =
        request(timeoutMs, bridges, cancel = false) { id -> PageServeFrame.bridge(id, request) }.reply ?: throw Failed("no reply")

    private fun request(timeoutMs: Long, slots: Semaphore = inFlight, cancel: Boolean = true, frame: (Int) -> String): Pending {
        if (closed) throw Failed("channel closed")
        if (!slots.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) throw Failed("timeout")
        try {
            val id = nextId.getAndIncrement()
            val p = Pending()
            pending[id] = p
            send(frame(id))
            if (!p.done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                pending.remove(id)
                if (cancel) runCatching { send(PageServeFrame.cancel(id)) }
                throw Failed("timeout")
            }
            p.error?.let { throw Failed(it) }
            return p
        } finally { slots.release() }
    }

    private fun send(line: String) = synchronized(out) { out.write((line + "\n").toByteArray()); out.flush() }

    override fun close() { closed = true; runCatching { session.close() } }

    companion object {
        const val MAX_IN_FLIGHT = 8
        const val BRIDGE_TIMEOUT_MS = 15 * 60_000L
    }
}
