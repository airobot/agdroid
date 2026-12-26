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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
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

internal fun applyWebLoad(state: Presentation.PageState, load: WebLoad, address: String?): Presentation.PageState =
    state.copy(
        load = load.load,
        title = load.title,
        error = load.error,
        address = address ?: state.address,
        canGoBack = load.canGoBack,
        canGoForward = load.canGoForward,
    )

internal fun applyWebUpdate(state: Presentation.PageState, update: WebPageUpdate, address: String?): Presentation.PageState =
    state.copy(
        title = if (update.hasTitle) update.title else state.title,
        address = address ?: state.address,
        canGoBack = update.canGoBack,
        canGoForward = update.canGoForward,
    )

/**
 * Страницы панели поверх терминала (04 §3.5): последняя сверху, у каждой полоска «× · терминал · ← → ⟳».
 * Скрытая страница живёт дальше (WebView не пересоздаётся), а поверх терминала остаётся кнопка «показать».
 */
@Composable
fun BoxScope.PaneOverlay(pages: PanePages, bars: PageBars = remember { PageBars() }, askShown: Boolean = false) {
    val shown by pages.shown.collectAsState()
    val controls = remember { mutableMapOf<String, PageControl>() }

    val texts = remember { mutableMapOf<String, TextController>() }
    val reloads = remember { mutableStateMapOf<String, Int>() }

    LaunchedEffect(pages) {
        pages.commands.collect { c ->
            if (c.isText) {
                val s = pages.shown.value.firstOrNull { it.page.page == c.page }
                val t = texts[c.page]
                val (ok, text, error) = t.run(c, s?.page?.source is PageSource.Text)
                pages.result(c.page, c.seq, ok, text, error, t?.state?.value)
                return@collect
            }
            val ctl = controls[c.page]
            when (c.action) {
                "reloadOriginal" -> ctl?.reloadOriginal()
                "reloadCurrent" -> ctl?.reload()
                "back" -> ctl?.back()
                "forward" -> ctl?.forward()
                else -> {} // resize — у телефона всё во весь экран; browser — только по кнопке человека
            }
            pages.report(c.page) {
                it.copy(
                    hidden = when (c.action) { "hide" -> true; "show" -> false; else -> it.hidden },
                    appliedSeq = maxOf(it.appliedSeq, c.seq),
                )
            }
        }
    }

    LaunchedEffect(shown) {
        val openIds = shown.mapTo(HashSet()) { it.page.page }
        controls.keys.retainAll(openIds)
        texts.keys.retainAll(openIds)
        reloads.keys.retainAll(openIds)
    }

    val topVisible = shown.lastOrNull { !it.state.hidden }?.page?.page
    // видимая страница сменилась или все скрыты: панели снова на месте
    LaunchedEffect(topVisible) { bars.hidden = false }
    shown.forEach { s ->
        key(s.page.page) {
            val isTop = s.page.page == topVisible
            val active = isTop && !askShown
            val ctl = controls.getOrPut(s.page.page) { PageControl() }
            // Only the top visible overlay participates in semantics, focus, Back, hit-testing, and log polling;
            // hidden or covered overlays stay mounted at 0dp so WebView state survives without blocking lower layers.
            Box(
                if (isTop) Modifier.fillMaxSize()
                else Modifier.size(0.dp).alpha(0f).clearAndSetSemantics {}
                    .focusProperties { canFocus = false }
                    .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }
            ) {
                Column(Modifier.fillMaxSize().testTag("pane-page")) {
                    if (!bars.hidden) {
                        PageBar(
                            s = s,
                            ctl = ctl,
                            interactive = active,
                            onClose = { pages.closeByUser(s.page.page); controls.remove(s.page.page); texts.remove(s.page.page); reloads.remove(s.page.page) },
                            onHide = { pages.hideAll() },
                        )
                    }
                    val fw = s.forward
                    val mapAddress = { raw: String? -> if (fw != null && raw != null) fw.page.origin(raw, fw.port) else raw }
                    val onLoad = { l: WebLoad, raw: String? ->
                        // маку — адрес его dev-сервера, а не порт телефона
                        val address = mapAddress(raw)
                        pages.report(s.page.page) { applyWebLoad(it, l, address) }
                    }
                    if (s.page.source is PageSource.Forwarded && fw == null) {
                        ctl.reloadOriginal = { if (active) pages.retryLink(s.page.page) }
                        val reason = if (s.state.error == PanePages.NO_FORWARD || s.state.error.isNullOrBlank())
                            stringResource(R.string.link_no_forward) else s.state.error.orEmpty()
                        Column(
                            Modifier.weight(1f).fillMaxWidth().background(MaterialTheme.colorScheme.background).padding(24.dp).testTag("page-error"),
                            verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(stringResource(R.string.page_load_failed), style = MaterialTheme.typography.titleMedium)
                            Text(reason, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            androidx.compose.material3.Button(
                                onClick = { if (active) pages.retryLink(s.page.page) },
                                Modifier.padding(top = 16.dp),
                                enabled = active,
                            ) { Text(stringResource(R.string.page_reload)) }
                        }
                    } else if (s.page.source is PageSource.Text) {
                        val t = texts.getOrPut(s.page.page) {
                            TextController(s.page.textLog != null, s.page.textLog?.follow == true, s.page.textSeed, (s.page.source as PageSource.Text).path).also { t ->
                                t.onChange = { st -> pages.report(s.page.page) { it.copy(text = st) } }
                                pages.report(s.page.page) { it.copy(text = t.state.value) }
                            }
                        }
                        ctl.reloadOriginal = { reloads[s.page.page] = (reloads[s.page.page] ?: 0) + 1 }
                        key(reloads[s.page.page]) {
                            TextPageView(
                                s.page,
                                { path -> pages.fetch(s.page.page, path) },
                                s.page.textLog?.let { { stamp -> pages.tail(s.page.page, stamp) } },
                                t,
                                Modifier.weight(1f),
                                active = active,
                                onLoad = onLoad,
                                onRetry = { ctl.reloadOriginal() },
                            )
                        }
                    } else {
                        // проброс: WebView видит ту же ссылку с портом телефона
                        val shownPage = if (fw != null) s.page.copy(source = PageSource.Url(fw.url)) else s.page
                        PageWeb(
                            shownPage,
                            { path -> pages.fetch(s.page.page, path) },
                            Modifier.weight(1f),
                            showNavigation = false,
                            control = ctl,
                            onLoad = onLoad,
                            bridge = { request -> pages.bridge(s.page.page, request) },
                            stillOpen = { pages.shown.value.any { it.page.page == s.page.page } },
                            onBars = { if (isTop) bars.hidden = it },
                            takesBack = active,
                            active = active,
                            onPageUpdate = { u ->
                                val address = mapAddress(u.address)
                                pages.report(s.page.page) { applyWebUpdate(it, u, address) }
                            },
                        )
                    }
                }
            }
        }
    }
    // все страницы скрыты — кнопка вернуть верхнюю; две скрытые — меню, иначе нижняя осталась бы недоступна (iOS PageLayer `pageButton`)
    val top = shown.lastOrNull()?.takeIf { topVisible == null }
    if (top != null) {
        var pick by remember { mutableStateOf(false) }
        LaunchedEffect(askShown) { if (askShown) pick = false }
        fun show(s: PanePages.Shown) { if (!askShown) pages.setHidden(s.page.page, false) }
        Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
            Surface(Modifier.testTag("page-show").clickable(enabled = !askShown) { if (!askShown) { if (shown.size > 1) pick = true else show(top) } },
                shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Web, null, Modifier.size(18.dp))
                    Text(top.page.displayIdentity(top.state.address), Modifier.padding(start = 8.dp).width(160.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge)
                }
            }
            androidx.compose.material3.DropdownMenu(pick && !askShown, { pick = false }) {
                shown.reversed().forEach { s ->
                    // у двух страниц может быть одно имя: каждая говорит, какое место занимает
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(when (s.slot) { "session" -> R.string.page_slot_session; dev.agdroid.ssh.PanePages.LINK -> R.string.page_slot_link; else -> R.string.page_slot_pane }, s.page.displayIdentity(s.state.address)),
                            maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        onClick = { pick = false; show(s) }, modifier = Modifier.testTag("page-show:${s.slot}"))
                }
            }
        }
    }
}

