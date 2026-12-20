package dev.agdroid.ui

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.LaunchedEffect
import com.termux.terminal.TerminalColors
import androidx.compose.foundation.isSystemInDarkTheme
import dev.agdroid.core.UiText
import dev.agdroid.R
import dev.agdroid.core.TerminalFontSize
import androidx.compose.ui.res.stringResource
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardReturn
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import dev.agdroid.ssh.PaneController

/** Подпись фазы для шапки терминала; null — всё хорошо, ничего не показываем. */
fun phaseLabel(p: PaneController.Phase): UiText? = when (p) {
    PaneController.Phase.Opening -> UiText.of(R.string.phase_opening)
    PaneController.Phase.Live -> null
    PaneController.Phase.TakenBack -> UiText.of(R.string.phase_taken_back)
    is PaneController.Phase.Reconnecting -> UiText.of(R.string.phase_reconnecting, p.reason)
    is PaneController.Phase.Gone -> p.reason
    is PaneController.Phase.Failed -> UiText.of(R.string.failed_with, p.reason)
}

/** Короткое состояние для подзаголовка шапки. */
fun phaseShort(p: PaneController.Phase): Int = when (p) {
    PaneController.Phase.Opening -> R.string.short_opening
    PaneController.Phase.Live -> R.string.short_live
    PaneController.Phase.TakenBack -> R.string.short_taken
    is PaneController.Phase.Reconnecting -> R.string.short_reconnecting
    is PaneController.Phase.Gone -> R.string.short_gone
    is PaneController.Phase.Failed -> R.string.short_failed
}

/** Шапка, карточка состояния и полоса клавиш без самого терминала: проверяется UI-тестами. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalChrome(
    title: String,
    phase: PaneController.Phase,
    ctrl: Boolean,
    onTakeBack: () -> Unit,
    onKey: (TerminalKey) -> Unit,
    onCtrl: () -> Unit,
    onCompose: (text: String, send: Boolean) -> Unit = { _, _ -> },
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    onPaste: () -> Unit = {},
    onKeyboard: () -> Unit = {},
    overlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {},
    header: @Composable () -> Unit = {},
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    terminal: @Composable (Modifier) -> Unit,
) {
    var composing by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(dev.agdroid.core.TextSymbols.plain(title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(subtitle, stringResource(phaseShort(phase))).joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { onBack?.let { IconButton(onClick = it) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } } },
                actions = actions,
            )
        },
    ) { inner ->
        Column(Modifier.padding(inner).consumeWindowInsets(inner).imePadding().fillMaxSize()) {
            header() // переключатель половин разделённой сессии
            val label = phaseLabel(phase)?.get(LocalContext.current)
            if (label != null && phase != PaneController.Phase.Opening) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).testTag("phase"))
                        if (phase == PaneController.Phase.TakenBack || phase is PaneController.Phase.Failed) {
                            Button(onClick = onTakeBack) { Text(stringResource(R.string.take_back)) }
                        }
                    }
                }
            }
            if (phase == PaneController.Phase.Opening || phase is PaneController.Phase.Reconnecting) {
                LinearProgressIndicator(Modifier.fillMaxWidth().testTag("phase-progress"))
            }
            // пока ведёт мак — терминал притушен: смотреть можно, печатать нельзя
            val dim = phase != PaneController.Phase.Live
            Box(Modifier.weight(1f).fillMaxWidth()) {
                terminal(Modifier.fillMaxSize().background(terminalBackground()).alpha(if (dim) 0.55f else 1f))
                overlay() // страницы панели поверх терминала
            }
            KeyBar(ctrl, onKey, onCtrl, onPaste = onPaste, onCompose = { composing = true }, onKeyboard = onKeyboard)
        }
    }
    if (composing) ComposeDialog(onDismiss = { composing = false }, onDone = { text, send -> composing = false; onCompose(text, send) })
}

/**
 * Две строки клавиш, которых нет на экранной клавиатуре, как в iOS-приложении, но тональными кнопками Material:
 * Esc, Tab, ⇧Tab, ^C, Ctrl, ↑, вставить / клавиатура, текст, широкий Enter, ← ↓ →: стрелки «Т», как на клавиатуре.
 */
