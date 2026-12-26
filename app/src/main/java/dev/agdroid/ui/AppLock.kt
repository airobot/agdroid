package dev.agdroid.ui

import android.app.KeyguardManager
import android.content.Context
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.agdroid.R
import dev.agdroid.core.LockRule

/** Состояние замка приложения на весь процесс: пересоздание экрана (смена языка, поворот) замок не ставит. */
object AppLock {
    private const val KEY = "appLock"
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun enabled(c: Context) = prefs(c).getBoolean(KEY, false) && secure(c)
    fun setEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY, on).apply()

    /** Без блокировки экрана спросить нечем: настройка недоступна. */
    fun secure(c: Context) = c.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    val locked = mutableStateOf(false)
    private var leftAt: Long? = null

    /** true — замок только что поставлен: показать окно отпечатка сразу, один раз. */
    fun started(c: Context): Boolean {
        if (locked.value || !LockRule.locks(enabled(c), leftAt, SystemClock.elapsedRealtime())) return false
        locked.value = true
        return true
    }

    fun stopped() { leftAt = SystemClock.elapsedRealtime() }

    /**
     * Приложение открыто заново (иконкой, после «Назад» или смахивания из недавних), а не возвращено из фона:
     * это запуск, хоть процесс и жив — его держит служба уведомлений.
     */
    fun launched() { leftAt = null }

    /** С замком снимок приложения в списке недавних не показывается (Android 13+; скриншоты остаются). */
    fun hideRecents(a: android.app.Activity) {
        if (android.os.Build.VERSION.SDK_INT >= 33) a.setRecentsScreenshotEnabled(!enabled(a))
    }
}

/** Экран замка поверх приложения: под ним ничего не видно и не нажать (Surface забирает касания); Назад уводит в фон. */
@Composable
fun LockScreen(onUnlock: () -> Unit, onBack: () -> Unit) {
    val mode = resolveTheme(Appearance.theme.value, isSystemInDarkTheme())
    val view = LocalView.current
    DisposableEffect(view, mode) {
        TerminalLook.lockOverlay = true
        applySystemBarContrast(view, mode == ThemeMode.LIGHT)
        onDispose {
            TerminalLook.lockOverlay = false
            applySystemBarContrast(view, effectiveLightSystemBars(mode, TerminalLook.hostDark, AppLock.locked.value))
        }
    }
    BackHandler(onBack = onBack)
    Surface(Modifier.fillMaxSize().testTag("app-lock")) {
        Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Outlined.Lock, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.app_lock_locked), style = MaterialTheme.typography.titleLarge)
            Button(onClick = onUnlock, modifier = Modifier.testTag("app-unlock")) { Text(stringResource(R.string.app_lock_unlock)) }
        }
    }
}

/** Переключатель «Вход по отпечатку»: в настройках и на экране первого запуска. */
@Composable
fun AppLockRow() {
    val ctx = LocalContext.current
    val secure = remember { AppLock.secure(ctx) }
    var lock by remember { mutableStateOf(AppLock.enabled(ctx)) }
    fun set(on: Boolean) { lock = on; AppLock.setEnabled(ctx, on); (ctx as? android.app.Activity)?.let { AppLock.hideRecents(it) } }
    ListItem(modifier = Modifier.clickable(enabled = secure) { set(!lock) }.testTag("app-lock-setting"),
        leadingContent = { Icon(Icons.Outlined.Lock, null) },
        headlineContent = { Text(stringResource(R.string.app_lock)) },
        supportingContent = { Text(stringResource(if (secure) R.string.app_lock_sub_setting else R.string.app_lock_no_screen_lock)) },
        trailingContent = { Switch(lock, { set(it) }, enabled = secure) })
}
