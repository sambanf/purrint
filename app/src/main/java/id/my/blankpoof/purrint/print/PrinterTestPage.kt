package id.my.blankpoof.purrint.print

/**
 * A page that proves the printer works, and proves the paper width is set correctly.
 *
 * Test connection only opens the link, so it reports a healthy printer that is out of paper or has
 * the roll in backwards. This puts ink - well, heat - on paper.
 *
 * [ruler] is exactly [PaperWidth.columns] characters wide, which makes the width setting checkable by
 * eye: an over-wide setting does not error, it silently makes the printer wrap every line. If the
 * ruler fits on one line and reaches the edge of the paper, the setting is right.
 */
object PrinterTestPage {

    private const val NL = "\n"

    /** A scale exactly [columns] characters wide: dots with the count marked every fifth character. */
    fun ruler(columns: Int): String {
        val out = StringBuilder()
        var position = 1
        while (out.length < columns) {
            if (position % 5 == 0) {
                val marker = position.toString()
                // Only if the whole number fits; half a "30" would read as a different measurement.
                if (out.length + marker.length <= columns) {
                    out.append(marker)
                    position += marker.length
                    continue
                }
            }
            out.append('.')
            position++
        }
        return out.toString().take(columns)
    }

    /**
     * The page, laid out for [columns] characters per line. Prose is left as one line per paragraph
     * because [PrintText.wrap] breaks it for whatever width is set.
     */
    fun body(paperWidth: PaperWidth, columns: Int, timestamp: String): String = buildString {
        append("PURRINT TEST").append(NL)
        append("-".repeat(columns)).append(NL)
        append("Paper: ${paperWidth.label}").append(NL)
        append("Characters per line: $columns").append(NL)
        append(NL)
        append(ruler(columns)).append(NL)
        append(NL)
        append("The scale above should reach the right edge on one line. ")
        append("If its end is cut off, lower Characters per line. ")
        append("If it stops short of the edge, raise it.").append(NL)
        append(NL)
        append(timestamp).append(NL)
    }
}
