package id.my.blankpoof.purrint

import id.my.blankpoof.purrint.print.EscPos
import id.my.blankpoof.purrint.print.ImageRaster
import id.my.blankpoof.purrint.print.PaperWidth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageRasterTest {

    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val transparent = 0x00000000

    @Test
    fun `transparent pixels are paper, not ink`() {
        // ARGB 0 is black with zero alpha: read without compositing, every transparent PNG
        // background would print as a solid block.
        assertEquals(255, ImageRaster.luminance(transparent))
        assertEquals(white, ImageRaster.monochrome(intArrayOf(transparent), 1, 1, dither = false)[0])
    }

    @Test
    fun `opaque black and white survive both modes`() {
        listOf(false, true).forEach { dither ->
            val out = ImageRaster.monochrome(intArrayOf(black, white), 2, 1, dither)
            assertEquals("dither=$dither", listOf(black, white), out.toList())
        }
    }

    @Test
    fun `threshold turns mid grey into one colour, dithering into roughly half ink`() {
        val grey = 0xFF808080.toInt()
        val size = 32
        val px = IntArray(size * size) { grey }

        val threshold = ImageRaster.monochrome(px, size, size, dither = false)
        assertEquals(1, threshold.toSet().size)

        val dithered = ImageRaster.monochrome(px, size, size, dither = true)
        val inked = dithered.count { it == black }.toDouble() / dithered.size
        assertTrue("expected ~50% ink, got $inked", inked in 0.4..0.6)
    }

    @Test
    fun `output is strictly black or white, so the encoder threshold is exact`() {
        val px = IntArray(64) { (0xFF shl 24) or (it * 4 * 0x010101) }
        val out = ImageRaster.monochrome(px, 8, 8, dither = true)
        assertTrue(out.all { it == black || it == white })
        // And the encoder agrees with what the preview shows, pixel for pixel.
        val bytes = EscPos.rasterBands(out, 8, 8)
        out.forEachIndexed { i, p ->
            val bit = (bytes[8 + i / 8].toInt() shr (7 - i % 8)) and 1
            assertEquals(if (p == black) 1 else 0, bit)
        }
    }

    @Test
    fun `widths are whole bytes and never exceed the roll`() {
        PaperWidth.entries.forEach { paper ->
            (1..100).forEach { percent ->
                val dots = ImageRaster.widthFor(paper, percent)
                assertEquals(0, dots % 8)
                assertTrue(dots in 8..paper.dots)
            }
            assertEquals(paper.dots, ImageRaster.widthFor(paper, 100))
        }
    }

    @Test
    fun `darkness shifts ink coverage darker or lighter in both modes`() {
        val midGrey = 0xFF808080.toInt()
        val size = 32
        val px = IntArray(size * size) { midGrey }

        // Threshold mode: mid-grey (128) becomes black when darkened (+16), white when lightened (-16).
        val darkerThreshold = ImageRaster.monochrome(px, size, size, dither = false, darkness = 16)
        val lighterThreshold = ImageRaster.monochrome(px, size, size, dither = false, darkness = -16)
        assertTrue(darkerThreshold.all { it == black })
        assertTrue(lighterThreshold.all { it == white })

        // Dither mode: positive darkness puts more black dots on paper than negative darkness.
        val darkerDither = ImageRaster.monochrome(px, size, size, dither = true, darkness = 48)
        val lighterDither = ImageRaster.monochrome(px, size, size, dither = true, darkness = -48)
        val darkCount = darkerDither.count { it == black }
        val lightCount = lighterDither.count { it == black }
        assertTrue("expected darker ($darkCount) > lighter ($lightCount)", darkCount > lightCount)
    }
}
