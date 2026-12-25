package dev.agdroid.ui

import android.content.Context
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.Updates
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** «Позже» и «Пропустить» не путаются: первое возвращает предложение завтра, второе молчит до следующей версии. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class UpdateCheckTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val ctx = ApplicationProvider.getApplicationContext<Context>()

    @After fun reset() { UpdateCheck.offer.value = null }

    /** Последний ответ GitHub, записанный только что: до следующих суток приложение в сеть не идёт. */
    private fun found(version: String, now: Long = System.currentTimeMillis()) =
        ctx.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().putLong("last", now).putString("version", version)
            .putString("page", "https://github.com/airobot/agdroid/releases/tag/v$version").commit()

    private fun offered(now: Long = System.currentTimeMillis()) = runBlocking { UpdateCheck.run(ctx, now); UpdateCheck.offer.value?.version }

    private fun onHosts(block: () -> Unit) {
        Welcome.done(ctx)
        found("99.0.0")
        ActivityScenario.launch(MainActivity::class.java).use {
            rule.waitUntil(5_000) { rule.onAllNodes(hasTestTag("update-banner")).fetchSemanticsNodes().isNotEmpty() }
            block()
            rule.waitForIdle()
            rule.onNodeWithTag("update-banner").assertDoesNotExist()
        }
    }

    @Test fun laterBringsTheOfferBackTomorrow() {
        onHosts { rule.onNodeWithTag("update-later").performClick() }
        assertEquals(null, offered())
        val tomorrow = System.currentTimeMillis() + Updates.DAY_MS + 1000
        found("99.0.0", tomorrow)
        assertEquals("99.0.0", offered(tomorrow))
    }

    @Test fun skipHidesThatVersionOnly() {
        onHosts {
            rule.onNodeWithTag("update-details").performClick()
            rule.onNodeWithTag("update-skip").performClick()
        }
        val tomorrow = System.currentTimeMillis() + Updates.DAY_MS + 1000
        found("99.0.0", tomorrow)
        assertEquals(null, offered(tomorrow))
        found("99.0.1", tomorrow)
        assertEquals("99.0.1", offered(tomorrow))
    }
}
