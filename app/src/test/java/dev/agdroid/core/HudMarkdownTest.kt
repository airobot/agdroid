package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Текст HUD пишет программа на маке, рисует его главный поток поверх терминала: любой текст до предела мака не роняет и не вешает экран. */
class HudMarkdownTest {
    private fun rows(source: String, width: Int = 40) = HudMarkdown.rows(HudMarkdown.lines(source), width)
    private fun plain(source: String, width: Int = 40) = rows(source, width).map { row -> row.joinToString("") { it.text } }

    // предел мака на markdown-сообщение (HudSpec.maxMarkdownLength)
    private val max = 4096

    @Test(timeout = 20_000) fun noTextWithinTheMacsLimitHangsOrCrashes() {
        val wideHeadingManyRows = "| ${"w".repeat(1800)} |\n|---|\n" + "| x |\n".repeat(380)
        val sparseCols = 300
        val wideSparseTable = "|" + (1..sparseCols).joinToString("|") { "c" } + "|\n|" +
            (1..sparseCols).joinToString("|") { "-" } + "|\n" + "| 1 |\n".repeat(200)
        val texts = listOf(">", "> ", "-", "- ", "*", "_", "**", "~~", "`", "```\n", "[", "<", "[a](", "](", "\\", "#", " ", "\t", "\n", "- a\n", "1. ", "|", "é", "日本", "👩‍💻")
            .flatMap { listOf(it.repeat(max / it.length), "x" + it.repeat((max - 2) / it.length) + "x") } +
            listOf(
                "# a" + " ".repeat(max - 4) + "b",
                "# a" + " #".repeat(max / 2 - 3) + "b",
                "- - ".repeat(max / 4),
                "", "```", "> ```", "[a](b", "\r", "[".repeat(max - 4) + "](a)",
                "<".repeat(max - 4) + "a",
                "| a" + " ".repeat(max - 12) + " |\n|---|",
                "|a|\n|-|\n".repeat(max / 8),
                wideHeadingManyRows,
                wideSparseTable,
                "/a " + "b ".repeat(max / 2 - 2),
                "/:" + ":".repeat(max - 2),
                "/" + ".".repeat(max - 1),
                "/a.b" + " c.".repeat(max / 4),
                "https://" + "a".repeat(max - 8),
                "https://example.com/" + ".".repeat(max - 20),
                "https://example.com/" + ")".repeat(max - 20),
                "https://(".repeat(max / 9),
                "https://(".repeat(max / 10) + "a)",
                "https://a([)]".repeat(max / 13),
                "file://remote.example/" + "a".repeat(max - 22),
            )
        for (text in texts) for (width in listOf(7, 60)) {
            val layout = HudLayout.nativeLayout(HudSpec(text, markdown = true), 10.0, 20.0, width * 12.0, 600.0)
            assertTrue(layout.rows.all { HudMarkdown.width(it) <= layout.textColumns })
        }
    }

    @Test(timeout = 2_000) fun wideHeadingManyRowsAndWideSparseTablesClipLazilyWithExactOmittedCount() {
        val wideHeading = "| ${"w".repeat(2000)} |\n|---|\n" + "| x |\n".repeat(500)
        val clipped = HudLayout.nativeLayout(HudSpec(wideHeading, markdown = true), 10.0, 20.0, 600.0, 240.0)
        // высота 240 * 0.8 / 20 = 9 строк, минус 2 строки рамки = 7 видимых строк (6 контентных + «… N more»)
        assertEquals(7, clipped.rows.size)
        assertTrue(clipped.rows.all { HudMarkdown.width(it) <= clipped.textColumns })
        // всего строк таблицы: 500 + 4 = 504; показано 6, скрыто 498
        assertEquals("… 498 more", clipped.rows.last().joinToString("") { it.text })

        val sparseCols = 300
        val sparse = "|" + (1..sparseCols).joinToString("|") { "c" } + "|\n|" +
            (1..sparseCols).joinToString("|") { "-" } + "|\n" + "| 1 |\n".repeat(120)
        val sparseClipped = HudLayout.nativeLayout(HudSpec(sparse, markdown = true), 10.0, 20.0, 600.0, 240.0)
        assertEquals(7, sparseClipped.rows.size)
        assertTrue(sparseClipped.rows.all { HudMarkdown.width(it) <= sparseClipped.textColumns })
        assertEquals("… 118 more", sparseClipped.rows.last().joinToString("") { it.text })
    }

    @Test fun aHeaderKeepsTheHashOfItsLastWord() {
        assertEquals(listOf("Port to C#"), plain("# Port to C#"))
        assertEquals(listOf("Done"), plain("## Done ##"))
    }

