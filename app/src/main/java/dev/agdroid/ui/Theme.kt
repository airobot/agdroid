package dev.agdroid.ui

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import java.util.Properties

/** Тема приложения: как в системе, светлая, тёмная или чёрная (чистый чёрный для OLED). */
enum class ThemeMode { SYSTEM, LIGHT, DARK, BLACK }

/** Настройки внешнего вида; тема — наблюдаемое состояние, экран перерисовывается сразу. */
object Appearance {
    private const val PREFS = "settings"
    val theme = mutableStateOf(ThemeMode.SYSTEM)
    /** Не гасить экран, пока приложение на переднем плане (iOS `KeepAwake`, #1268); по умолчанию выключено. */
    val keepAwake = mutableStateOf(false)

    fun load(c: Context) {
        val prefs = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        theme.value = runCatching { ThemeMode.valueOf(prefs.getString("theme", null)!!) }.getOrDefault(ThemeMode.SYSTEM)
        keepAwake.value = prefs.getBoolean("keepScreenAwake", false)
    }

    fun setKeepAwake(c: Context, on: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("keepScreenAwake", on).apply()
        keepAwake.value = on
    }

    fun setTheme(c: Context, mode: ThemeMode) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("theme", mode.name).apply()
        theme.value = mode
    }
}

/** Нейтральные палитры без синего: серые, как системные цвета iOS; акцент — почти чёрный или почти белый. */
object Palettes {
    val light: ColorScheme = lightColorScheme(
        primary = Color(0xFF1C1C1E), onPrimary = Color.White,
        primaryContainer = Color(0xFFE5E5EA), onPrimaryContainer = Color(0xFF1C1C1E),
        secondary = Color(0xFF636366), onSecondary = Color.White,
        secondaryContainer = Color(0xFFE5E5EA), onSecondaryContainer = Color(0xFF1C1C1E),
        tertiary = Color(0xFFB25E00), onTertiary = Color.White,
        tertiaryContainer = Color(0xFFFFE8CC), onTertiaryContainer = Color(0xFF3D2000),
        background = Color(0xFFF2F2F7), onBackground = Color(0xFF1C1C1E),
        surface = Color(0xFFF2F2F7), onSurface = Color(0xFF1C1C1E),
        surfaceVariant = Color(0xFFE5E5EA), onSurfaceVariant = Color(0xFF6C6C70),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF7F7FA), surfaceContainer = Color(0xFFEFEFF4),
        surfaceContainerHigh = Color(0xFFE9E9EE), surfaceContainerHighest = Color(0xFFE2E2E7),
        outline = Color(0xFFC7C7CC), outlineVariant = Color(0xFFD1D1D6),
    )
    val dark: ColorScheme = darkColorScheme(
        primary = Color(0xFFF2F2F7), onPrimary = Color(0xFF1C1C1E),
        primaryContainer = Color(0xFF3A3A3C), onPrimaryContainer = Color(0xFFF2F2F7),
        secondary = Color(0xFFAEAEB2), onSecondary = Color(0xFF1C1C1E),
        secondaryContainer = Color(0xFF3A3A3C), onSecondaryContainer = Color(0xFFF2F2F7),
        tertiary = Color(0xFFFFB45C), onTertiary = Color(0xFF3D2000),
        tertiaryContainer = Color(0xFF4A3015), onTertiaryContainer = Color(0xFFFFE8CC),
        background = Color(0xFF1C1C1E), onBackground = Color(0xFFF2F2F7),
        surface = Color(0xFF1C1C1E), onSurface = Color(0xFFF2F2F7),
        surfaceVariant = Color(0xFF2C2C2E), onSurfaceVariant = Color(0xFF98989F),
        surfaceContainerLowest = Color(0xFF121214), surfaceContainerLow = Color(0xFF1F1F21), surfaceContainer = Color(0xFF242426),
        surfaceContainerHigh = Color(0xFF2C2C2E), surfaceContainerHighest = Color(0xFF363638),
        outline = Color(0xFF545458), outlineVariant = Color(0xFF3A3A3C),
    )
    val black: ColorScheme = dark.copy(
        background = Color.Black, surface = Color.Black,
        surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF0A0A0A), surfaceContainer = Color(0xFF0E0E0F),
        surfaceContainerHigh = Color(0xFF161617), surfaceContainerHighest = Color(0xFF1E1E20),
        secondaryContainer = Color(0xFF242426), primaryContainer = Color(0xFF242426), surfaceVariant = Color(0xFF161617),
    )
}

