package id.my.blankpoof.purrint.print

import java.nio.charset.Charset

/**
 * Turns typed text into the bytes a printer in code page 437 expects.
 *
 * Stokancil sent US-ASCII, which was enough for receipts it formatted itself. Free text is not:
 * accented letters, box-drawing and a handful of symbols exist in CP437 and would otherwise all
 * print as `?`. Anything CP437 lacks still becomes `?` - [EscPos.CODEPAGE_437] is selected at the
 * start of every job, so encoding to anything else would print the wrong characters instead.
 */
object PrintText {

    private const val CRLF = "\r\n"

    private val charset: Charset =
        runCatching { Charset.forName("IBM437") }.getOrDefault(Charsets.US_ASCII)

    /** Normalises line endings to CRLF and guarantees the last line is terminated, so it prints. */
    fun normalise(text: String): String {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n')
        val body = lines.replace("\n", CRLF)
        return if (body.endsWith(CRLF)) body else body + CRLF
    }

    fun encode(text: String): ByteArray = normalise(text).toByteArray(charset)

    /**
     * Breaks every line at spaces so no word is split across two lines.
     *
     * Left alone, the printer wraps at exactly [columns] characters wherever that falls - mid-word.
     * Breaking here instead also keeps center and right alignment right, since the printer aligns
     * each line it is given. A word longer than a whole line has no space to break at and is cut at
     * [columns], which is the most the paper can hold.
     */
    fun wrap(text: String, columns: Int): String {
        if (columns <= 0) return text
        return text.replace("\r\n", "\n").replace('\r', '\n')
            .split('\n')
            .flatMap { wrapLine(it, columns) }
            .joinToString("\n")
    }

    private fun wrapLine(line: String, columns: Int): List<String> {
        val out = mutableListOf<String>()
        var rest = line
        while (rest.length > columns) {
            // One character past the line, so a space landing exactly at the edge still counts.
            val breakAt = rest.lastIndexOf(' ', startIndex = columns)
            if (breakAt <= 0) {
                out += rest.substring(0, columns)
                rest = rest.substring(columns)
            } else {
                out += rest.substring(0, breakAt).trimEnd()
                rest = rest.substring(breakAt).trimStart()
            }
        }
        if (rest.isNotEmpty() || out.isEmpty()) out += rest
        return out
    }
}
