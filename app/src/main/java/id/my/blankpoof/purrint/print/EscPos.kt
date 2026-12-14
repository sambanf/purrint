package id.my.blankpoof.purrint.print

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/**
 * ESC/POS command bytes and bitmap encoding.
 *
 * Ported from Stokancil, where the raster encoder was proven on real hardware. The pixel packing and
 * the 24-row banding are unchanged - see [IMAGE_BAND_ROWS] for why the banding matters. The text
 * style, feed and cut commands are new here.
 */
object EscPos {

    /** ESC @ - initialise, clearing any state left by a previous job. */
    val INITIALIZE = byteArrayOf(0x1B, 0x40)

    /** FS . - cancel Chinese character mode. */
    val CANCEL_CHINESE_MODE = byteArrayOf(0x1C, 0x2E)

    /** ESC t 0 - select code page 437. [PrintText] encodes to match. */
    val CODEPAGE_437 = byteArrayOf(0x1B, 0x74, 0x00)

    /** CAN - cancel print data in page mode. */
    val CANCEL = byteArrayOf(0x18)

    val ALIGN_LEFT = byteArrayOf(0x1B, 0x61, 0x00)
    val ALIGN_CENTER = byteArrayOf(0x1B, 0x61, 0x01)

    /**
     * One blank line fed before anything is printed.
     *
     * Cheap printers lose the first few dot rows of a job after sitting idle - the motor takes up
     * the paper's slack as it starts - which slices the top off whatever comes first. Feeding a line
     * first means that slack is taken up on blank paper.
     */
    val LEAD_IN = byteArrayOf(0x0A)

    /** Two line feeds, used to push a printed image clear of the head. */
    val FEED_TWO_LINES = byteArrayOf(0x0A, 0x0A)

    /**
     * GS V 66 0 - feed to the cutter and partial-cut.
     *
     * Printers without a cutter - most 58mm portables - ignore it, which is why it is safe to offer
     * without knowing the model.
     */
    val CUT = byteArrayOf(0x1D, 0x56, 0x42, 0x00)

    /** ESC a n */
    fun align(align: TextAlign): ByteArray = byteArrayOf(0x1B, 0x61, align.code)

    /** ESC E n */
    fun bold(on: Boolean): ByteArray = byteArrayOf(0x1B, 0x45, if (on) 1 else 0)

    /** GS ! n - character width multiplier in the high nibble, height in the low, both 1-8. */
    fun size(size: TextSize): ByteArray {
        val n = ((size.width - 1) shl 4) or (size.height - 1)
        return byteArrayOf(0x1D, 0x21, n.toByte())
    }

    /** ESC d n - print and feed n lines. */
    fun feed(lines: Int): ByteArray = byteArrayOf(0x1B, 0x64, lines.coerceIn(0, 255).toByte())

    /** Alignment, weight and size for a block of text, in that order. */
    fun style(style: TextStyle): ByteArray =
        align(style.align) + bold(style.bold) + size(style.size)

    /**
     * Rows per `GS v 0` command.
     *
     * A raster header promises the printer an exact byte count and it stops parsing commands until
     * that many bytes have arrived. Sent as one command, a large image promises many kilobytes - and
     * if the connection drops midway, the printer sits waiting for the remainder. The next job's
     * `ESC @` is then swallowed as image data instead of resetting anything, and once the count is
     * finally satisfied the parser resumes misaligned, printing the rest as random characters.
     * Only a power cycle clears it.
     *
     * Banding bounds that damage: a truncation strands at most one strip, so the printer resynchs
     * within a few hundred bytes and the next reset actually lands.
     */
    const val IMAGE_BAND_ROWS = 24

    /**
     * Encodes a bitmap as a sequence of `GS v 0` raster images, [IMAGE_BAND_ROWS] rows each.
     *
     * Expects a bitmap already reduced to black and white by [ImageRaster.prepare]; anything else is
     * thresholded at a mean-channel value of 128.
     */
    fun rasterImage(bmp: Bitmap): ByteArray {
        val width = bmp.width
        val height = bmp.height
        val bwPx = IntArray(width * height)
        bmp.getPixels(bwPx, 0, width, 0, 0, width, height)
        return rasterBands(bwPx, width, height)
    }

    /**
     * The framing and packing, split out from [Bitmap] so it can be unit-tested off-device.
     *
     * A miscounted band header does not crash - it prints a page of garbage - so it is worth
     * having a test that reads the bytes rather than trusting the arithmetic.
     */
    fun rasterBands(bwPx: IntArray, width: Int, height: Int): ByteArray {
        val widthInBytes = (width + 7) / 8

        val bands = (height + IMAGE_BAND_ROWS - 1) / IMAGE_BAND_ROWS
        val data = ByteArrayOutputStream(height * widthInBytes + bands * RASTER_HEADER_BYTES)

        var row = 0
        while (row < height) {
            val bandRows = minOf(IMAGE_BAND_ROWS, height - row)

            // GS v 0 <mode=0> xL xH yL yH - the height is this band's, not the whole image's.
            data.write(0x1D); data.write(0x76); data.write(0x30); data.write(0x00)
            data.write(widthInBytes and 0xFF); data.write((widthInBytes shr 8) and 0xFF)
            data.write(bandRows and 0xFF); data.write((bandRows shr 8) and 0xFF)

            for (i in row until row + bandRows) {
                for (j in 0 until widthInBytes) {
                    var byteVal = 0
                    for (k in 0 until 8) {
                        val x = j * 8 + k
                        if (x < width) {
                            val pixel = bwPx[i * width + x]
                            // Unpacked by hand rather than via android.graphics.Color, which keeps
                            // the encoder testable off-device, where the Color accessors are stubs.
                            val red = (pixel shr 16) and 0xFF
                            val green = (pixel shr 8) and 0xFF
                            val blue = pixel and 0xFF
                            val gray = (red + green + blue) / 3
                            if (gray < 128) byteVal = byteVal or (1 shl (7 - k))
                        }
                    }
                    data.write(byteVal)
                }
            }
            row += bandRows
        }
        return data.toByteArray()
    }

    private const val RASTER_HEADER_BYTES = 8
}
