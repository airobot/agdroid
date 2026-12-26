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

/** Итог отправки текста из панели «Текст»: очищать черновик можно только при [WRITTEN]. */
enum class ComposeOutcome { WRITTEN, DISCARDED, FAILED }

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
    /** Вызывает `done` с итогом [ComposeOutcome] после записи+flush (или немедленного отказа). */
    onCompose: (text: String, send: Boolean, done: (ComposeOutcome) -> Unit) -> Unit = { _, _, done -> done(ComposeOutcome.WRITTEN) },
    /** Явное скрытие/закрытие панели «Текст» (Скрыть, Отмена, Back) или перекрытие: отменяет последующий Enter. */
    onComposeDismiss: () -> Unit = {},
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
    covered: Boolean = false,
    /** Живая проверка перекрытия (без задержки рекомпозиции) для кнопки открытия «Текста». */
    isCoveredNow: () -> Boolean = { covered },
    /** Панель на связи, но её история ещё не пришла вся ([ReplayHold.opening]). */
    opening: Boolean = false,
    /** Страница поверх терминала раскрыта на весь экран поверх панелей (прокрутили вниз): размер терминала не меняется. */
    expandOverlay: Boolean = false,
    /** Ввод открыт: телефон ведёт панель и мак подтвердил `question presence` (iOS `PaneSession.inputOpen`). */
    inputOpen: Boolean = phase == PaneController.Phase.Live,
    terminal: @Composable (Modifier) -> Unit,
) {
    val live = phase == PaneController.Phase.Live
    val storeDrafts by compose.storeFlow.collectAsState()
    val storeDraft = storeDrafts[compose.storeKey]
    LaunchedEffect(storeDraft) {
        val wasPending = compose.submitting
        val prevRev = compose.revision
        compose.syncFromStore(storeDraft)
        if (wasPending && storeDraft == null && prevRev != 0L) {
            compose.open = false
        }
    }
    // страница или вопрос поверх терминала: панель уступает, черновик хранится, последующий Enter отменяется
    LaunchedEffect(covered) {
        if (covered) {
            compose.open = false
            onComposeDismiss()
        }
    }
    // системный «Назад» прячет панель и отменяет последующий Enter, не стирая набранное
    androidx.activity.compose.BackHandler(compose.open) {
        compose.open = false
        onComposeDismiss()
    }
    // место терминала на экране: там лежат страницы панели, пока их не раскрыли поверх панелей
    // место терминала читается при раскладке слоя: запомненный прямоугольник опаздывал (onGloballyPositioned не
    // приходил после отступов окна), и страница первые кадры закрывала весь экран
    var slot by remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    var placed by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val slotAt0 = remember { arrayOf<androidx.compose.ui.geometry.Rect?>(null) }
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
                            Button(onClick = onTakeBack) { Text(stringResource(R.string.take_back)) }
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
            var panelHeight by remember { mutableStateOf(0) }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(terminalBackground())) {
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
                        if (off) KeyBar(ctrl, {}, {}, onPaste = {}, onCompose = {}, onKeyboard = {})
                        else KeyBar(ctrl, onKey, onCtrl, onPaste = onPaste, onCompose = { if (!covered && !isCoveredNow()) compose.open = true }, onKeyboard = onKeyboard,
                            draftWaiting = compose.text.isNotEmpty())
                    }
                }
                // поверх терминала, а не над ним: исчезнув, полоса сменила бы размер панели, и программа печатала бы всё заново
                if (opening || phase == PaneController.Phase.Opening || phase is PaneController.Phase.Reconnecting) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().testTag("phase-progress"))
                }
                if (compose.open) {
                    // касание терминала под панелью не должно ни печатать, ни прокручивать
                    Box(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } })
                    val reason = when {
                        !inputOpen -> stringResource(R.string.compose_paused)
                        compose.submitting -> stringResource(R.string.compose_sending_hide)
                        compose.uncertain -> stringResource(R.string.compose_delivery_uncertain)
                        else -> null
                    }
                    ComposePanel(
                        compose, colors = composeColors, sends = composeSends,
                        reason = reason,
                        enabled = inputOpen && !compose.submitting && compose.text.isNotEmpty(),
                        travel = { room -> maxOf(0, room - panelHeight) },
                        modifier = Modifier.align(if (compose.atBottom) Alignment.BottomCenter else Alignment.TopCenter)
                            .padding(8.dp).onSizeChanged { panelHeight = it.height },
                        onDismiss = {
                            compose.open = false
                            onComposeDismiss()
                        },
                        onSubmit = {
                            val sub = compose.beginPending()
                            if (sub != null) {
                                val text = compose.text
                                onCompose(text, composeSends) { outcome ->
                                    // Повторно не меняет ComposeDrafts, если поток записи уже зафиксировал эту попытку.
                                    compose.settleInStore(sub, outcome)
                                    val latest = compose.currentStoreDraft()
                                    compose.syncFromStore(latest)
                                    if (outcome == ComposeOutcome.WRITTEN && latest == null) {
                                        compose.open = false
                                    }
                                }
                            }
                        },
                    )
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
    }
}

