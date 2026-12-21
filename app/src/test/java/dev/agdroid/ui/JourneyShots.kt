package dev.agdroid.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.R
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.CatalogQuestion
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.CatalogStatus
import dev.agdroid.core.RowSnooze
import dev.agdroid.core.SessionRow
import dev.agdroid.core.SnoozeWake
import dev.agdroid.core.UiText
import dev.agdroid.core.catalogJson
import dev.agdroid.hosts.Host
import dev.agdroid.hosts.HostStore
import dev.agdroid.ssh.CatalogStream
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Путь пользователя с первой установки на вымышленных данных, не тест: без AGDROID_JOURNEY_SHOTS пропускается и пишет
 * только в app/build/journey. Экраны до хоста — настоящий MainActivity на чистых настройках.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "ru-w411dp-h891dp-night-xxhdpi", sdk = [35])
class JourneyShots {
    @Before fun only() = assumeTrue(System.getenv("AGDROID_JOURNEY_SHOTS") != null)

    @get:Rule val activity = createAndroidComposeRule<MainActivity>()

    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun firstLaunch() {
        save("01-welcome")
        activity.onNodeWithTag("welcome-done").performClick()
        save("02-hosts-empty")
        activity.onNodeWithText(ctx.getString(R.string.hosts_add), useUnmergedTree = true).performClick()
        save("03-add-host")
    }

    @Test fun settingsFromHosts() {
        activity.onNodeWithTag("welcome-done").performClick()
        activity.onNodeWithTag("settings").performClick()
        save("05-settings")
    }

    /** Окна (экран и шторки) снимаются по отдельности: складываем их, как на экране. */
    private fun save(name: String) = JourneySave.save(activity.mainClock, { activity.waitForIdle() }, name)
}

