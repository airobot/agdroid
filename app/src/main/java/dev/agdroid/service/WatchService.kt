package dev.agdroid.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import dev.agdroid.R
import dev.agdroid.core.AlertRules
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import dev.agdroid.ssh.CatalogHub
import dev.agdroid.ssh.DeviceKey
import dev.agdroid.ssh.HostCheck
import dev.agdroid.ssh.HostConnection
import dev.agdroid.ssh.HostWatch
import dev.agdroid.ui.MainActivity

/**
 * Фоновое наблюдение за маками (этап 7, вариант B): держит поток каталога по каждому маку и показывает
 * уведомление, когда сессия ждёт ответа и мак свободен. Сервер и сторонние сервисы не нужны.
 */
class WatchService : Service() {

    private val watches = mutableMapOf<String, HostWatch>()
    private var watchingAway: Boolean? = null
    /** Маки, за которыми следим: весь [Host], а не адрес — новый ключ мака или имя в уведомлениях тоже пересобирают слежение. */
    internal var watched: Set<Host> = emptySet()
        private set

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channels(this)
        val hosts = HostStore(this).all()
        startForeground(ONGOING_ID, ongoing(hosts.size), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        // для E2E в отладочной сборке: считать мак свободным, чтобы уведомление пришло без блокировки экрана
        val assumeAway = dev.agdroid.BuildConfig.DEBUG && intent?.getBooleanExtra(EXTRA_ASSUME_AWAY, false) == true
        // пересоздаём при смене маков и при смене режима: иначе отладочное «мак свободен» пережило бы обычный запуск
        if (assumeAway != watchingAway || hosts.toSet() != watched) {
            watchingAway = assumeAway
            watched = hosts.toSet()
            watches.values.forEach { it.stop() }
            watches.clear()
            hosts.forEach { h ->
                val connect = { HostConnection.open(h.address, h.port, h.user, HostCheck.Pinned(h.hostKey), DeviceKey.auth(h)) }
                val w = HostWatch(
                    connect = connect,
                    acquire = { CatalogHub.shared.acquire(h.streamKey, connect) },
                    release = { CatalogHub.shared.release(h.streamKey, it) },
                    onAlert = { notify(h, it) },
                    onSettled = { waiting -> settle(h, waiting) },
                    watching = { Watching.session },
                    assumeAway = assumeAway,
                )
                watches[key(h)] = w
                w.start()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        watches.values.forEach { it.stop() }
        watches.clear()
        super.onDestroy()
    }

    private fun key(h: Host) = "${h.user}@${h.address}:${h.port}"

    private fun ongoing(n: Int): Notification =
        Notification.Builder(this, CH_ONGOING)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(getString(R.string.watch_title))
            .setContentText(if (n == 1) getString(R.string.watch_text) else getString(R.string.watch_text_many, n))
            .setContentIntent(open(this, null, null, 0))
            .setOngoing(true)
            .build()

    internal fun notify(h: Host, a: AlertRules.Alert) {
        val title = dev.agdroid.core.TextSymbols.plain("${h.name}: ${a.sessionName}")
        val text = when {
            a.questionId == null -> getString(R.string.alert_waiting)
            a.questionTitle != null -> getString(R.string.alert_question_title, a.questionTitle)
            else -> getString(R.string.alert_question)
        }
        val id = a.sessionId.hashCode()
        val public = Notification.Builder(this, CH_WAITING).setSmallIcon(R.drawable.ic_notify).setContentTitle(getString(R.string.app_name)).setContentText(getString(R.string.alert_public)).build()
        val n = Notification.Builder(this, CH_WAITING)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PRIVATE) // на экране блокировки без названия и текста вопроса
            .setPublicVersion(public)
            .setAutoCancel(true)
            .setContentIntent(open(this, h, a.sessionId, id))
            .setExtras(android.os.Bundle().apply { putString(EXTRA_SESSION, a.sessionId) })
            .build()
        getSystemService(NotificationManager::class.java).notify(key(h), id, n)
    }

    /** Снимает уведомления этого хоста о сессиях, что уже не ждут (iOS PushAlert `settled`, `unlisted`). */
    internal fun settle(h: Host, waiting: Set<String>) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.activeNotifications.filter { it.tag == key(h) && it.notification.extras.getString(EXTRA_SESSION) !in waiting }
            .forEach { nm.cancel(it.tag, it.id) }
    }

    companion object {
        const val CH_WAITING = "waiting"
        const val CH_ONGOING = "watch"
        const val ONGOING_ID = 1
        const val EXTRA_HOST = "host"
        const val EXTRA_SESSION = "session"
        const val EXTRA_ASSUME_AWAY = "assumeAway"
        private const val PREFS = "watch"

        fun enabled(c: Context) = c.getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean("on", false)

        fun setEnabled(c: Context, on: Boolean) {
            c.getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean("on", on).apply()
            if (on) start(c) else c.stopService(Intent(c, WatchService::class.java))
        }

        /** Список маков сменился (сопряжение, «Забыть», имя): служба читает его только при запуске. */
        fun sync(c: Context) {
            if (!enabled(c)) return
            if (HostStore(c).all().isEmpty()) c.stopService(Intent(c, WatchService::class.java)) else start(c)
        }

        fun start(c: Context, assumeAway: Boolean = false) {
            if (HostStore(c).all().isEmpty()) return
            c.startForegroundService(Intent(c, WatchService::class.java).putExtra(EXTRA_ASSUME_AWAY, assumeAway))
        }

        fun channels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_WAITING, c.getString(R.string.channel_waiting), NotificationManager.IMPORTANCE_HIGH)
                .apply { description = c.getString(R.string.channel_waiting_desc) })
            nm.createNotificationChannel(NotificationChannel(CH_ONGOING, c.getString(R.string.channel_watch), NotificationManager.IMPORTANCE_MIN)
                .apply { description = c.getString(R.string.channel_watch_desc) })
        }

        private fun open(c: Context, h: Host?, session: String?, req: Int): PendingIntent {
            val i = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (h != null) i.putExtra(EXTRA_HOST, "${h.user}@${h.address}:${h.port}")
            if (session != null) i.putExtra(EXTRA_SESSION, session)
            return PendingIntent.getActivity(c, req, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}

/** Какая сессия сейчас открыта терминалом на телефоне: по ней не уведомляем. */
object Watching {
    @Volatile var session: String? = null
}
