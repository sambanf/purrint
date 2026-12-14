package id.my.blankpoof.purrint.print

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.util.UUID

/**
 * One open link to a printer, alive for exactly one job.
 *
 * The whole point of the abstraction is how little of it there is: everything above this line - the
 * command set, the 24-row image bands, the chunk sizes, the settle pauses - is about what a thermal
 * printer does with bytes, and none of it cares which wire they arrived on. So a transport's entire
 * job is to produce an [OutputStream] and to close whatever it opened.
 */
internal interface PrinterLink : Closeable {
    val output: OutputStream
}

/**
 * A way of reaching the selected printer.
 *
 * [unavailable] and [open] are split because they fail differently. A radio that is switched off or a
 * cable that is not plugged in is not going to fix itself between two attempts, so it is reported
 * once with no retry; a link that drops mid-connect usually is transient, and that is what the one
 * retry in [PrinterService] is for.
 */
internal interface PrinterTransport {

    /** Why no job can be attempted at all, or null to go ahead. Reported as-is, without retrying. */
    fun unavailable(): PrintOutcome?

    /**
     * How long to wait after the link opens before writing the first byte.
     *
     * Per transport on purpose. These are hardware-tuned numbers and averaging them into one shared
     * constant would make both wrong - the same mistake the three copies of this code made before
     * [PrinterService] absorbed them.
     */
    val connectSettleMillis: Long

    /** Opens a link. Throws [IOException] for a transient failure worth one more attempt. */
    @Throws(IOException::class)
    fun open(): PrinterLink
}

/**
 * ESC/POS over Bluetooth Serial Port Profile.
 *
 * The original and still the default: a 58mm portable printer with no cable is what most small shops
 * already own.
 */