/** Хосты после сопряжения: настоящий MainActivity с одним сохранённым хостом (вымышленным). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "ru-w411dp-h891dp-night-xxhdpi", sdk = [35])
class JourneyHostShots {
    @Before fun only() = assumeTrue(System.getenv("AGDROID_JOURNEY_SHOTS") != null)

    @get:Rule val rule = androidx.compose.ui.test.junit4.createEmptyComposeRule()

    @Test fun hostsWithOne() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        HostStore(ctx).save(Host("Mac Studio", "mac.example.ts.net", 22, "me", "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIExampleKeyOnly", "mac", presence = true))
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use {
            JourneySave.save(rule.mainClock, { rule.waitForIdle() }, "04-hosts-one")
        }
    }
}

/** Экраны после сопряжения: список сессий во всех состояниях, поверх него вопрос, и просмотр картинки. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "ru-w411dp-h891dp-night-xxhdpi", sdk = [35])
class JourneySessionShots {
    @Before fun only() = assumeTrue(System.getenv("AGDROID_JOURNEY_SHOTS") != null)

    @get:Rule val rule = createComposeRule()

    private val now = System.currentTimeMillis() / 1000.0
    private val pane = listOf(CatalogPane("P1", "agterm-1"))
    private val split = listOf(CatalogPane("L", "agterm-l"), CatalogPane("R", "agterm-r"))
    private fun s(id: String, name: String, state: String? = null, context: String? = null, ago: Int = 0, question: CatalogQuestion? = null,
                  panes: List<CatalogPane> = pane, page: JsonObject? = null, flagged: Boolean? = null, lifecycle: String = "live", axis: String? = null) =
        CatalogSession(id, name, status = state?.let { CatalogStatus(it) }, context = context, panes = panes, statusSince = now - ago,
            question = question, page = page, flagged = flagged, lifecycle = lifecycle, axis = axis)

    private val step = catalogJson.parseToJsonElement(
        """{"buttons":[{"id":"agent","label":"В Claude"},{"id":"next","label":"Отправить"}],"cancelID":"agent","choices":{"checked":["0"],"choices":[{"id":"0","label":"Оставить старый API","subtitle":"Добавить рядом v2"},{"id":"1","label":"Заменить","subtitle":"Одна миграция, клиенты обновятся вместе"}],"multiple":false,"other":"Другое"},"defaultID":"next","id":"Q1","message":"Claude Code","owner":0,"title":"Как выкатить изменение API?"}"""
    ) as JsonObject
    private val question = CatalogQuestion(step, "PQ", expires = now + 280)

    private val all = listOf(
        SessionRow.Header("", SessionRow.Kind.NEEDS_YOU),
        SessionRow.Item(s("A", "api: пагинация", "blocked", "спрашивает, как выкатить", 40, question), "Backend", "W", 0),
        SessionRow.Item(s("B", "Падает тест логина", "blocked", "ждёт разрешения", 300), "Web", "W", 0),
        SessionRow.Header("Backend"),
        SessionRow.Item(s("A", "api: пагинация", "blocked", "спрашивает, как выкатить", 40, question), "Backend", "W", 0),
        SessionRow.Item(s("C", "Миграция на Postgres 17", "active", "гоняет миграции", 90, panes = split, axis = "vertical"), "Backend", "W", 0),
        SessionRow.Item(s("D", "tests", "active", null, 20), "Backend", "W", 1, companionOf = "C"),
        SessionRow.Item(s("E", "Заметки к релизу 2.4", "completed", null, 1800, flagged = true), "Backend", "W", 0),
        SessionRow.Item(s("P", "README.md", page = buildJsonObject { put("kind", "markdown"); put("title", "README.md") }), "Backend", "W", 0),
        SessionRow.Header("Web"),
        SessionRow.Item(s("B", "Падает тест логина", "blocked", "ждёт разрешения", 300), "Web", "W", 0),
        SessionRow.Item(s("F", "Тёмная тема", "completed", null, 3600), "Web", "W", 0),
        SessionRow.Item(s("G", "~/projects/site", "idle"), "Web", "W", 0),
        SessionRow.Item(s("H", "старый сервер", lifecycle = "ended"), "Web", "W", 0),
        SessionRow.Header("1", SessionRow.Kind.SNOOZED),
        SessionRow.Item(s("I", "Ночной билд", "active", "собирает", 600), "Web", "W", 0,
            snooze = RowSnooze(now + 3600, SnoozeWake.ON_BLOCKED, held = false, owner = "I", wakesParent = false)),
    )

    private fun screen(state: CatalogStream.State, name: String) {
        rule.setContent { AgTheme { SessionsScreen("Mac Studio", state, onOpen = {}, onRetry = {}, onForget = {}, onBack = {}) } }
        JourneySave.save(rule.mainClock, { rule.waitForIdle() }, name)
    }

    @Test fun connecting() = screen(CatalogStream.State(), "10-sessions-connecting")
    @Test fun live() = screen(CatalogStream.State(CatalogStream.Status.Live, all, fresh = true), "11-sessions-all-kinds")
    @Test fun empty() = screen(CatalogStream.State(CatalogStream.Status.Live, emptyList(), fresh = true), "12-sessions-empty")
    @Test fun retrying() = screen(CatalogStream.State(CatalogStream.Status.Retrying(UiText.raw("истекло время ожидания")), all, fresh = false), "13-sessions-connection-lost")
    @Test fun refused() = screen(CatalogStream.State(CatalogStream.Status.Refused(UiText.raw("Ключ хоста изменился"), keyChanged = "SHA256:Zm9vYmFyZXhhbXBsZWtleQ"), emptyList()), "14-sessions-key-changed")

    @Test fun questionCard() {
        rule.setContent {
            AgTheme {
                SessionsScreen("Mac Studio", CatalogStream.State(CatalogStream.Status.Live, all, fresh = true), onOpen = {}, onRetry = {}, onForget = {}, onBack = {})
                QuestionCard("api: пагинация", question, busy = false, note = null, onAnswer = { _, _ -> }, onOpenSession = {}, onDismiss = {})
            }
        }
        JourneySave.save(rule.mainClock, { rule.waitForIdle() }, "15-question")
    }

    /** Превью картинки, какое Claude Code шлёт в терминал (~290 точек), в просмотре на весь экран. */
    @Test fun imagePreview() {
        val file = System.getenv("AGDROID_JOURNEY_IMAGE") ?: return
        val image = BitmapFactory.decodeFile(file)
        rule.setContent { AgTheme { ImageViewer(image) {} } }
        JourneySave.save(rule.mainClock, { rule.waitForIdle() }, "30-image-viewer")
    }
}

internal object JourneySave {
    fun save(clock: androidx.compose.ui.test.MainTestClock, idle: () -> Unit, name: String) {
        clock.autoAdvance = false
        repeat(40) { clock.advanceTimeBy(50); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        idle()
        @Suppress("UNCHECKED_CAST")
        val views = Class.forName("android.view.WindowManagerGlobal").let { c ->
            val g = c.getMethod("getInstance").invoke(null)
            (c.getDeclaredField("mViews").apply { isAccessible = true }.get(g) as List<android.view.View>).toList()
        }
        val w = views[0].width; val h = views[0].height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).apply { views.forEach { v -> val at = IntArray(2).also { v.getLocationOnScreen(it) }; save(); translate(at[0].toFloat(), at[1].toFloat()); v.draw(this); restore() } }
        val dir = File("build/journey").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        clock.autoAdvance = true
    }
}
