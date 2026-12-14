package id.my.blankpoof.purrint

import id.my.blankpoof.purrint.print.EscPos
import id.my.blankpoof.purrint.print.PaperWidth
import id.my.blankpoof.purrint.print.PrintText
import id.my.blankpoof.purrint.print.PrinterTestPage
import id.my.blankpoof.purrint.print.TextSize
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PrintTextTest {

    @Test
    fun `every line ending becomes CRLF and the last line is terminated`() {
        assertEquals("a\r\nb\r\nc\r\n", PrintText.normalise("a\nb\r\nc"))
        assertEquals("a\r\n", PrintText.normalise("a\r\n"))
        assertEquals("a\r\nb\r\n", PrintText.normalise("a\rb"))
    }

    @Test
    fun `accented letters use their code page 437 bytes`() {
        // é is 0x82 in CP437. As US-ASCII it would print as '?'.
        assertArrayEquals(byteArrayOf(0x82.toByte(), 0x0D, 0x0A), PrintText.encode("é"))
    }

    @Test
    fun `characters outside the code page become a question mark, not garbage`() {
        assertArrayEquals(byteArrayOf('?'.code.toByte(), 0x0D, 0x0A), PrintText.encode("€"))
    }

    @Test
    fun `lines break at spaces, never inside a word`() {
        assertEquals(
            "the quick\nbrown fox\njumps",
            PrintText.wrap("the quick brown fox jumps", 10),
        )
    }

    @Test
    fun `a space exactly at the edge is used as the break`() {
        // "0123456789" is exactly 10 wide; the space after it must not push it down a line.
        assertEquals("0123456789\nnext", PrintText.wrap("0123456789 next", 10))
    }

    @Test
    fun `a word longer than a line is cut at the edge`() {
        assertEquals("abcdefghij\nklm", PrintText.wrap("abcdefghijklm", 10))
    }

    @Test
    fun `short lines, blank lines and existing breaks are kept`() {
        assertEquals("one\n\ntwo", PrintText.wrap("one\n\ntwo", 10))
        assertEquals("a\nb", PrintText.wrap("a\r\nb", 10))
    }

    @Test
    fun `size command packs width and height multipliers into one byte`() {
        assertArrayEquals(byteArrayOf(0x1D, 0x21, 0x00), EscPos.size(TextSize.NORMAL))
        assertArrayEquals(byteArrayOf(0x1D, 0x21, 0x01), EscPos.size(TextSize.TALL))
        assertArrayEquals(byteArrayOf(0x1D, 0x21, 0x10), EscPos.size(TextSize.WIDE))
        assertArrayEquals(byteArrayOf(0x1D, 0x21, 0x11), EscPos.size(TextSize.LARGE))
    }

    @Test
    fun `the test page ruler is exactly one line of the roll`() {
        PaperWidth.entries.forEach {
            assertEquals(it.columns, PrinterTestPage.ruler(it.columns).length)
        }
        assertEquals("....5....10...15...20...25...30.", PrinterTestPage.ruler(32))
    }
}
