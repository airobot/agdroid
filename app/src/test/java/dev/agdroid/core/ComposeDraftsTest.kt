package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
