package id.my.blankpoof.purrint.print

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.OutputStream

/** Why a print did or did not happen. Callers decide how to surface it. */
sealed interface PrintOutcome {

    data object Success : PrintOutcome

    /** No printer has been chosen for the connection that is switched on. */
    data object NoPrinterSelected : PrintOutcome

    /**
     * The grant this connection needs is missing. Bluetooth needs a manifest permission that can be
     * requested from any screen, USB needs a per-device grant from the system's own dialog.
     */
    data class MissingPermission(val connection: PrinterConnection) : PrintOutcome

    /** The connection cannot carry a job right now, in the transport's own words. */
    data class Unavailable(val reason: String) : PrintOutcome

    data class Failed(val message: String?) : PrintOutcome

    /** The one sentence that says what went wrong, or null when nothing did. */
    val problem: String?
        get() = when (this) {
            Success -> null
            NoPrinterSelected -> "Choose a printer first"
            is MissingPermission -> when (connection) {
                PrinterConnection.BLUETOOTH -> "Bluetooth permission is required to print"
                PrinterConnection.USB -> "Allow access to the USB printer - tap Choose printer"
            }
            is Unavailable -> reason
            is Failed -> message?.let { "Printing failed: $it" } ?: "Printing failed"
        }
}

/** Everything one tap of Print sends: an optional image, optional text, and optional QR code. */
data class PrintJob(
    /** Already one-bit and at most the roll's width - see [ImageRaster.prepare]. */
    val image: Bitmap?,
    val text: String,
    val style: TextStyle = TextStyle(),
    /** Optional one-bit QR code printed after the text - see [QrCode.render]. */
    val qr: Bitmap? = null,
    /** How many copies to print over the same connection. */
    val copies: Int = 1,
    /** Blank lines after the content, so the last line clears the tear bar. */
    val feedLines: Int = 3,
    val cut: Boolean = false,
)

/**
 * The single owner of thermal printing.
 *
 * Ported from Stokancil's `PrinterService`, keeping its hardware-tuned pacing: raster in 256-byte
 * chunks every 100ms, text in 512-byte chunks every 80ms, a recovery reset between image and text,
 * and one retry with a fresh connection. Only the job shape is new - one generic image-then-text job
 * instead of a receipt and a label.
 *
 * Which wire the bytes go down is a [PrinterTransport], and that is the *only* thing the two
 * connections disagree about.
 */
