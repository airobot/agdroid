package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposeDraftsTest {
    // отправленный черновик ушёл: иначе следующее «Отправить» вставило бы его в терминал второй раз
    @Test fun aSentOrEmptiedDraftIsGone() {
        val d = ComposeDrafts()
        val r1 = d.keep("A", "S", "git push")
        assertEquals(r1, d.revision("A"))
        d.keep("A", "S", "")
        assertNull(d.text("A"))
        val r2 = d.keep("A", "S", "git push")
        d.drop("A")
        assertNull(d.text("A"))
        // dropIf не стирает более новый черновик другой ревизии
        val rA = d.keep("A", "S", "draft A")
        val rB = d.keep("A", "S", "draft B")
        org.junit.Assert.assertFalse(d.dropIf("A", rA))
        org.junit.Assert.assertFalse(d.dropIf("A", r2))
        assertEquals("draft B", d.text("A"))
        org.junit.Assert.assertTrue(d.dropIf("A", rB))
        assertNull(d.text("A"))
    }

    @Test fun deliveryStatusFollowsRevisionAndResetsOnEdit() {
        val d = ComposeDrafts()
        val r1 = d.keep("A", "S", "first")
        assertEquals(ComposeDrafts.Delivery.IDLE, d.delivery("A"))
        org.junit.Assert.assertTrue(d.setDeliveryIf("A", r1, ComposeDrafts.Delivery.PENDING))
        assertEquals(ComposeDrafts.Delivery.PENDING, d.delivery("A"))
        org.junit.Assert.assertTrue(d.setDeliveryIf("A", r1, ComposeDrafts.Delivery.UNCERTAIN))
        assertEquals(ComposeDrafts.Delivery.UNCERTAIN, d.delivery("A"))
        // новая правка сбрасывает статус в IDLE и выдаёт новую ревизию; старая ревизия не может её перезаписать
        val r2 = d.keep("A", "S", "edited")
        assertEquals(ComposeDrafts.Delivery.IDLE, d.delivery("A"))
        org.junit.Assert.assertFalse(d.setDeliveryIf("A", r1, ComposeDrafts.Delivery.UNCERTAIN))
        org.junit.Assert.assertFalse(d.setDeliveryIf("A", r1, ComposeDrafts.Delivery.PENDING))
        assertEquals(ComposeDrafts.Delivery.IDLE, d.delivery("A"))
        org.junit.Assert.assertTrue(d.setDeliveryIf("A", r2, ComposeDrafts.Delivery.PENDING))
        assertEquals(ComposeDrafts.Delivery.PENDING, d.delivery("A"))
    }

    // остановленная половина остаётся в списке и вернётся — её черновик не «потерян»; ушедшая из списка — потерян,
    // но только пока показанная половина ещё есть, иначе закончилась вся сессия и вопрос задаёт её карточка
    @Test fun onlyADraftOfASideGoneFromTheSplitIsStranded() {
        val d = ComposeDrafts()
        d.keep("B", "S", "ответ для правой")
        d.keep("X", "other", "чужая сессия")
        assertNull(d.stranded("S", shown = "A", listed = listOf("A", "B")))
        assertEquals("B", d.stranded("S", shown = "A", listed = listOf("A")))
        assertNull(d.stranded("S", shown = "A", listed = listOf("B")))
    }
}