    // управляющий символ не доходит до экрана ни из текста, ни из кода
    @Test fun controlCharactersAreNeutralized() {
        assertEquals(listOf("x \uFFFD[31m y"), plain("x \u001b[31m y"))
        assertEquals(listOf("  \uFFFD]0;t\uFFFD"), plain("```\n\u001b]0;t\u0007\n```"))
    }

    // узкая панель переносит, а не теряет: пропавшее слово в сообщении агента никто не заметит
    @Test fun everyWordSurvivesANarrowPanel() {
        val source = "# Deploy notes\n\nThe **staging api** is *almost* ready in snake_case_name\n\n- first item with a long tail\n  1. nested one\n\n> quoted words here\n\n```\nmake deploy\n```\n\nsee [the docs](https://example.com/d) or 2 * 3 * 4"
        val shown = plain(source, 24)
        assertTrue(shown.toString(), shown.all { HudLayout.cellCount(it) <= 24 })
        val text = shown.joinToString(" ")
        for (word in "Deploy notes staging api almost ready snake_case_name first item long tail nested one quoted words here make deploy the docs 2 * 3 * 4".split(' '))
            assertTrue("$word: $shown", word in text)
    }

    @Test fun markdownTableDrawsBoxBordersWithAlignmentAndBoldHeaders() {
        val source = """
            | host | load | note |
            |:-----|-----:|:----:|
            | web1 | 0.5  | ok   |
            | api  | 12.3 |      |
        """.trimIndent()
        val rendered = rows(source, 60)
        assertEquals(
            listOf(
                "┌──────┬──────┬──────┐",
                "│ host │ load │ note │",
                "├──────┼──────┼──────┤",
                "│ web1 │  0.5 │  ok  │",
                "│ api  │ 12.3 │      │",
                "└──────┴──────┴──────┘",
            ),
            rendered.map { row -> row.joinToString("") { it.text } },
        )
        // заголовки — жирные, тело — обычное
        assertTrue(rendered[1].any { it.text == "host" && (it.style and HudMarkdown.BOLD) != 0 })
        assertTrue(rendered[3].none { (it.style and HudMarkdown.BOLD) != 0 })
    }

    @Test fun headerOnlyTableIncludesHeaderSeparatorRow() {
        assertEquals(
            listOf(
                "┌───┐",
                "│ h │",
                "├───┤",
                "└───┘",
            ),
            plain("| h |\n|---|", 40),
        )
    }

    @Test(timeout = 1_000) fun crossedBracketTrimmedUrlDoesNotRescanOrDropTrailingText() {
        val sample = "https://a([)]https://b([)] tail"
        val layout = HudLayout.nativeLayout(HudSpec(sample), 10.0, 20.0, 800.0, 400.0)
        val runs = layout.rows.flatten()
        assertEquals(sample, runs.joinToString("") { it.text })
        assertEquals(listOf("https://a"), runs.mapNotNull { it.link })

        // непарная закрывающая скобка внутри одного сырого URL-совпадения не запускает второе совпадение (как в HudMarkdown.swift:113,157-167)
        val unmatchedCloser = "https://a)https://b"
        val closerLayout = HudLayout.nativeLayout(HudSpec(unmatchedCloser), 10.0, 20.0, 800.0, 400.0)
        val closerRuns = closerLayout.rows.flatten()
        assertEquals(unmatchedCloser, closerRuns.joinToString("") { it.text })
        assertEquals(listOf("https://a"), closerRuns.mapNotNull { it.link })

        val repeated = "https://a([)]".repeat(max / 13)
        val large = HudLayout.nativeLayout(HudSpec(repeated), 10.0, 20.0, 800.0, 400.0)
        assertEquals(listOf("https://a"), large.rows.flatten().mapNotNull { it.link })
    }

    @Test fun markdownTableOpeningAListItemCarriesListMarkerOnTopBorder() {
        val source = "- | k | v |\n  |---|---|\n  | a | 1 |"
        assertEquals(
            listOf(
                "• ┌───┬───┐",
                "  │ k │ v │",
                "  ├───┼───┤",
                "  │ a │ 1 │",
                "  └───┴───┘",
            ),
            plain(source, 40),
        )
    }