class PrinterService(
    context: Context,
    private val preferences: PrinterPreferences,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val appContext = context.applicationContext

    private val bluetooth: PrinterTransport by lazy {
        BluetoothTransport(appContext) { preferences.printerAddress }
    }

    private val usb: PrinterTransport by lazy {
        UsbTransport(appContext) { preferences.usbPrinterId }
    }

    suspend fun print(job: PrintJob): PrintOutcome = withPrinter { session ->
        val totalCopies = job.copies.coerceAtLeast(1)
        repeat(totalCopies) { copyIndex ->
            if (copyIndex == 0) {
                session.initialize()
            } else {
                session.recoveryReset(IMAGE_RESET_SETTLE_MS)
            }
            session.write(EscPos.LEAD_IN)

            if (job.image != null) {
                session.write(EscPos.ALIGN_CENTER)
                session.image(job.image)
                session.write(EscPos.FEED_TWO_LINES)
                session.flush()

                // Clears whatever state the raster left the printer in before text is styled.
                session.recoveryReset(IMAGE_RESET_SETTLE_MS)
            }

            if (job.text.isNotEmpty()) {
                session.write(EscPos.style(job.style))
                session.pause(HEADER_SETTLE_MS)
                val columns = job.style.size.columnsOf(preferences.columns)
                val bytes = PrintText.encode(PrintText.wrap(job.text, columns))
                session.chunked(bytes, TEXT_CHUNK_BYTES, TEXT_CHUNK_DELAY_MS)
                // Back to plain before feeding, or the feed lines are double height too.
                session.write(EscPos.style(TextStyle()))
            }

            if (job.qr != null) {
                if (job.text.isNotEmpty()) {
                    session.write(EscPos.feed(1))
                }
                session.write(EscPos.ALIGN_CENTER)
                session.image(job.qr)
                session.write(EscPos.FEED_TWO_LINES)
                session.flush()
                session.recoveryReset(IMAGE_RESET_SETTLE_MS)
            }

            session.write(EscPos.feed(job.feedLines))
            if (job.cut) session.write(EscPos.CUT)
        }

        session.finish()
    }

    /** Feeds [lines] blank lines so the user can tear cleanly on printers without an auto-cutter. */
    suspend fun feedPaper(lines: Int = 4): PrintOutcome = withPrinter { session ->
        session.initialize()
        session.write(EscPos.feed(lines.coerceIn(1, 20)))
        session.finish()
    }

    /**
     * Opens and immediately closes a connection, to prove the selected printer can be reached.
     *
     * Printing opens a link per job and closes it again - there is no persistent connection - so
     * this is the only truthful basis for telling the user they are "connected".
     */
    suspend fun testConnection(): PrintOutcome = withPrinter { /* connecting is the whole test */ }

    private fun transport(): PrinterTransport = when (preferences.connection) {
        PrinterConnection.BLUETOOTH -> bluetooth
        PrinterConnection.USB -> usb
    }

    private suspend fun withPrinter(block: (PrinterSession) -> Unit): PrintOutcome =
        withContext(ioDispatcher) {
            val transport = transport()
            transport.unavailable()?.let { return@withContext it }

            var lastError: String? = null
            repeat(PRINT_ATTEMPTS) { attempt ->
                var link: PrinterLink? = null
                try {
                    link = transport.open()
                    Thread.sleep(transport.connectSettleMillis)
                    block(PrinterSession(link.output))
                    return@withContext PrintOutcome.Success
                } catch (e: IOException) {
                    // A dropped link is usually transient - printer asleep, buffer stall, a
                    // neighbouring radio. Worth one more go with a fresh connection.
                    lastError = e.message
                } catch (e: Exception) {
                    return@withContext PrintOutcome.Failed(e.message)
                } finally {
                    runCatching { link?.close() }
                }
                if (attempt < PRINT_ATTEMPTS - 1) Thread.sleep(RETRY_BACKOFF_MS)
            }
            PrintOutcome.Failed(lastError)
        }

    companion object {
        /** Raster data is written in small chunks so the printer's buffer does not overrun. */
        const val IMAGE_CHUNK_BYTES = 256
        const val IMAGE_CHUNK_DELAY_MS = 100L
        const val TEXT_CHUNK_BYTES = 512
        const val TEXT_CHUNK_DELAY_MS = 80L

        private const val IMAGE_RESET_SETTLE_MS = 500L
        private const val INIT_SETTLE_MS = 300L
        private const val HEADER_SETTLE_MS = 100L
        private const val SHUTDOWN_SETTLE_MS = 2000L

        /**
         * One retry, not more. A retry after a mid-print drop reprints from the top, so a partial
         * print can be followed by a complete one - acceptable once, wasteful five times.
         */
        private const val PRINT_ATTEMPTS = 2
        private const val RETRY_BACKOFF_MS = 400L

        /**
         * Bytes per second the pacing above allows for raster data - about 2.5 KB/s. Used to tell
         * the user how long a tall image will take, because a minute of silence reads as a hang.
         */
        const val IMAGE_BYTES_PER_SECOND = IMAGE_CHUNK_BYTES * 1000 / IMAGE_CHUNK_DELAY_MS

        /**
         * The runtime permissions a connection needs asked for before a job, by API level.
         *
         * Empty for USB: a USB grant is per device, given by the system's own dialog - see
         * [UsbPrinters.requestPermission].
         *
         * No BLUETOOTH_SCAN: the app never calls `startDiscovery`. Pairing happens in Android's own
         * settings and this only reads `bondedDevices`, which BLUETOOTH_CONNECT alone permits.
         */
        fun requiredPermissions(connection: PrinterConnection): Array<String> =
            when (connection) {
                PrinterConnection.USB -> emptyArray()
                PrinterConnection.BLUETOOTH ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
                    } else {
                        arrayOf(Manifest.permission.BLUETOOTH)
                    }
            }

        fun hasPermission(context: Context, connection: PrinterConnection): Boolean =
            requiredPermissions(connection).all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
    }

    /**
     * A connected printer. Scoped to one job so no caller can hold the stream past the link.
     *
     * [pause] blocks its dispatcher thread rather than suspending, on purpose: a print must not be
     * abandoned halfway because the screen that started it went away, which is exactly what a
     * cancellable `delay` would allow.
     */
    inner class PrinterSession internal constructor(private val out: OutputStream) {

        fun write(bytes: ByteArray) {
            out.write(bytes)
        }

        fun flush() {
            out.flush()
        }

        fun pause(millis: Long) {
            Thread.sleep(millis)
        }

        /** Hard reset, code page selection, and a settle before anything is drawn. */
        fun initialize() {
            write(EscPos.INITIALIZE)
            write(EscPos.CANCEL_CHINESE_MODE)
            write(EscPos.CODEPAGE_437)
            pause(INIT_SETTLE_MS)
        }

        /** Clears any state the printer was left in by a raster image. */
        fun recoveryReset(settleMillis: Long) {
            write(EscPos.CANCEL)
            write(EscPos.INITIALIZE)
            write(EscPos.CANCEL_CHINESE_MODE)
            write(EscPos.CODEPAGE_437)
            pause(settleMillis)
        }

        fun finish() {
            write(EscPos.INITIALIZE)
            flush()
            pause(SHUTDOWN_SETTLE_MS)
        }

        fun image(bitmap: Bitmap) {
            chunked(EscPos.rasterImage(bitmap), IMAGE_CHUNK_BYTES, IMAGE_CHUNK_DELAY_MS)
        }

        fun chunked(bytes: ByteArray, chunkSize: Int, delayMillis: Long) {
            var offset = 0
            while (offset < bytes.size) {
                val length = minOf(chunkSize, bytes.size - offset)
                out.write(bytes, offset, length)
                offset += length
                pause(delayMillis)
            }
        }
    }
}
