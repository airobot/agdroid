package dev.agdroid.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DataObject
import androidx.compose.material.icons.outlined.Difference
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.agdroid.R
import dev.agdroid.core.FileListing
import dev.agdroid.core.FileTree
import dev.agdroid.core.FolderModel
import dev.agdroid.core.PageSource
import dev.agdroid.core.Presentation
import dev.agdroid.core.PresentationPage
import dev.agdroid.core.TextPage
import dev.agdroid.core.TextSeed
import dev.agdroid.core.TextState
import dev.agdroid.ssh.PageServeClient
import dev.agdroid.ssh.PanePages
import dev.agdroid.ssh.ReviewReplica
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Страница файлов ([PageSource.Folder]) и проверка папки ([review], iOS `PhoneFilesView`): связывает [FolderModel] с маком и
 * рисует список или файл перед ним.
 */
@Composable
fun FilesPane(
    page: PresentationPage, pages: PanePages, control: PageControl, active: Boolean, interactive: Boolean, modifier: Modifier = Modifier,
    onModel: (FolderModel?) -> Unit, onText: (TextController?) -> Unit,
    review: ReviewReplica? = null, onScreen: (ReviewScreen?) -> Unit = {}, onLeave: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val id = page.page
    val colors = pageColors(page.backgroundColor)
    val screen = remember(review) { review?.let { ReviewScreen(ctx, id, it, colors) } }
    val model = remember(id, review) {
        FolderModel((page.source as? PageSource.Folder)?.root.orEmpty(), CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext.job)),
            ask = { pages.folder(id, it) },
            onReport = { state, change -> pages.report(id, change) { it.copy(folder = state) } },
            onLoad = { load, error -> pages.report(id) { it.copy(load = load, error = error?.get(ctx)) } },
            words = { it.get(ctx) }, page = screen)
    }
    DisposableEffect(model) {
        onModel(model)
        control.reloadOriginal = model::reload
        onScreen(screen)
        screen?.folder = model
        // о своей загрузке страница проверки молчит: показан или нет — список
        screen?.onLoad = { l -> if (l.load == "failed") pages.report(id) { it.copy(load = l.load, error = l.error) } }
        screen?.onLeave = onLeave
        screen?.load()
        model.start(pages.folderLeftOff.remove(id))
        onDispose {
            model.leftOff?.let { pages.folderLeftOff[id] = it }
            model.close(); onModel(null); onText(null)
            onScreen(null); screen?.close()
        }
    }
    LaunchedEffect(screen, colors) { screen?.wear(colors) }
    LaunchedEffect(model, active) { model.setOnScreen(active) }
    FilesView(model, page, { path -> pages.fetch(id, path) }, active, interactive, modifier, onText, { pages.shown.value.any { it.page.page == id } }, screen) { text, address ->
        pages.report(id) { it.copy(text = text, address = address) }
    }
    screen?.link?.let { OutsideLink(it) { screen.link = null } }
}

/** Команда мака `openFile` или `diff`: итог, ответ, причина отказа. */
suspend fun FolderModel?.run(c: Presentation.PageCommand): Triple<Boolean, String?, String?> {
    if (this == null) return Triple(false, null, "the overlay is not a folder page")
    // мак ждёт 30 с, а за этой командой стоят следующие
    return withTimeoutOrNull(25_000) {
        if (c.action == "diff") diff(c.toggle).let { (ok, said) -> Triple(ok, said.takeIf { ok }, said.takeIf { !ok }) }
        else c.file.orEmpty().let { file -> openFile(file).let { Triple(it == null, file.takeIf { _ -> it == null }, it) } }
    } ?: Triple(false, null, "the page did not answer")
}

