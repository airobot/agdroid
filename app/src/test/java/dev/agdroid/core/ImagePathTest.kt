package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Путь к оригиналу под картинкой: открыть не тот файл хуже, чем показать превью. */
class ImagePathTest {
    private val box = "  ╭───────────────╮\n  │\uDB3B\uDEEE\uDB3B\uDEEE│\n  ╰───────────────╯"

    @Test fun findsTheHookLineAfterTheToolLines() {
        val below = "$box\n  ⎿  \$ ls docs\n  ⎿  PostToolUse:Read says: \uD83D\uDDBC /Users/me/shots/screen.png\n\n⏺ Готово"
        assertEquals("/Users/me/shots/screen.png", ImagePath.find(below))
    }

    @Test fun joinsAPathClaudeWrappedOnANarrowPane() {
        val below = "$box\n  ⎿  PostToolUse:Read says: \uD83D\uDDBC /Users/me/Documents/Projects/a\n     gterm-android/docs/readme/terminal.png\n⏺ ok"
        assertEquals("/Users/me/Documents/Projects/agterm-android/docs/readme/terminal.png", ImagePath.find(below))
    }

    @Test fun aPastedPictureDoesNotTakeTheNextReadsPath() {
        // картинка из буфера в сообщении пользователя, а путь — у картинки из следующего ответа Claude
        val below = "$box\n\n⏺ Смотрю скрин\n  ⎿  PostToolUse:Read says: \uD83D\uDDBC /Users/me/other.png"
        assertNull(ImagePath.find(below))
        assertNull(ImagePath.find("$box\n❯ \n  ⎿  PostToolUse:Read says: \uD83D\uDDBC /Users/me/other.png"))
    }

    @Test fun onlyAnAbsolutePathToAPicture() {
        assertNull(ImagePath.find("$box\n  \uD83D\uDDBC notes.txt"))
        assertNull(ImagePath.find("$box\n  \uD83D\uDDBC docs/shot.png"))
        assertEquals("~/Downloads/x.JPG", ImagePath.find("$box\n  \uD83D\uDDBC ~/Downloads/x.JPG"))
    }

    @Test fun eachPictureOfARowOpensItsOwnFile() {
        // группа из четырёх чтений: в ряду три последние картинки, первая спрятана за «… +1 image»
        val hook = listOf("first", "second", "third", "fourth").joinToString("\n") { "  ⎿  PostToolUse:Read says: \uD83D\uDDBC /Users/me/$it.png" }
        val below = "$box\n  … +1 image\n$hook\n⏺ ok"
        assertEquals(listOf("/Users/me/second.png", "/Users/me/third.png", "/Users/me/fourth.png"), (0..2).map { ImagePath.find(below, it, 3) })
        // путей меньше, чем картинок: чей какой, не понять
        assertNull(ImagePath.find("$box\n  ⎿  PostToolUse:Read says: \uD83D\uDDBC /Users/me/one.png\n⏺ ok", 1, 2))
    }
}
