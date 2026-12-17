package dev.agdroid.ui

import com.termux.view.ComposingDiff
import org.junit.Assert.assertEquals
import org.junit.Test

/** Слово клавиатуры уходит в терминал по букве; правка слова — стиранием и допечаткой разницы. */
class ComposingDiffTest {
    private fun d(a: String, b: String) = ComposingDiff.of(a, b).let { it.erase to it.append }

    @Test fun typingAddsOnlyNewLetters() {
        assertEquals(0 to "п", d("", "п"))
        assertEquals(0 to "р", d("п", "пр"))
        assertEquals(0 to "ивет", d("пр", "привет"))
    }

    @Test fun backspaceAndAutocorrect() {
        assertEquals(1 to "", d("прив", "при"))
        assertEquals(3 to "вет", d("приыыт", "привет")) // клавиатура поправила слово
        assertEquals(0 to " ", d("ls", "ls ")) // коммит с пробелом
        assertEquals(2 to "", d("ls", ""))
    }

    @Test fun emojiIsNotSplit() {
        assertEquals(1 to "😀", d("a😃", "a😀")) // один символ, а не половина пары
    }
}