@Composable
internal fun FilesView(
    model: FolderModel, page: PresentationPage, fetch: (String) -> PageServeClient.Response, active: Boolean, interactive: Boolean,
    modifier: Modifier = Modifier, onText: (TextController?) -> Unit = {}, stillOpen: () -> Boolean = { false },
    review: ReviewScreen? = null, onShown: (TextState?, String?) -> Unit = { _, _ -> },
) {
    val v by model.view.collectAsState()
    val colors = pageColors(page.backgroundColor)
    val ink = Color(android.graphics.Color.parseColor(colors.foreground))
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current
    val front = v.front
    // широкая панель (планшет): список и файл рядом, как на маке, и возвращаться от файла не к чему
    var wide by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    // страница проверки лежит сверху: вся, когда рисует сам текст, список или редактор, иначе только её кнопки и карточки
    var room by remember { mutableStateOf(0f) }
    val isOpen = review?.inner == true
    val isWhole = review != null && (isOpen || front?.inReview == true || review.failure != null)
    val top = if (review == null) 0f else minOf(review.height, room * 0.6f)
    // под открытым списком или редактором ничего не сдвигается
    var under by remember { mutableStateOf(0f) }
    LaunchedEffect(top, isOpen) { if (!isOpen) under = top }
    BackHandler(enabled = active && interactive && front != null && !wide) { model.back() }
    BackHandler(enabled = active && interactive && isOpen) { review?.back() }
    // поле фильтра ушло с экрана: набранное дальше — уже не ему. Не по isOpen: фокус тогда у редактора в WebView, и он терял бы буквы
    LaunchedEffect(active, front == null) { if (!active || front != null) focus.clearFocus() }
    LaunchedEffect(v.scroll) {
        val at = v.tree.rows.indexOfFirst { it.path == v.tree.selected }
        if (at >= 0) list.scrollToItem(at, -list.layoutInfo.viewportSize.height / 3)
    }
    Column(modifier.fillMaxSize().onSizeChanged { wide = with(density) { it.width.toDp() } >= 840.dp }
        .background(Color(android.graphics.Color.parseColor(colors.background))).testTag("files")) {
        Box(Modifier.weight(1f).fillMaxWidth().onSizeChanged { room = with(density) { it.height.toDp().value } }) {
            Row(Modifier.fillMaxSize()) {
                if (wide || front == null) Box((if (wide) Modifier.width(LIST_WIDTH.dp) else Modifier.weight(1f).padding(top = under.dp)).fillMaxHeight()) {
                    val failure = v.failure
                    when {
                        v.listed -> FilesList(model, v, list, colors, ink)
                        failure != null -> Column(Modifier.fillMaxSize().padding(24.dp).testTag("page-error"), Arrangement.Center, Alignment.CenterHorizontally) {
                            Text(failure.get(LocalContext.current), color = ink, textAlign = TextAlign.Center)
                            Button(onClick = model::reload, Modifier.padding(top = 16.dp)) { Text(stringResource(R.string.page_reload)) }
                        }
                        else -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    }
                }
                if (wide) VerticalDivider(color = ink.copy(alpha = 0.15f))
                // одно место и рядом со списком, и перед ним: при повороте просмотрщик не создаётся заново
                if (front != null) Box(Modifier.weight(1f).fillMaxHeight().padding(top = under.dp)) {
                    FileFront(model, v, front, page, fetch, active && interactive && !isWhole, ink, onText, stillOpen, onShown)
                } else if (wide) Box(Modifier.weight(1f).fillMaxHeight().testTag("files-pick"), Alignment.Center) {
                    Text(stringResource(R.string.files_pick), color = ink.copy(alpha = 0.6f))
                }
            }
            // одно место для любого размера: иначе WebView переезжал бы и терял редактор
            if (review != null) Box(Modifier.padding(start = if (wide) (LIST_WIDTH + 1).dp else 0.dp).fillMaxWidth()
                .then(if (isWhole) Modifier.fillMaxHeight() else Modifier.height(top.dp))) { ReviewWeb(review, model::reload, showsLoading = false) }
        }
        Row(Modifier.fillMaxWidth()) {
            if (wide || front == null) Box(if (wide) Modifier.width(LIST_WIDTH.dp) else Modifier.weight(1f)) { TreeBar(model, v) }
            if (front != null) Box(Modifier.weight(1f)) { FileBar(model, v, front, canGoBack = !wide) }
        }
    }
}

private const val LIST_WIDTH = 360

