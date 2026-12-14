package id.my.blankpoof.purrint.print

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import java.util.Locale

/**
 * Finding a printer on the USB bus, and getting permission to write to it.
 *
 * Kept apart from [PrinterTransport] because two very different callers need it: the transport, which
 * wants the endpoint to write bytes to, and Settings, which wants a list to show and a way to ask the
 * user for the grant. Neither needs the other's half.
 */
object UsbPrinters {

    /**
     * Broadcast the system sends back with the answer to [requestPermission].
     *
     * Namespaced to this app and delivered to a receiver registered `RECEIVER_NOT_EXPORTED`: the
     * broadcast is sent under this app's own identity, because that is what a `PendingIntent` does.
     */
    const val ACTION_PERMISSION = "id.my.blankpoof.purrint.USB_PERMISSION"

    /** An interface that accepts print data, and the endpoint on it that takes the bytes. */
    data class Target(val iface: UsbInterface, val endpoint: UsbEndpoint)

    /**
     * The stable name for a USB printer: its vendor and product ids, lower-case hex.
     *
     * Not [UsbDevice.getDeviceName], which is a bus path (`/dev/bus/usb/001/004`) and changes when
     * the cable is moved to another port - the shop would silently lose its printer. Not the serial
     * number either: reading that needs the very permission the id is used to look up.
     *
     * The cost is that two identical printers on one phone are indistinguishable. A till with two of
     * the same model wired to it is rare enough to be worth the trade, and the alternative loses the
     * selection on every replug for everyone.
     */
    fun identify(vendorId: Int, productId: Int): String =
        String.format(Locale.ROOT, "%04x:%04x", vendorId, productId)

    fun identify(device: UsbDevice): String = identify(device.vendorId, device.productId)

    /** Attached devices that could take print data, in a stable order so the list does not jump. */
    fun attached(manager: UsbManager): List<UsbDevice> =
        manager.deviceList.values
            .filter { bulkOut(it) != null }
            .sortedBy { identify(it) }

    /** The attached device with this id, or null when it is unplugged or was never there. */
    fun find(manager: UsbManager, id: String?): UsbDevice? {
        if (id == null) return null
        return manager.deviceList.values.firstOrNull { identify(it) == id }
    }

    /**
     * Where print data goes on this device, or null if nowhere does.
     *
     * A printer-class interface is preferred, because a device that declares itself a printer is the
     * one to trust. Vendor-specific is the fallback rather than the disqualifier: plenty of cheap
     * ESC/POS boards declare no class at all, and those are exactly the printers this app is bought
     * to drive. Every other class - mass storage, HID, hubs - is left out, so a memory stick in an
     * OTG hub never appears in the printer list.
     */
    fun bulkOut(device: UsbDevice): Target? =
        bulkOutOnClass(device, UsbConstants.USB_CLASS_PRINTER)
            ?: bulkOutOnClass(device, UsbConstants.USB_CLASS_VENDOR_SPEC)

    private fun bulkOutOnClass(device: UsbDevice, interfaceClass: Int): Target? {
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass != interfaceClass) continue
            for (e in 0 until iface.endpointCount) {
                val endpoint = iface.getEndpoint(e)
                if (endpoint.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                    endpoint.direction == UsbConstants.USB_DIR_OUT
                ) {
                    return Target(iface, endpoint)
                }
            }
        }
        return null
    }

    /** What to call this printer on screen. Falls back through to the ids, which always exist. */
    fun label(device: UsbDevice): String =
        device.productName?.takeIf { it.isNotBlank() }
            ?: device.manufacturerName?.takeIf { it.isNotBlank() }
            ?: "USB printer"

    /**
     * Asks the system for access to one device.
     *
     * A USB grant is per device and lasts only while it stays attached - unplugging the printer, or
     * power-cycling it, revokes it. There is no manifest permission that covers it, so this is the
     * only way to be allowed to write, and it has to be asked from a screen. Settings is that screen;
     * the till has no way to put a dialog in front of a customer mid-sale.
     *
     * Two flags matter and neither is optional:
     *  - `FLAG_MUTABLE` from API 31, because the system fills [UsbManager.EXTRA_PERMISSION_GRANTED]
     *    and [UsbManager.EXTRA_DEVICE] into the broadcast. An immutable `PendingIntent` gets a
     *    broadcast with no extras, which reads as "denied" however the user answered.
     *  - `setPackage`, because from API 34 a `PendingIntent` built on an implicit intent is rejected.
     */
    fun requestPermission(context: Context, manager: UsbManager, device: UsbDevice) {
        val intent = Intent(ACTION_PERMISSION).setPackage(context.packageName)
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or PendingIntent.FLAG_MUTABLE
        }
        manager.requestPermission(
            device,
            PendingIntent.getBroadcast(context, 0, intent, flags),
        )
    }

    /** The USB host service, or null on a phone with no USB host support at all. */
    fun manager(context: Context): UsbManager? =
        context.getSystemService(Context.USB_SERVICE) as? UsbManager
}