@Composable
private fun KeyBar(ctrl: Boolean, onKey: (TerminalKey) -> Unit, onCtrl: () -> Unit, onPaste: () -> Unit, onCompose: () -> Unit, onKeyboard: () -> Unit) {
    // сетка 7 колонок: стрелки перевёрнутой «Т», как на клавиатуре ноутбука — ↑ ровно над ↓, ← и → по бокам от ↓
    BoxWithConstraints(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(6.dp).testTag("keybar")) {
        val gap = 6.dp
        val cell = (maxWidth - gap * 6) / 7
        val one = Modifier.width(cell)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                KeyCap("Esc", one) { onKey(TerminalKey.ESC) }
                KeyCap("Tab", one) { onKey(TerminalKey.TAB) }
                KeyCap("⇧Tab", one) { onKey(TerminalKey.SHIFT_TAB) }
                KeyCap("^C", one) { onKey(TerminalKey.CTRL_C) }
                KeyCap("Ctrl", one, selected = ctrl, onClick = onCtrl)
                KeyCap(null, one, icon = Icons.Outlined.ArrowUpward, description = stringResource(R.string.key_up), repeat = true) { onKey(TerminalKey.UP) }
                KeyCap(null, one, icon = Icons.Outlined.ContentPaste, description = stringResource(R.string.key_paste), onClick = onPaste)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                KeyCap(null, one, icon = Icons.Outlined.Keyboard, description = stringResource(R.string.key_keyboard), onClick = onKeyboard)
                KeyCap(null, one, icon = Icons.Outlined.EditNote, description = stringResource(R.string.key_compose), onClick = onCompose)
                // Enter на две колонки вместе с промежутком: следующие клавиши остаются в сетке
                KeyCap(null, Modifier.width(cell * 2 + gap), icon = Icons.AutoMirrored.Outlined.KeyboardReturn, description = stringResource(R.string.key_enter)) { onKey(TerminalKey.ENTER) }
                KeyCap(null, one, icon = Icons.AutoMirrored.Outlined.ArrowBack, description = stringResource(R.string.key_left), repeat = true) { onKey(TerminalKey.LEFT) }
                KeyCap(null, one, icon = Icons.Outlined.ArrowDownward, description = stringResource(R.string.key_down), repeat = true) { onKey(TerminalKey.DOWN) }
                KeyCap(null, one, icon = Icons.AutoMirrored.Outlined.ArrowForward, description = stringResource(R.string.key_right), repeat = true) { onKey(TerminalKey.RIGHT) }
            }
        }
    }
}

/** Клавиша-плашка; [repeat] — повтор при удержании: сразу, через 400 мс — каждые 70 мс. */
@Composable
private fun KeyCap(
    label: String?,
    modifier: Modifier,
    icon: ImageVector? = null,
    description: String? = null,
    selected: Boolean = false,
    repeat: Boolean = false,
    onClick: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val press = if (repeat) Modifier.pointerInput(Unit) {
        detectTapGestures(onPress = {
            val job = scope.launch { onClick(); delay(400); while (true) { onClick(); delay(70) } }
            tryAwaitRelease()
            job.cancel()
        })
    } else Modifier.clickable(onClick = onClick)
    Surface(
        modifier = modifier.height(44.dp).clip(RoundedCornerShape(10.dp)).then(press)
            .semantics { role = Role.Button; if (description != null) contentDescription = description; this.selected = selected },
        color = if (selected) colors.primary else colors.secondaryContainer,
        contentColor = if (selected) colors.onPrimary else colors.onSecondaryContainer,
        shape = RoundedCornerShape(10.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, null, Modifier.size(22.dp))
            else Text(label.orEmpty(), fontFamily = FontFamily.Monospace, fontSize = 15.sp, maxLines = 1)
        }
    }
}

/** Окно ввода для диктовки и длинного текста: проверить перед отправкой, вставить без Enter или отправить. */
@Composable
private fun ComposeDialog(onDismiss: () -> Unit, onDone: (String, Boolean) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        // как ComposeSheet в iOS: Cancel всегда под рукой, а набранное не теряется от случайного тапа мимо окна
        properties = DialogProperties(dismissOnClickOutside = text.isEmpty()),
        title = { Text(stringResource(R.string.compose_title)) },
        text = {
            OutlinedTextField(text, { text = it }, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth().testTag("compose-field"),
                placeholder = { Text(stringResource(R.string.compose_hint)) })
        },
        confirmButton = { TextButton(enabled = text.isNotEmpty(), onClick = { onDone(text, true) }) { Text(stringResource(R.string.btn_send)) } },
        // Material 3: отменяющее действие — текстовая кнопка слева от подтверждающих
        dismissButton = {
            Row {
                TextButton(onClick = onDismiss, Modifier.testTag("compose-cancel")) { Text(stringResource(R.string.cancel)) }
                TextButton(enabled = text.isNotEmpty(), onClick = { onDone(text, false) }) { Text(stringResource(R.string.compose_insert)) }
            }
        },
    )
}