internal class BluetoothTransport(
    private val context: Context,
    private val address: () -> String?,
) : PrinterTransport {

    /**
     * `connect()` returns when the RFCOMM channel is up, which is not the same as the printer's
     * firmware being ready for bytes. Without this the *first* write is the one that gets torn down.
     */
    override val connectSettleMillis = 200L

    private val adapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    override fun unavailable(): PrintOutcome? {
        if (!PrinterService.hasPermission(context, PrinterConnection.BLUETOOTH)) {
            return PrintOutcome.MissingPermission(PrinterConnection.BLUETOOTH)
        }
        if (address() == null) return PrintOutcome.NoPrinterSelected
        val adapter = adapter ?: return PrintOutcome.Unavailable("This device has no Bluetooth")
        if (!adapter.isEnabled) return PrintOutcome.Unavailable("Bluetooth is off")
        return null
    }

    @SuppressLint("MissingPermission")
    override fun open(): PrinterLink {
        val adapter = adapter ?: throw IOException("Bluetooth is unavailable")
        val target = address() ?: throw IOException("No printer selected")

        // Documented requirement: an active discovery starves the RFCOMM connect. This app never
        // starts one, but any other app on the phone can, and the failure lands here.
        runCatching { adapter.cancelDiscovery() }

        val socket = adapter.getRemoteDevice(target).createRfcommSocketToServiceRecord(SPP_UUID)
        try {
            socket.connect()
        } catch (e: IOException) {
            // Closed here rather than left to the caller: there is no link to hand back, so nothing
            // else has a reference to close.
            runCatching { socket.close() }
            throw e
        }
        return BluetoothLink(socket)
    }

    private class BluetoothLink(private val socket: BluetoothSocket) : PrinterLink {
        override val output: OutputStream = socket.outputStream
        override fun close() {
            socket.close()
        }
    }

    private companion object {
        /** Standard Serial Port Profile UUID. */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}

/**
 * ESC/POS over a USB cable, for a counter-top printer wired to the till.
 *
 * Worth having alongside Bluetooth for two reasons a shop notices: nothing to pair and nothing to
 * drop mid-receipt, and the printer draws its own power from the wall rather than a battery that goes
 * flat on a Saturday.
 *
 * Requires the phone or tablet to support USB host mode ("OTG"). That is declared
 * `required="false"` in the manifest, so the app still installs on hardware without it and Bluetooth
 * still works there - which is why an absent [UsbManager] is a reportable state rather than a crash.
 */
internal class UsbTransport(
    private val context: Context,
    private val deviceId: () -> String?,
) : PrinterTransport {

    /**
     * There is no channel to negotiate - the bus enumerated the printer when the cable went in,
     * possibly hours ago - but claiming the interface forces whatever kernel driver held it to let
     * go, and bytes written across that transition are the ones that vanish. Deliberately shorter
     * than Bluetooth's, and deliberately not zero.
     */
    override val connectSettleMillis = 100L

    override fun unavailable(): PrintOutcome? {
        val manager = UsbPrinters.manager(context)
            ?: return PrintOutcome.Unavailable("This device cannot connect USB accessories")
        val id = deviceId() ?: return PrintOutcome.NoPrinterSelected
        val device = UsbPrinters.find(manager, id)
            ?: return PrintOutcome.Unavailable("The USB printer is not plugged in")
        if (!manager.hasPermission(device)) {
            return PrintOutcome.MissingPermission(PrinterConnection.USB)
        }
        if (UsbPrinters.bulkOut(device) == null) {
            return PrintOutcome.Unavailable("That USB device does not accept print data")
        }
        return null
    }

    override fun open(): PrinterLink {
        val manager = UsbPrinters.manager(context) ?: throw IOException("No USB support")
        val id = deviceId() ?: throw IOException("No printer selected")
        val device = UsbPrinters.find(manager, id)
            ?: throw IOException("The USB printer is not plugged in")
        val target = UsbPrinters.bulkOut(device)
            ?: throw IOException("No print endpoint on that USB device")

        val connection = manager.openDevice(device)
            ?: throw IOException("Could not open the USB printer")
        // force, so a printer the kernel's own usblp driver has taken can still be driven from here.
        if (!connection.claimInterface(target.iface, true)) {
            connection.close()
            throw IOException("Another app is using the USB printer")
        }
        return UsbLink(connection, target)
    }

    /**
     * Bulk transfers dressed up as an [OutputStream], so the session code above is identical on both
     * transports.
     *
     * `flush` is a no-op and correct as one: `bulkTransfer` has already handed the bytes to the
     * controller by the time it returns, so there is nothing buffered here to push.
     */
    private class UsbLink(
        private val connection: UsbDeviceConnection,
        private val target: UsbPrinters.Target,
    ) : PrinterLink {

        override val output: OutputStream = object : OutputStream() {

            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(bytes: ByteArray, offset: Int, length: Int) {
                var sent = 0
                while (sent < length) {
                    val chunk = minOf(MAX_TRANSFER_BYTES, length - sent)
                    val moved = connection.bulkTransfer(
                        target.endpoint,
                        bytes,
                        offset + sent,
                        chunk,
                        TRANSFER_TIMEOUT_MS,
                    )
                    // Negative is the documented failure. Zero cannot happen for a non-empty request
                    // and is only guarded so a printer that stops accepting data stalls the job with
                    // an error instead of spinning this loop forever.
                    if (moved <= 0) throw IOException("The USB printer stopped accepting data")
                    sent += moved
                }
            }
        }

        override fun close() {
            runCatching { connection.releaseInterface(target.iface) }
            connection.close()
        }

        private companion object {
            /**
             * The per-transfer ceiling `bulkTransfer` is documented to accept. Nothing here writes
             * anywhere near it - raster goes out in 256-byte chunks - so this is a guard against a
             * future caller handing over a whole image and having it silently rejected.
             */
            const val MAX_TRANSFER_BYTES = 16384

            /**
             * Long enough for a printer that is mid-line and has a full buffer, short enough that a
             * printer switched off at the wall fails the sale's print rather than hanging the till.
             */
            const val TRANSFER_TIMEOUT_MS = 5_000
        }
    }
}
