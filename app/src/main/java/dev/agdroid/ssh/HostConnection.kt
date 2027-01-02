package dev.agdroid.ssh

import dev.agdroid.core.HasUiText
import dev.agdroid.core.UiText
import dev.agdroid.R
import com.trilead.ssh2.ChannelCondition
import com.trilead.ssh2.Connection
import com.trilead.ssh2.ServerHostKeyVerifier
import com.trilead.ssh2.Session
import com.trilead.ssh2.transport.OwnedSocket
import com.trilead.ssh2.auth.SignatureProxy
import dev.agdroid.core.Remote
import java.io.IOException
import java.util.Base64
import java.security.KeyPair

/** Как проверять ключ мака при подключении. */
sealed interface HostCheck {
    /** Сопряжение: отпечаток предъявленного ключа должен быть среди отпечатков из QR. */
    data class Fingerprints(val allowed: List<String>) : HostCheck
    /** Обычный вход: ключ должен совпасть байт в байт с закреплённым (`"<type> <base64>"`). */
    data class Pinned(val openSshKey: String) : HostCheck
}

/** [presented] — отпечаток ключа, что показал хост сейчас (`SHA256:…`). */
class HostKeyMismatch(override val text: UiText, val presented: String = "") : IOException(text.toString()), HasUiText
class KeyRefused : IOException("phone key refused"), HasUiText { override val text = UiText.of(R.string.key_refused) }

/** Мак запрещает пробросы этому входу: строка ключа телефона на нём старше страниц dev-серверов. */
class ForwardRefused(cause: Throwable) : IOException(cause)

/** Мак принял соединение и замолчал: команда не ответила в срок. */
class NoAnswer : IOException("no answer in time"), HasUiText { override val text = UiText.of(R.string.mac_no_answer) }

/** Повтор не поможет, пока человек не вмешается (iOS `LinkError.waitsForUser`); отказы ключа OpenSSH ещё и наказывает блокировкой. */
val Throwable.waitsForUser get() = this is KeyRefused || this is HostKeyMismatch

/**
 * Одно ssh-соединение с маком; на каждую команду свой канал (docs/protocol/01 §1).
 * Ключ предлагается ровно один раз и только publickey: повторные отказы OpenSSH наказывает блокировкой.
 */
