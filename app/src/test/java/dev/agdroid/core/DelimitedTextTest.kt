package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A CSV laid out in columns must put every cell under its own heading: a shifted cell is a wrong value (agterm #1339). */
class DelimitedTextTest {
    private fun laid(text: String) = DelimitedText.format(text, tabs = false, budget = Int.MAX_VALUE)

    @Test fun cellsLandInTheirColumns() {
        val cases = listOf(
            Triple("id,name,note\r\n1,\"Smith, J\",\"said \"\"hi\"\"\"\r\n22,\"two\nlines\",x\n",
                listOf("id  name       note", "1   Smith, J   said \"hi\"", "22  two↵lines  x", ""), listOf(0, 1, 2, 2, 3)),
            Triple("\uFEFF\"a\",b\n# a comment, alone\n\n1,,3", listOf("a            b", "# a comment   alone", "", "1              3"), listOf(0, 1, 2, 3, 4)),
            // an unclosed quote is text and does not swallow the records after it
            Triple("a,b\n1,\"open\n2,\"Smith, J\"\n3,4", listOf("a  b", "1  \"open", "2  Smith, J", "3  4"), listOf(0, 1, 2, 3, 4)),
            // Excel's semicolons where the comma is the decimal mark
            Triple("a;b\n\"1;5\";2,50", listOf("a    b", "1;5  2,50"), listOf(0, 1, 2)),
            Triple("\"a;b\"\"\n1,5;2,50", listOf("\"a   b\"\"", "1,5  2,50"), listOf(0, 1, 2)),
            Triple("\"Last, First\";\"Qty, pcs\"\nx;1,5", listOf("Last, First  Qty, pcs", "x            1,5"), listOf(0, 1, 2)),
            Triple("id,\"size (S; M; L)\"\n1,S", listOf("id  size (S; M; L)", "1   S"), listOf(0, 1, 2)),
            Triple("a,b,c\nחיפה,נצרת,1", listOf("a     b     c", "חיפה\u200E  נצרת\u200E  1"), listOf(0, 1, 2)),
            Triple("a,b,c\n\u202E1,\"\u20672…\",3", listOf("a  b   c", "1  2…  3"), listOf(0, 1, 2)),
        )
        for ((text, rows, starts) in cases) {
            val out = laid(text)
            assertEquals(text, rows.joinToString("\n"), out.text)
            assertEquals(text, starts, out.starts)
        }
    }

    @Test fun rowsPastTheBudgetStayAsWritten() {
        val text = "a,b\n" + "x".repeat(60) + ",1\ny,\"2\n3\"\nz,4"
        val out = DelimitedText.format(text, tabs = false, budget = text.toByteArray().size + 80)
        assertTrue(out.text.toByteArray().size <= text.toByteArray().size + 80)
        assertTrue(out.text, out.text.endsWith("\ny,\"2\n3\"\nz,4"))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), out.starts)
    }

    @Test fun aTabSeparatedFileSplitsAtTabsOnly() {
        assertEquals("a,b  c\n1    2", DelimitedText.format("a,b\tc\n1\t2", tabs = true, budget = Int.MAX_VALUE).text)
    }
}
