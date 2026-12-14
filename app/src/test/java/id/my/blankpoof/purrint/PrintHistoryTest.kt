package id.my.blankpoof.purrint

import id.my.blankpoof.purrint.history.HistoryEntry
import id.my.blankpoof.purrint.history.PrintHistory
import id.my.blankpoof.purrint.print.TextAlign
import id.my.blankpoof.purrint.print.TextSize
import id.my.blankpoof.purrint.print.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrintHistoryTest {

    private fun entry(text: String, at: Long, style: TextStyle = TextStyle(), image: String? = null) =
        HistoryEntry(id = "$text@$at", text = text, printedAt = at, style = style, image = image)

    @Test
    fun `newest print goes on top`() {
        val list = PrintHistory.prepend(listOf(entry("old", 1)), entry("new", 2))
        assertEquals(listOf("new", "old"), list.map { it.text })
    }

    @Test
    fun `printing the same thing again moves it up instead of duplicating it`() {
        val list = PrintHistory.prepend(listOf(entry("b", 2), entry("a", 1)), entry("a", 3))
        assertEquals(listOf("a", "b"), list.map { it.text })
        assertEquals(3L, list.first().printedAt)
    }

    @Test
    fun `the same text in a different style or with an image is a separate entry`() {
        val plain = entry("hello", 1)
        val large = entry("hello", 2, style = TextStyle(TextAlign.CENTER, bold = true, size = TextSize.LARGE))
        val withLogo = entry("hello", 3, image = "abc.png")

        assertFalse(plain.sameContentAs(large))
        assertFalse(plain.sameContentAs(withLogo))
        assertTrue(plain.sameContentAs(entry("hello", 99)))

        val list = PrintHistory.prepend(PrintHistory.prepend(listOf(plain), large), withLogo)
        assertEquals(3, list.size)
    }

    @Test
    fun `the oldest fall off past the cap`() {
        val full = List(3) { entry("t$it", it.toLong()) }
        val list = PrintHistory.prepend(full, entry("new", 9), max = 3)
        assertEquals(listOf("new", "t0", "t1"), list.map { it.text })
    }
}