/** Файл перед списком: сам или его изменения; под изменениями он остаётся, где был. */
@Composable
private fun FileFront(model: FolderModel, v: FolderModel.View, front: FolderModel.Front, page: PresentationPage, fetch: (String) -> PageServeClient.Response,
                      active: Boolean, ink: Color, onText: (TextController?) -> Unit, stillOpen: () -> Boolean, onShown: (TextState?, String?) -> Unit) {
    // перенос строк — для всех файлов, поиск — только для открытого
    val kept = remember { Kept() }
    val seen = front.isReady && front.message == null
    Box(Modifier.fillMaxSize()) {
        listOfNotNull(front.own, front.changes).forEach { shown ->
            val isTop = shown === front.shown
            key(front.path, shown.file, shown.patch != null) {
                // за краем, а не сжатый: сжатый терял бы прокрутку
                Box(Modifier.fillMaxSize().offscreen(!isTop || !seen)) {
                    FileViewer(shown, page, if (shown.patch != null) { _ -> PageServeClient.Response("text/plain", shown.patch.toByteArray()) } else fetch, v.root, isTop, active && isTop && seen,
                        v.seed.takeIf { front.changes == null || shown.patch != null }, kept, onText, stillOpen, onShown) { error -> model.loaded(shown, error) }
                }
            }
        }
        front.message?.let { Text(it.get(LocalContext.current), Modifier.align(Alignment.Center).padding(24.dp).testTag("files-message"), color = ink.copy(alpha = 0.6f), textAlign = TextAlign.Center) }
        if (!front.isReady) CircularProgressIndicator(Modifier.align(Alignment.Center).testTag("page-loading"))
    }
    if (front.shown == null) LaunchedEffect(front.path) { onText(null); onShown(null, null) }
    DisposableEffect(Unit) { onDispose { onText(null); onShown(null, null) } }
}

private class Kept { var wrap = false; var revision = 0 }

private fun Modifier.offscreen(hidden: Boolean) = alpha(if (hidden) 0f else 1f).layout { m, c ->
    val p = m.measure(c)
    layout(p.width, p.height) { p.place(if (hidden) p.width * 2 else 0, 0) }
}

/** Один файл или патч в том же просмотрщике, что у отдельной страницы. */
@Composable
private fun FileViewer(shown: FolderModel.Shown, page: PresentationPage, fetch: (String) -> PageServeClient.Response, root: String, isTop: Boolean, active: Boolean,
                       seed: TextSeed?, kept: Kept, onText: (TextController?) -> Unit, stillOpen: () -> Boolean, onShown: (TextState?, String?) -> Unit, onLoaded: (String?) -> Unit) {
    val isPatch = shown.patch != null
    val source = if (isPatch) PageSource.Text(shown.file, null) else PageSource.viewing(shown.file)
    val first = remember { shown.revision }
    val told by androidx.compose.runtime.rememberUpdatedState(onLoaded)
    val said by androidx.compose.runtime.rememberUpdatedState(onShown)
    val top by androidx.compose.runtime.rememberUpdatedState(isTop)
    val onLoad = { l: WebLoad, _: String? -> if (l.load != "loading") told(l.error) }
    if (source is PageSource.Text) {
        val text = remember {
            TextController(log = false, follow = false, path = shown.file, ofFile = isPatch, seed = seed ?: TextSeed(null, null, kept.wrap, kept.revision, !isPatch && TextPage.isTable(shown.file)))
        }
        // у прежнего файла остались свой перенос и поиск: перенос общий
        LaunchedEffect(isTop) {
            if (!isTop) return@LaunchedEffect
            onText(text); onShown(text.state.value, shown.file)
            if (text.state.value.wrap != kept.wrap && seed == null) text.setWrap(kept.wrap)
        }
        text.onChange = { s -> kept.wrap = s.wrap; kept.revision = maxOf(kept.revision, s.revision); if (top) said(s, shown.file) }
        var stepped by remember { mutableStateOf(false) }
        if (isPatch) LaunchedEffect(stepped) { if (stepped) text.stepChange(true) }
        TextPageView(page.copy(source = source, textLog = null), fetch, null, text, Modifier.fillMaxSize(), active, shown.revision) { l, path ->
            onLoad(l, path)
            if (l.load == "loaded") stepped = true
        }
    } else {
        LaunchedEffect(isTop) { if (isTop) { onText(null); onShown(null, shown.file) } }
        PageWeb(page.copy(source = source, javascript = false, navigation = false, markdownLinks = null), fetch, Modifier.fillMaxSize(), showNavigation = false,
            control = remember { PageControl() }, onLoad = onLoad, stillOpen = stillOpen, takesBack = false, again = shown.revision - first, root = root)
    }
}

