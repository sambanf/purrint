package id.my.blankpoof.purrint

import id.my.blankpoof.purrint.print.EscPos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the `GS v 0` framing.
 *
 * A raster header promises the printer an exact byte count; if the count and the payload disagree,
 * nothing throws - the printer silently eats the following commands as image data and then prints
 * the rest of the receipt as random characters. That failure is invisible until it reaches paper,
 * which is why the framing is asserted byte by byte here.
 */
class EscPosRasterTest {

    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()

    private fun pixels(width: Int, height: Int, colour: Int = black) =
        IntArray(width * height) { colour }

    /** Offsets of every `GS v 0` header in the stream. */
    private fun headerOffsets(bytes: ByteArray, widthInBytes: Int): List<Int> {
        val offsets = mutableListOf<Int>()
        var i = 0
        while (i < bytes.size) {
            assertEquals("Expected a GS v 0 header at $i", 0x1D.toByte(), bytes[i])
            assertEquals(0x76.toByte(), bytes[i + 1])
            assertEquals(0x30.toByte(), bytes[i + 2])
            assertEquals(0x00.toByte(), bytes[i + 3])
            offsets.add(i)
            val rows = (bytes[i + 6].toInt() and 0xFF) or ((bytes[i + 7].toInt() and 0xFF) shl 8)
            i += HEADER + rows * widthInBytes
        }
        return offsets
    }

    @Test
    fun `an image taller than one band is split into several commands`() {
        val width = 160
        val height = 160
        val widthInBytes = 20
        val bytes = EscPos.rasterBands(pixels(width, height), width, height)

        val offsets = headerOffsets(bytes, widthInBytes)
        assertEquals("160 rows at ${EscPos.IMAGE_BAND_ROWS} per band", 7, offsets.size)
    }

    @Test
    fun `every band declares its own row count and the last one carries the remainder`() {
        val width = 160
        val height = 160   // 6 full bands of 24, then 16
        val widthInBytes = 20
        val bytes = EscPos.rasterBands(pixels(width, height), width, height)

        val offsets = headerOffsets(bytes, widthInBytes)
        val rowCounts = offsets.map {
            (bytes[it + 6].toInt() and 0xFF) or ((bytes[it + 7].toInt() and 0xFF) shl 8)
        }

        assertEquals(listOf(24, 24, 24, 24, 24, 24, 16), rowCounts)
        assertEquals("Bands must cover every row exactly once", height, rowCounts.sum())
    }

    @Test
    fun `declared payload length matches the bytes actually emitted`() {
        // The property that matters: if these ever disagree the printer is left waiting for bytes
        // that never arrive, and the next job's ESC @ is swallowed instead of resetting it.
        val width = 160
        val height = 100
        val widthInBytes = 20
        val bytes = EscPos.rasterBands(pixels(width, height), width, height)

        val offsets = headerOffsets(bytes, widthInBytes)
        val declared = offsets.sumOf {
            val rows = (bytes[it + 6].toInt() and 0xFF) or ((bytes[it + 7].toInt() and 0xFF) shl 8)
            rows * widthInBytes
        }
        assertEquals(bytes.size - offsets.size * HEADER, declared)
        assertEquals(height * widthInBytes, declared)
    }

    @Test
    fun `width is declared in bytes and rounds up to a whole byte`() {
        val width = 17   // 3 bytes, with 7 bits of padding
        val height = 8
        val bytes = EscPos.rasterBands(pixels(width, height), width, height)

        val declaredWidth = (bytes[4].toInt() and 0xFF) or ((bytes[5].toInt() and 0xFF) shl 8)
        assertEquals(3, declaredWidth)
    }

    @Test
    fun `an image shorter than one band emits a single command`() {
        val width = 160
        val height = 10
        val bytes = EscPos.rasterBands(pixels(width, height), width, height)

        assertEquals(1, headerOffsets(bytes, 20).size)
        assertEquals(10, bytes[6].toInt() and 0xFF)
    }

    @Test
    fun `pixels are thresholded and packed MSB first`() {
        // One row, 8px: black, white x7 -> 0b10000000. Packing is unchanged from the original
        // encoder, so this pins it against an accidental bit-order flip during the banding change.
        val row = intArrayOf(black, white, white, white, white, white, white, white)
        val bytes = EscPos.rasterBands(row, 8, 1)

        assertEquals(HEADER + 1, bytes.size)
        assertEquals(0x80.toByte(), bytes[HEADER])
    }

    @Test
    fun `a fully black row sets every bit`() {
        val bytes = EscPos.rasterBands(pixels(8, 1), 8, 1)
        assertEquals(0xFF.toByte(), bytes[HEADER])
    }

    @Test
    fun `a fully white row sets no bits`() {
        val bytes = EscPos.rasterBands(pixels(8, 1, white), 8, 1)
        assertEquals(0x00.toByte(), bytes[HEADER])
    }

    @Test
    fun `padding bits beyond the image width stay clear`() {
        // 17px wide packs into 3 bytes; the trailing 7 bits are not image and must not print.
        val bytes = EscPos.rasterBands(pixels(17, 1), 17, 1)
        assertEquals(0xFF.toByte(), bytes[HEADER])
        assertEquals(0xFF.toByte(), bytes[HEADER + 1])
        assertEquals("Only the first bit of the last byte is real", 0x80.toByte(), bytes[HEADER + 2])
    }

    @Test
    fun `no band ever promises more than the printer will receive`() {
        // Sweep awkward heights around the band boundary.
        listOf(1, 23, 24, 25, 47, 48, 49, 200).forEach { height ->
            val bytes = EscPos.rasterBands(pixels(64, height), 64, height)
            val offsets = headerOffsets(bytes, 8)
            val declared = offsets.sumOf {
                val rows = (bytes[it + 6].toInt() and 0xFF) or ((bytes[it + 7].toInt() and 0xFF) shl 8)
                rows * 8
            }
            assertEquals("height $height", bytes.size - offsets.size * HEADER, declared)
            assertTrue("height $height produced no bands", offsets.isNotEmpty())
        }
    }

    private companion object {
        const val HEADER = 8
    }
}
