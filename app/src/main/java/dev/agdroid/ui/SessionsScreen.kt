package dev.agdroid.ui

import android.content.Context

import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.delay
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TextField
import androidx.compose.material3.LocalContentColor
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.AddToQueue
import androidx.compose.material.icons.outlined.CloseFullscreen
import androidx.compose.material.icons.outlined.DisabledByDefault
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material.icons.outlined.FilterList
import dev.agdroid.core.UiText
import dev.agdroid.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.ui.draw.alpha
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.VerticalSplit
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.SessionRow
import dev.agdroid.ssh.CatalogStream
import kotlinx.serialization.json.JsonPrimitive

/** Подпись и цвет статуса сессии: ждёт / готово / идёт. */
fun statusLabel(s: CatalogSession): Pair<Int, Color>? = when {
    s.question != null -> R.string.status_question to StatusColors.blocked
    s.status?.state == "blocked" -> R.string.status_blocked to StatusColors.blocked
    s.status?.state == "completed" -> R.string.status_completed to StatusColors.completed
    s.status?.state == "active" -> R.string.status_active to StatusColors.active
    !s.isLive -> R.string.status_ended to StatusColors.ended
    else -> null
}

/** Сессия подходит под строку поиска: имя, родитель или контекст. */
fun SessionRow.Item.matches(query: String): Boolean {
    val q = query.trim()
    if (q.isEmpty()) return true
    return listOfNotNull(session.name, parentName, session.context).any { it.contains(q, ignoreCase = true) }
}

/** Отрезки фильтра «занятые или изменённые за последние N минут», как в iOS. */
val recentSpans = listOf(5, 15, 60)

/**
 * Выбор в меню фильтра: все, отмеченные флагом или недавние. Запоминается на всё приложение и переживает
 * перезапуск, как `@AppStorage("sessionsShown")` в iOS (SessionsView.Shown).
 */
object SessionsShown {
    const val ALL = "all"
    const val FLAGGED = "flagged"
    val choices = listOf(ALL, FLAGGED) + recentSpans.map { it.toString() }
    private const val PREFS = "settings"
    private const val KEY = "sessionsShown"

    fun read(c: Context): String = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.takeIf { it in choices } ?: ALL

