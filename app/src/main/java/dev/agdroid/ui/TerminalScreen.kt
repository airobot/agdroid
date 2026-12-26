package dev.agdroid.ui

import androidx.compose.foundation.layout.windowInsetsPadding

import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.asPaddingValues

import androidx.compose.foundation.layout.WindowInsets

import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced

import androidx.compose.ui.layout.positionInRoot

import androidx.compose.ui.layout.boundsInRoot

import androidx.compose.ui.layout.onGloballyPositioned

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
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
    PaneController.Phase.SizeUnread -> UiText.of(R.string.size_unread)
}

/** Короткое состояние для подзаголовка шапки. */
fun phaseShort(p: PaneController.Phase): Int = when (p) {
    PaneController.Phase.Opening -> R.string.short_opening
    PaneController.Phase.Live -> R.string.short_live
    PaneController.Phase.TakenBack -> R.string.short_taken
    is PaneController.Phase.Reconnecting -> R.string.short_reconnecting
    is PaneController.Phase.Gone -> R.string.short_gone
    is PaneController.Phase.Failed -> R.string.short_failed
    PaneController.Phase.SizeUnread -> R.string.short_size_unread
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
    onRetrySize: () -> Unit = {},
    onPhoneSize: () -> Unit = {},
    onCtrl: () -> Unit,
    onCompose: (text: String, send: Boolean) -> dev.agdroid.core.PasteOutcome = { _, _ -> dev.agdroid.core.PasteOutcome.SENT },
    subtitle: String? = null,
    /** Показанная половина, пока строка половин спрятана: «Левая ◆» перед хостом (iOS `PaneView.subtitle`). */
    side: String? = null,
    /** Статус агента для подзаголовка, пока панель на связи (iOS `PaneView.subtitle`); null — показать состояние связи. */
    agentStatus: Int? = null,
    onBack: (() -> Unit)? = null,
    onPaste: () -> Unit = {},
    onKeyboard: () -> Unit = {},
    overlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {},
    header: @Composable () -> Unit = {},
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    compose: ComposeState = remember { ComposeState() },
    composeSends: Boolean = true,
    composeColors: ComposeColors = ComposeColors(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.onSurface),
    presenceOk: Boolean = true,
    sessionReady: Boolean = true,
    inputGeneration: Long = 0L,
    readInputGeneration: () -> Long = { inputGeneration },
    onRepeatKey: (TerminalKey, Long) -> Unit = { key, _ -> onKey(key) },
    onDismissPendingCompose: () -> Unit = {},
    sending: Boolean = false,
    composeManaged: Boolean = false,
    pasteRefused: Boolean = false,
    onDismissPasteRefused: () -> Unit = {},
    covered: Boolean = false,
    /** Панель на связи, но её история ещё не пришла вся ([ReplayHold.opening]). */
    opening: Boolean = false,
    /** Страница поверх терминала раскрыта на весь экран поверх панелей (прокрутили вниз): размер терминала не меняется. */
    expandOverlay: Boolean = false,
    terminal: @Composable (Modifier) -> Unit,
) {
    val live = phase == PaneController.Phase.Live
    val typable = live && presenceOk && sessionReady && !covered
    val composable = !compose.open && !covered && (phase == PaneController.Phase.Live || phase is PaneController.Phase.Reconnecting)
    LaunchedEffect(compose) { compose.observeDrafts() }
    // страница или вопрос поверх терминала: панель уступает; уже записанный текст сбрасываем, а queued/неотправленный черновик сохраняем
    LaunchedEffect(covered) {
        if (covered) {
            if (compose.sent) compose.finishSent() else compose.open = false
        }
    }
    // для автономных тестов TerminalChrome без TerminalInputController
    LaunchedEffect(composeManaged, compose.sent, sending) {
        if (!composeManaged && compose.sent && !sending) compose.finishSent()
    }
    // системный «Назад» прячет панель, но не стирает набранное; при зависшем writer (queued) выпускает и подавляет поздний Enter
    androidx.activity.compose.BackHandler(compose.open) {
        if (compose.queued) {
            onDismissPendingCompose()
            compose.open = false
        } else if (!compose.sent) {
            compose.open = false
        }
    }
    if (pasteRefused) {
        AlertDialog(
            onDismissRequest = onDismissPasteRefused,
            modifier = Modifier.testTag("paste-refused-dialog"),
            title = { Text(stringResource(R.string.paste_refused_title)) },
            text = { Text(stringResource(R.string.paste_refused_body)) },
            confirmButton = {
                TextButton(onClick = onDismissPasteRefused, modifier = Modifier.testTag("paste-refused-ok")) {
                    Text(stringResource(R.string.ok))
                }
            },
        )
    }
    // место терминала на экране: там лежат страницы панели, пока их не раскрыли поверх панелей
    // место терминала читается при раскладке слоя: запомненный прямоугольник опаздывал (onGloballyPositioned не
    // приходил после отступов окна), и страница первые кадры закрывала весь экран
    var slot by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    var placed by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val slotAt0 = remember { arrayOf<androidx.compose.ui.geometry.Rect?>(null) }
    // место области терминала с полосой клавиш: там поверх HUD лежит панель «Текст»
    var composeSlot by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    var composePlaced by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val composeSlotAt0 = remember { arrayOf<androidx.compose.ui.geometry.Rect?>(null) }
    var panelHeight by remember { mutableStateOf(0) }
    Box(Modifier.fillMaxSize()) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(dev.agdroid.core.TextSymbols.plain(title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // одна строка: длинное имя хоста сокращается посередине, статус остаётся виден (iOS #1340)
                        val state = stringResource(agentStatus?.takeIf { phase == PaneController.Phase.Live } ?: phaseShort(phase))
                        val small = MaterialTheme.typography.labelMedium
                        val dim = MaterialTheme.colorScheme.onSurfaceVariant
                        Row(Modifier.semantics(mergeDescendants = true) {}) {
                            if (side != null) Text("$side · ", style = small, color = dim, maxLines = 1)
                            if (subtitle != null) {
                                Text(subtitle, Modifier.weight(1f, fill = false), style = small, color = dim, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                                Text(" · ", style = small, color = dim, maxLines = 1)
                            }
                            Text(state, style = small, color = dim, maxLines = 1)
                        }
                    }
                },
                // пока открыт «Текст», назад, страницы и команды ждут (iOS PaneView): всё набранное — для этой панели
                navigationIcon = { if (!compose.open) onBack?.let { IconButton(onClick = it) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } } },
                actions = { Waiting(compose.open) { Row(content = actions) } },
            )
        },
    ) { inner ->
        Column(Modifier.padding(inner).consumeWindowInsets(inner).imePadding().fillMaxSize()) {
            Waiting(compose.open) { header() } // переключатель половин разделённой сессии
            val label = phaseLabel(phase)?.get(LocalContext.current)
            if (label != null && phase != PaneController.Phase.Opening) {
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    // iOS PaneView `sizeUnread`: два действия под текстом, главное справа
                    if (phase == PaneController.Phase.SizeUnread) Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
                        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("phase"))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = onPhoneSize, modifier = Modifier.testTag("phone-size")) { Text(stringResource(R.string.open_phone_size)) }
                            TextButton(onClick = onRetrySize, modifier = Modifier.testTag("retry-size")) { Text(stringResource(R.string.retry)) }
                        }
                    } else
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).testTag("phase"))
                        if (phase == PaneController.Phase.TakenBack || phase is PaneController.Phase.Failed) {
                            Button(onClick = onTakeBack) {
                                Text(stringResource(if (phase is PaneController.Phase.Failed) R.string.retry else R.string.take_back))
                            }
                        }
                        // закончившаяся панель не вернётся, и «Текст» к ней уже не отправить: черновик — только скопировать (iOS PaneView `draftCopy`)
                        if (phase is PaneController.Phase.Gone && compose.text.isNotEmpty()) {
                            val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                            var copied by remember(compose.text) { mutableStateOf(false) }
                            TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(compose.text)); copied = true },
                                modifier = Modifier.testTag("copy-draft")) {
                                Text(stringResource(if (copied) R.string.draft_copied else R.string.copy_draft))
                            }
                        }
                    }
                }
            }
            // пока ведёт мак — терминал притушен: смотреть можно, печатать нельзя
            val dim = !live
            var keyBarHeight by remember { mutableStateOf(0) }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(terminalBackground())
                .onPlaced { composeSlot = it; val at = it.boundsInRoot(); if (at != composeSlotAt0[0]) { composeSlotAt0[0] = at; composePlaced++ } }) {
                Column(Modifier.fillMaxSize()) {
                    // сверху панель закрывает первые строки — терминал съезжает на место спрятанных клавиш; снизу — уходит
                    // вверх, чтобы строка ввода осталась над панелью (iOS PaneView/TerminalHost.bottomCover)
                    val shift = when {
                        !compose.open -> 0f
                        compose.atBottom -> -maxOf(0, panelHeight - keyBarHeight).toFloat()
                        else -> keyBarHeight.toFloat()
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer { translationY = shift }) {
                        terminal(Modifier.fillMaxSize().background(terminalBackground()).alpha(if (dim) 0.55f else 1f))
                        Box(Modifier.matchParentSize().onPlaced { slot = it; val at = it.boundsInRoot(); if (at != slotAt0[0]) { slotAt0[0] = at; placed++ } })
                    }
                    // спрятана, а не убрана: без неё терминал вырос бы, и панель на маке поменяла бы размер
                    val off = compose.open
                    Box(Modifier.onSizeChanged { keyBarHeight = it.height }.alpha(if (off) 0f else 1f)
                        .then(if (off) Modifier.clearAndSetSemantics {} else Modifier)) {
                        if (off) KeyBar(ctrl, {}, {}, onPaste = {}, onCompose = {}, onKeyboard = {}, typable = false, composable = false, inputGeneration = inputGeneration)
                        else KeyBar(ctrl, onKey, onCtrl, onPaste = onPaste, onCompose = { compose.refused = false; compose.open = true }, onKeyboard = onKeyboard,
                            draftWaiting = compose.text.isNotEmpty(), typable = typable, composable = composable,
                            inputGeneration = inputGeneration, readInputGeneration = readInputGeneration, onRepeatKey = onRepeatKey)
                    }
                }
                // поверх терминала, а не над ним: исчезнув, полоса сменила бы размер панели, и программа печатала бы всё заново
                if (opening || phase == PaneController.Phase.Opening || phase is PaneController.Phase.Reconnecting) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().testTag("phase-progress"))
                }
            }
        }
    }
    // страницы и HUD — одним слоем: на месте терминала или, раскрытые, во весь экран поверх панелей. Слой не переезжает
    // в дереве (WebView бы пересоздался), меняется только его место
    // без анимации: WebView, меняя размер каждый кадр, не успевает перерисоваться, и сквозь страницу видно панели
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        .layout { m, c ->
            placed // перекладывать слой, когда терминал сдвинулся
            val target = slot?.takeIf { it.isAttached }
            val full = androidx.compose.ui.unit.IntSize(c.maxWidth, c.maxHeight)
            val size = if (expandOverlay || target == null) full else target.size
            val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(if (target == null && !expandOverlay) 0 else size.width, if (target == null && !expandOverlay) 0 else size.height))
            layout(c.maxWidth, c.maxHeight) {
                val at = if (expandOverlay || target == null) androidx.compose.ui.geometry.Offset.Zero
                    else coordinates?.localPositionOf(target, androidx.compose.ui.geometry.Offset.Zero) ?: androidx.compose.ui.geometry.Offset.Zero
                p.place(at.x.toInt(), at.y.toInt())
            }
        }.testTag("pane-overlay-layer")) {
        // WebView в первом кадре закрашивает всё окно: без обрезки экран на миг чернел целиком
        Box(Modifier.fillMaxSize().clipToBounds()) { overlay() }
    }
    // панель «Текст» поверх HUD (чтобы HUD не закрывал черновик) и ниже диалогов/вопросов (iOS PaneView)
    if (compose.open) {
        Box(Modifier.fillMaxSize().layout { m, c ->
            composePlaced
            val target = composeSlot?.takeIf { it.isAttached }
            val size = target?.size ?: androidx.compose.ui.unit.IntSize.Zero
            val p = m.measure(androidx.compose.ui.unit.Constraints.fixed(size.width, size.height))
            layout(c.maxWidth, c.maxHeight) {
                val at = if (target == null) androidx.compose.ui.geometry.Offset.Zero
                    else coordinates?.localPositionOf(target, androidx.compose.ui.geometry.Offset.Zero) ?: androidx.compose.ui.geometry.Offset.Zero
                p.place(at.x.toInt(), at.y.toInt())
            }
        }.testTag("compose-layer")) {
            Box(Modifier.fillMaxSize().clipToBounds()) {
                // касание терминала под панелью не должно ни печатать, ни прокручивать
                Box(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } })
                ComposePanel(
                    compose, colors = composeColors, sends = composeSends,
                    reason = when {
                        compose.queued -> stringResource(R.string.compose_sending_pending)
                        !typable -> stringResource(R.string.compose_paused)
                        compose.refused -> stringResource(R.string.paste_refused_body)
                        compose.deliveryUncertain -> stringResource(R.string.compose_delivery_uncertain)
                        else -> null
                    },
                    enabled = typable && !compose.locked && compose.text.isNotEmpty(),
                    travel = { room -> maxOf(0, room - panelHeight) },
                    modifier = Modifier.align(if (compose.atBottom) Alignment.BottomCenter else Alignment.TopCenter)
                        .padding(8.dp).onSizeChanged { panelHeight = it.height },
                    onDismissPending = onDismissPendingCompose,
                    onSubmit = {
                        val outcome = onCompose(compose.text, composeSends)
                        if (composeManaged) {
                            if (outcome == dev.agdroid.core.PasteOutcome.REFUSED) compose.refused = true
                        } else {
                            when (outcome) {
                                dev.agdroid.core.PasteOutcome.SENT -> {
                                    if (composeSends) compose.markSent()
                                    else { compose.text = ""; compose.open = false }
                                }
                                dev.agdroid.core.PasteOutcome.REFUSED -> compose.refused = true
                                dev.agdroid.core.PasteOutcome.CLOSED -> {}
                            }
                        }
                    },
                )
            }
        }
    }
    }
}

