package dev.agdroid.ui

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.lifecycle.repeatOnLifecycle
import dev.agdroid.hosts.LastSeen
import dev.agdroid.core.SessionList
import dev.agdroid.ssh.HostLogin
import dev.agdroid.ssh.sessionAction
import dev.agdroid.core.SessionAction
import dev.agdroid.core.ActionReply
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
import dev.agdroid.service.NetworkReturn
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.agdroid.core.PairingCode
import dev.agdroid.core.Remote
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import dev.agdroid.hosts.Pairer
import dev.agdroid.ssh.DeviceKey
import kotlin.concurrent.thread

class MainActivity : androidx.fragment.app.FragmentActivity() {

    private lateinit var store: HostStore

    private sealed interface Screen {
        data object Hosts : Screen
        data object AddHost : Screen
        data object Settings : Screen
        data object Welcome : Screen
        /**
         * [focus] — сессия из уведомления: открыть её вопрос или терминал, когда придёт список; [tap] — номер нажатия:
         * второе по той же сессии иначе равно первому и ничего не делает.
         */
        data class HostDetail(val host: Host, val focus: String? = null, val tap: Int = 0) : Screen
        /** [window] — окно каталога сессии: его ждут команды мака (`keymap run --window`). */
        /** [keeping] — размер на это открытие из меню строки (iOS `open(keeping:)`); null — настройка «Сохранять текущий размер». */
        /** [pane] — половина, с которой открыть: та, что задала вопрос; null — обычный выбор. */
        data class Terminal(val host: Host, val session: CatalogSession, val window: String? = null, val keeping: Boolean? = null, val pane: String? = null) : Screen
        data class Page(val host: Host, val session: CatalogSession, val window: String? = null) : Screen
    }

