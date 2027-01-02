package dev.agdroid.ssh

import com.trilead.ssh2.signature.ECDSASHA2Verify.ECDSASHA2NISTP256Verify
import dev.agdroid.core.Remote
import org.apache.sshd.common.config.keys.AuthorizedKeyEntry
import org.apache.sshd.common.config.keys.PublicKeyEntry
import org.apache.sshd.common.keyprovider.KeyPairProvider
import org.apache.sshd.server.Environment
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.serialization.json.put

fun ecKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

/** Строка `ecdsa-sha2-nistp256 <base64>` для EC-ключа, как её шлёт телефон в redeem. */
fun ecOpenSsh(kp: KeyPair): String =
    "ecdsa-sha2-nistp256 " + Base64.getEncoder().encodeToString(ECDSASHA2NISTP256Verify.get().encodePublicKey(kp.public))

/**
 * Мак для тестов: настоящий sshd (Apache MINA) и подставной agtermctl по строке команды.
 * Пускает только ключи из [allowed] (форма `"<type> <base64>"`), пароли выключены.
 */
class FakeMac : AutoCloseable {
    init {
        // провайдер EdDSA один на всю JVM, а MINA есть и в песочнице Robolectric со своим загрузчиком классов: чужой
        // провайдер отдавал ключ ed25519 чужого класса, и ключ приглашения не узнавался — тесты сопряжения падали,
        // когда до них шёл UI-тест с FakeMac
        val mine = Class.forName("net.i2p.crypto.eddsa.EdDSASecurityProvider", true, FakeMac::class.java.classLoader)
        if (java.security.Security.getProvider("EdDSA")?.javaClass != mine) {
            java.security.Security.removeProvider("EdDSA")
            java.security.Security.addProvider(mine.getConstructor().newInstance() as java.security.Provider)
        }
    }

    val hostKey: KeyPair = ecKeyPair()
    val allowed = CopyOnWriteArrayList<String>()
    val authAttempts = AtomicInteger()
    val commands = CopyOnWriteArrayList<String>()
    val catalogReceived = LinkedBlockingQueue<String>()
    val subscribes = AtomicInteger()

