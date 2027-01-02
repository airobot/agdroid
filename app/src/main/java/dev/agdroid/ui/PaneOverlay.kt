package dev.agdroid.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Web
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.agdroid.R
import dev.agdroid.core.Presentation
import dev.agdroid.core.FormDraft
import dev.agdroid.core.answer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.setValue
import dev.agdroid.core.PageSource
import dev.agdroid.ssh.PanePages
import dev.agdroid.ssh.PresentStream
import kotlinx.coroutines.delay

/**
 * Страницы панели поверх терминала (04 §3.5): последняя сверху, у каждой полоска «× · терминал · ← → ⟳».
 * Скрытая страница живёт дальше (WebView не пересоздаётся), а поверх терминала остаётся кнопка «показать».
 * [interactive] — панель ведёт телефон: иначе страницы видны, но ввода не берут, и мак скоро их переложит (iOS `pageInput`).
 */
@Composable
fun BoxScope.PaneOverlay(pages: PanePages, bars: PageBars = remember { PageBars() }, interactive: Boolean = true) {
    val shown by pages.shown.collectAsState()
    val controls = remember { mutableMapOf<String, PageControl>() }

    val texts = remember { mutableMapOf<String, TextController>() }
    val reloads = remember { mutableStateMapOf<String, Int>() }
    val reviews = remember { mutableStateMapOf<String, ReviewScreen>() }
    val folders = remember { mutableStateMapOf<String, dev.agdroid.core.FolderModel>() }

    LaunchedEffect(pages) {
        pages.commands.collect { c ->
            if (c.isText) {
                val s = pages.shown.value.firstOrNull { it.page.page == c.page }
                if ((s?.page?.source as? PageSource.Review)?.isFolder == false) {
                    pages.result(c.page, c.seq, false, null, "a review on a phone has no text controls", null)
                    return@collect
                }
                val t = texts[c.page]
                if (c.action == "openFile" || c.action == "diff") {
                    val (ok, text, error) = folders[c.page].run(c)
                    // открытый файл мог смениться
                    pages.result(c.page, c.seq, ok, text, error, texts[c.page]?.state?.value)
                    return@collect
                }
                val (ok, text, error) = t.run(c, s?.page?.source.let { it is PageSource.Text || it is PageSource.Folder || it is PageSource.Review })
                pages.result(c.page, c.seq, ok, text, error, t?.state?.value)
                return@collect
            }
            val ctl = controls[c.page]
            when (c.action) {
                "hide", "show" -> pages.report(c.page) { it.copy(hidden = c.action == "hide") }
                "reloadOriginal" -> ctl?.reloadOriginal()
                "reloadCurrent" -> ctl?.reload()
                "back" -> ctl?.back()
                "forward" -> ctl?.forward()
                else -> {} // resize — у телефона всё во весь экран; browser — только по кнопке человека
            }
            pages.applied(c.page, c.seq)
        }
    }

    // видимая страница сменилась или все скрыты: панели снова на месте
    val visible = shown.filter { !it.state.hidden }.map { it.page.page }
    // раскрытая страница закрыла бы «Забрать»
    LaunchedEffect(visible, interactive) { bars.hidden = false }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(interactive) { if (!interactive && visible.isNotEmpty()) { keyboard?.hide(); focus.clearFocus(force = true) } }
    shown.forEach { s ->
        key(s.page.page) {
            val isHidden = s.state.hidden
            val ctl = controls.getOrPut(s.page.page) { PageControl() }
            // скрытая страница остаётся в композиции, но не видна и не ловит касания
            Column(Modifier.fillMaxSize().alpha(if (isHidden) 0f else 1f).layout { m, c ->
                // за краем экрана в полном размере: прозрачная, она забирала бы касания терминала, а сжатая — теряла прокрутку
                val p = m.measure(c)
                layout(p.width, p.height) { p.place(if (isHidden) p.width * 2 else 0, 0) }
            }.testTag("pane-page")) {
                if (!bars.hidden) {
                    PageBar(s, ctl, folders[s.page.page],
                        onClose = close@{
                            if (!interactive) return@close
                            val review = reviews[s.page.page]
                            // проверку крестик отменяет, как на iPhone: переспросит, если есть что терять
                            if (review?.cancel() != true) { pages.closeByUser(s.page.page); controls.remove(s.page.page); texts.remove(s.page.page) }
                        },
                        onHide = { if (interactive) pages.hideAll() })
                }
                val fw = s.forward
                val onLoad = { l: WebLoad, raw: String? ->
                    // маку — адрес его dev-сервера, а не порт телефона
                    val address = if (fw != null && raw != null) fw.page.origin(raw, fw.port) else raw
                    pages.report(s.page.page) {
                        it.copy(load = l.load, title = l.title ?: it.title, error = l.error, address = address ?: it.address,
                            canGoBack = l.canGoBack, canGoForward = l.canGoForward)
                    }
                }
                if (s.page.source is PageSource.Review && !s.page.source.isFolder) {
                    ReviewPane(s.page.page, s.page.source.title, s.review, ctl, active = !isHidden, onLoad = { onLoad(it, null) }, onLeave = { pages.closeByUser(s.page.page) },
                        modifier = Modifier.weight(1f), onScreen = { if (it == null) reviews.remove(s.page.page) else reviews[s.page.page] = it })
                } else if (s.page.source is PageSource.Review && s.review == null) {
                    // канал поднимается: до него у страницы нет ни списка, ни проверки
                    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { androidx.compose.material3.CircularProgressIndicator(Modifier.testTag("page-loading")) }
                } else if (s.page.source is PageSource.Folder || s.page.source is PageSource.Review) {
                    FilesPane(s.page, pages, ctl, active = !isHidden, interactive = interactive, modifier = Modifier.weight(1f),
                        onModel = { if (it == null) folders.remove(s.page.page) else folders[s.page.page] = it },
                        onText = { if (it == null) texts.remove(s.page.page) else texts[s.page.page] = it },
                        review = s.review, onScreen = { if (it == null) reviews.remove(s.page.page) else reviews[s.page.page] = it }, onLeave = { pages.closeByUser(s.page.page) })
                } else if (s.page.source is PageSource.Text) {
                    val t = texts.getOrPut(s.page.page) {
                        TextController(s.page.textLog != null, s.page.textLog?.follow == true, s.page.textSeed, (s.page.source as PageSource.Text).path).also { t ->
                            t.onChange = { st -> pages.report(s.page.page) { it.copy(text = st) } }
                            pages.report(s.page.page) { it.copy(text = t.state.value) }
                        }
                    }
                    ctl.reloadOriginal = { reloads[s.page.page] = (reloads[s.page.page] ?: 0) + 1 }
                    key(reloads[s.page.page]) { TextPageView(s.page, { path -> pages.fetch(s.page.page, path) },
                        s.page.textLog?.let { { stamp -> pages.tail(s.page.page, stamp) } }, t, Modifier.weight(1f), active = !isHidden, onLoad = onLoad) }
                } else {
                    // проброс: WebView видит ту же ссылку с портом телефона
                    val shownPage = if (fw != null) s.page.copy(source = PageSource.Url(fw.url)) else s.page
                    PageWeb(shownPage, { path -> pages.fetch(s.page.page, path) }, Modifier.weight(1f), showNavigation = false, control = ctl, onLoad = onLoad,
                        failure = if (s.forwardRefused) stringResource(R.string.page_forward_refused) else null,
                        bridge = { request -> pages.bridge(s.page.page, request) },
                        stillOpen = { pages.shown.value.any { it.page.page == s.page.page } }, onBars = { bars.hidden = it && interactive }, takesBack = !isHidden && interactive)
                }
            }
        }
    }
    // все страницы скрыты — кнопка вернуть верхнюю; две скрытые — меню, иначе нижняя осталась бы недоступна (iOS PageLayer `pageButton`)
    val top = shown.lastOrNull()?.takeIf { shown.all { s -> s.state.hidden } }
    if (top != null) {
        var pick by remember { mutableStateOf(false) }
        fun show(s: PanePages.Shown) { if (interactive) pages.report(s.page.page) { it.copy(hidden = false) } }
        Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
        Surface(Modifier.testTag("page-show").clickable { if (shown.size > 1) pick = true else show(top) },
            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Web, null, Modifier.size(18.dp))
                Text(top.page.identity, Modifier.padding(start = 8.dp).width(160.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge)
            }
        }
        androidx.compose.material3.DropdownMenu(pick, { pick = false }) {
            shown.reversed().forEach { s ->
                // у двух страниц может быть одно имя: каждая говорит, какое место занимает
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(stringResource(when (s.slot) { "session" -> R.string.page_slot_session; dev.agdroid.ssh.PanePages.LINK -> R.string.page_slot_link; else -> R.string.page_slot_pane }, s.page.identity),
                        maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    onClick = { pick = false; show(s) }, modifier = Modifier.testTag("page-show:${s.slot}"))
            }
        }
        }
    }
    if (!interactive && visible.isNotEmpty()) {
        Box(Modifier.matchParentSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } })
    }
}