/**
 * Что набрано в «Тексте» и где панель. С [drafts] набранное хранится по панели [pane] при каждой правке, так что ни
 * уход из сессии, ни смена половины его не теряют (iOS #1332).
 */
class ComposeState(atBottom: Boolean = false, private val drafts: dev.agdroid.core.ComposeDrafts? = null,
                   private val pane: String = "", private val session: String = "") {
    private val store = drafts ?: dev.agdroid.core.ComposeDrafts()
    internal val storeKey: String = if (drafts != null) pane else ""
    internal val storeFlow: kotlinx.coroutines.flow.StateFlow<Map<String, dev.agdroid.core.ComposeDrafts.Draft>>
        get() = store.drafts

    var open by mutableStateOf(false)
    private var typed by mutableStateOf(store.draft(storeKey)?.text.orEmpty())
    var revision by mutableStateOf(store.draft(storeKey)?.revision ?: 0L)
        private set
    var delivery by mutableStateOf(store.draft(storeKey)?.delivery ?: dev.agdroid.core.ComposeDrafts.Delivery.IDLE)
        private set
    val submitting: Boolean get() = delivery == dev.agdroid.core.ComposeDrafts.Delivery.PENDING
    val uncertain: Boolean get() = delivery == dev.agdroid.core.ComposeDrafts.Delivery.UNCERTAIN
    internal class Submission(
        val revision: Long,
        val previousDelivery: dev.agdroid.core.ComposeDrafts.Delivery,
    ) {
        private val settled = java.util.concurrent.atomic.AtomicBoolean(false)
        fun claimSettle(): Boolean = settled.compareAndSet(false, true)
    }

    @Volatile private var activeSubmission: Submission? = null

    internal fun currentStoreDraft(): dev.agdroid.core.ComposeDrafts.Draft? = store.draft(storeKey)

    internal fun syncFromStore(draft: dev.agdroid.core.ComposeDrafts.Draft?) {
        if (draft == null) {
            typed = ""
            revision = 0L
            delivery = dev.agdroid.core.ComposeDrafts.Delivery.IDLE
        } else {
            typed = draft.text
            revision = draft.revision
            delivery = draft.delivery
        }
    }

    internal fun beginPending(): Submission? {
        val claimed = store.beginPending(storeKey) ?: return null
        syncFromStore(store.draft(storeKey))
        return Submission(claimed.first, claimed.second).also { activeSubmission = it }
    }

    internal fun activePending(): Submission? = activeSubmission

    /** Атомарно и ровно один раз фиксирует итог [submission] в общем [ComposeDrafts] (безопасно после dispose). */
    internal fun settleInStore(submission: Submission, outcome: ComposeOutcome): Boolean {
        if (!submission.claimSettle()) return false
        return when (outcome) {
            ComposeOutcome.WRITTEN -> store.dropIfRevision(storeKey, submission.revision)
            ComposeOutcome.DISCARDED -> store.setDeliveryIf(storeKey, submission.revision, submission.previousDelivery)
            ComposeOutcome.FAILED -> store.setDeliveryIf(storeKey, submission.revision, dev.agdroid.core.ComposeDrafts.Delivery.UNCERTAIN)
        }
    }

    var text: String
        get() = typed
        set(value) {
            // Движение каретки/выделения не меняет текст: не создаём новую ревизию и не сбрасываем Delivery.
            if (typed == value) return
            // Во время отправки правки заблокированы, чтобы не потерять предупреждение о доставке.
            if (submitting) return
            typed = value
            val updated = store.keep(storeKey, session, value)
            revision = updated?.revision ?: 0L
            delivery = updated?.delivery ?: dev.agdroid.core.ComposeDrafts.Delivery.IDLE
        }
    var atBottom by mutableStateOf(atBottom)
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
    onDismiss: () -> Unit,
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
                // синхронизация с общим хранилищем (например, пересозданный экран после фонового завершения доставки)
                LaunchedEffect(state.text, state.revision) {
                    if (value.text != state.text) {
                        value = androidx.compose.ui.text.input.TextFieldValue(state.text, androidx.compose.ui.text.TextRange(state.text.length))
                    }
                }
                androidx.compose.foundation.text.BasicTextField(
                    // клавиатура может дописать подчёркнутое слово уже после «Отправить»: оно не должно вернуться черновиком
                    value, {
                        if (state.open && !state.submitting) {
                            value = it
                            if (it.text != state.text) state.text = it.text
                        }
                    },
                    readOnly = state.submitting,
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
                    LaunchedEffect(state.submitting) { if (state.submitting) asking = false }
                    // с текстом «Отмена» спрашивает: стереть набранное одним касанием легко по ошибке (iOS #1332)
                    if (asking && !state.submitting) androidx.compose.material3.AlertDialog(
                        onDismissRequest = { asking = false },
                        title = { Text(stringResource(R.string.draft_keep_title)) },
                        dismissButton = { TextButton(onClick = { asking = false; state.text = ""; onDismiss() },
                            modifier = Modifier.testTag("draft-delete")) { Text(stringResource(R.string.draft_delete)) } },
                        confirmButton = { TextButton(onClick = { asking = false; onDismiss() },
                            modifier = Modifier.testTag("draft-keep")) { Text(stringResource(R.string.draft_keep)) } },
                    )
                    if (state.submitting) {
                        TextButton(onClick = onDismiss, colors = buttons, modifier = Modifier.testTag("compose-hide")) {
                            Text(stringResource(R.string.compose_hide), fontFamily = FontFamily.Monospace)
                        }
                    } else {
                        TextButton(onClick = { if (state.text.isEmpty()) onDismiss() else asking = true }, colors = buttons,
                            modifier = Modifier.testTag("compose-cancel")) { Text(stringResource(R.string.cancel), fontFamily = FontFamily.Monospace) }
                    }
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
                   draftWaiting: Boolean = false) {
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
                // точка — ждёт неотправленный черновик (iOS DraftDot)
                KeyCap(null, one, icon = Icons.Outlined.EditNote, description = stringResource(R.string.key_compose), onClick = onCompose,
                    state = if (draftWaiting) stringResource(R.string.draft_waiting) else null, dot = draftWaiting)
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
    state: String? = null,
    dot: Boolean = false,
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
            .semantics { role = Role.Button; if (description != null) contentDescription = description; this.selected = selected
                if (state != null) stateDescription = state },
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

/** Экран терминала одной сессии: эмулятор Termux поверх [PaneController]. */
@Composable
fun TerminalScreen(title: String, controller: PaneController, subtitle: String? = null, side: String? = null, onBack: (() -> Unit)? = null, stream: dev.agdroid.ssh.PresentStream? = null,
                   header: @Composable () -> Unit = {}, actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
                   switchPane: ((Int) -> Unit)? = null,
                   /** Где хранить «Текст» этой панели: черновики хоста, имя панели и сессии. */
                   drafts: dev.agdroid.core.ComposeDrafts? = null, draftPane: String? = null, draftSession: String? = null,
                   /** Открыть оригинал картинки с мака по пути; ответ — открылся ли (иначе показываем превью). */
                   openOriginal: ((String, (Boolean) -> Unit) -> Unit)? = null,
                   /** Дополнительный признак перекрытия терминала (страница/вопрос) для тестов. */
                   coveredOverlay: Boolean = false) {
    val original = androidx.compose.runtime.rememberUpdatedState(openOriginal)
    val context = LocalContext.current
    val phase by controller.state.collectAsState()
    val presenceOk by controller.presence.collectAsState()
    var ctrl by remember { mutableStateOf(false) }
    val holder = remember { arrayOfNulls<TerminalView>(1) }
    val hold = remember(controller) { ReplayHold { holder[0] } }
    val session = remember(controller) {
        TerminalSession(controller, 5000, SessionClient(context, hold::output) { holder[0] }).also { s ->
            s.setRoleListener { controller.onRoleReport(it) }
        }
    }
    DisposableEffect(controller) {
        controller.onRedraw = { holder[0]?.post { hold.reprint() } }
        onDispose { controller.onRedraw = null; hold.stop(); controller.close() }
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

    // видимая (не скрытая) страница или вопрос поверх терминала: клавиатура, открытие «Текста» и Return уступают
    val visiblePages = stream?.pages?.shown?.collectAsState()?.value?.any { !it.state.hidden } == true
    val covered = coveredOverlay || visiblePages || askShown
    val inputOpen = phase == PaneController.Phase.Live && presenceOk && !covered
    val coveredOverlayNow = androidx.compose.runtime.rememberUpdatedState(coveredOverlay)
    // Один согласованный снимок `(covered, epoch)` без задержки рекомпозиции, включая проверки на потоке записи перед I/O.
    fun liveCoverage(): dev.agdroid.ssh.PresentStream.Coverage {
        val snap = stream?.coverage() ?: dev.agdroid.ssh.PresentStream.Coverage(false, 0L)
        return if (coveredOverlayNow.value) snap.copy(covered = true) else snap
    }
    fun isCoveredLive(): Boolean = liveCoverage().covered

    LaunchedEffect(covered) {
        val view = holder[0] ?: return@LaunchedEffect
        if (covered && view.hasFocus()) {
            context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
            view.clearFocus()
        }
    }

    val compose = remember(controller) { ComposeState(atBottom = ComposePrefs.atBottom(context), drafts, draftPane.orEmpty(), draftSession.orEmpty()) }
    val bars = remember(controller) { PageBars() }
    val scope = rememberCoroutineScope()
    val returnGen = remember(controller) { java.util.concurrent.atomic.AtomicLong(0L) }
    data class SendToken(val input: PaneController.InputToken, val returnGen: Long, val coverEpoch: Long)

    fun enqueueDraft(text: String, onSettled: (SendToken?, ComposeOutcome) -> Unit): Boolean {
        val gen = returnGen.get()
        val snap = liveCoverage()
        if (snap.covered) return false
        val formatted = session.emulator?.formatPaste(text)
        if (formatted.isNullOrEmpty()) return false
        val sub = compose.activePending()
        return controller.writeUser(
            formatted.toByteArray(Charsets.UTF_8),
            beforeWrite = { !isCoveredLive() },
        ) { outcome ->
            val composeOutcome = when (outcome) {
                is PaneController.WriteOutcome.Written -> ComposeOutcome.WRITTEN
                PaneController.WriteOutcome.Discarded -> ComposeOutcome.DISCARDED
                PaneController.WriteOutcome.Failed -> ComposeOutcome.FAILED
            }
            // Фиксируем итог в общем ComposeDrafts ровно один раз прямо на потоке записи: работает даже после dispose.
            if (sub != null) compose.settleInStore(sub, composeOutcome)
            scope.launch {
                val token = (outcome as? PaneController.WriteOutcome.Written)?.token
                if (token != null) hold.release()
                val now = liveCoverage()
                val sendToken = if (
                    token != null &&
                    returnGen.get() == gen &&
                    !now.covered &&
                    now.epoch == snap.epoch
                ) SendToken(token, gen, snap.epoch) else null
                onSettled(sendToken, composeOutcome)
            }
        } != null
    }
    val sender = remember(session, controller) {
        dev.agdroid.core.ComposeSend<SendToken, ComposeOutcome>(
            paste = ::enqueueDraft, // с bracketed paste одним куском; Return ставится только после write+flush
            enter = { sendToken ->
                // Один согласованный снимок `(covered, epoch)` перепроверяется при постановке и на dequeue перед I/O.
                controller.writeUser(
                    "\r".toByteArray(),
                    expected = sendToken.input,
                    beforeWrite = {
                        val now = liveCoverage()
                        returnGen.get() == sendToken.returnGen &&
                            !now.covered &&
                            now.epoch == sendToken.coverEpoch
                    },
                )
            },
            later = { ms, action -> val job = scope.launch { delay(ms); action() }; { job.cancel() } },
        )
    }
    fun cancelFollowUpReturn() {
        returnGen.incrementAndGet()
        sender.cancelReturn()
    }
    // Enter после вставки уходит, только пока панель ведёт телефон, аренда подтверждена и терминал не перекрыт
    LaunchedEffect(phase, presenceOk) { if (phase != PaneController.Phase.Live || !presenceOk) { returnGen.incrementAndGet(); sender.drop() } }
    LaunchedEffect(covered) { if (covered) cancelFollowUpReturn() }
    LaunchedEffect(stream) {
        if (stream != null) {
            launch { stream.pages.shown.collect { pages -> if (pages.any { !it.state.hidden }) cancelFollowUpReturn() } }
            launch { stream.ask.collect { ask -> if (ask != null) cancelFollowUpReturn() } }
        }
    }
    // курсор терминала прячется, пока каретка — в «Тексте» (iOS #1295)
    LaunchedEffect(compose.open) { holder[0]?.setCursorHidden(compose.open) }
    // схему Termux эффект выше обновит позже этой композиции: цвета мака берём из его темы напрямую
    val palette = TerminalColors.COLOR_SCHEME.mDefaultColors
    val background = look?.background?.let(::hostColor) ?: palette[com.termux.terminal.TextStyle.COLOR_INDEX_BACKGROUND]
    // тот же порог читаемости, что у текста терминала; цвета мака не трогаем, как и в самом терминале
    val foreground = look?.foreground?.let(::hostColor)
        ?: com.termux.view.ContrastFloor.raise(palette[com.termux.terminal.TextStyle.COLOR_INDEX_FOREGROUND], background)

    TerminalChrome(
        title = title, phase = phase, ctrl = ctrl, subtitle = subtitle, side = side, onBack = onBack, agentStatus = agentStatus,
        compose = compose, composeSends = ComposePrefs.sends(context), covered = covered, isCoveredNow = ::isCoveredLive, opening = hold.opening, expandOverlay = visiblePages && bars.hidden,
        inputOpen = inputOpen,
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
        onPaste = { hold.release(); SessionClient(context) { holder[0] }.onPasteTextFromClipboard(session) },
        onKeyboard = {
            val view = holder[0] ?: return@TerminalChrome
            val imm = context.getSystemService(InputMethodManager::class.java)
            val shown = androidx.core.view.ViewCompat.getRootWindowInsets(view)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime()) == true
            if (shown) imm.hideSoftInputFromWindow(view.windowToken, 0) else { view.requestFocus(); imm.showSoftInput(view, 0) }
        },
        onCtrl = { ctrl = !ctrl },
        onCompose = { text, send, done ->
            val accepted = if (send) sender.send(text, done) else enqueueDraft(text) { _, outcome -> done(outcome) }
            if (!accepted) done(ComposeOutcome.DISCARDED)
        },
        onComposeDismiss = { cancelFollowUpReturn() },
        onKey = { key ->
            hold.release()
            val view = holder[0]
            when {
                key.bytes != null -> session.write(key.bytes.toByteArray(), 0, key.bytes.length)
                view != null -> view.handleKeyCode(key.keyCode, 0)
            }
        },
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
                    setTerminalViewClient(ViewClient(this, readCtrl = { ctrl.also { if (it) ctrl = false } }, zoomable = { zoomable.value }, onImage = { viewed = it }, onLink = { asked = it }, openOriginal = { original.value }))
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

private class SessionClient(private val context: Context, private val output: () -> Unit = {}, private val view: () -> TerminalView?) : TerminalSessionClient {
    override fun onTextChanged(changedSession: TerminalSession) { output(); view()?.onScreenUpdated() }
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