    var version = """{"ok":true,"result":{"app":{"version":"0.47.2"},"macCatalog":{"server":"0.47.2","protocol":1,"catalog":1,"live":true,"statusSince":true,"windows":true}}}"""
    /** Что `zmx tree` говорит о переднем плане панели теста. */
    @Volatile var foreground = "zsh"
    val tree get() = """{"ok":true,"result":{"remote":{"sessions":[{"panes":[{"daemon":"agterm-11111111111111111111111111111111","foreground":["$foreground"]}]}]}}}"""
    /** Ответ redeem: строки stdout. */
    var redeemReplies = listOf("""{"confirm":"123456","expires":1}""", """{"added":true,"phone":{"id":"abc","name":"x","paired":"2026-12-17"}}""")
    var redeemCalls = 0
    /** Связь рвётся, когда ключ уже принят, а ответ не ушёл. */
    @Volatile var redeemDrop = false
    /** Строка ключа старше пробросов (`restrict,pty`); права sshd читает при входе. */
    @Volatile var oldKeyOptions = false
    private val oldLogins: MutableSet<org.apache.sshd.common.session.Session> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    val upgrades = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile var upgradeReply = "changed"
    /** Подписка: что делать после ответа снапшотом (пусто — держать поток). */
    @Volatile var catalogOut: ((String) -> Unit)? = null
    @Volatile var closeCatalog: (() -> Unit)? = null
    /** Attach: строки команд, размеры pty, принятый ввод, ручки для обрыва и выхода. */
    val attaches = CopyOnWriteArrayList<String>()
    val attachSizes = CopyOnWriteArrayList<String>()
    val attachInput = LinkedBlockingQueue<Int>()
    /** Что пришло на stdin `paste receive`, и ответ хоста; пока функция не вернулась, картинка «копируется». */
    val pastes = CopyOnWriteArrayList<ByteArray>()
    @Volatile var pasteReply: () -> String = { """{"paths":["/tmp/a.png"]}""" }
    val typed = CopyOnWriteArrayList<String>()
    @Volatile var attachRole = "leader"
    @Volatile var attachDrop: (() -> Unit)? = null
    @Volatile var attachExit: ((Int) -> Unit)? = null
    /** question presence / answer: строки команд, ответы мака, что пришло на stdin. */
    val presences = CopyOnWriteArrayList<String>()
    private val closedViewers = CopyOnWriteArrayList<String>()
    @Volatile var presenceReply = """{"ok":true}"""
    val answers = CopyOnWriteArrayList<String>()
    @Volatile var answerReply = """{"ok":true}"""
    /** Действия из меню строки (`agtermctl session …`): команды без кавычек оболочки и ответ мака; null — оборвал, не ответив. */
    val sessionCommands = CopyOnWriteArrayList<String>()
    @Volatile var sessionReply: (String) -> String? = { """{"ok":true}""" }
    /** Мак умеет закрывать с проверкой компаньонов: без этого телефон «Закрыть» не предлагает. */
    @Volatile var checkedClose = false
    /** Ответ проверки «мак свободен». */
    @Volatile var awayReply = "agdroid-away 0 3 none"
    /** Ответ `zmx screen`: заголовок и текст; null — команда падает. */
    @Volatile var screenReply: String? = "78 142 56 2 9 0\nprompt"
    val awayProbes = AtomicInteger()
    /** page-attach: ответ мака; page-serve: файлы по путям, токены, принятые запросы, ручка обрыва. */
    @Volatile var pageAttachReply = ""
    val pageAttaches = CopyOnWriteArrayList<String>()
    val pageFiles = java.util.concurrent.ConcurrentHashMap<String, Pair<String, ByteArray>>()
    /** Пути, на которые мак не отвечает вовсе: телефон должен отменить запрос сам. */
    val pageSilent: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Лог страницы для `log.tail`: байты и смещение хвоста; отпечаток — размер файла. null — файла нет. */
    @Volatile var pageLog: Pair<Long, ByteArray>? = null
    val pageTokens = CopyOnWriteArrayList<String>()
    val pageRequests = CopyOnWriteArrayList<String>()
    @Volatile var pageServeDrop: (() -> Unit)? = null
    /** bridge: ответ мака на запрос страницы (строка JSON) или отказ `!причина`; отвечает в своём потоке, может ждать. */
    @Volatile var pageBridge: (String) -> String = { """{"ok":true}""" }
    /** review: ответ ведущего на запрос проверки (JSON `ReviewRequest`); null — молчит; отвечает в своём потоке. [pageSay] пишет в канал страницы от себя. */
    @Volatile var review: (String) -> String? = { null }
    @Volatile var pageSay: ((String) -> Unit)? = null
    /** folder: ответ на вопрос о папке (JSON `FolderRequest` → `FolderAnswer`), отказ `!причина` или null — молчит; в своём потоке. */
    @Volatile var folder: (String) -> String? = { null }
    /** zmx present: что прислал телефон, ручки «написать телефону» и «оборвать», hello мака, число подключений. */
    val presentReceived = java.util.concurrent.LinkedBlockingQueue<String>()
    @Volatile var presentOut: ((String) -> Unit)? = null
    @Volatile var presentDrop: (() -> Unit)? = null
    @Volatile var presentHello = """{"gen":7,"hello":{"kinds":["lead.report","offer.id","ended","asks.only","page.request","page.rejected","page.close","page.closed","page.command","page.state","page.content","page.pdf","page.document"],"mode":"mirror","version":1},"kind":"hello","rev":0}"""
    val presents = AtomicInteger()
    /** Что мак отвечает вместо `catalog.windows` и каталога окна: пустой список, отказ окна. */
    @Volatile var windowsReply: String? = null
    @Volatile var windowRefusal: String? = null
    /** Каталог окна ещё в пути: список окон мак прислал, а на запрос окна молчит. */
    @Volatile var windowHeld = false
    /** Не отвечать вообще (для сторожа тишины). */
    @Volatile var silentCatalog = false
    /** Команды, на которые мак не отвечает вовсе: сеть пропала, а соединение не порвалось. */
    @Volatile var mute: (String) -> Boolean = { false }
    /** Режим agterm-server: одиночный каталог без обёртки `catalog.window`; отказ на `windows:true`. */
    @Volatile var serverCatalog: List<String>? = null

    private val fixture = File("../docs/protocol/fixtures/catalog-mac-live.ndjson").readLines()

