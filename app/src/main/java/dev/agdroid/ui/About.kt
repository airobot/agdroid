package dev.agdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agdroid.R

/** Сторонний код в приложении: что, под какой лицензией и где её текст (assets). */
data class License(val name: String, val license: String, val url: String, val asset: String)

val LICENSES = listOf(
    License("agterm render.js, page.css", "MIT, © 2026 Umputun", "https://github.com/umputun/agterm", "markdown/agterm-render.LICENSE"),
    License("Termux terminal-emulator, terminal-view (modified)", "Apache License 2.0", "https://github.com/termux/termux-app", "licenses/apache-2.0.txt"),
    License("ConnectBot sshlib", "Apache License 2.0", "https://github.com/connectbot/sshlib", "licenses/apache-2.0.txt"),
    License("ZXing core", "Apache License 2.0", "https://github.com/zxing/zxing", "licenses/apache-2.0.txt"),
    License("Tink", "Apache License 2.0", "https://github.com/tink-crypto/tink-java", "licenses/apache-2.0.txt"),
    License("Kotlin, kotlinx.coroutines, kotlinx.serialization", "Apache License 2.0", "https://github.com/Kotlin", "licenses/apache-2.0.txt"),
    License("AndroidX, CameraX, Jetpack Compose, Material icons", "Apache License 2.0", "https://developer.android.com/jetpack", "licenses/apache-2.0.txt"),
    License("highlight.js 11.11.1", "BSD 3-Clause", "https://github.com/highlightjs/highlight.js", "markdown/highlight-11.11.1.LICENSE"),
    License("markdown-it 14.1.0", "MIT", "https://github.com/markdown-it/markdown-it", "markdown/markdown-it-14.1.0.LICENSE"),
    License("JetBrains Mono", "SIL Open Font License 1.1", "https://github.com/JetBrains/JetBrainsMono", "fonts/OFL.txt"),
    License("Nerd Fonts glyphs", "OFL 1.1 / MIT and others", "https://github.com/ryanoasis/nerd-fonts", "licenses/nerd-fonts.txt"),
)

/** Список лицензий; выбранная открывается текстом целиком. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LicensesScreen(selected: License?, onSelect: (License?) -> Unit, onBack: () -> Unit) {
    BackHandler { if (selected != null) onSelect(null) else onBack() }
    val ctx = LocalContext.current
    Scaffold(modifier = Modifier.readableScreen(MaterialTheme.colorScheme.background), topBar = {
        TopAppBar(title = { Text(selected?.name ?: stringResource(R.string.about_licenses), maxLines = 1) },
            navigationIcon = {
                IconButton(onClick = { if (selected != null) onSelect(null) else onBack() }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                }
            })
    }) { inner ->
        if (selected == null) Column(Modifier.padding(inner).fillMaxSize().readable().verticalScroll(rememberScrollState())) {
            LICENSES.forEach { l ->
                ListItem(modifier = Modifier.clickable { onSelect(l) }.testTag("license:${l.name}"),
                    headlineContent = { Text(l.name) }, supportingContent = { Text("${l.license} · ${l.url}") })
            }
        } else {
            val text = remember(selected) { runCatching { ctx.assets.open(selected.asset).bufferedReader().readText() }.getOrDefault(selected.url) }
            Text(text, Modifier.padding(inner).fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())
                .padding(16.dp).testTag("license-text"), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        }
    }
}

/** История изменений: вышедшие версии из CHANGELOG, вложенного в приложение при сборке, на языке приложения. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangelogScreen(onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val language = ctx.resources.configuration.locales[0].language
    val versions = remember(language) {
        val file = if (language == "ru") "changelog/CHANGELOG.ru.md" else "changelog/CHANGELOG.md"
        runCatching { ctx.assets.open(file).bufferedReader().readText() }.map { dev.agdroid.core.Updates.history(it) }.getOrDefault(emptyList())
    }
    val installed = dev.agdroid.BuildConfig.VERSION_NAME.substringBefore('-')
    Scaffold(modifier = Modifier.readableScreen(MaterialTheme.colorScheme.background), topBar = {
        TopAppBar(title = { Text(stringResource(R.string.about_changelog)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } })
    }) { inner ->
        Column(Modifier.padding(inner).fillMaxSize().readable().verticalScroll(rememberScrollState()).padding(16.dp).testTag("changelog"),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (versions.isEmpty()) Text(stringResource(R.string.update_no_notes))
            versions.forEachIndexed { i, v ->
                val title = buildString {
                    append(v.version)
                    if (v.date.isNotEmpty()) append(" · ").append(v.date)
                    if (v.version == installed) append(" · ").append(ctx.getString(R.string.changelog_installed))
                }
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = if (i == 0) 0.dp else 24.dp))
                Notes(remember(v) { dev.agdroid.core.Updates.notes(v.notes) })
            }
        }
    }
}