@Composable
private fun PageBar(s: PanePages.Shown, ctl: PageControl, folder: dev.agdroid.core.FolderModel?, onClose: () -> Unit, onHide: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 4.dp).testTag("page-bar"),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose, Modifier.testTag("page-close")) { Icon(Icons.Filled.Close, stringResource(if (s.page.source is PageSource.Review) R.string.review_cancel_review else R.string.page_close)) }
        IconButton(onClick = onHide) { Icon(Icons.Outlined.Terminal, stringResource(R.string.page_hide)) }
        // заголовок пишет сама страница: под ним — чей это сайт на самом деле (iOS #1443)
        val site = if (s.page.source is PageSource.Url) dev.agdroid.core.PageRules.site(s.state.address) ?: s.page.identity else null
        val heading = s.state.title?.takeIf { it.isNotBlank() }
        val file = folder?.view?.collectAsState()?.value?.front
        if (file != null) FileTitle(file.path, Modifier.weight(1f), file.isCopy) else Column(Modifier.weight(1f)) {
            if ((s.page.source as? PageSource.Review)?.isUntitledDiff != true) Text(heading ?: site ?: s.page.identity, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            if (heading != null && site != null && !dev.agdroid.core.PageRules.isLocal(site)) Text(site, Modifier.testTag("page-site"), maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val web = s.page.source is PageSource.Url || s.page.source is PageSource.File || s.page.source is PageSource.Forwarded || s.page.markdownLinks != null
        if (web && s.page.navigation) {
            IconButton(onClick = { ctl.back() }, enabled = s.state.canGoBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.page_back)) }
            IconButton(onClick = { ctl.forward() }, enabled = s.state.canGoForward) { Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.page_forward)) }
        }
        if (s.page.source !is PageSource.Review) IconButton(onClick = { ctl.reload() }) { Icon(Icons.Filled.Refresh, stringResource(R.string.page_reload)) }
    }
}

