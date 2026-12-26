package dev.agdroid.ssh

import dev.agdroid.R
import dev.agdroid.core.PageAttach
import dev.agdroid.core.PageSource
import dev.agdroid.core.PresentationPage
import dev.agdroid.core.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.concurrent.thread

/**
 * Page-строка каталога на телефоне (04 §2): `page-attach` даёт страницу и токен, по токену — канал файлов.
 * Обрыв канала страницу не убирает: открываем заново через секунду (новый токен), WebView остаётся.
 * Мак недоступен — повтор 1, 2, 4 … 30 с; отказ мака — конец, с его причиной.
 */
class PageLink(
    private val connect: () -> HostConnection,
    val session: String,
    private val retryBaseMs: Long = 1000,
    /** Команда захвата: `page-attach` строки или `sidebar panel attach` окна ([PageAttach.panelArgs]). */
    private val claim: String = PageAttach.args(session),
    /** Страница панели из каталога: мак отдал другую — отказ, новая придёт своим кадром. */
    private val expectPage: String? = null,
) : AutoCloseable {
    sealed interface Phase {
        data object Opening : Phase
        data class Live(val page: PresentationPage) : Phase
        /** [page] — что уже на экране (null, если ещё ничего не открывали). */
        data class Reconnecting(val page: PresentationPage?, val reason: UiText) : Phase
        data class Failed(val reason: UiText) : Phase
        /** Строки на маке больше нет (закрыли там). */
        data object Gone : Phase
    }

    private val _state = MutableStateFlow<Phase>(Phase.Opening)
    val state: StateFlow<Phase> = _state
    private val lock = Object()
    @Volatile private var closing = false
    private var conn: HostConnection? = null
    @Volatile private var client: PageServeClient? = null
    private var shown: PresentationPage? = null

    fun start() { thread(name = "page-link", isDaemon = true) { open(0) } }

    private fun open(failures: Int) {
        if (closing) return
        val result = try {
            val c = synchronized(lock) { conn ?: connect().also { conn = it } }
            PageAttach.expect(c.pageClaim(claim), expectPage)
        } catch (e: Exception) {
            dropConnection()
            PageAttach.Result.NoAnswer
        }
        when (result) {
            is PageAttach.Result.Ok -> {
                val page = result.page
                shown = page
                if (page.source.usesChannel) {
                    try {
                        client = synchronized(lock) { conn!! }.pageServe(page.token) { onChannelLost() }
                    } catch (e: Exception) {
                        dropConnection(); return retry(failures + 1, UiText.from(e))
                    }
                }
                _state.value = Phase.Live(page)
            }
            PageAttach.Result.NoAnswer -> { dropConnection(); retry(failures + 1, UiText.of(R.string.mac_no_answer)) }
            is PageAttach.Result.Refused -> _state.value = if (result.reason.startsWith("no such session")) Phase.Gone else Phase.Failed(
                if (result.loopback) UiText.of(R.string.page_loopback) else UiText.raw(result.reason))
        }
    }

    private fun retry(failures: Int, reason: UiText) {
        if (closing) return
        _state.value = Phase.Reconnecting(shown, reason)
        val delay = (retryBaseMs shl (failures - 1).coerceIn(0, 5)).coerceAtMost(30 * retryBaseMs)
        Thread.sleep(delay)
        open(failures)
    }

    private fun onChannelLost() {
        if (closing) return
        thread(name = "page-link", isDaemon = true) {
            _state.value = Phase.Reconnecting(shown, UiText.of(R.string.link_dropped))
            Thread.sleep(retryBaseMs)
            open(0)
        }
    }

    private fun dropConnection() = synchronized(lock) { runCatching { conn?.close() }; conn = null }

    /** Файл страницы по абсолютному пути на маке; во время переподключения ждёт новый канал до [timeoutMs]. */
    fun fetch(path: String, timeoutMs: Long = 30_000, maxBytes: Int = PageServeClient.MAX_BODY_BYTES): PageServeClient.Response {
        val until = System.currentTimeMillis() + timeoutMs
        while (true) {
            val c = client
            if (c != null && !c.closed) return c.fetch(path, (until - System.currentTimeMillis()).coerceAtLeast(1000), maxBytes)
            if (closing || System.currentTimeMillis() > until) throw PageServeClient.Failed("no channel")
            Thread.sleep(100)
        }
    }

    /** Запрос страницы к маку ([PageServeClient.bridge]); во время переподключения ждёт новый канал. */
    fun bridge(request: String): String {
        val until = System.currentTimeMillis() + 30_000
        while (true) {
            val c = client
            if (c != null && !c.closed) return c.bridge(request)
            if (closing || System.currentTimeMillis() > until) throw PageServeClient.Failed("no channel")
            Thread.sleep(100)
        }
    }

    /** Уход с экрана: снимаем каналы, страница на маке остаётся. */
    override fun close() {
        closing = true
        runCatching { client?.close() }
        dropConnection()
    }

    companion object {
        /** Что телефон умеет показать. */
        fun supported(source: PageSource) = source !is PageSource.Other
    }
}