enum class TerminalKey(val label: String, val keyCode: Int = 0, val bytes: String? = null, val repeats: Boolean = false) {
    ESC("Esc", bytes = "\u001b"),
    TAB("Tab", bytes = "\t"),
    CTRL("Ctrl"),
    UP("↑", KeyEvent.KEYCODE_DPAD_UP, repeats = true),
    DOWN("↓", KeyEvent.KEYCODE_DPAD_DOWN, repeats = true),
    LEFT("←", KeyEvent.KEYCODE_DPAD_LEFT, repeats = true),
    RIGHT("→", KeyEvent.KEYCODE_DPAD_RIGHT, repeats = true),
    CTRL_C("^C", bytes = "\u0003"),
    SHIFT_TAB("⇧Tab", bytes = "\u001b[Z"),
    ENTER("⏎", bytes = "\r"),
}

/** Экран терминала одной сессии: эмулятор Termux поверх [PaneController]. */
@Composable
fun TerminalScreen(title: String, controller: PaneController, subtitle: String? = null, onBack: (() -> Unit)? = null, stream: dev.agdroid.ssh.PresentStream? = null,
                   header: @Composable () -> Unit = {}, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {}) {
    val context = LocalContext.current
    val phase by controller.state.collectAsState()
    var ctrl by remember { mutableStateOf(false) }
    val holder = remember { arrayOfNulls<TerminalView>(1) }
    val session = remember(controller) {
        TerminalSession(controller, 5000, SessionClient(context) { holder[0] }).also { s ->
            s.setRoleListener { controller.onRoleReport(it) }
        }
    }
    DisposableEffect(controller) { onDispose { controller.close() } }
    // масштаб пальцами меняет сетку, а значит размер панели на маке: только пока телефон ведёт панель и вопроса нет (как iOS)
    val askShown = stream?.ask?.collectAsState()?.value != null
    val zoomable = androidx.compose.runtime.rememberUpdatedState(phase == PaneController.Phase.Live && !askShown)
    // поток событий сессии: мак узнаёт, что панель ведёт телефон, и шлёт сюда вопросы и страницы
    if (stream != null) {
        DisposableEffect(stream) { stream.start(); onDispose { stream.close() } }
        LaunchedEffect(stream, phase) { stream.setLeading(phase == PaneController.Phase.Live) }
        AskDialog(stream)
    }
    // палитра терминала по теме: общая схема Termux, затем сброс цветов эмулятора и перерисовка
    val mode = resolveTheme(Appearance.theme.value, isSystemInDarkTheme())
    LaunchedEffect(mode) {
        // палитра всегда телефонная, а программы подбирают цвета под тёмный фон мака: блеклый текст поднимаем до 7:1
        com.termux.view.TerminalRenderer.sReadable = true
        TerminalColors.COLOR_SCHEME.updateWith(terminalColors(mode))
        session.emulator?.mColors?.reset()
        holder[0]?.onScreenUpdated()
    }

    // страница поверх терминала: клавиатура не должна печатать в скрытую под ней строку
    val covered = stream?.pages?.shown?.collectAsState()?.value?.isNotEmpty() == true
    LaunchedEffect(covered) {
        val view = holder[0] ?: return@LaunchedEffect
        if (covered && view.hasFocus()) {
            context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
            view.clearFocus()
        }
    }

    TerminalChrome(
        title = title, phase = phase, ctrl = ctrl, subtitle = subtitle, onBack = onBack,
        overlay = { if (stream != null) PaneOverlay(stream.pages) },
        header = header,
        actions = actions,
        onTakeBack = { controller.takeBack() },
        onPaste = { SessionClient(context) { holder[0] }.onPasteTextFromClipboard(session) },
        onKeyboard = {
            val view = holder[0] ?: return@TerminalChrome
            val imm = context.getSystemService(InputMethodManager::class.java)
            val shown = androidx.core.view.ViewCompat.getRootWindowInsets(view)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
            if (shown) imm.hideSoftInputFromWindow(view.windowToken, 0) else { view.requestFocus(); imm.showSoftInput(view, 0) }
        },
        onCtrl = { ctrl = !ctrl },
        onCompose = { text, send ->
            session.emulator?.paste(text) // с bracketed paste, если программа его включила
            if (send) session.write("\r".toByteArray(), 0, 1)
        },
        onKey = { key ->
            val view = holder[0]
            when {
                key.bytes != null -> session.write(key.bytes.toByteArray(), 0, key.bytes.length)
                view != null -> view.handleKeyCode(key.keyCode, 0)
            }
        },
    ) { modifier ->
        AndroidView(
            modifier = modifier.testTag("terminal"),
            factory = { ctx ->
                TerminalView(ctx, null).apply {
                    holder[0] = this
                    setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, storedFontSize(ctx), ctx.resources.displayMetrics).toInt())
                    // Nerd Font: значки приглашений (git, папки) вместо квадратов
                    setTypeface(Typeface.createFromAsset(ctx.assets, "fonts/JetBrainsMonoNerdFontMono-Regular.ttf"))
                    setTerminalViewClient(ViewClient(this, readCtrl = { ctrl.also { if (it) ctrl = false } }, zoomable = { zoomable.value }))
                    isFocusable = true
                    isFocusableInTouchMode = true
                    attachSession(session)
                    requestFocus()
                }
            },
        )
    }
}

