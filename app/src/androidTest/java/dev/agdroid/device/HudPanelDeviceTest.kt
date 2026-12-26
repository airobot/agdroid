package dev.agdroid.device

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextDecoration
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.agdroid.core.Hud
import dev.agdroid.core.HudMarkdown
import dev.agdroid.core.HudPosition
import dev.agdroid.core.HudSpec
import dev.agdroid.core.HudSpinner
import dev.agdroid.ui.HudPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Проверка реального рендера HudPanel на устройстве/эмуляторе: alignLeading со спиннером при смене длины этапа,
 * Markdown-таблица в псевдографической рамке (включая CJK/эмодзи, выравнивание и границы строк) и подчёркивание
 * голых ASCII/Unicode URL и путей.
 */
@RunWith(AndroidJUnit4::class)
class HudPanelDeviceTest {
    @get:Rule val rule = createComposeRule()

    @Test fun rendersAlignLeadingTableAndBareUrlsWithoutClippingOrBlockingTouches() {
        var taps = 0
        var stage by mutableStateOf("Step 1\nWaiting")
        val tableMessage = """
            | svc | load | info |
            |:----|-----:|:-----|
            | api | 0.5  | https://a.io |
            | 日本 | 12.3 | /tmp/отчёт.md |
            | dev | ✅   | 👩‍💻 |
        """.trimIndent()
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    Box(Modifier.fillMaxSize().clickable { taps++ })
                    HudPanel(
                        Hud(
                            HudSpec(
                                message = stage,
                                spinner = HudSpinner.DOT,
                                sizePercent = 80,
                                position = HudPosition.CENTER,
                                alignLeading = true,
                            ),
                            null, 1, null,
                        ),
                        Color(0xFF1E1E1E), Color.White, 13f,
                    )
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    HudPanel(
                        Hud(
                            HudSpec(
                                message = tableMessage,
                                position = HudPosition.TOP_LEFT,
                                markdown = true,
                                sticky = true,
                            ),
                            null, 2, null,
                        ),
                        Color(0xFF1E1E1E), Color.White, 11f,
                    )
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()

        // 1. alignLeading держит единый левый край со спиннером при смене короткого этапа на длинный
        val shortLine1Left = rule.onNodeWithText("Step 1").getUnclippedBoundsInRoot().left
        val shortLine2Left = rule.onNodeWithText("Waiting").getUnclippedBoundsInRoot().left
        assertEquals(shortLine1Left.value, shortLine2Left.value, 1f)

        rule.runOnUiThread {
            stage = "Step 2: build passed\nStill running build"
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
        val longLine1Left = rule.onNodeWithText("Step 2: build passed").getUnclippedBoundsInRoot().left
        val longLine2Left = rule.onNodeWithText("Still running build").getUnclippedBoundsInRoot().left
        assertEquals(shortLine1Left.value, longLine1Left.value, 1f)
        assertEquals(longLine1Left.value, longLine2Left.value, 1f)

        // касание сквозь HUD доходит до слоя под ним
        rule.onNodeWithContentDescription("Step 2: build passed\nStill running build").performTouchInput { click(center) }
        rule.mainClock.advanceTimeByFrame()
        assertEquals(1, taps)

        // 2. таблица нарисована в рамках: CJK и эмодзи не переполняют панель и держат единую ширину и разделители
        val panelBounds = rule.onNodeWithContentDescription(tableMessage).fetchSemanticsNode().boundsInRoot
        val tableNodes = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes()
            .filter { node ->
                val t = node.config[SemanticsProperties.Text].firstOrNull()?.text.orEmpty()
                t.startsWith("┌") || t.startsWith("├") || t.startsWith("└") || t.startsWith("│")
            }
        assertEquals("Expected 7 framed table rows", 7, tableNodes.size)
        val expectedWidth = HudMarkdown.displayWidth(tableNodes.first().config[SemanticsProperties.Text].first().text)
        val expectedSeparators = tableNodes[1].config[SemanticsProperties.Text].first().text.let { header ->
            header.indices.filter { header[it] == '│' }.map { HudMarkdown.displayWidth(header.substring(0, it)) }
        }
        fun textLayoutOf(node: androidx.compose.ui.semantics.SemanticsNode, label: String): TextLayoutResult {
            val results = mutableListOf<TextLayoutResult>()
            val ok = node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results) == true
            assertTrue("Expected TextLayoutResult for $label", ok && results.isNotEmpty())
            return results.first()
        }
        fun renderedSepXs(node: androidx.compose.ui.semantics.SemanticsNode, rowText: String, layout: TextLayoutResult): List<Float> =
            rowText.indices.filter { rowText[it] == '│' }.map { node.boundsInRoot.left + layout.getBoundingBox(it).left }

        val headerNode = tableNodes[1]
        val headerText = headerNode.config[SemanticsProperties.Text].first().text
        val headerLayout = textLayoutOf(headerNode, headerText)
        val headerSepXs = renderedSepXs(headerNode, headerText, headerLayout)
        val cellWidthPx = headerLayout.getBoundingBox(1).width
        assertTrue("Expected positive monospace cell width: $cellWidthPx", cellWidthPx > 0f)

        for (node in tableNodes) {
            val rowText = node.config[SemanticsProperties.Text].first().text
            val layout = textLayoutOf(node, rowText)
            assertFalse("Single-line glyphs overflowed: $rowText", layout.hasVisualOverflow)
            assertEquals("Visual width mismatch: $rowText", expectedWidth, HudMarkdown.displayWidth(rowText))
            val renderedRight = node.boundsInRoot.left + layout.getBoundingBox(rowText.lastIndex).right
            assertTrue("Rendered glyphs overflowed panel: right=$renderedRight panel=$panelBounds row=$rowText", renderedRight <= panelBounds.right + 1f)
            if (rowText.startsWith("│")) {
                val sepIndices = rowText.indices.filter { rowText[it] == '│' }
                val seps = sepIndices.map { HudMarkdown.displayWidth(rowText.substring(0, it)) }
                assertEquals("Separator columns misaligned: $rowText", expectedSeparators, seps)
                val sepXs = renderedSepXs(node, rowText, layout)
                assertEquals(headerSepXs.size, sepXs.size)
                assertTrue("Rendered separators out of order: $sepXs ($rowText)", sepXs.zipWithNext().all { (a, b) -> a < b })
                // на ASCII-префиксе разделители совпадают попиксельно; после CJK/эмодзи допускаем разницу метрик fallback-шрифта в пределах ~1 клетки
                for (i in headerSepXs.indices) {
                    val prefix = rowText.substring(0, sepIndices[i])
                    val tolerance = if (prefix.all { it.code < 128 || it == '│' }) 1f else maxOf(cellWidthPx * 1.1f, 2f)
                    assertEquals("Rendered separator $i drifted on $rowText", headerSepXs[i], sepXs[i], tolerance)
                }
            }
        }

        // 3. голые ASCII URL и юникодный путь подчёркнуты целиком
        val urlText = rule.onNodeWithText("https://a.io", substring = true).fetchSemanticsNode().config[SemanticsProperties.Text].first()
        assertTrue(urlText.text.contains("0.5"))
        assertTrue(
            urlText.spanStyles.any {
                it.item.textDecoration == TextDecoration.Underline &&
                    urlText.text.substring(it.start, it.end) == "https://a.io"
            },
        )

        val pathText = rule.onNodeWithText("/tmp/отчёт.md", substring = true).fetchSemanticsNode().config[SemanticsProperties.Text].first()
        assertTrue(pathText.text.contains("日本"))
        assertTrue(
            pathText.spanStyles.any {
                it.item.textDecoration == TextDecoration.Underline &&
                    pathText.text.substring(it.start, it.end) == "/tmp/отчёт.md"
            },
        )
    }
}