    private val server: SshServer = SshServer.setUpDefaultServer().apply {
        host = "127.0.0.1"
        port = 0
        keyPairProvider = KeyPairProvider.wrap(hostKey)
        passwordAuthenticator = null
        keyboardInteractiveAuthenticator = null
        setPublickeyAuthenticator { _, key, session ->
            if (oldKeyOptions) oldLogins += session
            authAttempts.incrementAndGet()
            PublicKeyEntry.toString(key) in allowed
        }
        setCommandFactory { _, command -> commands += command; FakeCommand(command) }
        // как sshd мака с permitopen: direct-tcpip только к loopback
        forwardingFilter = object : org.apache.sshd.server.forward.ForwardingFilter by org.apache.sshd.server.forward.RejectAllForwardingFilter.INSTANCE {
            override fun canConnect(type: org.apache.sshd.server.forward.TcpForwardingFilter.Type, address: org.apache.sshd.common.util.net.SshdSocketAddress, session: org.apache.sshd.common.session.Session) =
                address.hostName in setOf("localhost", "127.0.0.1", "::1") && session !in oldLogins
        }
        start()
    }

    val port get() = server.port
    val hostKeyLine get() = ecOpenSsh(hostKey)
    val hostFingerprint get() = Remote.fingerprint(Base64.getDecoder().decode(hostKeyLine.substringAfter(' ')))

    /** Открытые ssh-соединения телефона. */
    val connections get() = server.activeSessions.size

    override fun close() = server.stop(true)