/** Имя файла и папка, в которой он лежит, — в шапке страницы. */
@Composable
internal fun FileTitle(path: String, modifier: Modifier, isCopy: Boolean = false) = Column(modifier.testTag("files-title")) {
    Text(FileTree.shown(path.substringAfterLast('/')), maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.titleSmall)
    listOfNotNull(if (isCopy) stringResource(R.string.files_copy) else null, FileTree.parent(path).takeIf { it.isNotEmpty() }?.let(FileTree::shown)).takeIf { it.isNotEmpty() }?.let {
        Text(it.joinToString(" · "), maxLines = 1, overflow = TextOverflow.StartEllipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FilesList(model: FolderModel, v: FolderModel.View, list: LazyListState, colors: PageColors, ink: Color) {
    val focus = LocalFocusManager.current
    val tree = v.tree
    // список прокручивают, чтобы читать: клавиатура его закрывала бы
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) focus.clearFocus() }
    Column(Modifier.fillMaxSize()) {
        // набранное видно сразу, а не после ответа модели: иначе поле ввода теряет буквы
        var typed by remember { mutableStateOf(tree.filter) }
        // сверяем с моделью, а не с нарисованным: пока кадр рисовался, могли набрать ещё букву
        LaunchedEffect(tree.filter) { typed = model.view.value.tree.filter }
        OutlinedTextField(typed, { typed = it; model.filter(it) }, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).testTag("files-filter"), singleLine = true,
            placeholder = { Text(stringResource(R.string.files_filter)) },
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = { if (typed.isNotEmpty()) IconButton(onClick = { typed = ""; model.filter("") }) { Icon(Icons.Filled.Close, stringResource(R.string.files_filter_clear)) } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false), keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            colors = OutlinedTextFieldDefaults.colors(focusedTextColor = ink, unfocusedTextColor = ink, cursorColor = ink,
                unfocusedBorderColor = ink.copy(alpha = 0.3f), unfocusedPlaceholderColor = ink.copy(alpha = 0.6f), focusedPlaceholderColor = ink.copy(alpha = 0.6f),
                unfocusedLeadingIconColor = ink.copy(alpha = 0.6f), focusedLeadingIconColor = ink.copy(alpha = 0.6f), unfocusedTrailingIconColor = ink.copy(alpha = 0.6f), focusedTrailingIconColor = ink.copy(alpha = 0.6f)))
        if (tree.base.isNotEmpty()) Row(Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.files_whole)) { model.narrow("") }.heightIn(min = 48.dp).padding(horizontal = 12.dp).testTag("files-whole"),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.files_whole), Modifier.size(20.dp), tint = ink.copy(alpha = 0.6f))
            Text(FileTree.shown(tree.base), Modifier.padding(start = 12.dp), color = ink.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.StartEllipsis, style = MaterialTheme.typography.bodyMedium)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("files-list"), list) {
            items(tree.rows, key = { it.path }) { FileRow(model, v, it, colors, ink) }
        }
        val matches = tree.matches
        val note = v.refusal?.get(LocalContext.current) ?: listOfNotNull(
            when { matches == null -> null; matches == 0 -> stringResource(R.string.files_no_match); matches > FileTree.MAX_MATCHES -> stringResource(R.string.files_many, FileTree.MAX_MATCHES)
                else -> stringResource(R.string.files_matches, matches) },
            if (matches == null && tree.rows.isEmpty()) stringResource(R.string.files_none) else null, v.note?.get(LocalContext.current)).joinToString(", ")
        if (note.isNotEmpty()) Text(note, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("files-note"), color = ink.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(model: FolderModel, v: FolderModel.View, row: FileTree.Row, colors: PageColors, ink: Color) {
    val isFolder = row.kind == FileListing.Kind.FOLDER
    val isSelected = row.path == v.tree.selected
    fun palette(i: Int) = colors.palette.getOrNull(i)?.let { Color(android.graphics.Color.parseColor(it)) } ?: ink
    var menu by remember { mutableStateOf(false) }
    val canNarrow = isFolder && v.tree.filter.isEmpty()
    val hasMenu = canNarrow || v.tree.base.isNotEmpty() || v.isGit
    Box {
        Row(Modifier.fillMaxWidth().background(if (isSelected) ink.copy(alpha = 0.1f) else Color.Transparent)
            .combinedClickable(onLongClick = if (hasMenu) ({ menu = true }) else null) { model.tapped(row) }
            .semantics { selected = isSelected }.alpha(if (row.isIgnored) 0.55f else 1f)
            .heightIn(min = 48.dp).padding(start = 8.dp + 14.dp * row.depth, end = 16.dp).testTag("file:${row.path}"),
            verticalAlignment = Alignment.CenterVertically) {
            if (isFolder) Icon(Icons.Filled.ChevronRight, null, Modifier.size(20.dp).rotate(if (row.isOpen) 90f else 0f), tint = ink.copy(alpha = 0.6f)) else Spacer(Modifier.width(20.dp))
            Icon(FileIcons.of(row), null, Modifier.padding(start = 4.dp).size(20.dp), tint = ink.copy(alpha = 0.6f))
            Text(row.name, Modifier.weight(1f).padding(horizontal = 12.dp), color = ink, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.bodyLarge,
                textDecoration = if (row.mark == FileListing.Mark.DELETED) TextDecoration.LineThrough else null)
            v.notes[row.path]?.let { count ->
                val said = pluralStringResource(R.plurals.files_notes, count, count)
                Row(Modifier.padding(end = 8.dp).clearAndSetSemantics { contentDescription = said }.testTag("files-notes:${row.path}"), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.ChatBubbleOutline, null, Modifier.size(16.dp), tint = palette(3))
                    Text("$count", Modifier.padding(start = 4.dp), color = palette(3), style = MaterialTheme.typography.labelLarge)
                }
            }
            if (row.mark != null) Text(row.mark.letter, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, color = palette(when (row.mark) {
                FileListing.Mark.ADDED, FileListing.Mark.UNTRACKED -> 2; FileListing.Mark.DELETED, FileListing.Mark.CONFLICT -> 1
                FileListing.Mark.MODIFIED -> 3; FileListing.Mark.RENAMED -> 6 }))
            else if (row.holdsMark) Box(Modifier.size(6.dp).background(palette(3), CircleShape))
        }
        DropdownMenu(menu, { menu = false }) {
            @Composable fun item(text: Int, act: () -> Unit) = DropdownMenuItem({ Text(stringResource(text)) }, { menu = false; act() })
            if (canNarrow) item(R.string.files_narrow) { model.narrow(row.path) }
            if (v.tree.base.isNotEmpty()) item(R.string.files_whole) { model.narrow("") }
            if (v.isGit) item(if (v.ignored) R.string.files_hide_ignored else R.string.files_show_ignored) { model.toggleIgnored() }
        }
    }
}