    fun write(c: Context, choice: String) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, choice).apply()

    /** Под фильтром по флагу «Ждут вас» тоже сужается до отмеченных (iOS `FlaggedNeedsYou`); по умолчанию выключено. */
    fun flaggedNeedsYou(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("flaggedNeedsYou", false)

    fun setFlaggedNeedsYou(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("flaggedNeedsYou", on).apply()

    /** Панели окон мака под списком (iOS `ShowSidebarPanels`, 78c157cf): по умолчанию выключены, и страниц с мака не грузим. */
    fun sidebarPanels(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("sidebarPanels", false)

    fun setSidebarPanels(c: Context, on: Boolean) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("sidebarPanels", on).apply()
}

/**
 * Сессия занята или меняла статус после [cutoff] (epoch-секунды): статус не «простаивает»
 * или `statusSince` не раньше отсечки. Как `isBusyOrChanged` в iOS.
 */
fun SessionRow.Item.busyOrChanged(cutoff: Double): Boolean =
    (session.status != null && session.status.state != "idle") || (session.statusSince?.let { it >= cutoff } ?: false)

/**
 * Что показать после поиска, фильтров и свёрнутых папок. Заголовок без видимых сессий убираем; свёрнутая папка
 * остаётся заголовком (без поиска), чтобы её можно было развернуть. При поиске и фильтре папки не сворачиваются, как в iOS.
 * С [flagged] в папках остаются только отмеченные сессии, компаньон стоит отдельно как «родитель › компаньон»,
 * а «Ждут вас» сужается, только если включено [flaggedNeedsYou] (iOS `SessionList.narrowed`, `FlaggedNeedsYou`).
 */
/** Ключ в наборе свёрток: раздел «Усыплённые» раскрыт. */
const val SNOOZED_OPEN = "\u0000snoozed-open"

/** Ключ свёрнутого окна мака в наборе свёрток. */
fun windowFold(id: String) = "\u0000window:$id"

/** Сколько ждущих сессий без флага уйдёт из «Ждут вас» под фильтром по флагу. */
fun hiddenFromNeedsYou(rows: List<SessionRow>): Int {
    var section: SessionRow.Kind? = null
    return rows.count { r ->
        if (r is SessionRow.Header) section = r.kind
        r is SessionRow.Item && (r.section ?: section) == SessionRow.Kind.NEEDS_YOU && r.session.flagged != true
    }
}

fun visibleRows(rows: List<SessionRow>, query: String, folded: Set<String>, cutoff: Double? = null, flagged: Boolean = false,
                flaggedNeedsYou: Boolean = false): List<SessionRow> {
    val searching = query.isNotBlank() || cutoff != null || flagged
    val out = mutableListOf<SessionRow>()
    var window: SessionRow.Header? = null
    var header: SessionRow.Header? = null
    var hidden = false
    var windowFolded = false
    var section: SessionRow.Kind? = null
    for (r in rows) when (r) {
        is SessionRow.Header -> { section = r.kind; when {
            // свёрнутое окно — один заголовок, его папки и сессии скрыты; поиск и фильтр окна не сворачивают, как в iOS
            r.kind == SessionRow.Kind.WINDOW -> {
                windowFolded = !searching && r.key != null && windowFold(r.key) in folded
                if (windowFolded) { out += r; window = null } else window = r
                header = null; hidden = false
            }
            windowFolded && r.kind == SessionRow.Kind.WORKSPACE -> {}
            // «Усыплённые» свёрнуты, пока их не раскрыли (iOS `snoozedFolded`); фильтр показывает их раскрытыми
            r.kind == SessionRow.Kind.SNOOZED -> { window = null; windowFolded = false
                if (!searching && SNOOZED_OPEN !in folded) { out += r; header = null; hidden = true } else { header = r; hidden = false } }
            !searching && r.kind == SessionRow.Kind.WORKSPACE && r.title in folded -> {
                window?.let { out += it }; window = null
                out += r; header = null; hidden = true
            }
            else -> { header = r; hidden = false }
        } }
        is SessionRow.Item -> {
            val needs = (r.section ?: section) == SessionRow.Kind.NEEDS_YOU
            if (r.section != null && header != null && header.kind != r.section) header = null
            val item = if (flagged && !needs) r.copy(indent = 0, parentName = r.companionOf) else r
            if (flagged && (!needs || flaggedNeedsYou) && item.session.flagged != true) continue
            if (hidden || (windowFolded && !needs) || !item.matches(query) || (cutoff != null && !item.busyOrChanged(cutoff))) continue
            window?.let { out += it }; window = null
            header?.let { out += it }; header = null
            out += item
        }
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionsScreen(
    title: String,
    state: CatalogStream.State,
    onOpen: (SessionRow.Item) -> Unit,
    onRetry: () -> Unit,
    onForget: () -> Unit,
    onRenameHost: (() -> Unit)? = null,
    onQuestion: (SessionRow.Item) -> Unit = onOpen,
    onBack: (() -> Unit)? = null,
    rowActions: (SessionRow.Item) -> List<RowAction> = { emptyList() },
    onRowAction: (RowAction, SessionRow.Item) -> Unit = { _, _ -> },
    /** Срок ([preset]) или режим ([wake]) snooze строки; меняется snooze владельца (своей или родителя). */
    onSnooze: (SessionRow.Item, String?, dev.agdroid.core.SnoozeWake?) -> Unit = { _, _, _ -> },
    onNewSession: (() -> Unit)? = null,
    /** Пункт меню строки «открыть в другом размере» (iOS #1301): его надпись и действие; null — пункта нет. */
    otherSize: Int? = null,
    onOpenOtherSize: (SessionRow.Item) -> Unit = {},
    /** Свёрнутые окна и папки хоста: живут между запусками, как в iOS (`HostSessions.foldedWindows`). */
    initialFolded: Set<String> = emptySet(),
    onFolded: (Set<String>) -> Unit = {},
    /** Страница панели окна мака (iOS #1372); null — дока панелей нет. */
    panelLink: ((dev.agdroid.core.Panels.Tab) -> dev.agdroid.ssh.PageLink)? = null,
    /** `reload`/`close` панели на маке; null — мак сейчас команд не принимает. */
    onPanelCommand: ((String, dev.agdroid.core.Panels.Tab) -> Unit)? = null,
    /** Док свёрнут и выбранная вкладка: живут между запусками, свои у каждого хоста, как в iOS. */
    initialPanelFolded: Boolean = true,
    onPanelFolded: (Boolean) -> Unit = {},
    initialPanelTab: String? = null,
    onPanelTab: (String?) -> Unit = {},
) {
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var folded by rememberSaveable { mutableStateOf(initialFolded) }
    var menu by remember { mutableStateOf(false) }
    var filterMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var shown by remember { mutableStateOf(SessionsShown.read(context)) }
    val within = shown.toIntOrNull()
    val flaggedOnly = shown == SessionsShown.FLAGGED
    // читается при каждом показе: настройку меняют на другом экране
    val flaggedNeedsYou = SessionsShown.flaggedNeedsYou(context)
    val sidebarPanels = SessionsShown.sidebarPanels(context)
    // ждущая сессия не пропадает молча: фильтр говорит, сколько их скрыто (iOS SessionsView)
    val hiddenWaiting = if (flaggedNeedsYou) hiddenFromNeedsYou(state.rows) else 0
    // часы для фильтра: отсечка сдвигается, даже когда каталог молчит
    val now by produceState(System.currentTimeMillis(), within) { while (within != null) { delay(30_000); value = System.currentTimeMillis() } }
    val cutoff = within?.let { now / 1000.0 - it * 60 }
    Scaffold(
        modifier = Modifier.readableScreen(MaterialTheme.colorScheme.background),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sub = when (state.status) {
                            CatalogStream.Status.Live -> stringResource(R.string.sessions_connected)
                            CatalogStream.Status.Connecting -> stringResource(R.string.sessions_connecting)
                            is CatalogStream.Status.Retrying -> stringResource(R.string.sessions_reconnecting)
                            is CatalogStream.Status.Refused -> stringResource(R.string.sessions_refused_short)
                        }
                        Text(sub, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { onBack?.let { IconButton(onClick = it) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } } },
                actions = {
                    IconButton(onClick = { searching = !searching; if (!searching) query = "" }, modifier = Modifier.testTag("search-toggle")) {
                        Icon(if (searching) Icons.Outlined.Close else Icons.Outlined.Search, stringResource(if (searching) R.string.search_close else R.string.search))
                    }
                    Box {
                        IconButton(onClick = { filterMenu = true }, modifier = Modifier.testTag("filter")) {
                            Icon(Icons.Outlined.FilterList, stringResource(R.string.filter),
                                tint = if (shown != SessionsShown.ALL) StatusColors.blocked else LocalContentColor.current)
                        }
                        DropdownMenu(filterMenu, { filterMenu = false }) {
                            SessionsShown.choices.forEach { choice ->
                                DropdownMenuItem(
                                    text = { Column {
                                        Text(when (choice) {
                                            SessionsShown.ALL -> stringResource(R.string.filter_all)
                                            SessionsShown.FLAGGED -> stringResource(R.string.filter_flagged)
                                            else -> spanLabel(choice.toInt())
                                        })
                                        if (choice == SessionsShown.FLAGGED && hiddenWaiting > 0) Text(
                                            pluralStringResource(R.plurals.filter_flagged_hidden, hiddenWaiting, hiddenWaiting),
                                            style = MaterialTheme.typography.bodySmall, color = StatusColors.blocked,
                                            modifier = Modifier.testTag("filter-hidden-waiting"))
                                    } },
                                    leadingIcon = { if (shown == choice) Icon(Icons.Outlined.Check, null) else Spacer(Modifier.size(24.dp)) },
                                    onClick = { shown = choice; SessionsShown.write(context, choice); filterMenu = false },
                                    modifier = Modifier.testTag("filter:$choice"),
                                )
                            }
                        }
                    }
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more)) }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.refresh)) }, onClick = { menu = false; onRetry() })
                        onRenameHost?.let { rename -> DropdownMenuItem(text = { Text(stringResource(R.string.host_rename)) }, onClick = { menu = false; rename() },
                            modifier = Modifier.testTag("host-rename")) }
                        DropdownMenuItem(text = { Text(stringResource(R.string.forget)) }, onClick = { menu = false; onForget() })
                    }
                },
            )
        },
        // док панелей в нижней панели: кнопка «Новая сессия» встаёт над ним, а не на нём
        bottomBar = {
            val tabs = if (sidebarPanels && panelLink != null && state.status is CatalogStream.Status.Live) dev.agdroid.core.Panels.tabs(state.windows) else emptyList()
            var panelTab by remember { mutableStateOf(initialPanelTab) }
            var panelFolded by remember { mutableStateOf(initialPanelFolded) }
            // окна, которого мак больше не показывает, нет и среди вкладок
            LaunchedEffect(state.windows.map { it.first.id }) {
                if (panelTab != null && state.windows.isNotEmpty() && state.windows.none { it.first.id.equals(panelTab, ignoreCase = true) }) {
                    panelTab = null; onPanelTab(null)
                }
            }
            dev.agdroid.core.Panels.shown(tabs, panelTab, emptySet())?.let { shown ->
                PanelDock(tabs, shown, named = state.windows.size > 1, folded = panelFolded, live = true, hidden = searching,
                    onToggle = { panelFolded = !panelFolded; onPanelFolded(panelFolded) },
                    onChoose = { panelTab = it; onPanelTab(it) },
                    onCommand = onPanelCommand?.let { cmd -> { verb: String -> cmd(verb, shown) } },
                    link = panelLink!!)
            }
        },
        floatingActionButton = {
            if (onNewSession != null) androidx.compose.material3.ExtendedFloatingActionButton(onClick = onNewSession,
                icon = { Icon(Icons.Outlined.Add, null) }, text = { Text(stringResource(R.string.new_session)) },
                modifier = Modifier.testTag("sessions-new"))
        },
    ) { inner ->
        PullToRefreshBox(isRefreshing = false, onRefresh = onRetry, modifier = Modifier.padding(inner).fillMaxSize()) {
            val rows = visibleRows(state.rows, query, folded, cutoff, flaggedOnly, flaggedNeedsYou)
            Column(Modifier.fillMaxSize()) {
            // поле поиска над списком: иначе список, прокрученный к первому разделу, прячет его выше экрана
            if (searching) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                TextField(query, { query = it }, singleLine = true, placeholder = { Text(stringResource(R.string.search_hint)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) }, shape = RoundedCornerShape(28.dp),
                    colors = TextFieldDefaults.colors(focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).focusRequester(focus).testTag("search"))
            }
            // место под кнопку «Новая сессия»: она не закрывает последнюю строку
            LazyColumn(Modifier.fillMaxSize().readable().testTag("sessions"),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = if (onNewSession != null) 88.dp else 0.dp)) {
                statusBanner(state)?.let { (t, retry) ->
                    item {
                        val text = t.get(LocalContext.current)
                        Surface(color = MaterialTheme.colorScheme.tertiaryContainer, shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Icon(Icons.Outlined.Sync, null)
                                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).testTag("status"))
                                if (retry) OutlinedButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
                            }
                        }
                    }
                }
                // сессии этих окон не показаны: без причины их сочли бы закрытыми (iOS SessionsView `sessions-refusal`)
                items(state.refused, key = { "refused:${it.first.id}" }) { (window, reason) ->
                    val text = reason.get(LocalContext.current)
                    Text(if (state.windows.size + state.refused.size > 1) "${window.name}: $text" else text,
                        Modifier.padding(16.dp).testTag("window-refused"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (state.status == CatalogStream.Status.Live && state.rows.none { it is SessionRow.Item }) {
                    if (state.loading) item {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { androidx.compose.material3.CircularProgressIndicator() }
                    }
                    else if (state.refused.isEmpty()) item { Text(stringResource(R.string.sessions_none), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                if (query.isNotBlank() && rows.none { it is SessionRow.Item }) {
                    item { Text(stringResource(R.string.search_nothing, query), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                } else if (shown != SessionsShown.ALL && state.rows.any { it is SessionRow.Item } && rows.none { it is SessionRow.Item }) {
                    item {
                        val text = if (flaggedOnly) stringResource(R.string.filter_flagged_none) else stringResource(R.string.filter_nothing, spanLabel(within!!))
                        Text(text, Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val groups = groupPositions(rows)
                itemsIndexed(rows, key = { i, r -> rowKey(rows, i, r) }) { i, row ->
                    when (row) {
                        is SessionRow.Header -> {
                            val key = when {
                                row.kind == SessionRow.Kind.SNOOZED -> SNOOZED_OPEN
                                row.kind == SessionRow.Kind.WINDOW && row.key != null -> windowFold(row.key)
                                else -> row.title
                            }
                            val isFolded = if (row.kind == SessionRow.Kind.SNOOZED) key !in folded else key in folded
                            val narrowing = query.isNotBlank() || cutoff != null || flaggedOnly
                            SectionHeader(row, isFolded, foldable = !(narrowing && row.kind != SessionRow.Kind.WORKSPACE), fresh = state.fresh) {
                                folded = if (key in folded) folded - key else folded + key
                                onFolded(folded - SNOOZED_OPEN)
                            }
                        }
                        is SessionRow.Item -> {
                            val section = row.section ?: sectionOf(rows, i)?.kind
                            val needs = section == SessionRow.Kind.NEEDS_YOU
                            // под Flagged отмечены все строки: без флажка, как на маке; «Ждут вас» свой держит
                            SessionItem(row, needs, groups[i], onOpen, onQuestion, plainIcon = flaggedOnly && !needs,
                                actions = rowActions(row), onAction = { onRowAction(it, row) },
                                snoozedAt = if (section == SessionRow.Kind.SNOOZED) now / 1000.0 else null,
                                changedSince = cutoff, nowMs = now,
                                onSnooze = { preset, wake -> onSnooze(row, preset, wake) },
                                // терминальная, живая, из свежего каталога (iOS `sizable`)
                                otherSize = otherSize?.takeIf { row.session.openable && state.fresh }, onOtherSize = { onOpenOtherSize(row) },
                                fresh = state.fresh)
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun spanLabel(minutes: Int): String = stringResource(when (minutes) { 5 -> R.string.filter_5; 15 -> R.string.filter_15; else -> R.string.filter_60 })

/** Место строки в карточке-группе: подряд идущие сессии одного раздела — одна карточка. Для заголовков (0, 1). */
fun groupPositions(rows: List<SessionRow>): List<Pair<Int, Int>> {
    val out = MutableList(rows.size) { 0 to 1 }
    var i = 0
    while (i < rows.size) {
        val first = rows[i] as? SessionRow.Item
        if (first == null) { i++; continue }
        val sec = first.section
        var j = i
        while (j < rows.size) {
            val item = rows[j] as? SessionRow.Item ?: break
            if (item.section != sec) break
            j++
        }
        for (k in i until j) out[k] = (k - i) to (j - i)
        i = j
    }
    return out
}

private fun statusBanner(state: CatalogStream.State): Pair<UiText, Boolean>? = when (val s = state.status) {
    CatalogStream.Status.Connecting -> UiText.of(R.string.banner_connecting) to false
    CatalogStream.Status.Live -> null
    is CatalogStream.Status.Retrying -> UiText.of(R.string.banner_retrying, s.reason) to true
    is CatalogStream.Status.Refused -> s.reason to true
}

private fun sectionOf(rows: List<SessionRow>, index: Int): SessionRow.Header? =
    rows.subList(0, index + 1).lastOrNull { it is SessionRow.Header } as? SessionRow.Header

@Composable
private fun SectionHeader(h: SessionRow.Header, folded: Boolean, foldable: Boolean = true, fresh: Boolean = true, onToggle: () -> Unit) {
    when (h.kind) {
        SessionRow.Kind.SNOOZED -> Row(
            Modifier.fillMaxWidth().clickable(enabled = foldable, onClick = onToggle).padding(start = 28.dp, end = 24.dp, top = 20.dp, bottom = 6.dp)
                .testTag("sessions-snoozed"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.Bedtime, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.snoozed_title, h.title.toIntOrNull() ?: 0), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (foldable) Icon(Icons.Outlined.ExpandMore, stringResource(if (folded) R.string.expand else R.string.collapse),
                Modifier.size(20.dp).rotate(if (folded) -90f else 0f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SessionRow.Kind.NEEDS_YOU -> Text(
            stringResource(R.string.needs_you).uppercase(), style = MaterialTheme.typography.labelLarge, color = StatusColors.blocked, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 28.dp, top = 12.dp, bottom = 6.dp),
        )
        SessionRow.Kind.WINDOW -> Row(
            Modifier.fillMaxWidth().clickable(enabled = foldable, onClick = onToggle).padding(start = 16.dp, end = 24.dp, top = 20.dp, bottom = 4.dp)
                .testTag("window:${h.key}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(h.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                // пока каталог не свежий, худший статус может быть устаревшим — не показываем (iOS `catalog.fresh`)
                if (fresh) h.worst?.let { w ->
                    Spacer(Modifier.width(8.dp))
                    StatusMark(w)
                }
            }
            if (foldable) Icon(Icons.Outlined.ExpandMore, stringResource(if (folded) R.string.expand else R.string.collapse),
                Modifier.size(20.dp).rotate(if (folded) -90f else 0f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SessionRow.Kind.WORKSPACE -> Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(start = 28.dp, end = 24.dp, top = 12.dp, bottom = 6.dp).testTag("workspace:${h.title}"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tint = tintColor(h.tint)
            Icon(Icons.Outlined.GridView, null, Modifier.size(14.dp), tint = tint ?: MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(8.dp))
            Text(h.title, style = MaterialTheme.typography.labelLarge, color = tint ?: MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Icon(Icons.Outlined.ExpandMore, stringResource(if (folded) R.string.expand else R.string.collapse), Modifier.size(20.dp).rotate(if (folded) -90f else 0f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Папка сессии для подписи; домашняя (`/Users/<имя>`) ничего не сообщает — её не показываем. */
fun folderOf(cwd: String): String? {
    val parts = cwd.trimEnd('/').split('/').filter { it.isNotEmpty() }
    if (parts.size <= 2 && parts.firstOrNull() in setOf("Users", "home")) return null
    return parts.lastOrNull()
}

private fun sessionIcon(s: CatalogSession): ImageVector = when {
    s.page != null -> Icons.AutoMirrored.Outlined.ListAlt
    s.panes.size > 1 && s.axis == "horizontal" -> Icons.Outlined.ViewAgenda
    s.panes.size > 1 -> Icons.Outlined.VerticalSplit
    else -> Icons.Outlined.Terminal
}

@Composable
private fun SessionItem(row: SessionRow.Item, needs: Boolean, group: Pair<Int, Int>, onOpen: (SessionRow.Item) -> Unit, onQuestion: (SessionRow.Item) -> Unit,
                        plainIcon: Boolean = false, actions: List<RowAction> = emptyList(), onAction: (RowAction) -> Unit = {},
                        snoozedAt: Double? = null, onSnooze: (String?, dev.agdroid.core.SnoozeWake?) -> Unit = { _, _ -> },
                        changedSince: Double? = null, nowMs: Long = 0, otherSize: Int? = null, onOtherSize: () -> Unit = {}, fresh: Boolean = true) {
    var menu by remember { mutableStateOf(false) }
    // подменю: сроки snooze или режим пробуждения — на месте основного меню, как вложенное меню Material
    var sub by remember { mutableStateOf<RowAction?>(null) }
    val parent = row.snooze != null && !row.snooze.owner.equals(row.session.id, ignoreCase = true)
    // меню привязано к точке нажатия, а не ко всей строке: строка во всю ширину прижимала его к краю экрана,
    // а от точки Compose открывает меню вправо или, если не помещается, влево от пальца
    var press by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    Box(Modifier.pointerInput(Unit) {
        awaitEachGesture { press = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position }
    }) {
    SessionItemRow(row, needs, group, onOpen, onQuestion, plainIcon, onLongClick = if (actions.isEmpty() && otherSize == null) null else ({ sub = null; menu = true }), snoozedAt = snoozedAt,
        changedSince = changedSince, nowMs = nowMs, fresh = fresh)
    // долгое нажатие: действия с сессией на маке (iOS contextMenu)
    Box(Modifier.offset { IntOffset(press.x.toInt(), press.y.toInt()) }) {
    DropdownMenu(menu, { menu = false }) {
        when (sub) {
            RowAction.SNOOZE -> dev.agdroid.core.Snooze.PRESETS.forEach { preset ->
                DropdownMenuItem(text = { Text(stringResource(presetLabel(preset))) }, onClick = { menu = false; onSnooze(preset, null) },
                    modifier = Modifier.testTag("snooze:$preset"))
            }
            RowAction.WAKE_MODE -> dev.agdroid.core.SnoozeWake.entries.forEach { mode ->
                DropdownMenuItem(text = { Text(stringResource(wakeLabel(mode))) }, onClick = { menu = false; onSnooze(null, mode) },
                    leadingIcon = { androidx.compose.material3.RadioButton(row.snooze?.mode == mode, null) }, modifier = Modifier.testTag("wake:$mode"))
            }
            else -> {
              otherSize?.let { label ->
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = { menu = false; onOtherSize() }, modifier = Modifier.testTag("row-other-size"),
                    leadingIcon = { Icon(if (label == R.string.open_phone_size_once) Icons.Outlined.CloseFullscreen else Icons.Outlined.OpenInFull, null) })
                if (actions.isNotEmpty()) androidx.compose.material3.HorizontalDivider()
              }
              actions.forEach { a ->
                val submenu = a == RowAction.SNOOZE || a == RowAction.WAKE_MODE
                DropdownMenuItem(
                    text = { Text(stringResource(when (a) {
                        RowAction.UNSNOOZE -> if (row.snooze?.wakesParent == true) R.string.unsnooze_parent else R.string.unsnooze
                        RowAction.SNOOZE -> if (parent) R.string.snooze_parent_for else R.string.snooze_for
                        RowAction.WAKE_MODE -> if (parent) R.string.wake_mode_parent else R.string.wake_mode
                        RowAction.RENAME -> R.string.session_rename
                        RowAction.DUPLICATE -> R.string.session_duplicate
                        RowAction.COMPANION -> R.string.session_companion
                        RowAction.FLAG -> if (row.session.flagged == true) R.string.session_unflag else R.string.session_flag
                        RowAction.CLOSE -> R.string.session_close
                    }), color = if (a == RowAction.CLOSE) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified) },
                    leadingIcon = { Icon(rowActionIcon(a), null, tint = if (a == RowAction.CLOSE) MaterialTheme.colorScheme.error else androidx.compose.material3.LocalContentColor.current) },
                    trailingIcon = if (submenu) ({ Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null) }) else null,
                    onClick = { if (submenu) sub = a else { menu = false; onAction(a) } },
                    modifier = Modifier.testTag("row-action:$a"),
                )
              }
            }
        }
    }
    }
    }
}

// значки — по SF Symbols меню строки в iOS (SessionsView.swift); у Material нет перечёркнутого флага, Unflag с тем же флагом
private fun rowActionIcon(a: RowAction) = when (a) {
    RowAction.UNSNOOZE -> Icons.Outlined.WbSunny
    RowAction.SNOOZE -> Icons.Outlined.Bedtime
    RowAction.WAKE_MODE -> Icons.Outlined.Notifications
    RowAction.RENAME -> Icons.Outlined.Edit
    RowAction.DUPLICATE -> Icons.Outlined.LibraryAdd
    RowAction.COMPANION -> Icons.Outlined.AddToQueue
    RowAction.FLAG -> Icons.Outlined.Flag
    RowAction.CLOSE -> Icons.Outlined.DisabledByDefault
}

private fun presetLabel(preset: String) = when (preset) {
    "1h" -> R.string.snooze_1h; "4h" -> R.string.snooze_4h; "8h" -> R.string.snooze_8h
    "1d" -> R.string.snooze_1d; "2d" -> R.string.snooze_2d; else -> R.string.snooze_1w
}

private fun wakeLabel(mode: dev.agdroid.core.SnoozeWake) = when (mode) {
    dev.agdroid.core.SnoozeWake.QUIET -> R.string.wake_quiet
    dev.agdroid.core.SnoozeWake.WHILE_BLOCKED -> R.string.wake_while
    dev.agdroid.core.SnoozeWake.ON_BLOCKED -> R.string.wake_on
}

/** «тихо · вернётся через 2 ч» под именем усыплённой строки (iOS `SnoozeReturnTime.backText`). */
@Composable
private fun snoozeLine(s: dev.agdroid.core.RowSnooze, now: Double): String {
    val mode = stringResource(when (s.mode) {
        dev.agdroid.core.SnoozeWake.QUIET -> R.string.wake_sum_quiet
        dev.agdroid.core.SnoozeWake.WHILE_BLOCKED -> R.string.wake_sum_while
        dev.agdroid.core.SnoozeWake.ON_BLOCKED -> R.string.wake_sum_on
    })
    val back = when (val b = dev.agdroid.core.Snooze.back(s.returns, now)) {
        is dev.agdroid.core.Snooze.Back.Minutes -> stringResource(R.string.back_min, b.n)
        is dev.agdroid.core.Snooze.Back.Hours -> stringResource(R.string.back_h, b.n)
        is dev.agdroid.core.Snooze.Back.At -> {
            val at = java.time.Instant.ofEpochMilli((b.epochSeconds * 1000).toLong()).atZone(java.time.ZoneId.systemDefault())
            val today = java.time.LocalDate.now()
            val time = at.format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))
            val days = java.time.temporal.ChronoUnit.DAYS.between(today, at.toLocalDate())
            when {
                days <= 0 -> time
                days == 1L -> stringResource(R.string.back_tomorrow, time)
                days < 7 -> at.format(java.time.format.DateTimeFormatter.ofPattern("EEE")) + " " + time
                else -> at.format(java.time.format.DateTimeFormatter.ofPattern("d MMM"))
            }
        }
    }
    return "$mode · $back"
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SessionItemRow(row: SessionRow.Item, needs: Boolean, group: Pair<Int, Int>, onOpen: (SessionRow.Item) -> Unit, onQuestion: (SessionRow.Item) -> Unit,
                           plainIcon: Boolean, onLongClick: (() -> Unit)?, snoozedAt: Double? = null,
                           changedSince: Double? = null, nowMs: Long = 0, fresh: Boolean = true) {
    val s = row.session
    val label = statusLabel(s)
    val enabled = s.openable || s.isPage || s.question != null
    val alpha = if (enabled) 1f else 0.5f
    val tint = tintColor(s.tint)
    // плотная строка, как в iOS: значок 20, имя 16 sp, подпись 13 sp, отступы 10 — вместо высокого ListItem
    Row(
        Modifier
            .groupedItem(group.first, group.second, dividerInset = 48.dp)
            .background(if (needs) StatusColors.blocked.copy(alpha = 0.12f) else Color.Transparent)
            // сессия с удержанным вопросом открывает карточку, а не терминал: открытие панели вернуло бы вопрос в Claude
            // бледная строка тоже нажимается: экран скажет, почему сессия не открылась
            .combinedClickable(onLongClick = onLongClick) { if (s.question != null) onQuestion(row) else onOpen(row) }
            .heightIn(min = 48.dp)
            .padding(start = 16.dp + (row.indent * 20).dp, end = 16.dp, top = 10.dp, bottom = 10.dp)
            .testTag("session:${s.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(sessionIcon(s), null, Modifier.size(20.dp), tint = (tint ?: MaterialTheme.colorScheme.onSurfaceVariant).copy(alpha = alpha))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val name = dev.agdroid.core.TextSymbols.plain(listOfNotNull(row.place, row.parentName?.let { "$it › ${s.name}" } ?: s.name).joinToString(" · "))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp, modifier = Modifier.weight(1f, fill = false),
                    color = (tint ?: MaterialTheme.colorScheme.onSurface).copy(alpha = alpha))
                // iOS заливает значок отмеченной сессии; у значков Material заливка почти не видна, поэтому флажок
                if (s.flagged == true && !plainIcon) {
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Filled.Flag, stringResource(R.string.flagged), Modifier.size(14.dp).testTag("flag:${s.id}"),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
                }
            }
            when {
                snoozedAt != null && row.snooze != null -> Text(snoozeLine(row.snooze, snoozedAt), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                s.question != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Outlined.HelpOutline, null, Modifier.size(13.dp), tint = StatusColors.blocked)
                    Spacer(Modifier.width(4.dp))
                    val title = (s.question.ask["title"] as? JsonPrimitive)?.content ?: stringResource(R.string.claude_question)
                    Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, color = StatusColors.blocked, fontSize = 13.sp)
                }
                else -> {
                    if (!s.context.isNullOrBlank() || folderOf(s.cwd) != null) {
                        val sub = listOfNotNull(s.context?.takeIf { it.isNotBlank() }, folderOf(s.cwd)).joinToString(" · ")
                        Text(sub, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha))
                    }
                    // истёкшую строку мак очищает сам; из устаревшего каталога очистка не дошла бы (iOS SessionsView)
                    s.info?.takeIf { fresh }?.let { InfoLine(it, alpha, Modifier.testTag("info:${s.id}")) }
                }
            }
        }
        // под фильтром «за N минут» — когда сменился статус (iOS SessionsView `row.changed(since:)`)
        s.statusSince?.takeIf { changedSince != null && it >= changedSince }?.let { since ->
            val ms = (since * 1000).toLong()
            Spacer(Modifier.width(8.dp))
            Text(if (nowMs - ms < 60_000) stringResource(R.string.host_seen_now)
                else android.text.format.DateUtils.getRelativeTimeSpanString(ms, nowMs, android.text.format.DateUtils.MINUTE_IN_MILLIS,
                    android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE).toString(),
                fontSize = 12.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("changed:${s.id}"))
        }
        label?.let { (id, base) ->
            // цвет и форму метки задаёт мак (iOS StatusMark); вопрос без статуса и завершённая — точкой
            val st = s.status?.takeIf { it.state != "idle" && s.isLive }
            val color = st?.color?.let(::tintColor) ?: base
            Spacer(Modifier.width(8.dp))
            Text(stringResource(id), fontSize = 12.sp, color = color)
            Spacer(Modifier.width(6.dp))
            if (st != null) StatusMark(st, Modifier.alpha(alpha), color = color)
            else Box(Modifier.size(8.dp).background(color.copy(alpha = alpha), CircleShape))
        }
    }
}

/** Постоянный ключ строки: сессия может стоять и в «Ждут вас», и в своей папке — различаем по разделу. */
private fun rowKey(rows: List<SessionRow>, index: Int, row: SessionRow): String {
    return when (row) {
        is SessionRow.Header -> "h:${row.kind}:${row.title}:$index"
        is SessionRow.Item -> {
            val tag = row.section?.name ?: rows.subList(0, index + 1).indexOfLast { it is SessionRow.Header }.toString()
            "s:$tag:${row.window}:${row.session.id}"
        }
    }
}