private class SessionClient(private val context: Context, private val view: () -> TerminalView?) : TerminalSessionClient {
    override fun onTextChanged(changedSession: TerminalSession) { view()?.onScreenUpdated() }
    override fun onTitleChanged(changedSession: TerminalSession) {}
    override fun onSessionFinished(finishedSession: TerminalSession) { view()?.onScreenUpdated() }
    override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("terminal", text))
    }
    override fun onPasteTextFromClipboard(session: TerminalSession) {
        val text = context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: return
        session.emulator?.paste(text)
    }
    override fun onBell(session: TerminalSession) {}
    override fun onColorsChanged(session: TerminalSession) {}
    override fun onTerminalCursorStateChange(state: Boolean) {}
    override fun getTerminalCursorStyle(): Int? = null
    override fun logError(tag: String, message: String) { android.util.Log.e(tag, message) }
    override fun logWarn(tag: String, message: String) { android.util.Log.w(tag, message) }
    override fun logInfo(tag: String, message: String) {}
    override fun logDebug(tag: String, message: String) {}
    override fun logVerbose(tag: String, message: String) {}
    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) { android.util.Log.e(tag, message, e) }
    override fun logStackTrace(tag: String, e: Exception) { android.util.Log.e(tag, "", e) }
}

private const val FONT_PREFS = "settings"
private const val FONT_KEY = "terminalFontSize"

/** Сохранённый размер шрифта терминала в sp. */
fun storedFontSize(c: Context): Float =
    c.getSharedPreferences(FONT_PREFS, Context.MODE_PRIVATE).getFloat(FONT_KEY, TerminalFontSize.STANDARD).let(TerminalFontSize::clamped)

/** Размер из настроек: тот же, что меняет щипок; открытый терминал берёт его при следующем открытии. */
fun saveFontSize(c: Context, sp: Float) =
    c.getSharedPreferences(FONT_PREFS, Context.MODE_PRIVATE).edit().putFloat(FONT_KEY, TerminalFontSize.clamped(sp)).apply()

private class ViewClient(private val view: TerminalView, private val readCtrl: () -> Boolean, private val zoomable: () -> Boolean) : TerminalViewClient {
    private var sp = storedFontSize(view.context)
    /** Накопленный масштаб жеста: шаг — целый пункт, как в iOS. */
    override fun onScale(scale: Float): Float {
        if (!zoomable()) return 1f
        val next = TerminalFontSize.clamped(sp * scale)
        if (next == sp) return scale
        sp = next
        view.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, view.resources.displayMetrics).toInt())
        view.context.getSharedPreferences(FONT_PREFS, Context.MODE_PRIVATE).edit().putFloat(FONT_KEY, sp).apply()
        return 1f
    }
    override fun onSingleTapUp(e: MotionEvent) {
        view.requestFocus()
        view.context.getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }
    override fun onOpenLink(url: String) {
        val open = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
        try {
            view.context.startActivity(open)
        } catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(view.context, R.string.link_no_app, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    override fun shouldBackButtonBeMappedToEscape() = false
    override fun shouldEnforceCharBasedInput() = true
    override fun keyboardWords() = true
    override fun shouldUseCtrlSpaceWorkaround() = false
    override fun isTerminalViewSelected() = true
    override fun copyModeChanged(copyMode: Boolean) {}
    override fun onKeyDown(keyCode: Int, e: KeyEvent, session: TerminalSession) = false
    override fun onKeyUp(keyCode: Int, e: KeyEvent) = false
    override fun onLongPress(event: MotionEvent) = false
    override fun readControlKey() = readCtrl()
    override fun readAltKey() = false
    override fun readShiftKey() = false
    override fun readFnKey() = false
    override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession) = false
    override fun onEmulatorSet() {}
    override fun logError(tag: String, message: String) { android.util.Log.e(tag, message) }
    override fun logWarn(tag: String, message: String) {}
    override fun logInfo(tag: String, message: String) {}
    override fun logDebug(tag: String, message: String) {}
    override fun logVerbose(tag: String, message: String) {}
    override fun logStackTraceWithMessage(tag: String, message: String, e: Exception) { android.util.Log.e(tag, message, e) }
    override fun logStackTrace(tag: String, e: Exception) { android.util.Log.e(tag, "", e) }
}

/** Фон под терминалом (виден, пока эмулятор не нарисовался): как фон палитры терминала. */
@Composable
fun terminalBackground(): Color = when (resolveTheme(Appearance.theme.value, isSystemInDarkTheme())) {
    ThemeMode.LIGHT -> Color.White
    ThemeMode.BLACK -> Color.Black
    else -> Color(0xFF1C1C1E)
}