@Composable
private fun Bar(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).heightIn(min = 48.dp).padding(horizontal = 8.dp).testTag("files-bar"),
        verticalAlignment = Alignment.CenterVertically, content = content)

/** Под списком — ветка или выбор рабочей копии; без git полосы нет. */
@Composable
private fun TreeBar(model: FolderModel, v: FolderModel.View) {
    if (v.branch == null && v.worktrees.size < 2) return
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Bar {
        val name = v.branch ?: stringResource(R.string.files_detached)
        if (v.worktrees.size > 1) {
            var menu by remember { mutableStateOf(false) }
            Box {
                TextButton(onClick = { menu = true }, Modifier.testTag("files-worktrees")) {
                    Icon(Icons.Outlined.AccountTree, stringResource(R.string.files_worktree), Modifier.size(18.dp))
                    Text(name, Modifier.weight(1f, fill = false).padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(18.dp))
                }
                DropdownMenu(menu, { menu = false }) {
                    v.worktrees.forEach { tree ->
                        val folder = tree.path.substringAfterLast('/')
                        DropdownMenuItem({ Column {
                            Text(tree.branch ?: stringResource(R.string.files_detached))
                            if (folder != tree.branch) Text(folder, style = MaterialTheme.typography.bodySmall, color = quiet)
                        } }, { menu = false; if (tree.path != v.root) { model.back(); model.show(tree) } }, trailingIcon = { if (tree.path == v.root) Icon(Icons.Filled.Check, null) })
                    }
                }
            }
        } else Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.AccountTree, null, Modifier.size(18.dp), tint = quiet)
            Text(name, Modifier.padding(start = 8.dp), color = quiet, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Под файлом — возврат к списку и «Diff». */
@Composable
private fun FileBar(model: FolderModel, v: FolderModel.View, front: FolderModel.Front, canGoBack: Boolean) {
    if (!v.isGit && !canGoBack) return
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Bar {
        if (canGoBack) TextButton(onClick = model::back, Modifier.testTag("files-back")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, null, Modifier.size(18.dp))
            Text(stringResource(R.string.files_list), Modifier.padding(start = 8.dp))
        }
        val ctx = LocalContext.current
        Column(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalAlignment = Alignment.End) {
            if (v.diff && v.isGit) listOfNotNull(front.notes.joinToString(", ") { it.get(ctx) }.ifEmpty { null },
                v.base?.let { if (it.main != null) stringResource(R.string.files_since_main, it.main) else if (it.commit != null) stringResource(R.string.files_since_commit) else null })
                .forEach { Text(it, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.labelSmall, color = quiet) }
        }
        if (v.isGit) FilterChip(v.diff, { model.setDiff(!v.diff) }, { Text(stringResource(R.string.files_diff)) }, Modifier.testTag("files-diff"), enabled = !v.isWriting,
            leadingIcon = { Icon(if (v.diff) Icons.Filled.Check else Icons.Outlined.Difference, null, Modifier.size(18.dp)) })
    }
}

private object FileIcons {
    private val byName: Map<String, ImageVector> = listOf(
        Icons.Outlined.Terminal to "sh bash zsh fish",
        Icons.Outlined.Code to "swift go c h cc cpp hpp m mm rs py rb js mjs ts tsx jsx java kt lua pl php sql zig html htm css scss xml vue",
        Icons.Outlined.DataObject to "json jsonl ndjson yml yaml toml",
        Icons.Outlined.TableChart to "csv tsv",
        Icons.AutoMirrored.Outlined.Article to "md markdown txt rst log license",
        Icons.Outlined.PictureAsPdf to "pdf",
        Icons.Outlined.Image to "png jpg jpeg gif webp svg ico icns heic",
        Icons.Outlined.Difference to "diff patch",
        Icons.Outlined.Settings to "conf cfg ini plist env mk makefile dockerfile lock entitlements xcconfig gitignore .gitignore .gitattributes .editorconfig .env",
        Icons.Outlined.FolderZip to "zip tar gz tgz xz bz2 dmg",
    ).flatMap { (icon, names) -> names.split(' ').map { it to icon } }.toMap()

    fun of(row: FileTree.Row): ImageVector = when (row.kind) {
        FileListing.Kind.FOLDER -> if (row.isOpen) Icons.Filled.FolderOpen else Icons.Outlined.Folder
        FileListing.Kind.REPOSITORY -> Icons.Outlined.Inventory2
        else -> row.path.substringAfterLast('/').lowercase().let { byName[it.substringAfterLast('.', "")] ?: byName[it] } ?: Icons.AutoMirrored.Outlined.InsertDriveFile
    }
}
