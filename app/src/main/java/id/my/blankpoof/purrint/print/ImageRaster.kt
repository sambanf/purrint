package id.my.blankpoof.purrint.print

import android.graphics.Bitmap
import android.graphics.Matrix
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Reduces any picture to the one-bit image a thermal head can print.
 *
 * The output is already pure black and white, so [EscPos.rasterBands]' threshold passes it through
 * unchanged - and the on-screen preview, drawn from the same bitmap, is exactly what reaches paper.
 */
object ImageRaster {

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()

    /**
     * Dots wide for an image taking [percent] of the roll.
     *
     * Rounded down to a whole byte: [EscPos.rasterBands] packs eight dots to a byte, and a width off
     * that boundary pads the raster's right edge with blank columns, nudging a centred image left.
     */
    fun widthFor(paper: PaperWidth, percent: Int): Int {
        val dots = paper.dots * percent.coerceIn(1, 100) / 100
        return max(8, dots / 8 * 8)
    }

    /**
     * Rotates [source] clockwise by [degrees] (in 90-degree steps). Returns [source] unchanged when
     * no rotation is needed.
     */
    fun rotate(source: Bitmap, degrees: Int): Bitmap {
        val norm = ((degrees % 360) + 360) % 360
        if (norm == 0) return source
        val matrix = Matrix().apply { postRotate(norm.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    /**
     * Scales [source] to [widthDots], preserving aspect ratio, and makes it one-bit.
     *
     * Downscaled by repeated halving before the final step. A single filtered scale from a phone
     * photo to 384 dots is bilinear across a 10x reduction, which samples a handful of source pixels
     * per dot and drops the rest - thin lines and text vanish. Halving averages all of them.
     *
     * [darkness] shifts the ink balance in `-64..64`: positive values print darker, negative lighter.
     */
    fun prepare(
        source: Bitmap,
        widthDots: Int,
        dither: Boolean,
        darkness: Int = 0,
        rotationDegrees: Int = 0,
    ): Bitmap {
        val oriented = rotate(source, rotationDegrees)
        var current = oriented
        while (current.width / 2 >= widthDots) {
            val next = Bitmap.createScaledBitmap(
                current, current.width / 2, max(1, current.height / 2), true,
            )
            if (current !== source) current.recycle()
            current = next
        }
        val height = max(1, (current.height * widthDots.toFloat() / current.width).roundToInt())
        val scaled = Bitmap.createScaledBitmap(current, widthDots, height, true)
        if (current !== source && current !== scaled) current.recycle()

        val px = IntArray(widthDots * height)
        scaled.getPixels(px, 0, widthDots, 0, 0, widthDots, height)
        if (scaled !== source) scaled.recycle()

        val mono = monochrome(px, widthDots, height, dither, darkness)
        return Bitmap.createBitmap(mono, widthDots, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Perceived brightness 0-255 of an ARGB pixel, composited over white paper.
     *
     * The compositing is not optional. A transparent PNG's background is ARGB 0x00000000 - black
     * with zero alpha - and read without it, every logo with a transparent background prints as a
     * solid black rectangle.
     */
    fun luminance(argb: Int): Int {
        val a = (argb ushr 24) and 0xFF
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        val lum = (299 * r + 587 * g + 114 * b) / 1000
        return (lum * a + 255 * (255 - a)) / 255
    }

    /**
     * Black and white pixels from [px], either thresholded or Floyd-Steinberg dithered.
     *
     * Threshold is right for logos, text and line art: edges stay crisp. Dithering is right for
     * photographs, where a threshold turns every face into a silhouette.
     *
     * [darkness] adjusts the ink balance (`-64..64`): positive values make prints darker, negative
     * values make prints lighter.
     */
    fun monochrome(
        px: IntArray,
        width: Int,
        height: Int,
        dither: Boolean,
        darkness: Int = 0,
    ): IntArray {
        val out = IntArray(width * height)
        val shift = darkness.coerceIn(-96, 96)
        if (!dither) {
            val threshold = (128 + shift).coerceIn(1, 254)
            for (i in px.indices) out[i] = if (luminance(px[i]) < threshold) BLACK else WHITE
            return out
        }

        // Error-diffused over a float copy, so accumulated error is not clipped at every step.
        val gray = FloatArray(width * height) { (luminance(px[it]) - shift).coerceIn(0, 255).toFloat() }
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val old = gray[i]
                val new = if (old < 128f) 0f else 255f
                out[i] = if (new == 0f) BLACK else WHITE
                val err = old - new
                if (x + 1 < width) gray[i + 1] += err * 7 / 16
                if (y + 1 < height) {
                    if (x > 0) gray[i + width - 1] += err * 3 / 16
                    gray[i + width] += err * 5 / 16
                    if (x + 1 < width) gray[i + width + 1] += err * 1 / 16
                }
            }
        }
        return out
    }

    /**
     * [image] centred on a strip as wide as the roll: what the preview shows, so the image's share
     * of the paper is visible rather than it being stretched to fill the screen.
     */
    fun onPaper(image: Bitmap, paper: PaperWidth): Bitmap {
        val strip = Bitmap.createBitmap(paper.dots, image.height, Bitmap.Config.ARGB_8888)
        strip.eraseColor(WHITE)
        val left = (paper.dots - image.width) / 2
        val row = IntArray(image.width)
        for (y in 0 until image.height) {
            image.getPixels(row, 0, image.width, 0, y, image.width, 1)
            strip.setPixels(row, 0, image.width, left, y, image.width, 1)
        }
        return strip
    }
}
