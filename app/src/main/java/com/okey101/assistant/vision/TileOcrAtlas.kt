package com.okey101.assistant.vision

import kotlin.math.min
import kotlin.math.roundToInt

/** Keeps a long rack at readable scale by laying the cropped tiles out in rows. */
internal class TileOcrAtlas private constructor(
    val image: PixelImage,
    val cells: List<PixelRect>,
) {
    companion object {
        const val COLUMNS = 6

        fun build(tiles: List<PixelImage>, retry: Boolean = false): TileOcrAtlas {
            require(tiles.isNotEmpty())
            val columns = min(tiles.size, if (retry) 4 else COLUMNS)
            val rows = (tiles.size + columns - 1) / columns
            val pad = if (retry) 22 else 12
            val maxWidth = if (retry) 118 else 86
            val maxHeight = if (retry) 158 else 124
            val cellWidth = maxWidth + 2 * pad
            val cellHeight = maxHeight + 2 * pad
            val atlas = PixelImage.ofSize(columns * cellWidth, rows * cellHeight, 0xFFF9F7EF.toInt())

            val cells = tiles.mapIndexed { i, tile ->
                val scale = min(maxWidth.toDouble() / tile.width, maxHeight.toDouble() / tile.height)
                val width = (tile.width * scale).roundToInt().coerceIn(1, maxWidth)
                val height = (tile.height * scale).roundToInt().coerceIn(1, maxHeight)
                val x0 = (i % columns) * cellWidth + (cellWidth - width) / 2
                val y0 = (i / columns) * cellHeight + (cellHeight - height) / 2
                for (y in 0 until height) {
                    val sy = (y * tile.height + tile.height / 2) / height
                    for (x in 0 until width) {
                        val sx = (x * tile.width + tile.width / 2) / width
                        atlas.set(x0 + x, y0 + y, tile[sx, sy])
                    }
                }
                PixelRect(x0, y0, width, height)
            }
            return TileOcrAtlas(atlas, cells)
        }
    }

    /** Reject tokens that span multiple tiles or land in the margins. */
    fun slot(box: PixelRect): Int? {
        val x = box.x + box.width / 2
        val y = box.y + box.height / 2
        return cells.indexOfFirst { rect ->
            x in rect.x until rect.right && y in rect.y until rect.bottom &&
                box.width.coerceAtLeast(1) <= rect.width
        }.takeIf { it >= 0 }
    }
}