    @Test fun markdownTableAlignsWideCjkAndEmojiColumns() {
        val source = """
            | lang | state |
            |------|-------|
            | 日本 | ✅    |
            | dev  | 👩‍💻    |
        """.trimIndent()
        val rendered = rows(source, 60)
        val lines = rendered.map { row -> row.joinToString("") { it.text } }
        assertEquals(
            listOf(
                "┌──────┬───────┐",
                "│ lang │ state │",
                "├──────┼───────┤",
                "│ 日本 │ ✅    │",
                "│ dev  │ 👩‍💻    │",
                "└──────┴───────┘",
            ),
            lines,
        )
        // каждая строка таблицы имеет одну и ту же визуальную ширину
        assertEquals(setOf(HudMarkdown.displayWidth(lines[0])), lines.map(HudMarkdown::displayWidth).toSet())
    }

    @Test fun wideTableKeepsItsLastCellWhenThePaneHasRoomAndClipsCleanlyWhenNarrow() {
        val value = "w".repeat(HudLayout.MAX_COLUMNS)
        val spec = HudSpec("| name | result |\n|---|---|\n| $value | passed |", spinner = HudSpinner.BAR, markdown = true)
        val wide = HudLayout.nativeLayout(spec, 9.0, 18.0, 1400.0, 800.0)
        assertTrue(wide.rows.flatten().joinToString("") { it.text }.contains("passed"))

        // в узкой панели таблица не переносит ячейки посреди строки, а ровно режет каждую строку по ширине с «…»
        val narrow = HudLayout.nativeLayout(spec, 10.0, 20.0, 300.0, 400.0)
        assertEquals(5, narrow.rows.size)
        assertTrue(narrow.rows.all { HudMarkdown.width(it) <= narrow.textColumns })
        assertTrue(narrow.rows.all { it.last().text == "…" })
    }

    @Test fun malformedTablesStayRawText() {
        // разное число столбцов в шапке и разделителе
        val mismatch = "| a | b |\n|---|\n| 1 | 2 |"
        assertTrue(plain(mismatch, 60).none { "┌" in it })
        // нет труб — это не таблица
        val noPipes = "foo\n---"
        assertTrue(plain(noPipes, 60).none { "┌" in it })
        // мусор в разделителе
        val badDelim = "| a | b |\n| --- | nope |"
        assertTrue(plain(badDelim, 60).none { "┌" in it })
        // экранированная труба внутри ячейки не ломает число столбцов
        val escaped = "| expr | ok |\n|---|---|\n| a \\| b | yes |"
        val rendered = plain(escaped, 60)
        assertEquals("│ a | b │ yes │", rendered[3])
    }

    @Test fun bareUrlsAndPathsAreUnderlinedAcrossWrapsAndSlashCommandsStayPlain() {
        val url = "https://example.com/a-long-path"
        val layout = HudLayout.nativeLayout(HudSpec("See $url", detail = "done"), 10.0, 20.0, 180.0, 400.0)
        val linked = layout.rows.flatten().filter { it.link != null }
        assertTrue(linked.size > 1)
        assertTrue(linked.all { it.link == url && (it.style and HudMarkdown.UNDERLINE) != 0 && (it.style and HudMarkdown.DETECTED_LINK) != 0 })
        assertEquals(url, linked.joinToString("") { it.text })
        assertEquals("done", layout.rows.last().first().text)
        assertEquals(HudMarkdown.DIM, layout.rows.last().first().style)

        val message = "/help /compact </b> /tmp/report ~/notes /index.md. Try /help. Type /init for src/main.swift /Users/me/My Dir/a.txt"
        val mixed = HudLayout.nativeLayout(HudSpec(message), 10.0, 20.0, 2600.0, 400.0)
        assertEquals(
            listOf("/tmp/report", "~/notes", "/index.md.", "/Users/me/My Dir/a.txt"),
            mixed.rows.flatten().mapNotNull { it.link },
        )
    }

