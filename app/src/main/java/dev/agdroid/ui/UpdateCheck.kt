package dev.agdroid.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.agdroid.BuildConfig
import dev.agdroid.R
import dev.agdroid.core.Updates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/** Проверка новой версии раз в сутки (core/Updates): что нашли, что отложили, включена ли. */
object UpdateCheck {
    private const val PREFS = "updates"
    /** Версия, которую сейчас предлагать; null — нечего. */
    val offer = mutableStateOf<Updates.Release?>(null)

    fun enabled(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", true)
    fun setEnabled(c: Context, on: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply()
        if (!on) offer.value = null
    }

    /** На старте приложения: показать уже найденное и, если пора, спросить GitHub. Ошибки сети молча ждут следующего дня. */
    suspend fun run(c: Context, now: Long = System.currentTimeMillis()) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        show(c, now)
        if (!Updates.due(enabled(c), p.getLong("last", 0), now)) return
        val release = withContext(Dispatchers.IO) { runCatching { fetch() }.getOrNull() } ?: return
        p.edit().putLong("last", now).putString("version", release.version).putString("page", release.page)
            .putString("notes", release.notes).apply()
        show(c, now)
    }

    private fun show(c: Context, now: Long) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val v = if (!enabled(c)) null
            else Updates.offer(p.getString("version", null), BuildConfig.VERSION_NAME, p.getString("skipped", null), p.getLong("laterUntil", 0), now)
        val page = p.getString("page", null)
        offer.value = if (v == null || page == null) null else Updates.Release(v, page, p.getString("notes", "").orEmpty())
    }

    /** «Позже»: убрать до завтра. */
    fun later(c: Context, now: Long = System.currentTimeMillis()) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("laterUntil", now + Updates.DAY_MS).apply()
        offer.value = null
    }

    /** «Пропустить версию»: не предлагать её больше, следующую — предложить. */
    fun skip(c: Context) {
        val v = offer.value?.version ?: return
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("skipped", v).apply()
        offer.value = null
    }

    private fun fetch(): Updates.Release? {
        val conn = URL(Updates.LATEST_URL).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 10_000; conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "agdroid")
            if (conn.responseCode != 200) null else Updates.parse(conn.inputStream.bufferedReader().readText().take(1 shl 20))
        } finally { conn.disconnect() }
    }
}

/** Плашка на экране хостов: новая версия; «Что нового» открывает экран обновления. */
@Composable
fun UpdateBanner(release: Updates.Release, onLater: () -> Unit, onDetails: () -> Unit, modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth().testTag("update-banner"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.SystemUpdate, null)
                Text(stringResource(R.string.update_available, release.version), style = MaterialTheme.typography.titleSmall)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onLater, Modifier.testTag("update-later")) { Text(stringResource(R.string.update_later)) }
                TextButton(onDetails, Modifier.testTag("update-details")) { Text(stringResource(R.string.update_details)) }
            }
        }
    }
}

/** Экран обновления: что изменилось в версии, скачать со страницы релиза, позже или пропустить версию. */
@Composable
fun UpdateDialog(release: Updates.Release, onLater: () -> Unit, onSkip: () -> Unit, onClose: () -> Unit) {
    val uri = LocalUriHandler.current
    val notes = remember(release.notes) { Updates.notes(release.notes) }
    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.testTag("update-dialog"),
        icon = { Icon(Icons.Outlined.SystemUpdate, null) },
        title = { Text(stringResource(R.string.update_title, release.version)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (notes.isEmpty()) Text(stringResource(R.string.update_no_notes))
                notes.forEach { n ->
                    when (n.kind) {
                        Updates.Kind.HEADING -> Text(n.text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                        Updates.Kind.ITEM -> Row { Text("•  "); Text(n.text, style = MaterialTheme.typography.bodyMedium) }
                        Updates.Kind.TEXT -> Text(n.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton({ uri.openUri(release.page); onClose() }, Modifier.testTag("update-open")) { Text(stringResource(R.string.update_open)) } },
        dismissButton = {
            Row {
                TextButton(onSkip, Modifier.testTag("update-skip")) { Text(stringResource(R.string.update_skip)) }
                TextButton(onLater) { Text(stringResource(R.string.update_later)) }
            }
        },
    )
}