    private inner class FakeCommand(private val command: String) : Command {
        private lateinit var input: InputStream
        private lateinit var output: OutputStream
        private lateinit var error: OutputStream
        private lateinit var exit: ExitCallback

        override fun setInputStream(`in`: InputStream) { input = `in` }
        override fun setOutputStream(out: OutputStream) { output = out }
        override fun setErrorStream(err: OutputStream) { error = err }
        override fun setExitCallback(callback: ExitCallback) { exit = callback }
        override fun destroy(channel: ChannelSession) {}

        override fun start(channel: ChannelSession, env: Environment) {
            thread(isDaemon = true) {
                try {
                    when {
                        mute(command) -> {}
                        command.contains("version --json") -> { write(version); exit.onExit(0) }
                        command.contains("zmx tree --json") -> { write(tree); exit.onExit(0) }
                        command.contains("agdroid-away") -> { awayProbes.incrementAndGet(); write(awayReply); exit.onExit(0) }
                        command.contains("question presence") -> {
                            presences += command
                            // снятый viewer мак больше не принимает (agtermCore `HeldQuestions.open`)
                            val viewer = command.substringAfter("--viewer ").substringBefore(" --")
                            val reply = if (command.contains("--close")) presenceReply.also { closedViewers += viewer }
                                else if (viewer in closedViewers) """{"ok":false,"error":"viewer closed"}""" else presenceReply
                            write(reply); exit.onExit(if (reply.contains("\"ok\":true")) 0 else 1)
                        }
                        command.contains("question answer") -> {
                            answers += input.bufferedReader().readLine()
                            write(answerReply); exit.onExit(if (answerReply.contains("\"ok\":true")) 0 else 1)
                        }
                        command.contains("page-attach") || command.contains("sidebar panel attach") -> { pageAttaches += command; write(pageAttachReply); exit.onExit(if (pageAttachReply.contains("\"ok\":true")) 0 else 1) }
                        command.contains("paste receive") -> { pastes += input.readBytes(); write(pasteReply()); exit.onExit(0) }
                        command.contains("page-serve") -> pageServe()
                        command.contains("zmx present") -> present()
                        command.contains("phone redeem") -> redeem(channel)
                        command.contains("phone upgrade") -> { upgrades += command; if (upgradeReply == "changed") oldKeyOptions = false; write(upgradeReply); exit.onExit(0) }
                        command.contains("catalog subscribe") -> catalog()
                        command.contains("' 'attach' '") -> attach(channel, env)
                        command.contains("' 'screen' '") -> screenReply?.let { write(it); exit.onExit(0) } ?: exit.onExit(1)
                        command.contains("' 'type' '") -> { typed += input.readBytes().toString(Charsets.ISO_8859_1); exit.onExit(0) }
                        command.contains("agtermctl '\\''session'") || command.contains("agtermctl '\\''keymap'") -> {
                            val plain = command.substringAfter("agtermctl ").replace("'", "").replace("\\", "")
                            sessionCommands += plain
                            when (val r = sessionReply(plain)) {
                                null -> channel.session.close(true)
                                else -> { write(r); exit.onExit(if (r.contains("\"ok\":true")) 0 else 1) }
                            }
                        }
                        else -> { error.write("unknown\n".toByteArray()); error.flush(); exit.onExit(127) }
                    }
                } catch (e: Exception) { runCatching { exit.onExit(1) } }
            }
        }

        private fun write(line: String) { synchronized(output) { output.write((line + "\n").toByteArray()); output.flush() } }

        private fun redeem(channel: ChannelSession) {
            redeemCalls++
            val req = input.readBytes().toString(Charsets.UTF_8)
            val key = Regex("\"key\":\"([^\"]+)\"").find(req)!!.groupValues[1]
            val entry = AuthorizedKeyEntry.parseAuthorizedKeyEntry(key)
            allowed += entry.keyType + " " + Base64.getEncoder().encodeToString(entry.keyData)
            if (redeemDrop) { channel.session.close(true); return }
            redeemReplies.forEach { write(it) }
            exit.onExit(if (redeemReplies.any { it.contains("\"confirmed\":false") }) 1 else 0)
        }

        private fun attach(channel: ChannelSession, env: Environment) {
            attaches += command
            attachSizes += "${env.env["COLUMNS"]}x${env.env["LINES"]}"
            env.addSignalListener({ _, _ -> attachSizes += "${env.env["COLUMNS"]}x${env.env["LINES"]}" }, org.apache.sshd.server.Signal.WINCH)
            val nonce = Regex("'ZMX_MANAGED=([0-9a-f]+)'").find(command)!!.groupValues[1]
            attachDrop = { channel.session.close(true) } // обрыв = соединение пропало
            attachExit = { code -> exit.onExit(code) }
            synchronized(output) { output.write("hello\u001b]2;zmx-role;$nonce:$attachRole:${attaches.size}\u001b\\".toByteArray()); output.flush() }
            while (true) {
                val b = input.read()
                if (b < 0) break
                attachInput += b
            }
        }

        /** Канал файлов: токен одноразовый; ответ `head`, куски по 64 KiB, `end` или `failure` (04 §4). */
        private fun pageServe() {
            val token = Regex("""page-serve '\\''([^']+)'""").find(command)?.groupValues?.get(1)
            if (token == null || !pageTokens.remove(token)) {
                error.write("error: page not claimable\n".toByteArray()); error.flush(); exit.onExit(1); return
            }
            pageServeDrop = { exit.onExit(0) }
            pageSay = { write(it) }
            val reader = input.bufferedReader()
            while (true) {
                val line = reader.readLine() ?: break
                pageRequests += line
                val id = Regex("\"id\":(\\d+)").find(line)!!.groupValues[1]
                if (line.contains("\"kind\":\"bridge\"")) {
                    val request = kotlinx.serialization.json.Json.parseToJsonElement(line).let { (it as kotlinx.serialization.json.JsonObject)["request"]!! }
                        .let { (it as kotlinx.serialization.json.JsonPrimitive).content }
                    Thread {
                        val r = pageBridge(request)
                        write(if (r.startsWith("!")) kotlinx.serialization.json.buildJsonObject { put("error", r.drop(1)); put("id", id.toInt()); put("kind", "failure") }.toString()
                            else kotlinx.serialization.json.buildJsonObject { put("id", id.toInt()); put("kind", "reply"); put("response", r) }.toString())
                    }.start()
                    continue
                }
                if (line.contains("\"kind\":\"review\"")) {
                    val data = Regex("\"data\":\"([^\"]+)\"").find(line)!!.groupValues[1]
                    Thread {
                        review(Base64.getDecoder().decode(data).toString(Charsets.UTF_8))?.let { r ->
                            write(kotlinx.serialization.json.buildJsonObject { put("id", id.toInt()); put("kind", "reply"); put("response", r) }.toString())
                        }
                    }.start()
                    continue
                }
                if (line.contains("\"kind\":\"folder\"")) {
                    val data = Regex("\"data\":\"([^\"]+)\"").find(line)!!.groupValues[1]
                    Thread {
                        val r = folder(Base64.getDecoder().decode(data).toString(Charsets.UTF_8)) ?: return@Thread
                        if (r.startsWith("!")) return@Thread write("""{"error":"${r.drop(1)}","id":$id,"kind":"failure"}""")
                        write("""{"id":$id,"kind":"head","mimeType":"application/json"}""")
                        r.toByteArray().toList().chunked(64 * 1024).forEach { write("""{"data":"${Base64.getEncoder().encodeToString(it.toByteArray())}","id":$id,"kind":"chunk"}""") }
                        write("""{"id":$id,"kind":"end"}""")
                    }.start()
                    continue
                }
                if (line.contains("\"log.tail\"")) {
                    val log = pageLog
                    if (log == null) { write("""{"error":"no such file","id":$id,"kind":"failure"}"""); continue }
                    val size = log.first + log.second.size
                    if (line.contains("\"size\":$size}")) { write("""{"id":$id,"kind":"log.unchanged"}"""); continue }
                    write("""{"id":$id,"kind":"log.head","offset":${log.first},"stamp":{"size":$size}}""")
                    write("""{"data":"${Base64.getEncoder().encodeToString(log.second)}","id":$id,"kind":"chunk"}""")
                    write("""{"id":$id,"kind":"end"}""")
                    continue
                }
                val path = Regex("\"path\":\"([^\"]+)\"").find(line)?.groupValues?.get(1) ?: continue
                if (path in pageSilent) continue
                val file = pageFiles[path]
                if (file == null) { write("""{"error":"file is outside the page's folder","id":$id,"kind":"failure"}"""); continue }
                write("""{"id":$id,"kind":"head","mimeType":"${file.first}"}""")
                file.second.toList().chunked(64 * 1024).forEach {
                    write("""{"data":"${Base64.getEncoder().encodeToString(it.toByteArray())}","id":$id,"kind":"chunk"}""")
                }
                write("""{"id":$id,"kind":"end"}""")
            }
            exit.onExit(0)
        }

        /** Поток презентации: ждёт hello телефона, отвечает своим hello и снапшотом; дальше пишет тест (02 §1). */
        private fun present() {
            presents.incrementAndGet()
            presentOut = { write(it) }
            presentDrop = { runCatching { output.close() }; exit.onExit(0) }
            val reader = input.bufferedReader()
            while (true) {
                val line = reader.readLine() ?: break
                presentReceived += line
                if (line.contains("\"kind\":\"hello\"")) { write(presentHello); write("""{"gen":7,"kind":"snapshot","rev":1,"snapshot":{}}""") }
            }
            exit.onExit(0)
        }

        private fun catalog() {
            subscribes.incrementAndGet()
            if (silentCatalog) { Thread.sleep(60_000); return }
            catalogOut = { write(it) }
            closeCatalog = { exit.onExit(0) }
            val reader = input.bufferedReader()
            while (true) {
                val line = reader.readLine() ?: break
                catalogReceived += line
                val server = serverCatalog
                if (server != null) {
                    if (line.startsWith("""{"hello"""")) {
                        if (line.contains("\"windows\":true")) {
                            write("""{"final":true,"kind":"refused","reason":"this host serves one catalog, not windows"}""")
                        } else server.forEach { write(it) }
                    }
                    continue
                }
                when {
                    line.startsWith("""{"hello"""") -> { write(if (checkedClose) fixture[0].replace("\"live\":true", "\"checkedClose\":true,\"live\":true") else fixture[0]); write(windowsReply ?: fixture[1]) }
                    windowHeld && line.contains("\"catalog.window\"") -> {}
                    line.contains("\"catalog.window\"") && line.contains("\"hello\"") -> windowRefusal?.let {
                        write("""{"frame":{"kind":"refused","reason":"$it"},"kind":"catalog.window","window":"7AD05211-9E89-434B-BA33-41F431BE096D"}""")
                    } ?: fixture.drop(2).forEach { write(if (checkedClose) it.replace("\"live\":true", "\"checkedClose\":true,\"live\":true") else it) }
                }
            }
            exit.onExit(0)
        }
    }

    fun awaitPresent(seconds: Long = 5, pred: (String) -> Boolean): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (System.nanoTime() < deadline) {
            val l = presentReceived.poll(100, TimeUnit.MILLISECONDS) ?: continue
            if (pred(l)) return l
        }
        throw AssertionError("телефон не прислал ожидаемый кадр потока")
    }

    fun awaitReceived(pred: (String) -> Boolean, seconds: Long = 5): String {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (System.nanoTime() < deadline) {
            val l = catalogReceived.poll(100, TimeUnit.MILLISECONDS) ?: continue
            if (pred(l)) return l
        }
        throw AssertionError("телефон не прислал ожидаемый кадр")
    }
}
