package dev.agdroid.ui

import androidx.compose.ui.Alignment

import androidx.compose.foundation.layout.widthIn

import androidx.compose.foundation.layout.Arrangement

import androidx.compose.foundation.layout.heightIn

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.agdroid.R

/**
 * Первый запуск после установки: предложить уведомления и вход по отпечатку, пока хостов нет. Разрешения здесь
 * спрашиваются только переключателем; камера — только когда открывают сканер QR.
 */
object Welcome {
    private const val KEY = "welcomed"
    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Показать один раз и только новой установке: у того, кто обновился, хосты уже есть. */
    fun due(c: Context, hasHosts: Boolean): Boolean {
        if (prefs(c).getBoolean(KEY, false)) return false
        if (hasHosts) { done(c); return false }
        return true
    }

    fun done(c: Context) = prefs(c).edit().putBoolean(KEY, true).apply()
}

@Composable
fun WelcomeScreen(notifications: @Composable () -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    // ушли с экрана любым путём (кнопка, Назад) — больше не показывать
    DisposableEffect(Unit) { onDispose { Welcome.done(ctx) } }
    Scaffold(modifier = Modifier.readableScreen(MaterialTheme.colorScheme.background)) { inner ->
        // блок по центру экрана; не влез (альбомный, крупный шрифт) — прокручивается целиком
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.padding(inner).fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).readable().testTag("welcome"),
            verticalArrangement = Arrangement.Center) {
            Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp))
            Text(stringResource(R.string.welcome_sub), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            notifications()
            AppLockRow()
            // на широком экране кнопка не тянется на всю строку, а стоит по центру
            Button(onClick = onDone, modifier = Modifier.align(Alignment.CenterHorizontally).padding(16.dp).widthIn(max = 360.dp).fillMaxWidth()
                .testTag("welcome-done")) {
                Text(stringResource(R.string.welcome_continue))
            }
        }
    }
    }
}
