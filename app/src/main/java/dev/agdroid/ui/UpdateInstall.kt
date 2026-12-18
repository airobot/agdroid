package dev.agdroid.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import dev.agdroid.R
import dev.agdroid.core.UiText
import dev.agdroid.core.Updates
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * Обновление из приложения: скачать APK релиза, сверить с `.sha256` того же релиза и отдать системному установщику.
 * Поставить без согласия Android не даёт: он сам спросит «Обновить?», а APK с другой подписью отвергнет.
 */
object UpdateInstall {
    sealed interface State {
        data object Idle : State
        /** [progress] 0..1; null — размер неизвестен. */
        data class Downloading(val version: String, val progress: Float?) : State
        /** Ждём, пока пользователь разрешит agdroid ставить приложения в настройках системы. */
        data class NeedsPermission(val release: Updates.Release) : State
        data object Installing : State
        data class Failed(val reason: UiText) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    @Volatile private var cancelled = false

    fun install(c: Context, release: Updates.Release) {
        if (release.apk == null || release.sha256 == null || _state.value is State.Downloading || _state.value == State.Installing) return
        if (!c.packageManager.canRequestPackageInstalls()) {
            _state.value = State.NeedsPermission(release)
            c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}")))
            return
        }
        cancelled = false
        _state.value = State.Downloading(release.version, null)
        val app = c.applicationContext
        thread(name = "update-download") {
            _state.value = runCatching { download(app, release) }.getOrElse { e ->
                if (cancelled) State.Idle else State.Failed(UiText.of(R.string.update_download_failed, UiText.from(e)))
            }
        }
    }

    /** Вернулись из настроек: разрешили — продолжаем, нет — снова ждём кнопку. */
    fun resume(c: Context) {
        val waiting = _state.value as? State.NeedsPermission ?: return
        _state.value = State.Idle
        if (c.packageManager.canRequestPackageInstalls()) install(c, waiting.release)
    }

    fun cancel() { cancelled = true; if (_state.value !is State.Installing) _state.value = State.Idle }

    fun dismiss() { if (_state.value is State.Failed || _state.value is State.NeedsPermission) _state.value = State.Idle }

    private fun download(c: Context, release: Updates.Release): State {
        val expected = get(release.sha256!!) { it.readBytes().take(4096).toByteArray().toString(Charsets.UTF_8) }
        val dir = File(c.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, "agdroid.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        get(release.apk!!) { input ->
            val total = contentLength.takeIf { it > 0 }
            var done = 0L
            file.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    if (cancelled) throw InterruptedException()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n); digest.update(buf, 0, n); done += n
                    _state.value = State.Downloading(release.version, total?.let { (done.toFloat() / it).coerceIn(0f, 1f) })
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!Updates.digestMatches(expected, actual)) { file.delete(); return State.Failed(UiText.of(R.string.update_bad_digest)) }
        if (cancelled) return State.Idle
        commit(c, file)
        return State.Installing
    }

    private fun <T> get(url: String, read: HttpURLConnection.(java.io.InputStream) -> T): T {
        // только файлы этого репозитория; дальше GitHub перенаправляет на своё хранилище по https
        require(url.startsWith(Updates.ASSETS))
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 15_000; conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", "agdroid")
            if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
            if (conn.url.protocol != "https") throw java.io.IOException("not https")
            conn.inputStream.use { conn.read(it) }
        } finally { conn.disconnect() }
    }

    private fun commit(c: Context, apk: File) {
        val installer = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(c.packageName) }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("agdroid.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; session.fsync(out) }
            // установщик дописывает в intent статус: PendingIntent должен быть изменяемым
            val done = PendingIntent.getBroadcast(c, id, Intent(c, UpdateReceiver::class.java).setPackage(c.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            session.commit(done.intentSender)
        }
    }

    internal fun onResult(c: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> _state.value = State.Idle
            PackageInstaller.STATUS_FAILURE_ABORTED -> _state.value = State.Idle
            // подпись не совпала: стоит отладочная или чужая сборка
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                _state.value = State.Failed(UiText.of(R.string.update_other_key))
            else -> _state.value = State.Failed(UiText.of(R.string.update_install_failed,
                UiText.raw(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: status.toString())))
        }
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = UpdateInstall.onResult(context, intent)
}
