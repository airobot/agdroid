package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposeDraftsTest {
    // отправленный черновик ушёл: иначе следующее «Отправить» вставило бы его в терминал второй раз
    @Test fun aSentOrEmptiedDraftIsGone() {
        val d = ComposeDrafts()
        d.keep("A", "S", "git push")
        d.keep("A", "S", "")
        assertNull(d.text("A"))
        d.keep("A", "S", "git push")
        d.drop("A")
        assertNull(d.text("A"))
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

    @Test fun revisionAndDeliveryAreGuardedAndUnchangedTextPreservesDelivery() {
        val d = ComposeDrafts()
        val first = d.keep("A", "S", "git status")!!
        assertEquals(ComposeDrafts.Delivery.IDLE, first.delivery)

        assertTrue(d.setDeliveryIf("A", first.revision, ComposeDrafts.Delivery.PENDING))
        assertEquals(ComposeDrafts.Delivery.PENDING, d.draft("A")!!.delivery)
        assertTrue(d.setDeliveryIf("A", first.revision, ComposeDrafts.Delivery.UNCERTAIN))
        assertEquals(ComposeDrafts.Delivery.UNCERTAIN, d.draft("A")!!.delivery)

        // Неизменённый текст (движение каретки/выделения) не меняет ревизию и не сбрасывает UNCERTAIN
        val same = d.keep("A", "S", "git status")!!
        assertEquals(first.revision, same.revision)
        assertEquals(ComposeDrafts.Delivery.UNCERTAIN, same.delivery)

        // Фактическая правка создаёт новую ревизию и сбрасывает UNCERTAIN
        val edited = d.keep("A", "S", "git status -s")!!
        assertTrue(edited.revision > first.revision)
        assertEquals(ComposeDrafts.Delivery.IDLE, edited.delivery)

        // Запоздалое завершение старой ревизии не трогает новый черновик
        assertFalse(d.dropIfRevision("A", first.revision))
        assertFalse(d.setDeliveryIf("A", first.revision, ComposeDrafts.Delivery.UNCERTAIN))
        assertEquals("git status -s", d.text("A"))
        assertEquals(ComposeDrafts.Delivery.IDLE, d.draft("A")!!.delivery)

        // Совпадающая ревизия удаляется чисто
        assertTrue(d.dropIfRevision("A", edited.revision))
        assertNull(d.draft("A"))
    }

    @Test fun beginPendingAtomicallyClaimsNonPendingDraft() {
        val d = ComposeDrafts()
        assertNull(d.beginPending("A"))

        val first = d.keep("A", "S", "ls")!!
        assertEquals(first.revision to ComposeDrafts.Delivery.IDLE, d.beginPending("A"))
        assertEquals(ComposeDrafts.Delivery.PENDING, d.draft("A")!!.delivery)
        // Повторный захват уже PENDING черновика возвращает null
        assertNull(d.beginPending("A"))

        assertTrue(d.setDeliveryIf("A", first.revision, ComposeDrafts.Delivery.UNCERTAIN))
        assertEquals(first.revision to ComposeDrafts.Delivery.UNCERTAIN, d.beginPending("A"))
        assertEquals(ComposeDrafts.Delivery.PENDING, d.draft("A")!!.delivery)
    }
}
