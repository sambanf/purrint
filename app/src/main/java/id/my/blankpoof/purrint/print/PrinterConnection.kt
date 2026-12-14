package id.my.blankpoof.purrint.print

/**
 * Which wire the ESC/POS bytes go down.
 *
 * The two selections are stored side by side rather than as one "selected printer" - see
 * [PrinterPreferences] - so switching between a cabled printer and a Bluetooth one and back does not
 * lose either choice.
 *
 * **Nothing above the wire changes with it.** The command set, the 24-row image banding, every settle
 * timing that paces raster data and the paper width are all properties of the printer, not of the
 * cable. [PrinterTransport] is the only thing that differs, and it differs only in how it gets an
 * `OutputStream`.
 */
enum class PrinterConnection(val key: String, val label: String) {
    BLUETOOTH("bluetooth", "Bluetooth"),
    USB("usb", "USB");

    companion object {
        /** Bluetooth: a portable 58mm printer is the most common thing this will be pointed at. */
        val DEFAULT = BLUETOOTH

        /** Unknown keys fall back rather than throwing: a bad preference must not brick printing. */
        fun fromKey(key: String?): PrinterConnection =
            entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}