/**
 * Что набрано в «Тексте» и где панель. С [drafts] набранное хранится по панели [pane] при каждой правке, так что ни
 * уход из сессии, ни смена половины его не теряют (iOS #1332).
 */
class ComposeState(atBottom: Boolean = false, private val drafts: dev.agdroid.core.ComposeDrafts? = null,
                   private val pane: String = "", private val session: String = "") {
    private val initialDraft = drafts?.draft(pane)
    var open by mutableStateOf(false)
    /** Начальная вставка стоит в очереди writer: повторная отправка заблокирована, но черновик ещё сохраняется. */
    var queued by mutableStateOf(initialDraft?.delivery == dev.agdroid.core.ComposeDrafts.Delivery.PENDING)
    /** Черновик уже локально записан в pty и ждёт своего Enter через [dev.agdroid.core.ComposeSend.GAP_MS]. */
    var sent by mutableStateOf(false)
    /** Последняя попытка вставить многострочный текст была отклонена программой без bracketed paste. */
    var refused by mutableStateOf(false)
    /** Локальная запись/flush завершилась ошибкой: доставка не подтверждена, черновик сохранён для ручной проверки. */
    var deliveryUncertain by mutableStateOf(initialDraft?.delivery == dev.agdroid.core.ComposeDrafts.Delivery.UNCERTAIN)
    val locked: Boolean get() = queued || sent
    var revision: Long = initialDraft?.revision ?: 0L
        private set
    private var typed by mutableStateOf(initialDraft?.text.orEmpty())
    var text: String
        get() = typed
        set(value) {
            if (typed == value) return
            refused = false
            deliveryUncertain = false
            typed = value
            if (!sent) revision = drafts?.keep(pane, session, value) ?: (revision + 1)
        }
    var atBottom by mutableStateOf(atBottom)

    /** Подписка на общее хранилище черновиков, чтобы пересозданный экран узнавал об исходе прошлой отправки. */
    suspend fun observeDrafts() {
        val store = drafts ?: return
        if (pane.isEmpty()) return
        store.drafts.collect { all -> reconcile(all[pane]) }
    }

    /** Примиряет локальное состояние с текущим состоянием той же ревизии в [ComposeDrafts] (не трогает новый черновик). */
    fun reconcile(current: dev.agdroid.core.ComposeDrafts.Draft?) {
        if (drafts == null || pane.isEmpty() || sent) return
        if (current == null) {
            if (revision != 0L) {
                queued = false
                refused = false
                deliveryUncertain = false
                revision = 0L
                typed = ""
                open = false
            }
            return
        }
        if (current.revision == revision) {
            queued = current.delivery == dev.agdroid.core.ComposeDrafts.Delivery.PENDING
            deliveryUncertain = current.delivery == dev.agdroid.core.ComposeDrafts.Delivery.UNCERTAIN
        }
    }

    fun markQueued(expectedRevision: Long? = null) {
        queued = true
        refused = false
        deliveryUncertain = false
        val rev = expectedRevision ?: revision
        if (rev != 0L) drafts?.setDeliveryIf(pane, rev, dev.agdroid.core.ComposeDrafts.Delivery.PENDING)
    }

    fun cancelQueued(expectedRevision: Long? = null, restoreUncertain: Boolean = false) {
        queued = false
        if (restoreUncertain) deliveryUncertain = true
        if (expectedRevision != null && expectedRevision != 0L) {
            val target = if (restoreUncertain) dev.agdroid.core.ComposeDrafts.Delivery.UNCERTAIN else dev.agdroid.core.ComposeDrafts.Delivery.IDLE
            drafts?.setDeliveryIf(pane, expectedRevision, target)
        }
    }

    /** Локальная ошибка I/O: сохраняем текст и черновик, показываем предупреждение и снимаем блокировку. */
    fun markFailed(expectedRevision: Long? = null) {
        queued = false
        sent = false
        deliveryUncertain = true
        val rev = expectedRevision ?: revision
        if (rev != 0L) drafts?.setDeliveryIf(pane, rev, dev.agdroid.core.ComposeDrafts.Delivery.UNCERTAIN)
    }

    /** Помечает текст локально записанным и убирает именно его ревизию из черновиков (не затирает более новый черновик). */
    fun markSent(expectedRevision: Long? = null) {
        queued = false
        sent = true
        refused = false
        deliveryUncertain = false
        if (expectedRevision != null) drafts?.dropIf(pane, expectedRevision) else drafts?.drop(pane)
    }

    /** Сбрасывает уже записанный текст после ухода/отмены Enter; в общем хранилище удаляет только свою ревизию. */
    fun finishSent(expectedRevision: Long? = null) {
        queued = false
        sent = false
        refused = false
        deliveryUncertain = false
        revision = 0L
        typed = ""
        if (expectedRevision != null) drafts?.dropIf(pane, expectedRevision) else drafts?.drop(pane)
        open = false
    }
}

