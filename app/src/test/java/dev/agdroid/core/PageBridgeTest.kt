package dev.agdroid.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Куда идёт запрос страницы и что она получает в ответ (iOS `addressesOwnPage`, `HtmlOverlayBridge.reply(raw:)`). */
class PageBridgeTest {
    private fun j(s: String) = Json.parseToJsonElement(s) as JsonObject

    // своя перезагрузка page-строки остаётся на телефоне; с адресом — это команда маку о другой странице
    @Test fun onlyAnUnaddressedReloadOrNavigationStaysOnThePhone() {
        assertTrue(PageBridge.addressesOwnPage(j("""{"cmd":"session.overlay.reload","target":null}""")))
        assertTrue(PageBridge.addressesOwnPage(j("""{"cmd":"session.overlay.navigate","args":{"to":"back"}}""")))
        assertFalse(PageBridge.addressesOwnPage(j("""{"cmd":"session.overlay.reload","target":"OTHER"}""")))
        assertFalse(PageBridge.addressesOwnPage(j("""{"cmd":"session.overlay.navigate","args":{"to":"back","window":"W"}}""")))
        assertFalse(PageBridge.addressesOwnPage(j("""{"cmd":"session.notify"}""")))
    }

    // поле ответа, которого телефон не знает, доходит до страницы; отказ — текстом мака
    @Test fun theMacsReplyReachesThePageWhole() {
        assertEquals(j("""{"id":"S","new":[1]}""") to null, PageBridge.reply("""{"ok":true,"result":{"id":"S","new":[1]}}"""))
        assertEquals(null to "no such session", PageBridge.reply("""{"ok":false,"error":"no such session"}"""))
    }

    // перезагрузка без `current` — текущая страница, как у мака (`HtmlBridge.withDefaults`) и iPhone (`PanePages`);
    // только явное `current: false` перезагружает исходную; битые `args`/`current` — отказ без перезагрузки
    @Test fun anOwnReloadDefaultsToCurrentUnlessExplicitlyFalse() {
        assertEquals(PageBridge.Own.Reload(current = true), PageBridge.own(j("""{"cmd":"session.overlay.reload"}""")))
        assertEquals(PageBridge.Own.Reload(current = true), PageBridge.own(j("""{"cmd":"session.overlay.reload","args":null}""")))
        assertEquals(PageBridge.Own.Reload(current = true), PageBridge.own(j("""{"cmd":"session.overlay.reload","args":{}}""")))
        assertEquals(PageBridge.Own.Reload(current = true), PageBridge.own(j("""{"cmd":"session.overlay.reload","args":{"current":null}}""")))
        assertEquals(PageBridge.Own.Reload(current = true), PageBridge.own(j("""{"cmd":"session.overlay.reload","args":{"current":true}}""")))
        assertEquals(PageBridge.Own.Reload(current = false), PageBridge.own(j("""{"cmd":"session.overlay.reload","args":{"current":false}}""")))
        assertEquals(PageBridge.Own.Navigate("back"), PageBridge.own(j("""{"cmd":"session.overlay.navigate","args":{"to":"back"}}""")))

        for (bad in listOf(
            """{"cmd":"session.overlay.reload","args":"bad"}""",
            """{"cmd":"session.overlay.reload","args":[1]}""",
            """{"cmd":"session.overlay.reload","args":{"current":"false"}}""",
            """{"cmd":"session.overlay.reload","args":{"current":123}}""",
            """{"cmd":"session.overlay.reload","args":{"current":{}}}""",
            """{"cmd":"session.overlay.reload","args":{"current":[]}}""",
            """{"cmd":"session.overlay.navigate","args":{"to":123}}""",
        )) {
            assertTrue("expected own local routing for $bad", PageBridge.addressesOwnPage(j(bad)))
            val own = PageBridge.own(j(bad))
            assertTrue("expected Own.Invalid for $bad, got $own", own is PageBridge.Own.Invalid && own.error.startsWith("invalid request"))
        }
    }
}
