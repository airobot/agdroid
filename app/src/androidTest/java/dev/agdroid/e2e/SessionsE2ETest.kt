package dev.agdroid.e2e

import androidx.compose.ui.test.hasText
import dev.agdroid.R
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.agdroid.hosts.HostStore
import dev.agdroid.ui.MainActivity
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E2E на телефоне против настоящего мака: приложение уже сопряжено, мак доступен через Tailscale.
 * Ожидаемые имена сессий передаёт скрипт с мака: `-e sessions "Релизы|Харнес"` (берёт из agtermctl).
 * Запуск: scripts/e2e.sh (не через connectedAndroidTest — тот удаляет приложение вместе с сопряжением).
 */
@RunWith(AndroidJUnit4::class)
class SessionsE2ETest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun sessionsMatchMac() {
        val host = HostStore(rule.activity).all().firstOrNull()
        assumeTrue("телефон не сопряжён с маком", host != null)
        val expected = InstrumentationRegistry.getArguments().getString("sessions").orEmpty().split('|').filter { it.isNotBlank() }
        rule.onNodeWithText(host!!.name).performClick()
        for (name in expected) {
            rule.waitUntil(20_000) { rule.onAllNodes(hasText(name, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        }
        rule.onNodeWithText(rule.activity.getString(R.string.banner_connecting)).assertDoesNotExist()
    }
}