    /** Переход из уведомления; читает экран при каждом новом интенте. */
    private var notified by mutableStateOf<Screen?>(null)
    private var taps = 0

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
        return Screen.HostDetail(host, i.getStringExtra(WatchService.EXTRA_SESSION), ++taps)
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        WatchService.setEnabled(this, granted)
        if (!granted) Toast.makeText(this, getString(R.string.notifications_denied), Toast.LENGTH_LONG).show()
    }

    private var afterLocalNetwork: (() -> Unit)? = null
    private val askLocalNetwork = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        // после onResume: до него ключу негде спросить отпечаток
        afterLocalNetwork?.let { window.decorView.post(it) }
        afterLocalNetwork = null
    }

    /** Отказ не останавливает [then]: хосту за VPN это разрешение не нужно. */
    private fun withLocalNetwork(then: () -> Unit) {
        if (!LocalNetwork.missing(this)) return then()
        afterLocalNetwork = then
        askLocalNetwork.launch(LocalNetwork.PERMISSION)
    }

    /** Причина обрыва; без доступа к локальной сети Android 17 отвечает тем же таймаутом, что и пропавший хост. */
    private fun reason(e: Throwable): UiText = UiText.from(e).let {
        if (it.id == R.string.net_timeout && LocalNetwork.missing(this)) UiText.of(R.string.net_local_denied) else it
    }

    private fun enableNotifications(on: Boolean) {
        if (on && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else WatchService.setEnabled(this, on)
    }

    override fun onStart() {
        super.onStart()
        Watching.onScreen = true
        if (away) returned = true
        NetworkReturn.watch(this)
        if (AppLock.started(this)) lockAsk = true
    }

    private var away = true
    private var returned = false

    override fun onStop() {
        Watching.onScreen = false
        away = !DeviceKey.gate.asking // PIN на Android 10 — отдельный экран: возврат с него не повод спрашивать снова
        AppLock.stopped()
        super.onStop()
    }

    /** Замок только что встал: спросить отпечаток при первом onResume, а не при каждом (окно само ставит экран на паузу). */
    private var lockAsk = false
    private val unlocking = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Отпечаток для замка — тем же окном, что и для ключа: ответ засчитывается и подключениям на 5 минут. */
    private fun unlock() {
        if (!unlocking.compareAndSet(false, true)) return
        DeviceKey.gate.reset()
        thread(name = "app-unlock") {
            try { if (DeviceKey.gate.await()) runOnUiThread { AppLock.locked.value = false } } finally { unlocking.set(false) }
        }
    }

    override fun onResume() {
        super.onResume()
        UpdateInstall.resume(this) // вернулись из настройки «Установка приложений»
        DeviceKey.gate.asker = ::askPresence
        // только возврат в приложение: после отказа на экране PIN (Android 10) onResume приходит тоже, и окно открывалось бы по кругу
        if (returned) { returned = false; DeviceKey.gate.reset(); CatalogHub.shared.wakeAll() } // после asker: ключу может понадобиться отпечаток
        DeviceKey.dropLegacyUnless(store.all())
        // после onResume: окно отпечатка показывается только экрану в состоянии RESUMED, а оно наступает после возврата отсюда
        if (lockAsk) { lockAsk = false; window.decorView.post { unlock() } }
    }

    /** Окно отпечатка открыто с этого экрана. */
    private var prompting = false

    override fun onDestroy() {
        if (prompting) DeviceKey.gate.abandon()
        super.onDestroy()
    }

    override fun onPause() {
        if (DeviceKey.gate.asker == ::askPresence) DeviceKey.gate.asker = null
        super.onPause()
    }

    /** Окно отпечатка или PIN (iOS PresenceGate.authorizeSigning): ключ телефона подпишет следующие 5 минут. */
    private fun askPresence(answer: (Boolean) -> Unit): Boolean {
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return false
        val done = { ok: Boolean -> prompting = false; answer(ok) }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread DeviceKey.gate.abandon()
            prompting = true
            runCatching {
                val prompt = androidx.biometric.BiometricPrompt(this, androidx.core.content.ContextCompat.getMainExecutor(this),
                    object : androidx.biometric.BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: androidx.biometric.BiometricPrompt.AuthenticationResult) = done(true)
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                            // ушли из приложения при открытом окне: это не отказ, после возврата спросим снова
                            if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) away = true
                            done(false)
                        }
                    })
                val info = androidx.biometric.BiometricPrompt.PromptInfo.Builder()
                    .apply {
                        // одно окно на замок и ключ; под замком — подписи замка
                        if (AppLock.locked.value) setTitle(getString(R.string.app_lock_title)).setSubtitle(getString(R.string.app_lock_sub))
                        else setTitle(getString(R.string.presence_title)).setSubtitle(getString(R.string.presence_sub))
                    }
                    // лицо узнано — сразу дальше, без кнопки «Подтвердить» (подсказка: производитель может её не учесть)
                    .setConfirmationRequired(false)
                    .apply {
                        // сильная биометрия вместе с PIN в одном окне есть только с Android 11
                        if (android.os.Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(
                            androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG or androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                        else @Suppress("DEPRECATION") setDeviceCredentialAllowed(true)
                    }
                    .build()
                prompt.authenticate(info)
            }.onFailure { done(false) }
        }
        return true
    }

    /** Звать до смены экрана: просьба действует, пока жив вид, которому клавиатура открыта. */
    private fun hideKeyboard() {
        getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(window.decorView.windowToken, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        store = HostStore(this)
        Appearance.load(this)
        // E2E: `am start … --ez assumeAway true` в отладочной сборке — служба считает мак свободным
        val assumeAway = dev.agdroid.BuildConfig.DEBUG && intent.getBooleanExtra(WatchService.EXTRA_ASSUME_AWAY, false)
        if (WatchService.enabled(this)) WatchService.start(this, assumeAway)
        // пересозданный экран и запуск из недавних получают старый интент: то нажатие уже отработало
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) notified = fromNotification(intent)
        AppLock.hideRecents(this)
        // без сохранённого состояния экран открыт заново, а не пересоздан сменой языка или поворотом
        if (savedInstanceState == null) AppLock.launched()
        setContent {
            AgTheme {
                // смена языка пересоздаёт экран: настройки остаются открытыми
                var screen by remember { mutableStateOf<Screen>(when {
                    savedInstanceState?.getBoolean("settings") == true -> Screen.Settings
                    Welcome.due(this@MainActivity, store.all().isNotEmpty()) -> Screen.Welcome
                    // единственный хост открывается сразу, назад — к списку (iOS HostsView, a7a2b5bd)
                    else -> store.all().singleOrNull()?.let { Screen.HostDetail(it) } ?: Screen.Hosts
                }) }
                SideEffect { onSettings = screen == Screen.Settings }
                // флаг окна действует, только пока окно видно: ушли из приложения — экран снова гаснет сам
                val awake = Appearance.keepAwake.value
                SideEffect {
                    if (awake) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                LaunchedEffect(notified) { notified?.let { if (it !is Screen.Terminal) hideKeyboard(); screen = it; notified = null } }
                // и при возврате: приложение живёт в фоне неделями, запуска можно не дождаться
                LaunchedEffect(Unit) { repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) { UpdateCheck.run(this@MainActivity) } }
                var hosts by remember { mutableStateOf(store.all()) }
                val back = {
                    hideKeyboard()
                    screen = when (val s = screen) { is Screen.Terminal -> Screen.HostDetail(s.host); is Screen.Page -> Screen.HostDetail(s.host); else -> Screen.Hosts }
                    hosts = store.all()
                }
                BackHandler(enabled = screen != Screen.Hosts) { back() }
                val locked = AppLock.locked.value
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                // под замком приложение не видно и спецвозможностям: дерево семантики пустое
                Surface(Modifier.fillMaxSize().then(if (locked) Modifier.clearAndSetSemantics {} else Modifier)) {
                    when (val s = screen) {
                        Screen.Hosts -> HostsScreen(hosts, onAdd = { screen = Screen.AddHost }, onOpen = { screen = Screen.HostDetail(it) }, onSettings = { screen = Screen.Settings })
                        Screen.Settings -> SettingsScreen(onBack = back, notifications = { NotificationsRow() })
                        Screen.Welcome -> WelcomeScreen(notifications = { NotificationsRow() }, onDone = { screen = Screen.Hosts })
                        Screen.AddHost -> AddHostScreen(onBack = back, onDone = { screen = Screen.HostDetail(it); hosts = store.all() })
                        // свой экран на хост: окно с ответом одного хоста не остаётся над другим, открытым из уведомления
                        is Screen.HostDetail -> key(s.host.streamKey) { HostDetailScreen(s.host, s.focus, s.tap, onBack = back,
                            onOpen = { row, keeping, pane -> screen = if (row.session.isPage) Screen.Page(s.host, row.session, row.window) else Screen.Terminal(s.host, row.session, row.window, keeping, pane) },
                            onRemoved = { store.remove(s.host); hosts = store.all(); screen = Screen.Hosts },
                            onRenamed = { renamed -> store.save(renamed); hosts = store.all(); screen = s.copy(host = renamed) }) }
                        is Screen.Terminal -> PaneScreen(s.host, s.session, s.window, s.keeping, s.pane, onBack = back)
                        is Screen.Page -> {
                            val link = remember(s.host, s.session.id) {
                                PageLink({ HostLogin.open(s.host) }, s.session.id)
                            }
                            PageScreen(s.session.name, s.host.name, link, onBack = back,
                                actions = { live -> TerminalMenu(s.host, s.session.id, s.window, null, enabled = live) })
                        }
                    }
                }
                if (locked) LockScreen(onUnlock = ::unlock, onBack = { moveTaskToBack(true) })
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

    /** Имя, под которым телефон виден на хосте (iOS AddHostView `pairingName`): по умолчанию имя устройства, пробелы — дефисами. */
    private fun pairingName(): String = getSharedPreferences("settings", MODE_PRIVATE).getString("pairingName", null)
        ?: dev.agdroid.hosts.cleanPhoneName(deviceName().trim().replace(Regex("\\s+"), "-"))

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
                    UpdateOffer(r, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                } }
                if (hosts.isEmpty()) item {
                    Text(stringResource(R.string.hosts_empty),
                        Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(hosts, key = { _, it -> "${it.user}@${it.address}:${it.port}" }) { i, h ->
                    HostRow(h, Modifier.groupedItem(i, hosts.size)) { onOpen(h) }
                }
                if (hosts.isNotEmpty()) item {
                    Text(stringResource(R.string.hosts_footer),
                        Modifier.padding(horizontal = 32.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    /**
     * Строка хоста (iOS HostsView.swift `HostRow`, `HostSummary`): как стоит связь, когда был на связи, число окон
     * и худший статус. Держит тот же общий поток каталога, что экран сессий и фоновая служба.
     */
    @Composable
    private fun HostRow(h: Host, modifier: Modifier, onOpen: () -> Unit) {
        val stream = remember(h) {
            CatalogHub.shared.acquire(h.streamKey) { HostLogin.open(h) }
        }
        DisposableEffect(stream) { onDispose { CatalogHub.shared.release(h.streamKey, stream) } }
        val state by stream.state.collectAsState()
        SeenWhileLive(h, state.status)
        val unreachable = state.status is CatalogStream.Status.Retrying
        val kind = state.hostKind ?: h.kind
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        ListItem(
            modifier = modifier.clickable { askAgain(stream); onOpen() }.alpha(if (unreachable) 0.5f else 1f).testTag("host:${h.name}"),
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            leadingContent = { Icon(if (kind == "server") Icons.Outlined.Dns else Icons.Outlined.LaptopMac, null, Modifier.size(28.dp)) },
            headlineContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(h.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(if (kind == "server") R.string.host_kind_server else R.string.host_kind_mac),
                        style = MaterialTheme.typography.labelSmall, color = muted)
                }
            },
            supportingContent = { Column {
                when (val s = state.status) {
                    CatalogStream.Status.Live -> Text(stringResource(R.string.sessions_connected))
                    CatalogStream.Status.Connecting -> Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.sessions_connecting))
                    }
                    // без подтверждения личности хост не «недоступен»: связь есть, ключ ждёт отпечатка
                    is CatalogStream.Status.Retrying -> if (s.reason.id == R.string.presence_needed || s.reason.id == R.string.presence_key_invalidated)
                        Text(s.reason.get(this@MainActivity), color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis) else {
                        val now by produceState(System.currentTimeMillis()) { while (true) { kotlinx.coroutines.delay(30_000); value = System.currentTimeMillis() } }
                        val ago = LastSeen.get(this@MainActivity, h)?.let {
                            if (now - it < 60_000) stringResource(R.string.host_seen_now)
                            else android.text.format.DateUtils.getRelativeTimeSpanString(it, now, android.text.format.DateUtils.MINUTE_IN_MILLIS,
                                android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE).toString()
                        }
                        Text(listOfNotNull(stringResource(R.string.host_unreachable), s.reason.get(this@MainActivity).trimEnd('.'),
                            ago?.let { stringResource(R.string.host_seen, it) }).joinToString(" · "), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    is CatalogStream.Status.Refused -> Text(if (s.keyChanged != null) stringResource(R.string.key_changed_row) else s.reason.get(this@MainActivity),
                        color = if (s.keyChanged != null) MaterialTheme.colorScheme.error else StatusColors.blocked, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                // сопряжён до ключа с подтверждением личности: входит без отпечатка, пока не сопрягут заново
                if (!h.presence) Text(stringResource(R.string.presence_repair_row), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("repair-host"))
            } },
            trailingContent = {
                if (state.status == CatalogStream.Status.Live) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("host-summary")) {
                    // число окон знает только мак; пока каталог не свежий, худший статус может быть неполным
                    val windows = (state.windows.size + state.refused.size).takeIf { kind != "server" && it > 0 }
                        ?.let { pluralStringResource(R.plurals.host_windows, it, it) }
                    val text = listOfNotNull(windows, stringResource(R.string.host_incomplete).takeIf { !state.fresh || state.loading || state.refused.isNotEmpty() }).joinToString(" · ")
                    if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.labelMedium, color = muted)
                    SessionList.worst(state.windows.map { it.second })?.let { w ->
                        Spacer(Modifier.width(6.dp))
                        StatusMark(w)
                    }
                }
            },
        )
    }

    /**
     * Человек сам нажал на хост или «Повторить»: пробуем сразу и после отказа снова спрашиваем отпечаток. iOS на строке
     * недоступного хоста только повторяет; здесь она ещё и открывается: переименовать и забыть хост можно лишь внутри.
     */
    private fun askAgain(stream: CatalogStream) {
        val s = stream.state.value.status
        // хосту с другим ключом повтор не поможет: его можно только удалить
        if (s !is CatalogStream.Status.Retrying && !(s is CatalogStream.Status.Refused && s.keyChanged == null)) return
        val timedOut = s is CatalogStream.Status.Retrying && s.reason.id == R.string.net_timeout
        val retry = { DeviceKey.gate.reset(); stream.retryNow() }
        if (timedOut) withLocalNetwork(retry) else retry()
    }

    /** Отметка «был на связи», пока поток живой: и при входе, и раз в минуту, чтобы после обрыва время было верным. */
    @Composable
    private fun SeenWhileLive(h: Host, status: CatalogStream.Status) {
        LaunchedEffect(h, status == CatalogStream.Status.Live) {
            while (status == CatalogStream.Status.Live) { LastSeen.mark(this@MainActivity, h); kotlinx.coroutines.delay(60_000) }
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

    /** Переживает уход с экрана: тем же кодом пробуют ещё раз. */
    private val lastPairing = Pairer.Last()

    @Composable
    private fun AddHostContent(onDone: (Host) -> Unit) {
        var code by remember { mutableStateOf("") }
        var status by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        var name by remember { mutableStateOf(pairingName()) }
        Text(stringResource(R.string.add_hint),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(name, { typed ->
                name = dev.agdroid.hosts.cleanPhoneName(typed)
                getSharedPreferences("settings", MODE_PRIVATE).edit().putString("pairingName", name).apply()
            }, label = { Text(stringResource(R.string.add_name)) }, supportingText = { Text(stringResource(R.string.add_name_sub)) },
            singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("add-name"),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(autoCorrectEnabled = false,
                capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None))

        // ушли с экрана — сопряжение не должно открыть хост поверх того, куда ушли
        var pairer by remember { mutableStateOf<Pairer?>(null) }
        DisposableEffect(Unit) { onDispose { pairer?.cancel() } }
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        fun pair(parsed: PairingCode) {
            val attempt = Pairer(store, name.ifEmpty { pairingName() }.ifEmpty { "android" }, last = lastPairing).also { pairer = it }
            thread {
                try {
                    val host = attempt.pair(parsed) { step ->
                        runOnUiThread {
                            status = when (step) {
                                Pairer.Step.Connecting -> getString(R.string.pair_connecting, parsed.host)
                                is Pairer.Step.Confirm -> getString(R.string.pair_confirm, step.digits.chunked(3).joinToString(" "))
                                Pairer.Step.Finishing -> getString(R.string.pair_finishing)
                            }
                        }
                    }
                    runOnUiThread { busy = false; if (!attempt.cancelled) onDone(host) }
                } catch (e: Exception) {
                    runOnUiThread { busy = false; status = getString(R.string.failed_with, reason(e).get(this@MainActivity)) }
                }
            }
        }

        fun start(text: String) {
            focus.clearFocus() // ответ — под полем, клавиатура закрыла бы его
            val parsed = try { PairingCode.parse(text) } catch (e: PairingCode.Error) { status = e.text.get(this@MainActivity); return }
            busy = true
            status = ""
            withLocalNetwork { pair(parsed) }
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
    private fun PaneScreen(host: Host, opened: CatalogSession, window: String?, keeping: Boolean?, wanted: String?, onBack: () -> Unit) {
        // имя и половины меняются, пока терминал открыт (iOS PaneSession.catalog); без связи и у закрытой сессии — последние
        val catalog = remember(host) { CatalogHub.shared.acquire(host.streamKey) { HostLogin.open(host) } }
        DisposableEffect(catalog) { onDispose { CatalogHub.shared.release(host.streamKey, catalog) } }
        val state by catalog.state.collectAsState()
        val known = remember(host, opened.id) { arrayOf(opened) }
        val session = remember(known, state.rows) {
            state.rows.firstNotNullOfOrNull { r -> (r as? SessionRow.Item)?.session?.takeIf { it.id.equals(opened.id, ignoreCase = true) } }?.also { known[0] = it } ?: known[0]
        }
        val first = remember(host, opened.id) { opened.attachPane(wanted) }
        if (first == null) { LaunchedEffect(Unit) { onBack() }; return } // список такую не открывает
        // разделённая сессия: какая половина на экране; смена отпускает одну панель и берёт другую (как iOS switchPane)
        var shown by remember(host, session.id) { mutableStateOf(first.identity) }
        val held = remember(host, session.id) { arrayOf(first) }
        // показанная половина закончилась — остаёмся на ней: другую мог занять мак, её открывает только нажатие
        val pane = session.panes.firstOrNull { it.identity == shown && it.held != true && it.endpoint != null }?.also { held[0] = it } ?: held[0]
        val left = session.panes.none { it.identity == pane.identity } && session.attachPane() != null
        // свайп вбок по терминалу тоже переключает половину (iOS #1324)
        val swipe: ((Int) -> Unit)? = if (session.panes.size > 1) { step -> dev.agdroid.core.PaneSides.beside(session, pane.identity, step)?.let { shown = it } } else null
        val drafts = dev.agdroid.core.ComposeDrafts.of(host.hostKey)
        val kept by drafts.drafts.collectAsState()
        // половина с черновиком закончилась и ушла из разделения: дотянуться до неё больше нельзя — скопировать или
        // выбросить (iOS PaneView `stranded`)
        val stranded = if (kept.isEmpty()) null else drafts.stranded(session.id, pane.identity, session.panes.map { it.identity })
        if (stranded != null) {
            val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
            AlertDialog(onDismissRequest = {}, title = { Text(stringResource(R.string.split_other_ended)) },
                dismissButton = { TextButton(onClick = { drafts.drop(stranded) }, modifier = Modifier.testTag("stranded-discard")) { Text(stringResource(R.string.discard)) } },
                confirmButton = { TextButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(drafts.text(stranded).orEmpty())); drafts.drop(stranded) },
                    modifier = Modifier.testTag("stranded-copy")) { Text(stringResource(R.string.copy_draft)) } })
        }
        // спрятанная строка половин (iOS «Hide split switch»): сторона уходит в подзаголовок, переключает свайп
        val hide = remember { ComposePrefs.hideSplitSwitch(this@MainActivity) }
        val shownSide = if (hide && session.panes.size > 1) shownSideLabel(session, pane.identity) else null
        val switcher: (@Composable () -> Unit)? = if (session.panes.size < 2 && !left) null else {
            { PaneSwitcher(session, pane.identity, drafted = kept.keys, drafts = drafts) { shown = it } }
        }
        key(pane.identity) { PaneTerminal(host, session, window, pane, keeping, onBack, swipe, drafts, shownSide, switcher) { if (!hide || left) switcher?.invoke() } }
    }

    @Composable
    private fun PaneTerminal(host: Host, session: CatalogSession, window: String?, pane: dev.agdroid.core.CatalogPane, keeping: Boolean?, onBack: () -> Unit,
                             switchPane: ((Int) -> Unit)?, drafts: dev.agdroid.core.ComposeDrafts, shownSide: String?,
                             askSwitcher: (@Composable () -> Unit)?, header: @Composable () -> Unit) {
        val controller = remember(host, session.id) {
            PaneController({ HostLogin.open(host) }, pane, session.hasAgent,
                // выбор из меню строки держится и при смене половины, пока не вернулись к списку (iOS #1301)
                keepHostSize = { keeping ?: ComposePrefs.keepHostSize(this@MainActivity) })
        }
        DisposableEffect(session.id) { Watching.session = session.id; onDispose { if (Watching.session == session.id) Watching.session = null } }
        val stream = remember(host, session.id) {
            dev.agdroid.ssh.PresentStream({ HostLogin.open(host) }, session.id, pane.identity)
        }
        // в разделённой сессии — половина, которую ведёт телефон: первая — primary
        val side = if (session.panes.size > 1) (if (session.panes.indexOfFirst { it.identity == pane.identity } == 0) "primary" else "split") else null
        val openOriginal: (String, (Boolean) -> Unit) -> Unit = { path, done ->
            thread {
                val reply = runCatching {
                    val c = HostLogin.open(host)
                    try { c.sessionAction(SessionAction.imageArguments(session.id, window, side, path)) } finally { c.close() }
                }.getOrElse { ActionReply.Unanswered }
                done(reply is ActionReply.Ok)
            }
        }
        TerminalScreen(session.name, controller, subtitle = host.name, side = shownSide, onBack = onBack, stream = stream, header = header, switchPane = switchPane,
            drafts = drafts, draftPane = pane.identity, draftSession = session.id, openOriginal = openOriginal, askSwitcher = askSwitcher, actions = { covered, usable ->
            // в разделённой сессии — в показанной половине (`--pane-id`, новый мак)
            TerminalMenu(host, session.id, window, pane.identity.takeIf { session.panes.size > 1 }, enabled = usable, hidden = covered, stream = stream)
        })
    }

    /**
     * «⋮»: «Файлы» папки панели (на iPhone пункта нет: там страницу открывают командой) и «Свои команды» мака (iOS CustomCommands, #1272) для терминала и страницы: список `keymap list`, запуск
     * `keymap run` в окне сессии. У agterm-server своих команд нет — меню не показываем; [enabled] — канал живой.
     * [hidden] прячет кнопку, а не всё меню: команда может сама открыть страницу, и отказ мака всё равно надо показать.
     */
    @Composable
    private fun TerminalMenu(host: Host, session: String, window: String?, pane: String?, enabled: Boolean, hidden: Boolean = false, stream: dev.agdroid.ssh.PresentStream? = null) {
        val opensFolder = stream?.opensFolder?.collectAsState()?.value == true
        val folderRefusal = stream?.folderRefusal?.collectAsState()?.value
        folderRefusal?.let { OutcomeDialog(host.name, it.get(this)) { stream?.folderRefusalSeen() } }
        val hasCommands = !window.isNullOrEmpty()
        if (!hasCommands && !opensFolder) return
        var commands by remember { mutableStateOf(false) }
        var names by remember { mutableStateOf<List<String>?>(null) }
        var failure by remember { mutableStateOf<String?>(null) }
        var commandOutcome by remember { mutableStateOf<String?>(null) }
        var menu by remember { mutableStateOf(false) }
        LaunchedEffect(enabled) { if (!enabled) { commands = false; menu = false } }
        fun request(arguments: List<String>, operands: List<String> = emptyList(), done: (ActionReply) -> Unit) = thread {
            val reply = runCatching {
                val c = HostLogin.open(host)
                try { c.sessionAction(arguments, operands) } finally { c.close() }
            }.getOrElse { ActionReply.Unanswered }
            runOnUiThread { done(reply) }
        }
        if (!hidden) Box {
            IconButton(onClick = { menu = true }, enabled = enabled, modifier = Modifier.testTag("terminal-more")) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more)) }
            DropdownMenu(menu, { menu = false }) {
                if (opensFolder) DropdownMenuItem(text = { Text(stringResource(R.string.files_list)) }, modifier = Modifier.testTag("files-open"), onClick = { menu = false; stream?.openFolder() })
                if (hasCommands) DropdownMenuItem(text = { Text(stringResource(R.string.custom_commands)) }, modifier = Modifier.testTag("custom-commands-open"), onClick = {
                    menu = false; commands = true; names = null; failure = null
                    request(listOf("keymap", "list")) { r ->
                        when (r) {
                            is ActionReply.Ok -> names = ActionReply.commandNames(r.result)
                            is ActionReply.Refused -> failure = r.reason.get(this@MainActivity)
                            ActionReply.TooOld -> failure = getString(R.string.action_too_old, host.name)
                            ActionReply.Unanswered -> failure = getString(R.string.custom_commands_unanswered, host.name)
                        }
                    }
                })
            }
        }
        if (commands) CustomCommandsSheet(host.name, names, failure, onDismiss = { commands = false }, onRun = { name ->
            commands = false
            request(SessionAction.runArguments(session, window.orEmpty(), pane), listOf(name)) { r ->
                commandOutcome = when (r) {
                    is ActionReply.Ok -> null
                    is ActionReply.Refused -> r.reason.get(this@MainActivity)
                    ActionReply.TooOld -> getString(R.string.action_too_old, host.name)
                    ActionReply.Unanswered -> getString(R.string.custom_command_unanswered, host.name, name)
                }
            }
        })
        commandOutcome?.let { OutcomeDialog(host.name, it) { commandOutcome = null } }
    }

    @Composable
    private fun HostDetailScreen(host: Host, focus: String?, tap: Int, onBack: () -> Unit, onOpen: (SessionRow.Item, Boolean?, String?) -> Unit, onRemoved: () -> Unit,
                                 onRenamed: (Host) -> Unit = {}) {
        // тот же поток, что у фоновой службы: второй catalog subscribe на тот же мак не открываем
        val stream = remember(host) {
            CatalogHub.shared.acquire(host.streamKey) { HostLogin.open(host) }
        }
        DisposableEffect(stream) { onDispose { CatalogHub.shared.release(host.streamKey, stream) } }
        val state by stream.state.collectAsState()
        SeenWhileLive(host, state.status)
        var confirmForget by remember { mutableStateOf(false) }
        var renamingHost by remember { mutableStateOf(false) }
        val context = LocalContext.current
        // карточка вопроса: id сессии, отправка, итог
        var asking by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        var note by remember { mutableStateOf<String?>(null) }
        // действия с сессиями (iOS SessionsView, #1272): один запрос за раз, без повтора — мак мог его уже выполнить
        var creating by remember { mutableStateOf(false) }
        var renaming by remember { mutableStateOf<SessionRow.Item?>(null) }
        var closingGroup by remember { mutableStateOf<Closing?>(null) }
        var working by remember { mutableStateOf<String?>(null) }
        var outcome by remember { mutableStateOf<String?>(null) }
        var created by remember { mutableStateOf<String?>(null) }
        val acting = state.status == CatalogStream.Status.Live && state.fresh && working == null
        fun perform(label: String, unanswered: String, arguments: List<String>, operands: List<String> = emptyList(), onOk: (ActionReply.Ok) -> Unit = {},
                    onRefused: (ActionReply.Refused) -> Unit = { outcome = it.reason.get(this@MainActivity) }) {
            working = label
            thread {
                val reply = runCatching {
                    val c = HostLogin.open(host)
                    try { c.sessionAction(arguments, operands) } finally { c.close() }
                }.getOrElse { ActionReply.Unanswered }
                runOnUiThread {
                    working = null
                    when (reply) {
                        is ActionReply.Ok -> onOk(reply)
                        is ActionReply.Refused -> onRefused(reply)
                        ActionReply.TooOld -> outcome = getString(R.string.action_too_old, host.name)
                        ActionReply.Unanswered -> outcome = unanswered
                    }
                }
            }
        }
        fun create(action: SessionAction, window: String) = perform(getString(R.string.working_creating),
            getString(R.string.action_unanswered_create, host.name), action.arguments(window),
            onOk = { ok -> ok.id?.let { created = it } ?: run { outcome = getString(R.string.action_not_yet) } })
        fun close(group: Closing) = perform(getString(R.string.working_closing, group.name),
            getString(R.string.action_unanswered_close, host.name, group.name),
            SessionAction.closeArguments(group.id, group.catalog, group.companions.map { it.id }),
            onRefused = { refused ->
                // группа могла измениться, пока спрашивали: тогда спросить заново с новым списком компаньонов
                val now = closing(stream.state.value.windows, group.id, group.window)
                if (now != null && now.companions.map { it.id } != group.companions.map { it.id }) closingGroup = now
                else outcome = refused.reason.get(this@MainActivity)
            })
        fun snooze(row: SessionRow.Item, preset: String?, wake: dev.agdroid.core.SnoozeWake?) = perform(
            if (preset == null) getString(R.string.working_wake_mode) else getString(R.string.working_snoozing, row.session.name),
            getString(R.string.action_unanswered_snooze, host.name),
            dev.agdroid.core.Snooze.snoozeArguments(row.snooze?.owner ?: row.session.id, row.window, preset, wake))
        fun unsnooze(row: SessionRow.Item, then: () -> Unit = {}) = perform(getString(R.string.working_unsnoozing, row.session.name),
            getString(R.string.action_unanswered_unsnooze, host.name, row.session.name),
            dev.agdroid.core.Snooze.unsnoozeArguments(row.session.id, row.window), onOk = { then() })
        // не открылась — говорим почему, окном поверх списка, где бы он ни был прокручен (iOS #1423)
        fun open(row: SessionRow.Item, keeping: Boolean?, pane: String? = null) {
            val why = row.session.notOpening(host.name)
            when {
                why != null -> outcome = why.get(this@MainActivity)
                // усыплённую, чьи уведомления мак держит, сначала будим, как клик на маке (iOS `HostSessions.reach`)
                row.snooze?.held == true && acting -> unsnooze(row) {
                    // пока будили, сессия могла закончиться
                    val now = stream.state.value.rows.firstOrNull { it is SessionRow.Item && it.session.id == row.session.id } as? SessionRow.Item
                    val gone = if (now == null) getString(R.string.session_not_listed) else now.session.notOpening(host.name)?.get(this@MainActivity)
                    if (gone != null) outcome = gone else onOpen(now!!, keeping, pane)
                }
                else -> onOpen(row, keeping, pane)
            }
        }
        val keyChanged = (state.status as? CatalogStream.Status.Refused)?.keyChanged
        if (keyChanged != null) HostKeyMismatchScreen(host.name, pairedFingerprint(host.hostKey), keyChanged, onBack = onBack,
            onRemove = { confirmForget = true })
        else SessionsScreen(
            title = host.name, state = state,
            onOpen = { row -> open(row, null) },
            // другой размер на одно открытие (iOS SessionsView `otherSize`): те же правила snooze, что у нажатия
            otherSize = if (ComposePrefs.keepHostSize(this@MainActivity)) R.string.open_phone_size_once else R.string.open_host_size_once,
            onOpenOtherSize = { row -> open(row, !ComposePrefs.keepHostSize(this@MainActivity)) },
            onRetry = { askAgain(stream) },
            onForget = { confirmForget = true },
            onRenameHost = { renamingHost = true },
            onQuestion = { asking = it.session.id; note = null },
            onBack = onBack,
            rowActions = { row ->
                if (!acting) emptyList()
                else {
                    // как iOS `offered`: snooze-действия усыплённой, потом действия живой; «Усыпить» — у неусыплённой
                    val snoozed = if (row.snooze != null) listOf(RowAction.UNSNOOZE, RowAction.SNOOZE, RowAction.WAKE_MODE) else emptyList()
                    if (!row.session.isLive) snoozed
                    // флаг — только у мака, который их присылает (iOS: `flagged` не nil)
                    else snoozed + listOf(RowAction.RENAME, RowAction.DUPLICATE, RowAction.COMPANION) +
                        (if (row.session.flagged != null) listOf(RowAction.FLAG) else emptyList()) +
                        (if (row.snooze == null) listOf(RowAction.SNOOZE) else emptyList()) +
                        (if (state.checkedClose) listOf(RowAction.CLOSE) else emptyList())
                }
            },
            onSnooze = { row, preset, wake -> snooze(row, preset, wake) },
            onRowAction = { action, row ->
                when (action) {
                    RowAction.RENAME -> renaming = row
                    RowAction.DUPLICATE -> create(SessionAction.Duplicate(row.session.id, row.session.cwd), row.window)
                    RowAction.COMPANION -> create(SessionAction.CompanionOf(row.session.id), row.window)
                    RowAction.CLOSE -> closingGroup = closing(state.windows, row.session.id, row.window)
                        ?: run { outcome = getString(R.string.action_catching_up, host.name); null }
                    RowAction.UNSNOOZE -> unsnooze(row)
                    RowAction.FLAG -> {
                        val on = row.session.flagged != true
                        perform(getString(if (on) R.string.working_flagging else R.string.working_unflagging, row.session.name),
                            getString(R.string.action_unanswered_flag, host.name), SessionAction.flagArguments(row.session, row.window))
                    }
                    RowAction.SNOOZE, RowAction.WAKE_MODE -> {} // подменю в строке
                }
            },
            onNewSession = if (acting) ({ creating = true }) else null,
            initialFolded = remember(host) { dev.agdroid.hosts.Folds.get(this@MainActivity, host) },
            onFolded = { dev.agdroid.hosts.Folds.set(this@MainActivity, host, it) },
            panelLink = { tab ->
                PageLink({ HostLogin.open(host) },
                    tab.window, claim = dev.agdroid.core.PageAttach.panelArgs(tab.window), expectPage = tab.panel.page)
            },
            onPanelCommand = if (acting) ({ verb, tab ->
                perform(getString(if (verb == "close") R.string.working_panel_close else R.string.working_panel_reload),
                    getString(R.string.action_unanswered_panel, host.name), SessionAction.panelArguments(verb, tab.window, tab.panel.page))
            }) else null,
            initialPanelFolded = remember(host) { dev.agdroid.hosts.PanelPrefs.folded(this@MainActivity, host) },
            onPanelFolded = { dev.agdroid.hosts.PanelPrefs.setFolded(this@MainActivity, host, it) },
            initialPanelTab = remember(host) { dev.agdroid.hosts.PanelPrefs.tab(this@MainActivity, host) },
            onPanelTab = { dev.agdroid.hosts.PanelPrefs.setTab(this@MainActivity, host, it) },
        )
        if (creating) NewSessionSheet(state.windows, state.refused, state.loading, onPick = { action, window -> creating = false; create(action, window) }, onDismiss = { creating = false })
        renaming?.let { row ->
            RenameDialog(row.session.name, onDismiss = { renaming = null }, onRename = { name ->
                renaming = null
                perform(getString(R.string.working_renaming, row.session.name), getString(R.string.action_unanswered_rename, host.name, row.session.name),
                    SessionAction.renameArguments(row.session.id, row.window), listOf(name))
            })
        }
        closingGroup?.let { group -> CloseDialog(group, host.name, onClose = { closingGroup = null; close(group) }, onDismiss = { closingGroup = null }) }
        // созданная сессия открывается, как только каталог покажет её живой; не дождались за 10 с — говорим об этом
        created?.let { id ->
            WorkingDialog(stringResource(R.string.working_creating))
            val item = state.rows.firstOrNull { it is SessionRow.Item && it.session.id.equals(id, ignoreCase = true) && it.session.openable } as? SessionRow.Item
            LaunchedEffect(item != null) { if (item != null) { created = null; onOpen(item, null, null) } }
            LaunchedEffect(id) { kotlinx.coroutines.delay(10_000); if (created == id) { created = null; outcome = getString(R.string.action_not_yet) } }
        }
        working?.let { WorkingDialog(it) }
        outcome?.let { OutcomeDialog(host.name, it) { outcome = null } }
        // из уведомления: как только сессия появится в списке — её вопрос или терминал
        var focusDone by remember(focus, tap) { mutableStateOf(focus == null) }
        if (!focusDone) {
            val target = state.rows.firstOrNull { it is SessionRow.Item && it.session.id == focus } as? SessionRow.Item
            if (target != null) LaunchedEffect(target.session.id) {
                focusDone = true
                if (target.session.question != null) asking = target.session.id
                else target.session.notOpening(host.name)?.let { outcome = it.get(this@MainActivity) } ?: onOpen(target, null, null)
            } else if (state.fresh) LaunchedEffect(Unit) {
                // окна мака приходят по одному: сессия может быть в том, что ещё не дошло
                kotlinx.coroutines.delay(3_000)
                focusDone = true; outcome = getString(R.string.session_not_listed)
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
                        val c = HostLogin.open(host)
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
            onOpenSession = { asking = null; open(row, null, question.pane) },
            onDismiss = { asking = null },
        )
        // имя хоста живёт только на телефоне (на iPhone оно задаётся при добавлении): мак об этом не знает
        if (renamingHost) HostNameDialog(host.name, onDismiss = { renamingHost = false }, onSave = { renamingHost = false; onRenamed(host.copy(name = it.ifEmpty { Host.nameAt(host.address) })) })
        if (confirmForget) AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text(stringResource(R.string.forget_title, host.name)) },
            text = { Text(stringResource(R.string.forget_text)) },
            confirmButton = { TextButton(onClick = { confirmForget = false; onRemoved() }) { Text(stringResource(R.string.forget)) } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