@Composable
private fun PageBar(s: PanePages.Shown, ctl: PageControl, interactive: Boolean, onClose: () -> Unit, onHide: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 4.dp).testTag("page-bar"),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { if (interactive) onClose() }, Modifier.testTag("page-close"), enabled = interactive) { Icon(Icons.Filled.Close, stringResource(R.string.page_close)) }
        IconButton(onClick = { if (interactive) onHide() }, Modifier.testTag("page-hide"), enabled = interactive) { Icon(Icons.Outlined.Terminal, stringResource(R.string.page_hide)) }
        Column(Modifier.weight(1f)) {
            Text(
                s.page.displayIdentity(s.state.address),
                Modifier.testTag("page-identity"),
                maxLines = 1,
                overflow = TextOverflow.MiddleEllipsis,
                style = MaterialTheme.typography.titleSmall,
            )
            s.state.title?.takeIf { it.isNotBlank() }?.let { title ->
                Text(
                    title,
                    Modifier.testTag("page-title"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (s.page.navigation) {
            val web = s.page.source is PageSource.Url || s.page.source is PageSource.File || s.page.source is PageSource.Forwarded || s.page.markdownLinks != null
            if (web) {
                IconButton(onClick = { if (interactive) ctl.back() }, enabled = interactive && s.state.canGoBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.page_back)) }
                IconButton(onClick = { if (interactive) ctl.forward() }, enabled = interactive && s.state.canGoForward) { Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.page_forward)) }
            }
            IconButton(onClick = { if (interactive) ctl.reload() }, enabled = interactive) { Icon(Icons.Filled.Refresh, stringResource(R.string.page_reload)) }
        }
    }
}

