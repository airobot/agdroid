package dev.agdroid.ui

import dev.agdroid.core.UiText
import dev.agdroid.R
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.ListItemDefaults
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.res.stringResource
import android.Manifest
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.LaptopMac
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import dev.agdroid.service.WatchService
import dev.agdroid.service.Watching
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import androidx.compose.runtime.LaunchedEffect
import dev.agdroid.ssh.CatalogStream
import dev.agdroid.ssh.CatalogHub
import dev.agdroid.ssh.PaneController
import dev.agdroid.ssh.PageLink
import dev.agdroid.ssh.answerQuestion
import dev.agdroid.core.AnswerOutcome
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.SessionRow
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agdroid.core.PairingCode
import dev.agdroid.core.Remote
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import dev.agdroid.hosts.Pairer
import dev.agdroid.ssh.HostCheck
import dev.agdroid.ssh.DeviceKey
import dev.agdroid.ssh.HostConnection
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    private lateinit var store: HostStore

    private sealed interface Screen {
        data object Hosts : Screen
        data object AddHost : Screen
        data object Settings : Screen
        /** [focus] — сессия из уведомления: открыть её вопрос или терминал, когда придёт список. */
        data class HostDetail(val host: Host, val focus: String? = null) : Screen
        data class Terminal(val host: Host, val session: CatalogSession) : Screen
        data class Page(val host: Host, val session: CatalogSession) : Screen
    }

    /** Переход из уведомления; читает экран при каждом новом интенте. */
    private var notified by mutableStateOf<Screen?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        notified = fromNotification(intent)
        // E2E в отладочной сборке: `--ez assumeAway false` возвращает службе обычный режим после теста уведомлений
        if (dev.agdroid.BuildConfig.DEBUG && intent.hasExtra(WatchService.EXTRA_ASSUME_AWAY) && WatchService.enabled(this))
            WatchService.start(this, intent.getBooleanExtra(WatchService.EXTRA_ASSUME_AWAY, false))
    }

    private fun fromNotification(i: Intent?): Screen? {
        val key = i?.getStringExtra(WatchService.EXTRA_HOST) ?: return null
        val host = store.all().firstOrNull { "${it.user}@${it.address}:${it.port}" == key } ?: return null
        return Screen.HostDetail(host, i.getStringExtra(WatchService.EXTRA_SESSION))
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        WatchService.setEnabled(this, granted)
        if (!granted) Toast.makeText(this, getString(R.string.notifications_denied), Toast.LENGTH_LONG).show()
    }

    private fun enableNotifications(on: Boolean) {
        if (on && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else WatchService.setEnabled(this, on)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        store = HostStore(this)
        Appearance.load(this)
        // E2E: `am start … --ez assumeAway true` в отладочной сборке — служба считает мак свободным
        val assumeAway = dev.agdroid.BuildConfig.DEBUG && intent.getBooleanExtra(WatchService.EXTRA_ASSUME_AWAY, false)
        if (WatchService.enabled(this)) WatchService.start(this, assumeAway)
        notified = fromNotification(intent)
        setContent {
            AgTheme {
                // смена языка пересоздаёт экран: настройки остаются открытыми
                var screen by remember { mutableStateOf<Screen>(if (savedInstanceState?.getBoolean("settings") == true) Screen.Settings else Screen.Hosts) }
                SideEffect { onSettings = screen == Screen.Settings }
                // флаг окна действует, только пока окно видно: ушли из приложения — экран снова гаснет сам
                val awake = Appearance.keepAwake.value
                SideEffect {
                    if (awake) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                LaunchedEffect(notified) { notified?.let { screen = it; notified = null } }
                LaunchedEffect(Unit) { UpdateCheck.run(this@MainActivity) }
                var hosts by remember { mutableStateOf(store.all()) }
                val back = {
                    screen = when (val s = screen) { is Screen.Terminal -> Screen.HostDetail(s.host); is Screen.Page -> Screen.HostDetail(s.host); else -> Screen.Hosts }
                    hosts = store.all()
                }
                BackHandler(enabled = screen != Screen.Hosts) { back() }
                Surface(Modifier.fillMaxSize()) {
                    when (val s = screen) {
                        Screen.Hosts -> HostsScreen(hosts, onAdd = { screen = Screen.AddHost }, onOpen = { screen = Screen.HostDetail(it) }, onSettings = { screen = Screen.Settings })
                        Screen.Settings -> SettingsScreen(onBack = back, notifications = { NotificationsRow() })
                        Screen.AddHost -> AddHostScreen(onBack = back, onDone = { screen = Screen.HostDetail(it); hosts = store.all() })
                        is Screen.HostDetail -> HostDetailScreen(s.host, s.focus, onBack = back,
                            onOpen = { screen = if (it.session.isPage) Screen.Page(s.host, it.session) else Screen.Terminal(s.host, it.session) },
                            onRemoved = { store.remove(s.host); hosts = store.all(); screen = Screen.Hosts })
                        is Screen.Terminal -> PaneScreen(s.host, s.session, onBack = back)
                        is Screen.Page -> {
                            val link = remember(s.host, s.session.id) {
                                PageLink({ HostConnection.open(s.host.address, s.host.port, s.host.user, HostCheck.Pinned(s.host.hostKey), DeviceKey.auth()) }, s.session.id)
                            }
                            PageScreen(s.session.name, s.host.name, link, onBack = back)
                        }
                    }
                }
            }
        }
    }

    private var onSettings = false

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("settings", onSettings)
    }

    private fun deviceName(): String =
        Settings.Global.getString(contentResolver, "device_name")?.takeIf { it.isNotBlank() } ?: Build.MODEL

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun HostsScreen(hosts: List<Host>, onAdd: () -> Unit, onOpen: (Host) -> Unit, onSettings: () -> Unit) {
        val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
        Scaffold(
            modifier = Modifier.readableScreen(MaterialTheme.colorScheme.background).nestedScroll(scroll.nestedScrollConnection),
            topBar = {
                LargeTopAppBar(title = { Text(stringResource(R.string.hosts_title)) }, scrollBehavior = scroll,
                    actions = { IconButton(onClick = onSettings, modifier = Modifier.testTag("settings")) { Icon(Icons.Outlined.Settings, stringResource(R.string.settings)) } })
            },
            floatingActionButton = {
                ExtendedFloatingActionButton(onClick = onAdd, icon = { Icon(Icons.Outlined.Add, null) }, text = { Text(stringResource(R.string.hosts_add)) })
            },
        ) { inner ->
            LazyColumn(Modifier.padding(inner).fillMaxSize().readable()) {
                UpdateCheck.offer.value?.let { r -> item(key = "update") {
                    var details by remember { mutableStateOf(false) }
                    UpdateBanner(r, onLater = { UpdateCheck.later(this@MainActivity) }, onDetails = { details = true },
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    if (details) UpdateDialog(r, onLater = { details = false; UpdateCheck.later(this@MainActivity) },
                        onSkip = { details = false; UpdateCheck.skip(this@MainActivity) }, onClose = { details = false })
                } }
                if (hosts.isEmpty()) item {
                    Text(stringResource(R.string.hosts_empty),
                        Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(hosts, key = { _, it -> "${it.user}@${it.address}:${it.port}" }) { i, h ->
                    ListItem(
                        modifier = Modifier.groupedItem(i, hosts.size).clickable { onOpen(h) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = { Icon(if (h.kind == "server") Icons.Outlined.Dns else Icons.Outlined.LaptopMac, null, Modifier.size(28.dp)) },
                        headlineContent = { Text(h.name, fontWeight = FontWeight.SemiBold) },
                        supportingContent = { Text("${stringResource(if (h.kind == "server") R.string.host_kind_server else R.string.host_kind_mac)} · ${h.user}@${h.address}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingContent = { Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null) },
                    )
                }
                if (hosts.isNotEmpty()) item {
                    Text(stringResource(R.string.hosts_footer),
                        Modifier.padding(horizontal = 32.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    @Composable
    private fun NotificationsRow() {
        var on by remember { mutableStateOf(WatchService.enabled(this@MainActivity)) }
        val power = getSystemService(PowerManager::class.java)
        val battery = on && !power.isIgnoringBatteryOptimizations(packageName)
        ListItem(
            modifier = Modifier.clickable { on = !on; enableNotifications(on) }.testTag("notifications"),
            leadingContent = { Icon(Icons.Outlined.Notifications, null) },
            headlineContent = { Text(stringResource(R.string.notifications_switch)) },
            supportingContent = { Text(stringResource(R.string.notifications_sub)) },
            trailingContent = { Switch(on, { on = it; enableNotifications(it) }) },
        )
        if (battery) {
            ListItem(
                leadingContent = { Icon(Icons.Outlined.BatteryAlert, null, tint = MaterialTheme.colorScheme.error) },
                headlineContent = { Text(stringResource(R.string.battery_title)) },
                supportingContent = {
                    Column {
                        Text(stringResource(R.string.battery_sub))
                        FilledTonalButton(modifier = Modifier.padding(top = 8.dp), onClick = {
                            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                        }) { Text(stringResource(R.string.battery_button)) }
                    }
                },
            )
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun AddHostScreen(onBack: () -> Unit, onDone: (Host) -> Unit) {
        Scaffold(modifier = Modifier.readableScreen(MaterialTheme.colorScheme.background), topBar = {
            TopAppBar(title = { Text(stringResource(R.string.hosts_add)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) } })
        }) { inner ->
            Column(Modifier.padding(inner).readable().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                AddHostContent(onDone)
            }
        }
    }

    @Composable
    private fun AddHostContent(onDone: (Host) -> Unit) {
        var code by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        Text(stringResource(R.string.add_hint),
            color = MaterialTheme.colorScheme.onSurfaceVariant)

        fun start(text: String) {
            val parsed = try { PairingCode.parse(text) } catch (e: PairingCode.Error) { status = e.text.get(this@MainActivity); return }
            busy = true
            thread {
                try {
                    val host = Pairer(store, deviceName()).pair(parsed) { step ->
                        runOnUiThread {
                            status = when (step) {
                                Pairer.Step.Connecting -> getString(R.string.pair_connecting, parsed.host)
                                is Pairer.Step.Confirm -> getString(R.string.pair_confirm, step.digits.chunked(3).joinToString(" "))
                                Pairer.Step.Finishing -> getString(R.string.pair_finishing)
                            }
                        }
                    }
                    runOnUiThread { busy = false; onDone(host) }
                } catch (e: Exception) {
                    runOnUiThread { busy = false; status = getString(R.string.failed_with, UiText.from(e).get(this@MainActivity)) }
                }
            }
        }

        var scanning by remember { mutableStateOf(false) }
        if (scanning) QrScanner(onCode = { scanning = false; code = it; start(it) }, onClose = { scanning = false })
        else Button(enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("add-scan"), onClick = { scanning = true }) {
            Icon(Icons.Outlined.QrCodeScanner, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.add_scan)) }
        OutlinedTextField(code, { code = it }, label = { Text(stringResource(R.string.add_code_field)) }, modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Go),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onGo = { if (!busy && code.isNotBlank()) start(code.trim()) }))
        // обводная кнопка в нейтральной палитре включённой и выключенной выглядит одинаково: с кодом — заливка
        val ready = !busy && code.isNotBlank()
        if (ready) Button(onClick = { start(code.trim()) }, Modifier.fillMaxWidth().testTag("add-by-text")) { Text(stringResource(R.string.add_by_text)) }
        else OutlinedButton(onClick = {}, Modifier.fillMaxWidth().testTag("add-by-text"), enabled = false) { Text(stringResource(R.string.add_by_text)) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.titleMedium)
    }

    @Composable
    private fun PaneScreen(host: Host, session: CatalogSession, onBack: () -> Unit) {
        val first = session.attachPane()
        if (first == null) { Text(stringResource(R.string.no_pane)); return }
        // разделённая сессия: какая половина на экране; смена отпускает одну панель и берёт другую (как iOS switchPane)
        var shown by remember(host, session.id) { mutableStateOf(first.identity) }
        val pane = session.panes.firstOrNull { it.identity == shown && it.held != true && it.endpoint != null } ?: first
        key(pane.identity) { PaneTerminal(host, session, pane, onBack) { if (session.panes.size > 1) PaneSwitcher(session, pane.identity) { shown = it } } }
    }

    @Composable
    private fun PaneTerminal(host: Host, session: CatalogSession, pane: dev.agdroid.core.CatalogPane, onBack: () -> Unit, header: @Composable () -> Unit) {
        val controller = remember(host, session.id) {
            PaneController({ HostConnection.open(host.address, host.port, host.user, HostCheck.Pinned(host.hostKey), DeviceKey.auth()) }, pane, session.hasAgent)
        }
        DisposableEffect(session.id) { Watching.session = session.id; onDispose { if (Watching.session == session.id) Watching.session = null } }
        val stream = remember(host, session.id) {
            dev.agdroid.ssh.PresentStream({ HostConnection.open(host.address, host.port, host.user, HostCheck.Pinned(host.hostKey), DeviceKey.auth()) }, session.id, pane.identity)
        }
        TerminalScreen(session.name, controller, subtitle = host.name, onBack = onBack, stream = stream, header = header)
    }

    @Composable
    private fun HostDetailScreen(host: Host, focus: String?, onBack: () -> Unit, onOpen: (SessionRow.Item) -> Unit, onRemoved: () -> Unit) {
        // тот же поток, что у фоновой службы: второй catalog subscribe на тот же мак не открываем
        val stream = remember(host) {
            CatalogHub.shared.acquire(host.streamKey) { HostConnection.open(host.address, host.port, host.user, HostCheck.Pinned(host.hostKey), DeviceKey.auth()) }
        }
        DisposableEffect(stream) { onDispose { CatalogHub.shared.release(host.streamKey, stream) } }
        val state by stream.state.collectAsState()
        var confirmForget by remember { mutableStateOf(false) }
        val context = LocalContext.current
        // карточка вопроса: id сессии, отправка, итог
        var asking by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        var note by remember { mutableStateOf<String?>(null) }
        SessionsScreen(
            title = host.name, state = state,
            onOpen = onOpen,
            onRetry = { stream.retryNow() },
            onForget = { confirmForget = true },
            onQuestion = { asking = it.session.id; note = null },
            onBack = onBack,
        )
        // из уведомления: как только сессия появится в списке — её вопрос или терминал
        var focusDone by remember(focus) { mutableStateOf(focus == null) }
        if (!focusDone) {
            val target = state.rows.firstOrNull { it is SessionRow.Item && it.session.id == focus } as? SessionRow.Item
            if (target != null) LaunchedEffect(target.session.id) {
                focusDone = true
                if (target.session.question != null) asking = target.session.id else if (target.session.openable || target.session.isPage) onOpen(target)
            }
        }
        val row = asking?.let { id -> state.rows.firstOrNull { it is SessionRow.Item && it.session.id == id } as? SessionRow.Item }
        val question = row?.session?.question
        if (asking != null && question == null && !busy) {
            // вопрос ушёл из каталога: ответили, вернули Claude или истёк
            LaunchedEffect(asking) {
                if (note == null) Toast.makeText(context, context.getString(R.string.question_gone), Toast.LENGTH_SHORT).show()
                asking = null
            }
        }
        // следующий шаг AskUserQuestion — новый ask: старая подпись к нему не относится
        val askId = question?.ask?.get("id")?.toString()
        LaunchedEffect(askId) { if (!busy) note = null }
        if (row != null && question != null) QuestionCard(
            session = row.session.name, question = question, busy = busy, note = note,
            onAnswer = { _, answer ->
                busy = true; note = null
                thread {
                    val outcome = runCatching {
                        val c = HostConnection.open(host.address, host.port, host.user, HostCheck.Pinned(host.hostKey), DeviceKey.auth())
                        try { c.answerQuestion(question.pane, answer) } finally { c.close() }
                    }.getOrElse { AnswerOutcome.Unknown(UiText.from(it)) }
                    runOnUiThread {
                        busy = false
                        when (outcome) {
                            AnswerOutcome.Accepted -> { note = getString(R.string.answer_sent); Toast.makeText(context, getString(R.string.answer_sent), Toast.LENGTH_SHORT).show() }
                            AnswerOutcome.Ended -> { note = getString(R.string.answer_ended) }
                            AnswerOutcome.Misfit -> note = getString(R.string.answer_misfit)
                            is AnswerOutcome.Unknown -> note = getString(R.string.answer_unknown, outcome.reason.get(this@MainActivity))
                        }
                    }
                }
            },
            onOpenSession = { asking = null; onOpen(row) },
            onDismiss = { asking = null },
        )
        if (confirmForget) AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text(stringResource(R.string.forget_title, host.name)) },
            text = { Text(stringResource(R.string.forget_text)) },
            confirmButton = { TextButton(onClick = { confirmForget = false; onRemoved() }) { Text(stringResource(R.string.forget)) } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