/**
 * Вопрос `agtermctl ask` (02 §2.7), как карточка iOS: заголовок, текст, поле ввода или список со строкой «Другое»,
 * кнопки вопроса. Кнопка неактивна, пока мак такой ответ не примет. После ответа — «Ответ отправлен» до ask.dismiss.
 * Закрыть мимо кнопок нельзя: отвечает только кнопка. [switcher] — половины разделённой сессии: карточка закрывает
 * строку над терминалом, а по ней видно, где спросили, и можно уйти в другую (iOS `PaneView.cards`).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AskDialog(stream: PresentStream, switcher: (@Composable () -> Unit)? = null) {
    val ask by stream.ask.collectAsState()
    val sent by stream.sent.collectAsState()
    val a = ask ?: return
    var draft by androidx.compose.runtime.remember(a) { androidx.compose.runtime.mutableStateOf(FormDraft.of(a.input, a.choices)) }
    val deadline = androidx.compose.runtime.remember(a) { a.remaining?.let { System.currentTimeMillis() + (it * 1000).toLong() } }
    var now by androidx.compose.runtime.remember(a) { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    if (deadline != null) LaunchedEffect(a) {
        while (true) {
            now = System.currentTimeMillis()
            if (now >= deadline) { stream.expire(a); break }
            delay(minOf(1000, deadline - now))
        }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = {}, properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.testTag("ask")) {
            Column(Modifier.padding(24.dp)) {
                switcher?.let { Box(Modifier.padding(bottom = 16.dp)) { it() } }
                Column(Modifier.weight(1f, fill = false).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    Text(a.title, style = MaterialTheme.typography.headlineSmall)
                    a.message?.takeIf { it.isNotBlank() }?.let {
                        Text(it, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    AskFormFields(a.input, a.choices, draft, enabled = !sent) { draft = it }
                }
                if (sent) {
                    Text(stringResource(R.string.ask_sent), Modifier.padding(top = 20.dp).testTag("ask-sent"),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    if (deadline != null) {
                        val left = ((deadline - now + 999) / 1000).coerceAtLeast(0)
                        Text(stringResource(R.string.ask_closes_in, "%d:%02d".format(left / 60, left % 60)), Modifier.padding(top = 16.dp),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(top = 16.dp),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                        a.buttons.forEach { b ->
                            val answer = a.answer(b.id, draft)
                            val destructive = b.id == a.destructiveId
                            val m = Modifier.testTag("ask:${b.id}")
                            val onClick = { answer?.let { stream.answer(a, it) }; Unit }
                            if (b.id == a.defaultId) {
                                androidx.compose.material3.Button(onClick, m, enabled = answer != null,
                                    colors = if (destructive) androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else androidx.compose.material3.ButtonDefaults.buttonColors()) { Text(b.label) }
                            } else {
                                TextButton(onClick, m, enabled = answer != null) {
                                    Text(b.label, color = if (destructive && answer != null) MaterialTheme.colorScheme.error else Color.Unspecified)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Спрятаны ли панели вокруг страницы панели: её полоса, а заодно и панели терминала под ней. */
class PageBars {
    var hidden by mutableStateOf(false)
}
