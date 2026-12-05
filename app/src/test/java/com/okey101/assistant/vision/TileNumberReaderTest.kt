package com.okey101.assistant.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TileNumberReaderTest {
    private val two = listOf("01110", "10001", "00001", "00110", "01000", "10000", "11111")
    private val three = listOf("11110", "00001", "00001", "01110", "00001", "00001", "11110")

    @Test
    fun readsTheSameNumericShapeUnderDifferentBrightnessAndSize() {
        val reader = TileNumberReader(listOf(2 to draw(two, 4), 3 to draw(three, 4)))
        assertEquals(2, reader.read(draw(two, 6, dim = true)))
        assertEquals(3, reader.read(draw(three, 5)))
    }

    @Test
    fun leavesAnUnprintedOrUncertainTileForGeneralOcr() {
        val reader = TileNumberReader(listOf(2 to draw(two, 4), 3 to draw(three, 4)))
        assertNull(reader.read(PixelImage.ofSize(48, 68, 0xFFF9EEDD.toInt())))
        assertNull(reader.read(draw(List(7) { "11111" }, 4)))
    }

    @Test
    fun recognizesATwoDigitShapeCloseToTheSideMargins() {
        val one = listOf("010", "110", "010", "010", "010", "010", "111")
        val wide = one.zip(two) { left, right -> "${left}0${right}" }
        fun image(scale: Int, color: Int): PixelImage {
            val crop = PixelImage.ofSize(9 * scale + 4, 10 * scale, 0xFFD8CCAB.toInt())
            for ((y, row) in wide.withIndex()) for ((x, bit) in row.withIndex()) {
                if (bit == '1') {
                    for (dy in 0 until scale) for (dx in 0 until scale) {
                        crop.set(2 + x * scale + dx, (y + 1) * scale + dy, color)
                    }
                }
            }
            return crop
        }
        val reader = TileNumberReader(listOf(12 to image(4, 0xFF182A49.toInt()), 2 to draw(two, 4)))
        assertEquals(12, reader.read(image(6, 0xFF3A1821.toInt())))
    }

    private fun draw(number: List<String>, scale: Int, dim: Boolean = false): PixelImage {
        val background = if (dim) 0xFF7B7567.toInt() else 0xFFF6EBCE.toInt()
        val ink = if (dim) 0xFF581013.toInt() else 0xFFB11821.toInt()
        val image = PixelImage.ofSize(scale * 10, scale * 12, background)
        for ((y, row) in number.withIndex()) {
            for ((x, pixel) in row.withIndex()) {
                if (pixel != '1') continue
                for (yy in 0 until scale) for (xx in 0 until scale) {
                    image.set((2 + x) * scale + xx, (2 + y) * scale + yy, ink)
                }
            }
        }
        return image
    }
}
