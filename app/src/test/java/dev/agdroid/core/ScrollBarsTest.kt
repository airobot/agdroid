package dev.agdroid.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Спрятанные панели — это и кнопка закрытия страницы: они должны возвращаться от любого движения вверх и у верха. */
class ScrollBarsTest {
    @Test fun downHidesUpShowsAndTheTopAlwaysShows() {
        val b = ScrollBars(slop = 24)
        assertFalse(b.scrolled(10, 10)) // дрожь пальца не прячет
        assertTrue(b.scrolled(60, 50))
        assertTrue(b.scrolled(50, -10)) // чуть вверх — ещё нет
        assertFalse(b.scrolled(20, -30))
        assertTrue(b.scrolled(200, 180))
        // страница сама вернулась к верху (перезагрузка, якорь): панели снова видны
        assertFalse(b.scrolled(0, -200))
    }

    @Test fun aTapTogglesAndAScrollUpStillBringsThemBack() {
        val b = ScrollBars(slop = 24)
        assertTrue(b.toggle())
        assertFalse(b.toggle())
        b.toggle()
        assertFalse(b.scrolled(300, -40))
    }
}
