package id.my.blankpoof.purrint.print

/**
 * The roll the printer is loaded with.
 *
 * Two sizes cover essentially every thermal receipt printer sold: 58mm on portable and Bluetooth
 * units, 80mm on counter-top ones. Both print at 203 dpi - 8 dots per millimetre - which is what
 * makes [dots] a constant per size rather than something to discover per model.
 *
 * **It has to be a setting, not a detection.** ESC/POS gives no reliable way to ask a printer its
 * paper width, and many 80mm printers ship with a spacer so they can run 58mm rolls.
 */
enum class PaperWidth(
    val key: String,
    val label: String,
    /** Characters per line at font A: 12 dots per character. */
    val columns: Int,
    /** Printable dots across the head at 203 dpi. Both are multiples of 8, one raster byte. */
    val dots: Int,
) {
    MM_58("58", "58 mm", columns = 32, dots = 384),
    MM_80("80", "80 mm", columns = 48, dots = 576);

    companion object {
        val DEFAULT = MM_58

        /** Unknown keys fall back rather than throwing: a bad preference must not brick printing. */
        fun fromKey(key: String?): PaperWidth = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}