/** Какая палитра действует: SYSTEM — светлая или тёмная по системе. */
fun resolveTheme(mode: ThemeMode, systemDark: Boolean): ThemeMode = when (mode) {
    ThemeMode.SYSTEM -> if (systemDark) ThemeMode.DARK else ThemeMode.LIGHT
    else -> mode
}

/** Цвета терминала под тему: фон, текст, курсор (как `background`/`foreground`/`cursor` в termux.properties). */
/** Палитра телефона по теме, поверх неё — то, что задал мак ([look]); поле, что не разобралось, остаётся телефонным. */
fun terminalColors(mode: ThemeMode, look: dev.agdroid.core.HostLook?): Properties = terminalColors(mode).apply {
    if (look == null) return@apply
    fun hex(v: String?) = v?.takeIf { hostColor(it) != null }
    hex(look.foreground)?.let { put("foreground", it) }
    hex(look.background)?.let { put("background", it) }
    hex(look.cursor)?.let { put("cursor", it) }
    look.palette.take(16).forEachIndexed { i, c -> hex(c)?.let { put("color$i", it) } }
}

fun terminalColors(mode: ThemeMode): Properties = Properties().apply {
    when (mode) {
        // белый и ярко-белый ANSI на белом фоне пропали бы — делаем их серыми
        ThemeMode.LIGHT -> { put("background", "#ffffff"); put("foreground", "#1c1c1e"); put("cursor", "#1c1c1e"); put("color7", "#8e8e93"); put("color15", "#3a3a3c") }
        ThemeMode.BLACK -> { put("background", "#000000"); put("foreground", "#f2f2f7"); put("cursor", "#f2f2f7") }
        else -> { put("background", "#1c1c1e"); put("foreground", "#f2f2f7"); put("cursor", "#f2f2f7") }
    }
}

@Composable
fun AgTheme(content: @Composable () -> Unit) {
    val mode = resolveTheme(Appearance.theme.value, isSystemInDarkTheme())
    val scheme = when (mode) {
        ThemeMode.LIGHT -> Palettes.light
        ThemeMode.BLACK -> Palettes.black
        else -> Palettes.dark
    }
    // значки строки состояния и навигации: тёмные на светлой теме, светлые на тёмной
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        (view.context as? Activity)?.window?.let { w ->
            WindowCompat.getInsetsController(w, view).apply {
                isAppearanceLightStatusBars = mode == ThemeMode.LIGHT
                isAppearanceLightNavigationBars = mode == ThemeMode.LIGHT
            }
        }
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

/** Цвета статусов — как на маке и в iOS: ждёт — оранжевый, готово — зелёный, идёт — серо-сиреневый. */
object StatusColors {
    val blocked = Color(0xFFFF9500)
    val completed = Color(0xFF34C759)
    val active = Color(0xFFA6A3BA)
    val ended = Color.Gray
}

/** Цвет метки статуса агента (iOS StatusMark.swift `color`): свой цвет мака, иначе по состоянию. */
fun statusColor(s: dev.agdroid.core.CatalogStatus): Color = tintColor(s.color) ?: when (s.state) {
    "blocked" -> StatusColors.blocked
    "completed" -> StatusColors.completed
    "active" -> StatusColors.active
    else -> Color.Transparent
}

/** Оттенок agterm (`red`…`mint` или `#rrggbb`) в цвет; null — нет оттенка. */
fun tintColor(tint: String?): Color? {
    // розовый не системный: системный почти не отличить от красного на строке (agterm TintColor.pinkHex, 4605ae4e)
    if (tint.isNullOrBlank()) return null
    if (tint.length == 7 && tint[0] == '#') return tint.drop(1).toLongOrNull(16)?.let { Color(0xFF000000 or it) }
    return when (tint) {
        "red" -> Color(0xFFFF3B30); "orange" -> Color(0xFFFF9500); "yellow" -> Color(0xFFFFCC00)
        "green" -> Color(0xFF34C759); "blue" -> Color(0xFF007AFF); "purple" -> Color(0xFFAF52DE)
        "gray" -> Color(0xFF8E8E93); "teal" -> Color(0xFF30B0C7); "pink" -> Color(0xFFF050B0)
        "brown" -> Color(0xFFA2845E); "indigo" -> Color(0xFF5856D6); "mint" -> Color(0xFF00C7BE)
        else -> null
    }
}
