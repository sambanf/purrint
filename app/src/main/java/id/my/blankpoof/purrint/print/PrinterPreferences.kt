package id.my.blankpoof.purrint.print

import android.content.Context
import androidx.core.content.edit

/**
 * Which printer jobs go to, over which wire, and on what roll.
 *
 * **The two connections keep separate selections.** A Bluetooth address and a USB id are stored side
 * by side and [connection] only says which is live, so switching back and forth loses neither. It
 * also means "is a printer set up?" depends on the connection - [hasPrinter], not a null check.
 */
class PrinterPreferences(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The chosen Bluetooth printer's MAC address, or null if none has been selected yet. */
    var printerAddress: String?
        get() = prefs.getString(KEY_PRINTER_ADDRESS, null)
        set(value) = prefs.edit { putString(KEY_PRINTER_ADDRESS, value) }

    /** The chosen USB printer's vendor:product id - see [UsbPrinters.identify]. */
    var usbPrinterId: String?
        get() = prefs.getString(KEY_USB_PRINTER_ID, null)
        set(value) = prefs.edit { putString(KEY_USB_PRINTER_ID, value) }

    var connection: PrinterConnection
        get() = PrinterConnection.fromKey(prefs.getString(KEY_CONNECTION, null))
        set(value) = prefs.edit { putString(KEY_CONNECTION, value.key) }

    var paperWidth: PaperWidth
        get() = PaperWidth.fromKey(prefs.getString(KEY_PAPER_WIDTH, null))
        set(value) = prefs.edit { putString(KEY_PAPER_WIDTH, value.key) }

    /**
     * Characters that actually fit on one line of the current roll, at normal size.
     *
     * A setting because the nominal figure is not what every printer delivers: plenty of 58mm units
     * have a narrower printable area or a built-in margin, and on those the last characters of a
     * full 32-character line simply fall off the paper. Kept per paper width, so switching rolls
     * does not carry a 58mm correction onto 80mm. Never more than [PaperWidth.columns].
     */
    var columns: Int
        get() {
            val paper = paperWidth
            return prefs.getInt(columnsKey(paper), paper.columns).coerceIn(MIN_COLUMNS, paper.columns)
        }
        set(value) {
            val paper = paperWidth
            prefs.edit { putInt(columnsKey(paper), value.coerceIn(MIN_COLUMNS, paper.columns)) }
        }

    /** The identifier of the printer on the live connection, if one has been chosen at all. */
    val selectedId: String?
        get() = when (connection) {
            PrinterConnection.BLUETOOTH -> printerAddress
            PrinterConnection.USB -> usbPrinterId
        }

    val hasPrinter: Boolean get() = selectedId != null

    companion object {
        /** Below this a line is too short to be useful, and the setting is surely a mistake. */
        const val MIN_COLUMNS = 20

        private fun columnsKey(paper: PaperWidth) = "columns_${paper.key}"

        private const val PREFS_NAME = "purrint_printer"
        private const val KEY_PRINTER_ADDRESS = "selected_printer_address"
        private const val KEY_USB_PRINTER_ID = "selected_usb_printer_id"
        private const val KEY_CONNECTION = "printer_connection"
        private const val KEY_PAPER_WIDTH = "paper_width"
    }
}
