package id.my.blankpoof.purrint

import id.my.blankpoof.purrint.print.EscPos
import id.my.blankpoof.purrint.print.PaperWidth
import id.my.blankpoof.purrint.print.QrCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrCodeTest {

    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()

    @Test
    fun `qr raster is strictly one-bit, byte-aligned, and has a white quiet zone`() {
        val raster = QrCode.renderPixels("https://purrint.example", PaperWidth.MM_58.dots)

        assertEquals(0, raster.width % 8)
        assertTrue(raster.width in 8..PaperWidth.MM_58.dots + 8)
        assertTrue(raster.height > 0)
        assertTrue(raster.pixels.all { it == black || it == white })
        assertTrue("QR must contain black modules", raster.pixels.any { it == black })

        // Top and bottom rows belong to the white quiet zone.
        for (x in 0 until raster.width) {
            assertEquals(white, raster.pixels[x])
            assertEquals(white, raster.pixels[(raster.height - 1) * raster.width + x])
        }

        // Encodes cleanly into ESC/POS raster bands with zero error.
        val bands = EscPos.rasterBands(raster.pixels, raster.width, raster.height)
        assertTrue(bands.isNotEmpty())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `blank qr content is rejected`() {
        QrCode.renderPixels("   ", PaperWidth.MM_58.dots)
    }
}
