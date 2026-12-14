package id.my.blankpoof.purrint.print

enum class TextAlign(val code: Byte) {
    LEFT(0), CENTER(1), RIGHT(2)
}

/** Character magnification. Wide sizes halve the characters per line - see [columnsOf]. */
enum class TextSize(val width: Int, val height: Int) {
    NORMAL(1, 1),
    TALL(1, 2),
    WIDE(2, 1),
    LARGE(2, 2);

    /** Characters per line at this size, given how many fit at normal size. */
    fun columnsOf(normalColumns: Int): Int = normalColumns / width
}

data class TextStyle(
    val align: TextAlign = TextAlign.LEFT,
    val bold: Boolean = false,
    val size: TextSize = TextSize.NORMAL,
)