/** Цвета терминала для панели «Текст»: она выглядит его частью (iOS ComposePanel). */
data class ComposeColors(val background: Color, val foreground: Color)

/** Недоступное, пока открыт «Текст»: видно притушенным, касания не проходят. */
@Composable
private fun Waiting(on: Boolean, content: @Composable () -> Unit) {
    Box(Modifier.alpha(if (on) 0.38f else 1f)) {
        content()
        if (on) Box(Modifier.matchParentSize().clearAndSetSemantics {}.pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
        })
    }
}

/**
 * «Текст» как в iOS ComposePanel (#1291, #1295): панель над терминалом в его цветах и моноширинным шрифтом, так что
 * строка ввода видна между ней и клавиатурой. Под текстом «Отмена», ручка и «Отправить» (или «Вставить», если в
 * настройках выключено «Отправить нажимает Enter»). Ручкой панель переносится между верхом и низом, место запоминается.
 */
@Composable
private fun ComposePanel(
    state: ComposeState,
    colors: ComposeColors,
    sends: Boolean,
    reason: String?,
    enabled: Boolean,
    travel: (room: Int) -> Int,
    modifier: Modifier,
    onDismissPending: () -> Unit = {},
    onSubmit: () -> Unit,
) {
    val context = LocalContext.current
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    var dragged by remember { mutableStateOf(0f) }
    val slip = with(androidx.compose.ui.platform.LocalDensity.current) { 60.dp.toPx() }
    var room by remember { mutableStateOf(0) }
    val far = travel(room).toFloat()
    val fg = colors.foreground
    Box(Modifier.fillMaxSize().onSizeChanged { room = it.height }) {
        Surface(
            modifier = modifier.fillMaxWidth().graphicsLayer {
                translationY = if (state.atBottom) dragged.coerceIn(-far, 0f) else dragged.coerceIn(0f, far)
            }.testTag("compose-panel"),
            color = colors.background, contentColor = fg, shape = RoundedCornerShape(12.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, fg.copy(alpha = 0.3f)),
        ) {
            Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 2.dp)) {
                val style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace, color = fg)
                // вернувшийся черновик дописывают: каретка в конце, а не в начале
                var value by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(state.text, androidx.compose.ui.text.TextRange(state.text.length))) }
                LaunchedEffect(state.text) {
                    if (value.text != state.text) value = androidx.compose.ui.text.input.TextFieldValue(state.text, androidx.compose.ui.text.TextRange(state.text.length))
                }
                androidx.compose.foundation.text.BasicTextField(
                    // клавиатура может дописать подчёркнутое слово уже после «Отправить»: оно не должно вернуться черновиком
                    value, { if (state.open && !state.locked) { value = it; state.text = it.text } },
                    readOnly = state.locked,
                    textStyle = style,
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(fg),
                    // как клавиатура терминала: ни автозамены, ни заглавной буквы — shell прочитает ровно набранное
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().padding(end = 8.dp).heightIn(min = 36.dp, max = 112.dp)
                        .focusRequester(focus).testTag("compose-field"),
                    decorationBox = { field ->
                        Box {
                            if (state.text.isEmpty()) Text(stringResource(R.string.compose_hint), style = style, color = fg.copy(alpha = 0.5f))
                            field()
                        }
                    },
                )
                if (reason != null) Text(reason, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = fg.copy(alpha = 0.6f), modifier = Modifier.padding(top = 4.dp).testTag("compose-reason"))
                androidx.compose.material3.HorizontalDivider(Modifier.padding(top = 6.dp, end = 8.dp), color = fg.copy(alpha = 0.3f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val buttons = androidx.compose.material3.ButtonDefaults.textButtonColors(contentColor = fg, disabledContentColor = fg.copy(alpha = 0.38f))
                    var asking by remember { mutableStateOf(false) }
                    // с текстом «Отмена» спрашивает: стереть набранное одним касанием легко по ошибке (iOS #1332)
                    if (asking) androidx.compose.material3.AlertDialog(
                        onDismissRequest = { asking = false },
                        title = { Text(stringResource(R.string.draft_keep_title)) },
                        dismissButton = { TextButton(onClick = { asking = false; state.text = ""; state.open = false },
                            modifier = Modifier.testTag("draft-delete")) { Text(stringResource(R.string.draft_delete)) } },
                        confirmButton = { TextButton(onClick = { asking = false; state.open = false },
                            modifier = Modifier.testTag("draft-keep")) { Text(stringResource(R.string.draft_keep)) } },
                    )
                    TextButton(
                        onClick = {
                            when {
                                state.queued -> { onDismissPending(); state.open = false }
                                state.text.isEmpty() -> state.open = false
                                else -> asking = true
                            }
                        },
                        enabled = !state.sent,
                        colors = buttons,
                        modifier = Modifier.testTag("compose-cancel"),
                    ) { Text(stringResource(if (state.queued) R.string.compose_hide else R.string.cancel), fontFamily = FontFamily.Monospace) }
                    // ручка заполняет промежуток между кнопками: перетаскивание не нажмёт ни одну из них
                    val label = stringResource(if (state.atBottom) R.string.compose_move_up else R.string.compose_move_down)
                    Box(Modifier.weight(1f).height(40.dp)
                        .semantics { contentDescription = label; role = Role.Button }
                        .clickable(onClickLabel = label, enabled = far > 0) { flip(context, state) }
                        .draggable(rememberDraggableState { dragged += it }, Orientation.Vertical, enabled = far > 0,
                            onDragStopped = {
                                // короткий сдвиг — промах; где места мало, хватает половины пути
                                val moved = if (state.atBottom) -dragged else dragged
                                if (moved > minOf(slip, far / 2)) flip(context, state)
                                dragged = 0f
                            })
                        .testTag("compose-grip"),
                        contentAlignment = Alignment.Center) {
                        // ручка как у листов Material 3: 32 × 4 dp
                        Box(Modifier.size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(fg.copy(alpha = 0.4f)))
                    }
                    TextButton(onClick = onSubmit, enabled = enabled, colors = buttons, modifier = Modifier.testTag("compose-send")) {
                        Text(stringResource(if (sends) R.string.btn_send else R.string.compose_insert),
                            fontFamily = FontFamily.Monospace, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private fun flip(c: Context, state: ComposeState) {
    state.atBottom = !state.atBottom
    ComposePrefs.setAtBottom(c, state.atBottom)
}

/** Настройки «Текста» (iOS ComposeSends, ComposeAtBottom): общие для всех панелей. */
object ComposePrefs {
    private const val SENDS = "composeSends"
    private const val AT_BOTTOM = "composeAtBottom"
    private fun prefs(c: Context) = c.getSharedPreferences(FONT_PREFS, Context.MODE_PRIVATE)
    fun sends(c: Context) = prefs(c).getBoolean(SENDS, true)
    fun setSends(c: Context, on: Boolean) = prefs(c).edit().putBoolean(SENDS, on).apply()
    fun atBottom(c: Context) = prefs(c).getBoolean(AT_BOTTOM, false)
    /** Плавная прокрутка истории (iOS `SmoothScroll`); выключена — построчно. */
    fun smoothScroll(c: Context) = prefs(c).getBoolean("smoothScroll", true)
    fun setSmoothScroll(c: Context, on: Boolean) = prefs(c).edit().putBoolean("smoothScroll", on).apply()
    fun keepHostSize(c: Context) = prefs(c).getBoolean("keepHostSize", false)
    fun setKeepHostSize(c: Context, on: Boolean) = prefs(c).edit().putBoolean("keepHostSize", on).apply()
    /** Строка половин разделённой сессии спрятана, место — терминалу (iOS `HideSplitSwitch`). */
    fun hideSplitSwitch(c: Context) = prefs(c).getBoolean("hideSplitSwitch", false)
    fun setHideSplitSwitch(c: Context, on: Boolean) = prefs(c).edit().putBoolean("hideSplitSwitch", on).apply()
    fun setAtBottom(c: Context, on: Boolean) = prefs(c).edit().putBoolean(AT_BOTTOM, on).apply()
}

/**
 * Две строки клавиш, которых нет на экранной клавиатуре, как в iOS-приложении, но тональными кнопками Material:
 * Esc, Tab, ⇧Tab, ^C, Ctrl, ↑, вставить / клавиатура, текст, широкий Enter, ← ↓ →: стрелки «Т», как на клавиатуре.
 */
@Composable
private fun KeyBar(ctrl: Boolean, onKey: (TerminalKey) -> Unit, onCtrl: () -> Unit, onPaste: () -> Unit, onCompose: () -> Unit, onKeyboard: () -> Unit,
                   draftWaiting: Boolean = false, typable: Boolean = true, composable: Boolean = true,
                   inputGeneration: Long = 0L,
                   readInputGeneration: () -> Long = { inputGeneration },
                   onRepeatKey: (TerminalKey, Long) -> Unit = { key, _ -> onKey(key) }) {
    val scope = rememberCoroutineScope()
    val openRef = androidx.compose.runtime.rememberUpdatedState(typable)
    val genReaderRef = androidx.compose.runtime.rememberUpdatedState(readInputGeneration)
    val onRepeatRef = androidx.compose.runtime.rememberUpdatedState(onRepeatKey)
    val repeater = remember(scope) {
        dev.agdroid.core.KeyRepeat<TerminalKey>(
            send = { key, gen -> onRepeatRef.value(key, gen) },
            isOpen = { openRef.value },
            generation = { genReaderRef.value() },
            later = { ms, action -> val job = scope.launch { delay(ms); action() }; { job.cancel() } },
        )
    }
    val lastGen = remember { longArrayOf(inputGeneration) }
    androidx.compose.runtime.SideEffect {
        if (!typable || inputGeneration != lastGen[0]) {
            lastGen[0] = inputGeneration
            repeater.stop()
        }
    }
    LaunchedEffect(typable, inputGeneration) { if (!typable) repeater.stop() }
    DisposableEffect(repeater) { onDispose { repeater.stop() } }
    // сетка 7 колонок: стрелки перевёрнутой «Т», как на клавиатуре ноутбука — ↑ ровно над ↓, ← и → по бокам от ↓
    BoxWithConstraints(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(6.dp).testTag("keybar")) {
        val gap = 6.dp
        val cell = (maxWidth - gap * 6) / 7
        val one = Modifier.width(cell)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                KeyCap("Esc", one, enabled = typable) { onKey(TerminalKey.ESC) }
                KeyCap("Tab", one, enabled = typable) { onKey(TerminalKey.TAB) }
                KeyCap("⇧Tab", one, enabled = typable) { onKey(TerminalKey.SHIFT_TAB) }
                KeyCap("^C", one, enabled = typable) { onKey(TerminalKey.CTRL_C) }
                KeyCap("Ctrl", one, selected = ctrl, enabled = typable, onClick = onCtrl)
                KeyCap(null, one, icon = Icons.Outlined.ArrowUpward, description = stringResource(R.string.key_up), enabled = typable, repeatKey = TerminalKey.UP, repeater = repeater) { onKey(TerminalKey.UP) }
                KeyCap(null, one, icon = Icons.Outlined.ContentPaste, description = stringResource(R.string.key_paste), enabled = typable, onClick = onPaste)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                KeyCap(null, one, icon = Icons.Outlined.Keyboard, description = stringResource(R.string.key_keyboard), enabled = typable, onClick = onKeyboard)
                // точка — ждёт неотправленный черновик (iOS DraftDot)
                KeyCap(null, one, icon = Icons.Outlined.EditNote, description = stringResource(R.string.key_compose), enabled = composable, onClick = onCompose,
                    state = if (draftWaiting) stringResource(R.string.draft_waiting) else null, dot = draftWaiting)
                // Enter на две колонки вместе с промежутком: следующие клавиши остаются в сетке
                KeyCap(null, Modifier.width(cell * 2 + gap), icon = Icons.AutoMirrored.Outlined.KeyboardReturn, description = stringResource(R.string.key_enter), enabled = typable) { onKey(TerminalKey.ENTER) }
                KeyCap(null, one, icon = Icons.AutoMirrored.Outlined.ArrowBack, description = stringResource(R.string.key_left), enabled = typable, repeatKey = TerminalKey.LEFT, repeater = repeater) { onKey(TerminalKey.LEFT) }
                KeyCap(null, one, icon = Icons.Outlined.ArrowDownward, description = stringResource(R.string.key_down), enabled = typable, repeatKey = TerminalKey.DOWN, repeater = repeater) { onKey(TerminalKey.DOWN) }
                KeyCap(null, one, icon = Icons.AutoMirrored.Outlined.ArrowForward, description = stringResource(R.string.key_right), enabled = typable, repeatKey = TerminalKey.RIGHT, repeater = repeater) { onKey(TerminalKey.RIGHT) }
            }
        }
    }
}

/** Клавиша-плашка; [repeatKey] повторяется через [dev.agdroid.core.KeyRepeat] и сразу останавливается при закрытии ввода. */
@Composable
private fun KeyCap(
    label: String?,
    modifier: Modifier,
    icon: ImageVector? = null,
    description: String? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    repeatKey: TerminalKey? = null,
    repeater: dev.agdroid.core.KeyRepeat<TerminalKey>? = null,
    state: String? = null,
    dot: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val press = if (repeatKey != null && repeater != null) {
        if (enabled) Modifier.pointerInput(repeatKey, repeater) {
            detectTapGestures(onPress = {
                repeater.press(repeatKey)
                try {
                    tryAwaitRelease()
                } finally {
                    repeater.release(repeatKey)
                }
            })
        } else Modifier
    } else Modifier.clickable(enabled = enabled, onClick = onClick)
    Surface(
        modifier = modifier.height(44.dp).alpha(if (enabled) 1f else 0.38f).clip(RoundedCornerShape(10.dp)).then(press)
            .semantics {
                role = Role.Button
                if (description != null) contentDescription = description
                this.selected = selected
                if (state != null) stateDescription = state
                if (!enabled) disabled()
            },
        color = if (selected) colors.primary else colors.secondaryContainer,
        contentColor = if (selected) colors.onPrimary else colors.onSecondaryContainer,
        shape = RoundedCornerShape(10.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (dot) androidx.compose.material3.Badge(Modifier.align(Alignment.TopEnd).padding(6.dp).testTag("draft-dot"))
            if (icon != null) Icon(icon, null, Modifier.size(22.dp))
            else Text(label.orEmpty(), fontFamily = FontFamily.Monospace, fontSize = 15.sp, maxLines = 1)
        }
    }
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

internal fun encodeTerminalKey(key: TerminalKey, ctrl: Boolean, session: TerminalSession): ByteArray? {
    if (key.bytes != null) return key.bytes.toByteArray()
    val term = session.emulator ?: return null
    val mod = if (ctrl) com.termux.terminal.KeyHandler.KEYMOD_CTRL else 0
    val code = com.termux.terminal.KeyHandler.getCode(key.keyCode, mod, term.isCursorKeysApplicationMode(), term.isKeypadApplicationMode())
        ?: return null
    return code.toByteArray()
}

internal fun dispatchTerminalKey(key: TerminalKey, ctrl: Boolean, session: TerminalSession, view: TerminalView?) {
    when {
        key.bytes != null -> session.write(key.bytes.toByteArray(), 0, key.bytes.length)
        view != null && view.mEmulator != null ->
            view.handleKeyCode(key.keyCode, if (ctrl) com.termux.terminal.KeyHandler.KEYMOD_CTRL else 0)
    }
}

/**
 * Единая точка решений пользовательского ввода терминала (iOS `TerminalInput` + `PaneSession.send`):
 * залипание Ctrl, безопасная вставка с отказом многострочного текста и отложенный Enter с привязкой к поколению ввода.
 */
internal class TerminalInputController(
    private val session: TerminalSession,
    private val inputOpen: () -> Boolean,
    private val inputGeneration: () -> Long,
    private val writeReturn: (generation: Long) -> Boolean,
    later: (delayMs: Long, action: () -> Unit) -> () -> Unit,
    private val compose: ComposeState? = null,
    private val onUserInput: () -> Unit = {},
    private val onMain: (() -> Unit) -> Unit = { it() },
    private val writeKeyIfGeneration: ((generation: Long, bytes: ByteArray) -> Boolean)? = null,
) {
    var ctrl by mutableStateOf(false)
        private set
    var pasteRefused by mutableStateOf(false)
        private set
    var composePhase by mutableStateOf(dev.agdroid.core.ComposePhase.IDLE)
        private set
    val sending: Boolean get() = composePhase != dev.agdroid.core.ComposePhase.IDLE

    private var lastGeneration = inputGeneration()
    private var pendingRevision: Long? = null
    private var pendingPriorUncertain = false

    val sender = dev.agdroid.core.ComposeSend(
        paste = { text, onDone ->
            pasteText(text) { result -> onMain { onDone(result) } }
        },
        enter = { gen -> writeReturn(gen) },
        later = later,
        canSend = inputOpen,
        generation = inputGeneration,
        onStateChanged = { phase ->
            composePhase = phase
            when (phase) {
                dev.agdroid.core.ComposePhase.QUEUED -> compose?.markQueued(pendingRevision)
                dev.agdroid.core.ComposePhase.IDLE -> compose?.cancelQueued()
                dev.agdroid.core.ComposePhase.WAITING_RETURN -> {}
            }
        },
        onDraftConsumed = {
            compose?.markSent(pendingRevision)
        },
        onFinished = { result ->
            val rev = pendingRevision
            val priorUncertain = pendingPriorUncertain
            pendingRevision = null
            pendingPriorUncertain = false
            when (result) {
                dev.agdroid.core.SendResult.SENT -> compose?.finishSent(rev)
                dev.agdroid.core.SendResult.DISCARDED -> compose?.cancelQueued(rev, restoreUncertain = priorUncertain)
                dev.agdroid.core.SendResult.FAILED -> compose?.markFailed(rev)
            }
        },
    )

    fun sync(open: Boolean, generation: Long) {
        val changed = generation != lastGeneration
        lastGeneration = generation
        if (!open || changed) {
            sender.drop()
            ctrl = false
        }
    }

    fun dismissPending() {
        sender.dismissPending()
    }

    fun dismissPasteRefused() {
        pasteRefused = false
    }

    fun toggleCtrl() {
        if (inputOpen()) ctrl = !ctrl
    }

    fun readCtrlForView(): Boolean = ctrl.also { if (it) ctrl = false }

    fun pasteText(text: String, onDone: ((dev.agdroid.core.WriteOutcome) -> Unit)? = null): dev.agdroid.core.PasteOutcome {
        ctrl = false
        if (!inputOpen()) return dev.agdroid.core.PasteOutcome.CLOSED
        val em = session.emulator ?: return dev.agdroid.core.PasteOutcome.CLOSED
        val cb = onDone?.let { done ->
            com.termux.terminal.RemotePty.WriteCallback { r ->
                done(
                    when (r) {
                        com.termux.terminal.RemotePty.WriteResult.WRITTEN -> dev.agdroid.core.WriteOutcome.WRITTEN
                        com.termux.terminal.RemotePty.WriteResult.DISCARDED -> dev.agdroid.core.WriteOutcome.DISCARDED
                        com.termux.terminal.RemotePty.WriteResult.FAILED -> dev.agdroid.core.WriteOutcome.FAILED
                    },
                )
            }
        }
        return when (em.pasteWithResult(text, cb)) {
            com.termux.terminal.TerminalEmulator.PasteResult.SENT -> dev.agdroid.core.PasteOutcome.SENT
            com.termux.terminal.TerminalEmulator.PasteResult.REFUSED -> dev.agdroid.core.PasteOutcome.REFUSED
            com.termux.terminal.TerminalEmulator.PasteResult.REJECTED -> dev.agdroid.core.PasteOutcome.CLOSED
        }
    }

    fun pasteClipboard(readClipboard: () -> String?) {
        if (!inputOpen()) return
        onUserInput()
        ctrl = false
        val text = readClipboard() ?: return
        if (pasteText(text) == dev.agdroid.core.PasteOutcome.REFUSED) pasteRefused = true
    }

    fun composeSubmit(text: String, send: Boolean): dev.agdroid.core.PasteOutcome {
        if (!inputOpen()) return dev.agdroid.core.PasteOutcome.CLOSED
        if (sender.sending || compose?.locked == true) return dev.agdroid.core.PasteOutcome.CLOSED
        onUserInput()
        ctrl = false
        val rev = compose?.revision
        val priorUncertain = compose?.deliveryUncertain == true
        pendingRevision = rev
        pendingPriorUncertain = priorUncertain
        val outcome = sender.submit(text, pressEnter = send)
        if (outcome != dev.agdroid.core.PasteOutcome.SENT) {
            pendingRevision = null
            pendingPriorUncertain = false
            compose?.cancelQueued(rev, restoreUncertain = priorUncertain)
        }
        return outcome
    }

    fun pressKey(key: TerminalKey, view: TerminalView?, expectedGeneration: Long? = null) {
        if (!inputOpen()) return
        if (expectedGeneration != null && inputGeneration() != expectedGeneration) return
        onUserInput()
        val withCtrl = ctrl
        ctrl = false
        val versioned = writeKeyIfGeneration
        if (expectedGeneration != null && versioned != null) {
            val bytes = encodeTerminalKey(key, withCtrl, session) ?: return
            session.emulator?.setCursorBlinkState(true)
            versioned(expectedGeneration, bytes)
        } else {
            dispatchTerminalKey(key, withCtrl, session, view)
        }
    }
}

/** Экран терминала одной сессии: эмулятор Termux поверх [PaneController]. */
@Composable
fun TerminalScreen(title: String, controller: PaneController, subtitle: String? = null, side: String? = null, onBack: (() -> Unit)? = null, stream: dev.agdroid.ssh.PresentStream? = null,
                   header: @Composable () -> Unit = {}, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
                   switchPane: ((Int) -> Unit)? = null,
                   /** Где хранить «Текст» этой панели: черновики хоста, имя панели и сессии. */
                   drafts: dev.agdroid.core.ComposeDrafts? = null, draftPane: String? = null, draftSession: String? = null,
                   /** Открыть оригинал картинки с мака по пути; ответ — открылся ли (иначе показываем превью). */
                   openOriginal: ((String, (Boolean) -> Unit) -> Unit)? = null) {
    val original = androidx.compose.runtime.rememberUpdatedState(openOriginal)
    val context = LocalContext.current
    val phase by controller.state.collectAsState()
    val presenceOk by controller.presence.collectAsState()
    val sessionReady by controller.sessionReady.collectAsState()
    val inputGen by controller.inputGeneration.collectAsState()
    val holder = remember { arrayOfNulls<TerminalView>(1) }
    val hold = remember(controller) { ReplayHold { holder[0] } }
    val pasteClipboardAction = remember(controller) { arrayOf<() -> Unit>({}) }
    val session = remember(controller) {
        TerminalSession(controller, 5000, SessionClient(context, hold::output, onPaste = { pasteClipboardAction[0]() }) { holder[0] }).also { s ->
            s.setRoleListener { controller.onRoleReport(it) }
        }
    }
    DisposableEffect(controller) {
        controller.onRedraw = { holder[0]?.post { hold.reprint() } }
        onDispose { controller.onRedraw = null; controller.covered = false; hold.stop(); controller.close() }
    }
    LaunchedEffect(hold, phase) {
        when (phase) {
            PaneController.Phase.Opening, is PaneController.Phase.Reconnecting -> hold.opened()
            PaneController.Phase.Live, PaneController.Phase.TakenBack -> hold.attached()
            else -> hold.release() // последние слова панели видны
        }
    }
    // масштаб пальцами меняет сетку, а значит размер панели на маке: только пока телефон ведёт панель и вопроса нет (как iOS)
    val askShown = stream?.ask?.collectAsState()?.value != null
    val zoomable = androidx.compose.runtime.rememberUpdatedState(phase == PaneController.Phase.Live && !askShown)
    // поток событий сессии: мак узнаёт, что панель ведёт телефон, и шлёт сюда вопросы и страницы
    if (stream != null) {
        DisposableEffect(stream) {
            controller.onTyped = stream::typed
            stream.start()
            onDispose { controller.onTyped = null; stream.close() }
        }
        LaunchedEffect(stream, phase) { stream.setLeading(phase == PaneController.Phase.Live) }
        AskDialog(stream)
    }
    // статус агента, как в подзаголовке iPhone: пока поток событий жив; без статуса — idle
    val link = stream?.link?.collectAsState()?.value
    val status = stream?.status?.collectAsState()?.value
    val agentStatus = if (link != dev.agdroid.ssh.PresentStream.Link.LIVE) null else when {
        status?.pane == "scratch" -> R.string.status_in_scratch
        else -> when (status?.status) {
            "active" -> R.string.status_active
            "completed" -> R.string.status_completed
            "blocked" -> R.string.status_blocked
            else -> R.string.status_idle
        }
    }
    // картинка из терминала на весь экран; закрылась — клавиатура не возвращается сама, как и после ссылки
    var viewed by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    viewed?.let { ImageViewer(it) { viewed = null } }
    var asked by remember(controller) { mutableStateOf<String?>(null) }
    asked?.let { url -> LinkDialog(url, onDismiss = { asked = null }) { asked = null; openLink(context, url, stream) } }
    // палитра терминала: тема мака, если он её делит (iOS TerminalScreen `restyle`), иначе телефонная по теме;
    // общая схема Termux, затем сброс цветов эмулятора и перерисовка
    val mode = resolveTheme(Appearance.theme.value, isSystemInDarkTheme())
    val look by (stream?.look ?: remember { kotlinx.coroutines.flow.MutableStateFlow(null) }).collectAsState()
    LaunchedEffect(mode, look) {
        // программы подбирают цвета под фон мака: поднимаем блеклый текст до 7:1, только когда фон телефонный
        com.termux.view.TerminalRenderer.sReadable = look == null
        TerminalColors.COLOR_SCHEME.updateWith(terminalColors(mode, look))
        TerminalLook.background = look?.background?.let(::hostColor)
        session.emulator?.mColors?.reset()
        holder[0]?.onScreenUpdated()
    }
    DisposableEffect(Unit) { onDispose { TerminalLook.background = null } }

    // видимая страница или вопрос поверх терминала: скрытые страницы терминал не закрывают (iOS PaneSession.typable)
    val shownPages = stream?.pages?.shown?.collectAsState()?.value.orEmpty()
    val pageCovered = shownPages.any { !it.state.hidden }
    val covered = pageCovered || askShown
    androidx.compose.runtime.SideEffect { controller.covered = covered }
    LaunchedEffect(covered) {
        val view = holder[0] ?: return@LaunchedEffect
        if (covered && view.hasFocus()) {
            context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
            view.clearFocus()
        }
    }

    val inputOpen = phase == PaneController.Phase.Live && presenceOk && sessionReady && !covered
    val inputOpenRef = androidx.compose.runtime.rememberUpdatedState(inputOpen)
    val compose = remember(controller) { ComposeState(atBottom = ComposePrefs.atBottom(context), drafts, draftPane.orEmpty(), draftSession.orEmpty()) }
    val bars = remember(controller) { PageBars() }
    val scope = rememberCoroutineScope()
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val input = remember(session) {
        TerminalInputController(
            session = session,
            inputOpen = { inputOpenRef.value },
            inputGeneration = { controller.inputGeneration.value },
            writeReturn = { gen -> controller.writeIfGeneration(gen, "\r".toByteArray()) },
            later = { ms, action -> val job = scope.launch { delay(ms); action() }; { job.cancel() } },
            compose = compose,
            onUserInput = hold::release,
            onMain = { r -> if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) r() else mainHandler.post(r) },
            writeKeyIfGeneration = { gen, bytes -> controller.writeIfGeneration(gen, bytes) },
        )
    }
    fun readClipboard(): String? =
        context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
    pasteClipboardAction[0] = { input.pasteClipboard(::readClipboard) }
    // Enter после вставки и залипший Ctrl сбрасываются при закрытии ввода или смене поколения лидерства/сессии
    LaunchedEffect(inputOpen, inputGen) { input.sync(inputOpen, inputGen) }
    // курсор терминала прячется, пока каретка — в «Тексте» (iOS #1295)
    LaunchedEffect(compose.open) { holder[0]?.setCursorHidden(compose.open) }
    // схему Termux эффект выше обновит позже этой композиции: цвета мака берём из его темы напрямую
    val palette = TerminalColors.COLOR_SCHEME.mDefaultColors
    val background = look?.background?.let(::hostColor) ?: palette[com.termux.terminal.TextStyle.COLOR_INDEX_BACKGROUND]
    // тот же порог читаемости, что у текста терминала; цвета мака не трогаем, как и в самом терминале
    val foreground = look?.foreground?.let(::hostColor)
        ?: com.termux.view.ContrastFloor.raise(palette[com.termux.terminal.TextStyle.COLOR_INDEX_FOREGROUND], background)

    TerminalChrome(
        title = title, phase = phase, ctrl = input.ctrl, subtitle = subtitle, side = side, onBack = onBack, agentStatus = agentStatus,
        compose = compose, composeSends = ComposePrefs.sends(context), presenceOk = presenceOk, sessionReady = sessionReady,
        inputGeneration = inputGen, readInputGeneration = { controller.inputGeneration.value },
        onRepeatKey = { key, gen -> input.pressKey(key, holder[0], gen) },
        onDismissPendingCompose = input::dismissPending,
        sending = input.sending, composeManaged = true,
        pasteRefused = input.pasteRefused, onDismissPasteRefused = input::dismissPasteRefused,
        covered = covered, opening = hold.opening, expandOverlay = pageCovered && bars.hidden,
        composeColors = ComposeColors(Color(background), Color(foreground)),
        overlay = {
            if (stream != null) {
                PaneOverlay(stream.pages, bars)
                HudOverlay(stream, Color(background), Color(foreground)) // над страницами, как на маке
            }
        },
        header = header,
        actions = actions,
        onTakeBack = { controller.takeBack() },
        onRetrySize = { controller.retrySize() },
        onPhoneSize = { controller.openAtPhoneSize() },
        onPaste = { input.pasteClipboard(::readClipboard) },
        onKeyboard = {
            if (!inputOpenRef.value) return@TerminalChrome
            val view = holder[0] ?: return@TerminalChrome
            val imm = context.getSystemService(InputMethodManager::class.java)
            val shown = androidx.core.view.ViewCompat.getRootWindowInsets(view)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
            if (shown) imm.hideSoftInputFromWindow(view.windowToken, 0) else { view.requestFocus(); imm.showSoftInput(view, 0) }
        },
        onCtrl = input::toggleCtrl,
        onCompose = input::composeSubmit,
        onKey = { key -> input.pressKey(key, holder[0]) },
    ) { modifier ->
        AndroidView(
            // поле только у текста: страница поверх терминала занимает его место целиком, как на iPhone
            modifier = modifier.padding(horizontal = terminalMargin()).testTag("terminal"),
            factory = { ctx ->
                TerminalView(ctx, null).apply {
                    holder[0] = this
                    setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, storedFontSize(ctx), ctx.resources.displayMetrics).toInt())
                    setSmoothScroll(ComposePrefs.smoothScroll(ctx))
                    // Nerd Font: значки приглашений (git, папки) вместо квадратов
                    setTypeface(Typeface.createFromAsset(ctx.assets, "fonts/JetBrainsMonoNerdFontMono-Regular.ttf"))
                    setTerminalViewClient(ViewClient(this, readCtrl = input::readCtrlForView, zoomable = { zoomable.value }, onImage = { viewed = it }, onLink = { asked = it }, openOriginal = { original.value }))
                    isFocusable = true
                    isFocusableInTouchMode = true
                    // мак ведёт — размер телефона ему не уходит, и повтора не будет
                    setHoldListener(object : TerminalView.HoldListener by hold {
                        override fun onResized() { if (hold.opening || controller.state.value == PaneController.Phase.Live) hold.onResized() }
                    })
                    attachSession(session)
                    requestFocus()
                }
            },
            // разделённая сессия: свайп вбок тянет к соседней половине (iOS #1324)
            update = { v -> v.setPaneSwitch(switchPane?.let { s -> TerminalView.PaneSwitch { s(it) } }) },
        )
    }
}

