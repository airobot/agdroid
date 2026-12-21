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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.material3.LinearProgressIndicator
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
        remember(c, release, now)
        show(c, now)
    }

    sealed interface Manual {
        data class Newer(val release: Updates.Release) : Manual
        data object Latest : Manual
        data object Failed : Manual
    }

    /**
     * По кнопке «Проверить сейчас»: спросить GitHub сразу, даже при выключенной ежедневной проверке. Найденная версия
     * показывается, даже если её откладывали или пропускали: человек спросил сам.
     */
    suspend fun checkNow(c: Context, now: Long = System.currentTimeMillis()): Manual {
        val release = withContext(Dispatchers.IO) { runCatching { fetch() }.getOrNull() } ?: return Manual.Failed
        remember(c, release, now)
        if (!Updates.newer(release.version, BuildConfig.VERSION_NAME)) return Manual.Latest
        offer.value = release
        return Manual.Newer(release)
    }

    private fun remember(c: Context, release: Updates.Release, now: Long) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("last", now).putString("version", release.version)
            .putString("page", release.page).putString("notes", release.notes).putString("apk", release.apk).putString("sha256", release.sha256).apply()
    }

    private fun show(c: Context, now: Long) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val v = if (!enabled(c)) null
            else Updates.offer(p.getString("version", null), BuildConfig.VERSION_NAME, p.getString("skipped", null), p.getLong("laterUntil", 0), now)
        val page = p.getString("page", null)
        offer.value = if (v == null || page == null) null
            else Updates.Release(v, page, p.getString("notes", "").orEmpty(), p.getString("apk", null), p.getString("sha256", null))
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

/**
 * Плашка на экране хостов: новая версия; «Что нового» открывает экран обновления, «Обновить» ставит сразу.
 * Загрузка и её ошибки видны прямо в плашке.
 */
@Composable
fun UpdateBanner(release: Updates.Release, onLater: () -> Unit, onDetails: () -> Unit, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val install by UpdateInstall.state.collectAsState()
    Card(modifier.fillMaxWidth().testTag("update-banner"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.SystemUpdate, null)
                Text(stringResource(R.string.update_available, release.version), style = MaterialTheme.typography.titleSmall)
            }
            InstallProgress(install, Modifier.padding(top = 8.dp, end = 8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (install is UpdateInstall.State.Downloading) {
                    TextButton({ UpdateInstall.cancel() }, Modifier.testTag("update-banner-cancel")) { Text(stringResource(R.string.cancel)) }
                } else if (install != UpdateInstall.State.Installing) {
                    TextButton({ UpdateInstall.dismiss(); onLater() }, Modifier.testTag("update-later")) { Text(stringResource(R.string.update_later)) }
                    TextButton(onDetails, Modifier.testTag("update-details")) { Text(stringResource(R.string.update_details)) }
                    if (release.apk != null) TextButton({ UpdateInstall.install(context, release) }, Modifier.testTag("update-banner-install")) {
                        Text(stringResource(R.string.update_install))
                    }
                }
            }
        }
    }
}

/** Ход обновления: загрузка с процентами, ожидание разрешения или подтверждения Android, ошибка. Покой — ничего. */
@Composable
fun InstallProgress(install: UpdateInstall.State, modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (install) {
            is UpdateInstall.State.Downloading -> {
                Text(if (install.progress == null) stringResource(R.string.update_downloading)
                    else stringResource(R.string.update_downloading_percent, (install.progress * 100).toInt()), style = MaterialTheme.typography.bodyMedium)
                if (install.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("update-progress"))
                else LinearProgressIndicator({ install.progress }, Modifier.fillMaxWidth().testTag("update-progress"))
            }
            UpdateInstall.State.Installing -> Text(stringResource(R.string.update_installing), style = MaterialTheme.typography.bodyMedium)
            is UpdateInstall.State.NeedsPermission -> Text(stringResource(R.string.update_permission), style = MaterialTheme.typography.bodyMedium)
            is UpdateInstall.State.Failed -> Text(install.reason.get(context), color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("update-error"))
            UpdateInstall.State.Idle -> {}
        }
    }
}

/**
 * Экран обновления: что изменилось в версии; «Обновить» ставит APK релиза из приложения (UpdateInstall),
 * страница релиза — для тех, кто ставит сам. Пока идёт загрузка, окно показывает её и даёт только отменить.
 */
@Composable
fun UpdateDialog(release: Updates.Release, onLater: () -> Unit, onSkip: () -> Unit, onClose: () -> Unit) {
    val uri = LocalUriHandler.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val language = context.resources.configuration.locales[0].language
    val notes = remember(release.notes, language) { Updates.notes(Updates.localized(release.notes, language)) }
    val install by UpdateInstall.state.collectAsState()
    val busy = install is UpdateInstall.State.Downloading || install == UpdateInstall.State.Installing
    AlertDialog(
        onDismissRequest = { if (!busy) { UpdateInstall.dismiss(); onClose() } },
        modifier = Modifier.testTag("update-dialog"),
        icon = { Icon(Icons.Outlined.SystemUpdate, null) },
        title = { Text(stringResource(R.string.update_title, release.version)) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                InstallProgress(install)
                if (!busy) {
                    if (notes.isEmpty()) Text(stringResource(R.string.update_no_notes))
                    Notes(notes)
                    // для тех, кто ставит сам, и для релиза без APK
                    if (release.apk != null) TextButton({ uri.openUri(release.page) }, Modifier.testTag("update-page")) { Text(stringResource(R.string.update_page)) }
                }
            }
        },
        confirmButton = {
            when {
                busy -> if (install is UpdateInstall.State.Downloading) TextButton({ UpdateInstall.cancel() }, Modifier.testTag("update-cancel")) { Text(stringResource(R.string.cancel)) }
                release.apk != null -> TextButton({ UpdateInstall.install(context, release) }, Modifier.testTag("update-install")) { Text(stringResource(R.string.update_install)) }
                else -> TextButton({ uri.openUri(release.page); onClose() }, Modifier.testTag("update-open")) { Text(stringResource(R.string.update_open)) }
            }
        },
        dismissButton = {
            if (!busy) Row {
                TextButton({ UpdateInstall.dismiss(); onSkip() }, Modifier.testTag("update-skip")) { Text(stringResource(R.string.update_skip)) }
                TextButton({ UpdateInstall.dismiss(); onLater() }) { Text(stringResource(R.string.update_later)) }
            }
        },
    )
}

/** Текст релиза: заголовки, пункты списком, прочее абзацами; тот же вид на экране обновления и в истории изменений. */
@Composable
fun Notes(notes: List<Updates.Note>) {
    notes.forEach { n ->
        when (n.kind) {
            Updates.Kind.HEADING -> Text(n.text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            Updates.Kind.ITEM -> Row { Text("•  "); Text(n.text, style = MaterialTheme.typography.bodyMedium) }
            Updates.Kind.TEXT -> Text(n.text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