/**
 * Вопрос `agtermctl ask` (02 §2.7), как карточка iOS: заголовок, текст, поле ввода или список со строкой «Другое»,
 * кнопки вопроса. Кнопка неактивна, пока мак такой ответ не примет. После ответа — «Ответ отправлен» до ask.dismiss.
 * Закрыть мимо кнопок нельзя: отвечает только кнопка.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun AskDialog(stream: PresentStream) {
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
                Column(Modifier.weight(1f, fill = false).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    Text(a.title, style = MaterialTheme.typography.headlineSmall)
                    a.message?.takeIf { it.isNotBlank() }?.let {
                        Text(it, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    AskFormFields(a, draft, enabled = !sent) { draft = it }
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

@Composable
private fun AskFormFields(a: Presentation.Ask, draft: FormDraft, enabled: Boolean, onChange: (FormDraft) -> Unit) {
    a.input?.let { f ->
        androidx.compose.material3.OutlinedTextField(
            value = draft.text, onValueChange = { onChange(draft.withText(it)) }, enabled = enabled,
            singleLine = !f.multiline, minLines = if (f.multiline) 3 else 1, maxLines = if (f.multiline) 8 else 1,
            placeholder = f.placeholder?.let { p -> { Text(p) } },
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag("ask-input"),
        )
    }
    a.choices?.let { list ->
        Column(Modifier.padding(top = 8.dp)) {
            list.items.forEachIndexed { i, c ->
                Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(draft.toggle(i)) }.padding(vertical = 4.dp).testTag("ask-choice:${c.id}"),
                    verticalAlignment = Alignment.CenterVertically) {
                    Mark(c.id in draft.checked, list.multiple, enabled) { onChange(draft.toggle(i)) }
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(c.label, style = MaterialTheme.typography.bodyLarge)
                        c.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
            list.other?.let { hint ->
                // отмечает только сам кружок: касание поля ставит курсор и не снимает набранный ответ
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    Box(Modifier.testTag("ask-other-mark")) { Mark(draft.otherSelected, list.multiple, enabled && draft.otherEnabled) { onChange(draft.toggle(list.items.size)) } }
                    androidx.compose.material3.OutlinedTextField(draft.text, { onChange(draft.withText(it)) }, Modifier.padding(start = 8.dp).fillMaxWidth().testTag("ask-other"),
                        enabled = enabled, singleLine = true, placeholder = { Text(hint) })
                }
            }
        }
    }
}

@Composable
private fun Mark(checked: Boolean, multiple: Boolean, enabled: Boolean, onClick: () -> Unit) =
    if (multiple) androidx.compose.material3.Checkbox(checked, { onClick() }, enabled = enabled)
    else androidx.compose.material3.RadioButton(checked, onClick, enabled = enabled)

/** Спрятаны ли панели вокруг страницы панели: её полоса, а заодно и панели терминала под ней. */
class PageBars {
    var hidden by mutableStateOf(false)
}
