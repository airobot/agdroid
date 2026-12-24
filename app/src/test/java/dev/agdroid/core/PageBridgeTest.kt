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

    // перезагрузка без `current` — исходный файл, как у мака (`--current`) и iPhone (PanePages); навигация — куда просили
    @Test fun anOwnReloadWithoutCurrentReloadsTheOriginal() {
        assertEquals(PageBridge.Own.Reload(current = false), PageBridge.own(j("""{"cmd":"session.overlay.reload"}""")))
        assertEquals(PageBridge.Own.Reload(current = true), PageBridge.own(j("""{"cmd":"session.overlay.reload","args":{"current":true}}""")))
        assertEquals(PageBridge.Own.Navigate("back"), PageBridge.own(j("""{"cmd":"session.overlay.navigate","args":{"to":"back"}}""")))
    }
}
