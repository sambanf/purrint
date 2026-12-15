package id.my.blankpoof.purrint.print

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlin.math.max

/**
 * Renders crisp, integer-scaled one-bit QR codes for thermal printing.
 *
 * Printing QR codes as raster bitmaps (rather than native ESC/POS `GS ( k` commands) guarantees
 * identical output across every printer, including budget 58mm units whose firmware mishandles or
 * ignores QR commands. Integer module scaling keeps every square razor-sharp with zero blur.
 */
object QrCode {

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val QUIET_MODULES = 2

    data class Raster(val width: Int, val height: Int, val pixels: IntArray)

    /**
     * Encodes [content] into a byte-aligned one-bit pixel grid sized to fit within [maxWidthDots].
     *
     * Every QR module is drawn as an exact integer square (`moduleSize x moduleSize` dots) inside
     * a white quiet zone, centered in a whole-byte width so [EscPos.rasterImage] never nudges it.
     */
    fun renderPixels(content: String, maxWidthDots: Int): Raster {
        require(content.isNotBlank()) { "QR content must not be blank" }
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 0,
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
        val modules = matrix.width
        val totalModules = modules + QUIET_MODULES * 2
        val target = max(8, maxWidthDots / 8 * 8)
        val moduleSize = max(1, target / totalModules)
        val contentPx = totalModules * moduleSize
        // Round up to a whole byte (capped at target if possible) so raster packing adds no bias.
        val width = max(8, ((contentPx + 7) / 8) * 8)
        val height = contentPx
        val offsetX = (width - contentPx) / 2

        val pixels = IntArray(width * height) { WHITE }
        for (my in 0 until modules) {
            for (mx in 0 until modules) {
                if (!matrix.get(mx, my)) continue
                val startX = offsetX + (mx + QUIET_MODULES) * moduleSize
                val startY = (my + QUIET_MODULES) * moduleSize
                for (dy in 0 until moduleSize) {
                    val rowStart = (startY + dy) * width + startX
                    for (dx in 0 until moduleSize) {
                        pixels[rowStart + dx] = BLACK
                    }
                }
            }
        }
        return Raster(width = width, height = height, pixels = pixels)
    }

    /** One-bit [Bitmap] ready for both [ImageRaster.onPaper] preview and [PrinterService]. */
    fun render(content: String, maxWidthDots: Int): Bitmap {
        val raster = renderPixels(content, maxWidthDots)
        return Bitmap.createBitmap(raster.pixels, raster.width, raster.height, Bitmap.Config.ARGB_8888)
    }
}