    @Test fun bareUnicodePathsAndUrlsAreUnderlinedInFullAcrossWrapsAndUnlinkedWhenClipped() {
        val unicodePath = "/tmp/отчёт.md"
        val unicodeUrl = "https://example.com/путь"
        val wrapped = HudLayout.nativeLayout(HudSpec("See $unicodePath and $unicodeUrl"), 10.0, 20.0, 180.0, 600.0)
        val pathRuns = wrapped.rows.flatten().filter { it.link == unicodePath }
        val urlRuns = wrapped.rows.flatten().filter { it.link == unicodeUrl }
        assertEquals(unicodePath, pathRuns.joinToString("") { it.text })
        assertTrue(pathRuns.all { (it.style and HudMarkdown.UNDERLINE) != 0 && (it.style and HudMarkdown.DETECTED_LINK) != 0 })
        assertEquals(unicodeUrl, urlRuns.joinToString("") { it.text })
        assertTrue(urlRuns.size > 1)
        assertTrue(urlRuns.all { (it.style and HudMarkdown.UNDERLINE) != 0 && (it.style and HudMarkdown.DETECTED_LINK) != 0 })

        // обрезанный юникодный URL или путь в таблице полностью теряет цель и подчёркивание
        val clippedUrl = HudLayout.nativeLayout(HudSpec("| $unicodeUrl |\n|---|", markdown = true), 10.0, 20.0, 220.0, 400.0)
        assertTrue(clippedUrl.rows.flatten().all { it.link == null && (it.style and HudMarkdown.UNDERLINE) == 0 })
        val clippedPath = HudLayout.nativeLayout(HudSpec("| $unicodePath |\n|---|", markdown = true), 10.0, 20.0, 150.0, 400.0)
        assertTrue(clippedPath.rows.flatten().all { it.link == null && (it.style and HudMarkdown.UNDERLINE) == 0 })

        // явные цели Markdown по-прежнему требуют печатного ASCII (HudMarkdown.swift:174-179)
        assertNull(HudMarkdown.linkTarget(unicodeUrl))
        assertEquals("https://example.com/%D1%84", HudMarkdown.linkTarget("https://example.com/%D1%84"))
    }

    @Test fun detectedLinksKeepBalancedBracketsAndStopBeforeDiagnosticsAndDelimiters() {
        val cases = listOf(
            "https://en.wikipedia.org/wiki/Swift_(programming_language)",
            "http://[::1]",
            "https://example.com/a[b]",
            "file:/tmp/report.md",
            "/Applications/Visual Studio Code.app",
            "/tmp/file.?!;",
        )
        for (raw in cases) {
            val layout = HudLayout.nativeLayout(HudSpec("See ($raw)"), 10.0, 20.0, 300.0, 600.0)
            val linked = layout.rows.flatten().filter { it.link != null }
            assertEquals(raw, linked.joinToString("") { it.text })
            assertTrue(linked.all { it.link == raw && (it.style and HudMarkdown.UNDERLINE) != 0 })
        }

        val diag = HudLayout.nativeLayout(HudSpec("/p/Main.swift:12:3: error https://example.org|more"), 10.0, 20.0, 1200.0, 400.0)
        assertEquals(listOf("/p/Main.swift:12:3", "https://example.org"), diag.rows.flatten().mapNotNull { it.link })
    }

    @Test fun clippedLinksLoseTheirTargetAndUnderlineWhileWrappedLinksKeepThem() {
        val url = "https://accounts.example.com@evil.example/landing"
        val table = HudLayout.nativeLayout(HudSpec("| $url |\n|---|", markdown = true), 10.0, 20.0, 220.0, 400.0)
        val tableRuns = table.rows.flatten()
        assertTrue(tableRuns.joinToString("") { it.text }.contains("https://"))
        assertTrue(tableRuns.all { it.link == null && (it.style and HudMarkdown.UNDERLINE) == 0 && (it.style and HudMarkdown.DETECTED_LINK) == 0 })

        // явная ссылка с составной подписью в таблице при обрезке тоже снимает цель и подчёркивание целиком
        val explicit = HudLayout.nativeLayout(HudSpec("| [read **the report**]($url) |\n|---|", markdown = true), 10.0, 20.0, 160.0, 400.0)
        val explicitRuns = explicit.rows.flatten()
        assertTrue(explicitRuns.all { it.link == null && (it.style and HudMarkdown.UNDERLINE) == 0 })

        // путь с пробелом, перенесённый на две строки целиком, остаётся ссылкой; ссылка, отрезанная по высоте («… N more»), — нет
        val lines = listOf(
            HudMarkdown.Line("", "", listOf(HudMarkdown.Run("/tmp/My File.txt"))),
            HudMarkdown.Line("", "", listOf(HudMarkdown.Run("https://example.com/a"))),
            HudMarkdown.Line("", "", listOf(HudMarkdown.Run(url))),
        )
        val fitted = HudMarkdown.fitted(HudMarkdown.rows(lines, 10), 10, 6)
        val linked = fitted.flatten().filter { it.link != null }
        assertEquals(setOf("/tmp/My File.txt", "https://example.com/a"), linked.mapNotNull { it.link }.toSet())
        assertEquals("/tmp/MyFile.txt", linked.filter { it.link == "/tmp/My File.txt" }.joinToString("") { it.text })
        assertTrue(fitted.flatten().none { it.link == url })
        assertNull(HudMarkdown.linkTarget("javascript:alert(1)"))
    }
}