/**
 * Полный адрес перед переходом (iOS `LinkAlert`, #1327): программа может поставить за текстом любой адрес. Обычный
 * диалог Material 3: «Отмена» слева от «Открыть».
 */
@Composable
private fun LinkDialog(url: String, onDismiss: () -> Unit, onOpen: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.link_open_title)) },
    text = { Text(url, modifier = Modifier.testTag("link-address")) },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    confirmButton = { TextButton(onClick = onOpen, modifier = Modifier.testTag("link-open")) { Text(stringResource(R.string.link_open)) } },
)

/** Адрес на loopback мака — страницей поверх панели через проброс; остальное — в приложение телефона. */
private fun openLink(context: Context, url: String, stream: dev.agdroid.ssh.PresentStream?) {
    if (stream != null && dev.agdroid.core.ForwardedPage.of(url) != null) {
        if (!stream.pages.openLink(url)) android.widget.Toast.makeText(context, R.string.link_no_forward, android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    val open = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
        .addCategory(android.content.Intent.CATEGORY_BROWSABLE)
    try {
        context.startActivity(open)
    } catch (_: android.content.ActivityNotFoundException) {
        android.widget.Toast.makeText(context, R.string.link_no_app, android.widget.Toast.LENGTH_SHORT).show()
    }
}

private class SessionClient(
    private val context: Context,
    private val output: () -> Unit = {},
    private val onPaste: () -> Unit = {},
    private val view: () -> TerminalView?,
) : TerminalSessionClient {
    override fun onTextChanged(changedSession: TerminalSession) { output(); view()?.onScreenUpdated() }
    override fun onTitleChanged(changedSession: TerminalSession) {}
    override fun onSessionFinished(finishedSession: TerminalSession) { view()?.onScreenUpdated() }
    override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("terminal", text))
    }
    override fun onPasteTextFromClipboard(session: TerminalSession) {
        onPaste()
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

private class ViewClient(private val view: TerminalView, private val readCtrl: () -> Boolean, private val zoomable: () -> Boolean,
                         private val onImage: (android.graphics.Bitmap) -> Unit,
                         private val onLink: (String) -> Unit,
                         private val openOriginal: () -> ((String, (Boolean) -> Unit) -> Unit)? = { null }) : TerminalViewClient {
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
        view.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
        onLink(url)
    }
    override fun onOpenImage(image: android.graphics.Bitmap) {
        // клавиатура закрывается, чтобы после просмотра терминал был виден целиком
        view.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
        onImage(image)
    }
    override fun onOpenImage(image: android.graphics.Bitmap, below: String) = onOpenImage(image, below, 0, 1)
    override fun onOpenImage(image: android.graphics.Bitmap, below: String, index: Int, count: Int) {
        val path = dev.agdroid.core.ImagePath.find(below, index, count)
        val original = openOriginal()
        if (path == null || original == null) return onOpenImage(image)
        view.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
        // оригинал придёт страницей поверх панели; мак отказал или молчит — показываем превью
        original(path) { opened -> if (!opened) view.post { onImage(image) } }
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
fun terminalBackground(): Color = TerminalLook.background?.let { Color(it) } ?: when (resolveTheme(Appearance.theme.value, isSystemInDarkTheme())) {
    ThemeMode.LIGHT -> Color.White
    ThemeMode.BLACK -> Color.Black
    else -> Color(0xFF1C1C1E)
}

/** Фон терминала по теме мака, пока открыта панель с ней: им же красится место вокруг терминала. */
object TerminalLook {
    var background by mutableStateOf<Int?>(null)
}

/** Цвет мака `#rrggbb`; иное (имена ghostty, `cell-foreground`) не разбираем — остаётся цвет телефона. */
fun hostColor(value: String): Int? =
    value.takeIf { it.matches(Regex("#[0-9a-fA-F]{6}")) }?.let { (0xFF000000 or it.drop(1).toLong(16)).toInt() }

/**
 * Поле по бокам терминала, чтобы буквы не липли к краю экрана (iOS 685b3143, `TerminalView.margin`): 8 dp, за вычетом
 * того, что уже оставил вырез экрана или жестовая панель сбоку.
 */
@Composable
private fun terminalMargin(): androidx.compose.ui.unit.Dp {
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
    val side = maxOf(safe.calculateLeftPadding(dir), safe.calculateRightPadding(dir))
    return (8.dp - side).coerceAtLeast(0.dp)
}
