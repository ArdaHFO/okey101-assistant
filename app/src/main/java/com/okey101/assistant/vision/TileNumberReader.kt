package com.okey101.assistant.vision

import kotlin.math.abs

/** Recognizes well-formed 1–13 numerals and leaves ambiguous artwork to the general OCR. */
internal class TileNumberReader(samples: List<Pair<Int, PixelImage>>) {
    private data class Glyph(val rows: IntArray, val aspect: Double)
    private data class Example(val number: Int, val glyph: Glyph)
    private val examples = samples.mapNotNull { (number, image) ->
        signature(image)?.let { Example(number, it) }
    }

    fun read(image: PixelImage): Int? {
        val glyph = signature(image) ?: return null
        val distances = DoubleArray(14) { Double.POSITIVE_INFINITY }
        for ((number, expected) in examples) {
            var different = 0
            var either = 0
            for (row in glyph.rows.indices) {
                val a = glyph.rows[row]
                val b = expected.rows[row]
                different += Integer.bitCount(a xor b)
                either += Integer.bitCount(a or b)
            }
            val shape = different.toDouble() / either
            val proportion = abs(glyph.aspect - expected.aspect) / maxOf(glyph.aspect, expected.aspect)
            val distance = shape + 0.6 * proportion
            if (distance < distances[number]) distances[number] = distance
        }
        val closest = (1..13).minBy { distances[it] }
        val best = distances[closest]
        val next = (1..13).filter { it != closest }.minOf { distances[it] }
        return closest.takeIf { best <= 0.30 && next - best >= 0.085 }
    }

    private companion object {
        const val GRID_WIDTH = 20
        const val GRID_HEIGHT = 28

        fun signature(image: PixelImage): Glyph? {
            if (image.width < 10 || image.height < 16) return null
            val inset = maxOf(1, image.width / 10)
            return signature(image, inset)
                ?: signature(image, maxOf(1, image.width / 30), maxAspect = 1.8)
        }

        private fun signature(image: PixelImage, insetX: Int, maxAspect: Double = 1.55): Glyph? {
            val insetY = maxOf(2, image.height / 12)
            val w = image.width - 2 * insetX
            val h = image.height - 2 * insetY

            // The outer edges of a tile usually contain face color, even on a dimmed frame.
            val face = IntArray(((h + 2) / 3) * 2)
            var k = 0
            for (y in insetY until image.height - insetY step 3) {
                face[k++] = image.luminanceAt(insetX, y)
                face[k++] = image.luminanceAt(image.width - insetX - 1, y)
            }
            face.sort()
            val background = face[face.size / 2]
            val difference = maxOf(11, background / 10)
            val mask = BooleanArray(w * h)
            val rowInk = IntArray(h)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    if (abs(image.luminanceAt(insetX + x, insetY + y) - background) >= difference) {
                        mask[y * w + x] = true
                        rowInk[y]++
                    }
                }
            }

            // Ignore small marks above and below the main printed numeral.
            val range = tallestBand(rowInk) ?: return null
            if (range.count() < maxOf(9, image.height / 6) || range.count() > image.height * 0.79) return null
            var left = w
            var right = -1
            var area = 0
            for (y in range) {
                for (x in 0 until w) {
                    if (mask[y * w + x]) {
                        left = minOf(left, x)
                        right = maxOf(right, x)
                        area++
                    }
                }
            }
            val glyphWidth = right - left + 1
            val glyphHeight = range.count()
            if (glyphWidth < 3 || left == 0 || right == w - 1) return null
            val fill = area.toDouble() / (glyphWidth * glyphHeight)
            if (fill !in 0.12..0.86) return null
            val aspect = glyphWidth.toDouble() / glyphHeight
            if (aspect !in 0.14..maxAspect) return null

            val rows = IntArray(GRID_HEIGHT) { y ->
                val sy = range.first + (y * glyphHeight + glyphHeight / 2) / GRID_HEIGHT
                var bits = 0
                for (x in 0 until GRID_WIDTH) {
                    val sx = left + (x * glyphWidth + glyphWidth / 2) / GRID_WIDTH
                    if (mask[sy * w + sx]) bits = bits or (1 shl x)
                }
                bits
            }
            return Glyph(rows, aspect)
        }

        private fun tallestBand(rowInk: IntArray): IntRange? {
            var longest: IntRange? = null
            var start = -1
            var last = -1
            for (row in rowInk.indices) {
                if (rowInk[row] >= 2) {
                    if (start < 0) start = row
                    last = row
                } else if (start >= 0 && row - last > 1) {
                    if (last - start + 1 > (longest?.count() ?: 0)) longest = start..last
                    start = -1
                }
            }
            if (start >= 0 && last - start + 1 > (longest?.count() ?: 0)) longest = start..last
            return longest
        }
    }
}
