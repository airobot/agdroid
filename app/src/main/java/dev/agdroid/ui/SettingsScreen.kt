package dev.agdroid.ui

import androidx.compose.foundation.layout.size
import kotlinx.coroutines.launch
import dev.agdroid.core.TerminalFontSize

import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.agdroid.R

/** Язык приложения: системный или выбранный (Android 13+ хранит выбор сам, LocaleManager). */
enum class AppLanguage(val tag: String?) { SYSTEM(null), ENGLISH("en"), RUSSIAN("ru") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, notifications: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    // до ранних return: вернувшись из лицензий или истории изменений, список на том же месте
    val scroll = rememberScrollState()
    var licenses by remember { mutableStateOf(false) }
    var changelog by remember { mutableStateOf(false) }
    if (changelog) return ChangelogScreen(onBack = { changelog = false })
    var license by remember { mutableStateOf<License?>(null) }
    if (licenses) return LicensesScreen(license, { license = it }, onBack = { licenses = false })
    Scaffold(modifier = Modifier.readableScreen(MaterialTheme.colorScheme.background), topBar = {
        TopAppBar(title = { Text(stringResource(R.string.settings)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } })
    }) { inner ->
        Column(Modifier.padding(inner).fillMaxSize().readable().verticalScroll(scroll)) {
            SectionTitle(stringResource(R.string.notifications))
            notifications()
            Text(stringResource(R.string.notifications_rule), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            SectionTitle(stringResource(R.string.settings_theme))
            val theme = Appearance.theme.value
            listOf(
                ThemeMode.SYSTEM to R.string.theme_system, ThemeMode.LIGHT to R.string.theme_light,
                ThemeMode.DARK to R.string.theme_dark, ThemeMode.BLACK to R.string.theme_black,
            ).forEach { (mode, label) ->
                Choice(stringResource(label), theme == mode, "theme:${mode.name}") { Appearance.setTheme(ctx, mode) }
            }
            Text(stringResource(R.string.theme_host_look), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            // язык рядом с темой: оба про вид приложения
            if (Build.VERSION.SDK_INT >= 33) {
                SectionTitle(stringResource(R.string.settings_language))
                val lm = ctx.getSystemService(LocaleManager::class.java)
                var current by remember {
                    mutableStateOf(lm.applicationLocales.get(0)?.language.let { l -> AppLanguage.entries.firstOrNull { it.tag == l } ?: AppLanguage.SYSTEM })
                }
                listOf(AppLanguage.SYSTEM to R.string.language_system, AppLanguage.ENGLISH to R.string.language_english,
                    AppLanguage.RUSSIAN to R.string.language_russian).forEach { (lang, label) ->
                    Choice(stringResource(label), current == lang, "language:${lang.name}") {
                        current = lang
                        // Android сам пересоздаст экран на новом языке
                        lm.applicationLocales = lang.tag?.let { LocaleList.forLanguageTags(it) } ?: LocaleList.getEmptyLocaleList()
                    }
                }
            }
            // Android: замок приложения (на iPhone его нет) и правило ключа, которое повторяет iPhone
            SectionTitle(stringResource(R.string.settings_security))
            AppLockRow()
            Text(stringResource(R.string.presence_rule), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            SectionTitle(stringResource(R.string.settings_screen))
            val awake = Appearance.keepAwake.value
            ListItem(modifier = Modifier.clickable { Appearance.setKeepAwake(ctx, !awake) }.testTag("keep-awake"),
                leadingContent = { Icon(Icons.Outlined.LightMode, null) },
                headlineContent = { Text(stringResource(R.string.keep_awake)) },
                supportingContent = { Text(stringResource(R.string.keep_awake_sub)) },
                trailingContent = { androidx.compose.material3.Switch(awake, { Appearance.setKeepAwake(ctx, it) }) })
            // iOS SettingsView, раздел Session list: что показывает список сессий
            var flaggedNeedsYou by remember { mutableStateOf(SessionsShown.flaggedNeedsYou(ctx)) }
            ListItem(modifier = Modifier.clickable { flaggedNeedsYou = !flaggedNeedsYou; SessionsShown.setFlaggedNeedsYou(ctx, flaggedNeedsYou) }
                .testTag("flagged-needs-you"),
                leadingContent = { Icon(Icons.Outlined.Flag, null) },
                headlineContent = { Text(stringResource(R.string.flagged_needs_you)) },
                supportingContent = { Text(stringResource(R.string.flagged_needs_you_sub)) },
                trailingContent = { androidx.compose.material3.Switch(flaggedNeedsYou, { flaggedNeedsYou = it; SessionsShown.setFlaggedNeedsYou(ctx, it) }) })
            var sidebarPanels by remember { mutableStateOf(SessionsShown.sidebarPanels(ctx)) }
            ListItem(modifier = Modifier.clickable { sidebarPanels = !sidebarPanels; SessionsShown.setSidebarPanels(ctx, sidebarPanels) }
                .testTag("sidebar-panels"),
                leadingContent = { Icon(Icons.Outlined.ViewAgenda, null) },
                headlineContent = { Text(stringResource(R.string.sidebar_panels)) },
                supportingContent = { Text(stringResource(R.string.sidebar_panels_sub)) },
                trailingContent = { androidx.compose.material3.Switch(sidebarPanels, { sidebarPanels = it; SessionsShown.setSidebarPanels(ctx, it) }) })
            // iOS SettingsView (#1268): тот же размер, что меняет щипок, 8–20 с шагом 1 и сброс к 11
            SectionTitle(stringResource(R.string.settings_terminal))
            var size by remember { mutableStateOf(storedFontSize(ctx)) }
            ListItem(headlineContent = { Text(stringResource(R.string.text_size)) },
                trailingContent = { Text(stringResource(R.string.text_size_value, size.toInt())) })
            androidx.compose.material3.Slider(
                value = size, onValueChange = { size = TerminalFontSize.clamped(it); saveFontSize(ctx, size) },
                valueRange = TerminalFontSize.MIN..TerminalFontSize.MAX, steps = (TerminalFontSize.MAX - TerminalFontSize.MIN).toInt() - 1,
                modifier = Modifier.padding(horizontal = 16.dp).testTag("text-size"),
            )
            androidx.compose.material3.TextButton(onClick = { size = TerminalFontSize.STANDARD; saveFontSize(ctx, size) },
                enabled = size != TerminalFontSize.STANDARD, modifier = Modifier.padding(horizontal = 4.dp)) {
                Text(stringResource(R.string.text_size_reset, TerminalFontSize.STANDARD.toInt()))
            }
            // iOS SettingsView «Keep current size»
            var keep by remember { mutableStateOf(ComposePrefs.keepHostSize(ctx)) }
            ListItem(modifier = Modifier.clickable { keep = !keep; ComposePrefs.setKeepHostSize(ctx, keep) }.testTag("keep-host-size"),
                headlineContent = { Text(stringResource(R.string.keep_host_size)) },
                supportingContent = { Text(stringResource(R.string.keep_host_size_sub)) },
                trailingContent = { androidx.compose.material3.Switch(keep, { keep = it; ComposePrefs.setKeepHostSize(ctx, it) }) })
            var smooth by remember { mutableStateOf(ComposePrefs.smoothScroll(ctx)) }
            ListItem(modifier = Modifier.clickable { smooth = !smooth; ComposePrefs.setSmoothScroll(ctx, smooth) }.testTag("smooth-scroll"),
                headlineContent = { Text(stringResource(R.string.smooth_scroll)) },
                supportingContent = { Text(stringResource(R.string.smooth_scroll_sub)) },
                trailingContent = { androidx.compose.material3.Switch(smooth, { smooth = it; ComposePrefs.setSmoothScroll(ctx, it) }) })
            // iOS SettingsView «Hide split switch»
            var hideSplit by remember { mutableStateOf(ComposePrefs.hideSplitSwitch(ctx)) }
            ListItem(modifier = Modifier.clickable { hideSplit = !hideSplit; ComposePrefs.setHideSplitSwitch(ctx, hideSplit) }.testTag("hide-split-switch"),
                headlineContent = { Text(stringResource(R.string.hide_split_switch)) },
                supportingContent = { Text(stringResource(R.string.hide_split_switch_sub)) },
                trailingContent = { androidx.compose.material3.Switch(hideSplit, { hideSplit = it; ComposePrefs.setHideSplitSwitch(ctx, it) }) })
            // iOS SettingsView, раздел Compose (#1291)
            SectionTitle(stringResource(R.string.compose_title))
            var sends by remember { mutableStateOf(ComposePrefs.sends(ctx)) }
            ListItem(modifier = Modifier.clickable { sends = !sends; ComposePrefs.setSends(ctx, sends) }.testTag("compose-sends"),
                headlineContent = { Text(stringResource(R.string.compose_sends)) },
                supportingContent = { Text(stringResource(R.string.compose_sends_sub)) },
                trailingContent = { androidx.compose.material3.Switch(sends, { sends = it; ComposePrefs.setSends(ctx, it) }) })
            SectionTitle(stringResource(R.string.settings_updates))
            var updates by remember { mutableStateOf(UpdateCheck.enabled(ctx)) }
            ListItem(modifier = Modifier.clickable { updates = !updates; UpdateCheck.setEnabled(ctx, updates) }.testTag("updates"),
                headlineContent = { Text(stringResource(R.string.update_check)) },
                supportingContent = { Text(stringResource(R.string.update_check_sub)) },
                trailingContent = { androidx.compose.material3.Switch(updates, { updates = it; UpdateCheck.setEnabled(ctx, it) }) })
            // проверить сразу, не дожидаясь ежедневной проверки; нашлась версия — то же окно, что с плашки
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            var checking by remember { mutableStateOf(false) }
            var checked by remember { mutableStateOf<UpdateCheck.Manual?>(null) }
            var found by remember { mutableStateOf<dev.agdroid.core.Updates.Release?>(null) }
            ListItem(modifier = Modifier.clickable(enabled = !checking) {
                    checking = true; checked = null
                    scope.launch { val r = UpdateCheck.checkNow(ctx); checking = false; checked = r; found = (r as? UpdateCheck.Manual.Newer)?.release }
                }.testTag("update-now"),
                headlineContent = { Text(stringResource(R.string.update_now)) },
                supportingContent = {
                    when (val r = checked) {
                        null -> if (checking) Text(stringResource(R.string.update_checking)) else null
                        UpdateCheck.Manual.Latest -> Text(stringResource(R.string.update_latest, dev.agdroid.BuildConfig.VERSION_NAME))
                        UpdateCheck.Manual.Failed -> Text(stringResource(R.string.update_unreachable), color = MaterialTheme.colorScheme.error)
                        is UpdateCheck.Manual.Newer -> Text(stringResource(R.string.update_available, r.release.version))
                    }
                },
                trailingContent = { if (checking) androidx.compose.material3.CircularProgressIndicator(Modifier.size(24.dp)) })
            found?.let { r ->
                UpdateDialog(r, onLater = { found = null; UpdateCheck.later(ctx) }, onSkip = { found = null; UpdateCheck.skip(ctx) }, onClose = { found = null })
            }
            SectionTitle(stringResource(R.string.about))
            val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty() }
            ListItem(headlineContent = { Text("${stringResource(R.string.app_name)} $version") },
                supportingContent = { Text(stringResource(R.string.about_unofficial)) })
            ListItem(modifier = Modifier.clickable { changelog = true }.testTag("about-changelog"),
                headlineContent = { Text(stringResource(R.string.about_changelog)) })
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            ListItem(modifier = Modifier.clickable { uri.openUri(SOURCE_URL) }.testTag("about-source"),
                headlineContent = { Text(stringResource(R.string.about_source)) }, supportingContent = { Text(SOURCE_URL) })
            // iOS SettingsView, About: руководство по телефону и обсуждения agterm
            ListItem(modifier = Modifier.clickable { uri.openUri(PHONE_GUIDE_URL) }.testTag("about-guide"),
                headlineContent = { Text(stringResource(R.string.about_phone_guide)) }, supportingContent = { Text(PHONE_GUIDE_URL) })
            ListItem(modifier = Modifier.clickable { uri.openUri(DISCUSSIONS_URL) }.testTag("about-discussions"),
                headlineContent = { Text(stringResource(R.string.about_discussions)) }, supportingContent = { Text(DISCUSSIONS_URL) })
            ListItem(modifier = Modifier.clickable { licenses = true }.testTag("about-licenses"),
                headlineContent = { Text(stringResource(R.string.about_licenses)) })
        }
    }
}

const val SOURCE_URL = "https://github.com/airobot/agdroid"
const val PHONE_GUIDE_URL = "https://agterm.com/docs#phone"
const val DISCUSSIONS_URL = "https://github.com/umputun/agterm/discussions"

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, top = 20.dp, bottom = 4.dp))
}

@Composable
private fun Choice(text: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick).testTag(tag),
        headlineContent = { Text(text) },
        leadingContent = { RadioButton(selected, onClick) },
    )
}
