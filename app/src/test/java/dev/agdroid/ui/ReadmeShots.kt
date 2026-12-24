package dev.agdroid.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.CatalogPane
import dev.agdroid.core.CatalogQuestion
import dev.agdroid.core.CatalogSession
import dev.agdroid.core.CatalogStatus
import dev.agdroid.core.SessionRow
import dev.agdroid.core.catalogJson
import dev.agdroid.ssh.CatalogStream
import kotlinx.serialization.json.JsonObject
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Скриншоты README на вымышленных данных, не тест: без AGDROID_SHOTS пропускается.
 * `AGDROID_SHOTS=1 ./gradlew :app:testDebugUnitTest --tests dev.agdroid.ui.ReadmeShots --rerun` → docs/readme/.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-w411dp-h891dp-night-xxhdpi", sdk = [35])
class ReadmeShots {
    @get:Rule val rule = createComposeRule()

    @Before fun only() = assumeTrue(System.getenv("AGDROID_SHOTS") != null)

    private fun pane(n: Int) = listOf(CatalogPane("P$n", "agterm-$n"))
    private fun s(id: String, name: String, state: String? = null, context: String? = null, ago: Int = 0, question: CatalogQuestion? = null) =
        CatalogSession(id, name, status = state?.let { CatalogStatus(it) }, context = context, panes = pane(id.hashCode()),
            statusSince = (System.currentTimeMillis() / 1000 - ago).toDouble(), question = question)

    private val step = catalogJson.parseToJsonElement(
        """{"buttons":[{"id":"agent","label":"In Claude"},{"id":"next","label":"Submit"}],"cancelID":"agent","choices":{"checked":["0"],"choices":[{"id":"0","label":"Keep the old API","subtitle":"Add a v2 endpoint next to it"},{"id":"1","label":"Replace it","subtitle":"One migration, clients update together"},{"id":"2","label":"Feature flag","subtitle":"Ship both, switch per user"}],"multiple":false,"other":"Other"},"defaultID":"next","id":"Q1","message":"Claude Code","owner":0,"title":"How should the API change ship?"}"""
    ) as JsonObject
    private val question = CatalogQuestion(step, "PQ", expires = (System.currentTimeMillis() / 1000 + 280).toDouble())

    private val rows = listOf(
        SessionRow.Header("", SessionRow.Kind.NEEDS_YOU),
        SessionRow.Item(s("A", "api: pagination", "blocked", "asks how to ship the change", 40, question), "Backend", "W", 0),
        SessionRow.Item(s("B", "Fix flaky login test", "blocked", "waiting for permission", 300), "Web", "W", 0),
        SessionRow.Header("Backend"),
        SessionRow.Item(s("A", "api: pagination", "blocked", "asks how to ship the change", 40, question), "Backend", "W", 0),
        SessionRow.Item(s("C", "Migrate to Postgres 17", "active", "running migrations", 90)
            .copy(info = dev.agdroid.core.CatalogInfo("""^[**12/40**](color: "blue") tables · ETA 6 min""", markdown = true)), "Backend", "W", 0),
        SessionRow.Item(s("D", "tests", "active", null, 20), "Backend", "W", 1),
        SessionRow.Item(s("E", "Release notes 2.4", "completed", null, 1800), "Backend", "W", 0),
        SessionRow.Header("Web"),
        SessionRow.Item(s("B", "Fix flaky login test", "blocked", "waiting for permission", 300), "Web", "W", 0),
        SessionRow.Item(s("F", "Dark theme polish", "completed", null, 3600), "Web", "W", 0),
        SessionRow.Item(s("G", "~/projects/site"), "Web", "W", 0),
    )
    private val state = CatalogStream.State(CatalogStream.Status.Live, rows, fresh = true)

    @Test fun sessions() {
        rule.setContent { AgTheme { SessionsScreen("Mac Studio", state, onOpen = {}, onRetry = {}, onForget = {}) } }
        save("sessions")
    }

    @Test @Config(qualifiers = "en-w411dp-h891dp-notnight-xxhdpi", sdk = [35]) fun sessionsLight() {
        rule.setContent { AgTheme { SessionsScreen("Mac Studio", state, onOpen = {}, onRetry = {}, onForget = {}) } }
        save("sessions-light")
    }

    @Test fun question() {
        rule.setContent {
            AgTheme {
                SessionsScreen("Mac Studio", state, onOpen = {}, onRetry = {}, onForget = {})
                QuestionCard("api: pagination", question, busy = false, note = null, onAnswer = { _, _ -> }, onOpenSession = {}, onDismiss = {})
            }
        }
        save("question")
    }

    @Test @Config(qualifiers = "en-w411dp-h891dp-notnight-xxhdpi", sdk = [35]) fun settingsLight() {
        // у телефона на снимке есть блокировка экрана: иначе «Вход по отпечатку» недоступен
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.app.KeyguardManager::class.java)).setIsDeviceSecure(true)
        rule.setContent { AgTheme { SettingsScreen(onBack = {}) } }
        save("settings-light")
    }

    /** Окна (экран и шторка) снимаются по отдельности: складываем их, как на экране. */
    private fun save(name: String) {
        // шторка выезжает анимацией: часы Compose крутим вручную, иначе снимок застаёт её за краем
        rule.mainClock.autoAdvance = false
        repeat(40) { rule.mainClock.advanceTimeBy(50); org.robolectric.shadows.ShadowLooper.idleMainLooper() }
        rule.waitForIdle()
        // captureToImage снимает окно шторки как основное: рисуем корневые View всех окон сами
        @Suppress("UNCHECKED_CAST")
        val views = Class.forName("android.view.WindowManagerGlobal").let { c ->
            val g = c.getMethod("getInstance").invoke(null)
            (c.getDeclaredField("mViews").apply { isAccessible = true }.get(g) as List<android.view.View>).toList()
        }
        val w = views[0].width; val h = views[0].height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(out).apply { views.forEach { v -> val at = IntArray(2).also { v.getLocationOnScreen(it) }; save(); translate(at[0].toFloat(), at[1].toFloat()); v.draw(this); restore() } }
        val dir = File("../docs/readme").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