class HostConnection private constructor(private val conn: Connection, private val socket: java.net.Socket?, val hostKey: String,
    private val phoneKey: java.security.PublicKey?) : AutoCloseable {

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val OPEN_TIMEOUT_MS = 15_000L
        private const val SEND_BUFFER = 128 * 1024
        private const val PIECE = 16 * 1024
        private val timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "ssh-deadline").apply { isDaemon = true } }

        fun open(host: String, port: Int, user: String, check: HostCheck, auth: Auth): HostConnection {
            val conn = Connection(host, port)
            var socket: java.net.Socket? = null
            // тот же способ соединения, что у sshlib по умолчанию, но сокет остаётся у нас: см. [close]
            conn.setProxyData { h, p, timeout -> OwnedSocket.open(h, p, timeout).also {
                socket = it
                // система растит буфер под долгую отправку, и клавиша ждала бы всё, что в нём уже лежит (iOS `SSHParent.sendBuffer`)
                runCatching { it.sendBufferSize = SEND_BUFFER }
            } }
            var presented = ""
            var mismatch: String? = null
            var presentedPrint = ""
            try {
                conn.connect(ServerHostKeyVerifier { _, _, algorithm, key ->
                    presented = algorithm + " " + Base64.getEncoder().encodeToString(key)
                    val ok = when (check) {
                        is HostCheck.Fingerprints -> Remote.fingerprint(key) in check.allowed
                        is HostCheck.Pinned -> presented == check.openSshKey
                    }
                    if (!ok) { mismatch = "$algorithm ${Remote.fingerprint(key)}"; presentedPrint = Remote.fingerprint(key) }
                    ok
                }, CONNECT_TIMEOUT_MS, CONNECT_TIMEOUT_MS)
            } catch (e: IOException) {
                conn.close()
                // при сопряжении чужой ключ чаще всего значит, что по адресу ответил другой ssh-сервер (iOS #1423)
                mismatch?.let {
                    throw HostKeyMismatch(if (check is HostCheck.Fingerprints) UiText.of(R.string.pair_other_server, host, port.toString(), it)
                        else UiText.of(R.string.host_key_mismatch, it), presentedPrint)
                }
                throw e
            }
            val ok = try {
                when (auth) {
                    is Auth.Signer -> conn.authenticateWithPublicKey(user, auth.proxy)
                    is Auth.Key -> conn.authenticateWithPublicKey(user, auth.keyPair)
                }
            } catch (e: Exception) {
                conn.close()
                // sshlib заворачивает ошибку подписи: без подтверждения личности — его текст, а не «auth failed»
                generateSequence<Throwable>(e) { it.cause }.filterIsInstance<PresenceNeeded>().firstOrNull()?.let { throw it }
                throw e
            }
            if (!ok) { conn.close(); throw KeyRefused() }
            return HostConnection(conn, socket, presented, when (auth) { is Auth.Signer -> auth.proxy.publicKey; is Auth.Key -> auth.keyPair.public })
        }
    }

    sealed interface Auth {
        /** Ключ, который нельзя достать (Keystore): подписывает сам. */
        class Signer(val proxy: SignatureProxy) : Auth
        /** Обычная пара ключей: одноразовый ключ сопряжения, ключи в тестах. */
        class Key(val keyPair: KeyPair) : Auth
    }

    class Result(val status: Int?, val stdout: String, val stderr: String)

    /**
     * [work] не дольше [ms]. Чтение из канала само не прервётся: у пропавшей сети сокет молчит, а не рвётся. По сроку
     * закрываем [channel], чтобы остальные каналы жили; если его ещё нет или закрытие не помогло — всё соединение.
     */
    private fun <T> within(ms: Long, channel: () -> Session?, work: () -> T): T {
        val late = java.util.concurrent.atomic.AtomicBoolean()
        val done = java.util.concurrent.CountDownLatch(1)
        val deadline = timer.schedule({
            late.set(true)
            kotlin.concurrent.thread(name = "ssh-late", isDaemon = true) {
                val s = channel()
                if (s != null) kotlin.concurrent.thread(name = "ssh-late-close", isDaemon = true) { runCatching { s.close() } }
                if (s == null || !done.await(2, java.util.concurrent.TimeUnit.SECONDS)) close()
            }
        }, ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        try {
            val result = work()
            if (late.get()) throw NoAnswer()
            return result
        } catch (e: Exception) {
            throw if (late.get()) NoAnswer() else e
        } finally {
            done.countDown()
            deadline.cancel(false)
        }
    }

    /** Разовая команда без pty, целиком не дольше [timeoutMs]. stdin, если задан, отправляется целиком и закрывается (EOF). */
    fun run(command: String, stdin: String? = null, timeoutMs: Long = 15_000): Result {
        val opened = java.util.concurrent.atomic.AtomicReference<Session>()
        return within(timeoutMs, opened::get) { runIn(conn.openSession().also(opened::set), command, stdin, timeoutMs) }
    }

    /**
     * Команда, которой отдают [input] байтами; [opened] получает то, чем её оборвать. Кусками: между ними проходит ввод
     * других каналов. Хост мог ответить отказом, не дочитав, поэтому ответ читаем и после неудачной записи.
     */
    fun send(command: String, input: List<ByteArray>, timeoutMs: Long, opened: (AutoCloseable) -> Unit): Result {
        val session = java.util.concurrent.atomic.AtomicReference<Session>()
        return within(timeoutMs, session::get) {
            val s = conn.openSession().also(session::set)
            opened(AutoCloseable { s.close() })
            try {
                s.execCommand(wire(command))
                runCatching { s.stdin.use { out -> for (part in input) for (at in part.indices step PIECE) out.write(part, at, minOf(PIECE, part.size - at)) } }
                val out = s.stdout.readBytes().toString(Charsets.UTF_8)
                s.waitForCondition(ChannelCondition.EXIT_STATUS, 5_000)
                Result(s.exitStatus, out, "")
            } finally { s.close() }
        }
    }

    private fun runIn(s: Session, command: String, stdin: String?, timeoutMs: Long): Result {
        try {
            s.execCommand(wire(command))
            if (stdin != null) s.stdin.use { it.write(stdin.toByteArray()) } else s.stdin.close()
            val out = s.stdout.readBytes().toString(Charsets.UTF_8)
            val err = s.stderr.readBytes().toString(Charsets.UTF_8)
            s.waitForCondition(ChannelCondition.EXIT_STATUS, timeoutMs / 2) // вывод уже весь: без кода выхода ответ годится
            return Result(s.exitStatus, out, err)
        } finally { s.close() }
    }

    /** Канал для потоков (каталог, события сессии) и для redeem с построчным ответом. */
    fun open(command: String, pty: Pty? = null): Session = within(OPEN_TIMEOUT_MS, { null }) {
        val s = conn.openSession()
        if (pty != null) s.requestPTY("xterm-256color", pty.cols, pty.rows, 0, 0, null)
        s.execCommand(wire(command))
        s
    }

    data class Pty(val cols: Int, val rows: Int)

    /**
     * sshlib кодирует команду exec в ISO-8859-1, и кириллица в имени сессии или папки доходила до мака вопросами.
     * Отдаём ей байты UTF-8 по одному на символ: ISO-8859-1 переводит их обратно без потерь.
     */
    private fun wire(command: String) = String(command.toByteArray(Charsets.UTF_8), Charsets.ISO_8859_1)

    /**
     * Просит мак дать строке ключа, которым вошли, нынешние права (iOS `HostLink.upgradeKey`); true — строка изменилась.
     * sshd читает их при входе: действуют они только на новом соединении.
     */
    fun upgradeKey(): Boolean {
        val key = phoneKey as? java.security.interfaces.ECPublicKey ?: return false
        val line = "ecdsa-sha2-nistp256 " + Base64.getEncoder().encodeToString(
            com.trilead.ssh2.signature.ECDSASHA2Verify.ECDSASHA2NISTP256Verify.get().encodePublicKey(key))
        val r = run(Remote.agtermctl("phone upgrade --key " + Remote.shQuote(line)))
        return r.status == 0 && r.stdout.trim() == "changed"
    }

    /** Канал `direct-tcpip` к [host]:[port] на стороне мака (проброс dev-сервера, 04 §6). */
    fun tunnel(host: String, port: Int): PhoneForward.Tunnel {
        val f = try { conn.createLocalStreamForwarder(host, port) } catch (e: IOException) {
            // причину отказа sshlib отдаёт только текстом
            throw if ("SSH_OPEN_ADMINISTRATIVELY_PROHIBITED" in e.message.orEmpty()) ForwardRefused(e) else e
        }
        return object : PhoneForward.Tunnel {
            override val input = f.inputStream
            override val output = f.outputStream
            override fun close() { runCatching { f.close() } }
        }
    }

    /**
     * Сначала сокет: `Connection.close` и `openSession` в sshlib под одним замком, и пока канал ждёт ответа пропавшей
     * сети, закрытие ждало бы вместе с ним.
     */
    override fun close() {
        runCatching { socket?.close() }
        conn.close()
    }
}
