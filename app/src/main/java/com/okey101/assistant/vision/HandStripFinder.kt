package com.okey101.assistant.vision

import kotlin.math.abs

/** Finds a rack of one or two nearby rows in the lower part of a game screen. */
object HandStripFinder {
    data class Rack(val bounds: PixelRect, val tileWidth: Int, val boxes: List<PixelRect>)

    private data class Row(val tiles: List<PixelRect>) {
        val width = median(tiles.map { it.width })
        val height = median(tiles.map { it.height })
        val left = tiles.first().x
        val right = tiles.last().right
        val center = median(tiles.map { it.y + it.height / 2 })
    }

    fun findRack(image: PixelImage, config: DetectionConfig = DetectionConfig()): Rack? {
        val tiles = findTileBoxes(image, config)
        if (tiles.size < 8) return null
        val tileWidth = median(tiles.map { it.width })
        val verticalPad = (median(tiles.map { it.height }) / 10).coerceAtLeast(5)
        val left = (tiles.minOf { it.x } - tileWidth).coerceAtLeast(0)
        val top = (tiles.minOf { it.y } - verticalPad).coerceAtLeast(0)
        val right = (tiles.maxOf { it.right } + tileWidth).coerceAtMost(image.width)
        val bottom = (tiles.maxOf { it.bottom } + verticalPad).coerceAtMost(image.height)
        return Rack(PixelRect(left, top, right - left, bottom - top), tileWidth, tiles)
    }

    fun findTileBoxes(
        image: PixelImage,
        config: DetectionConfig = DetectionConfig(),
        maxBoxes: Int = 40,
    ): List<PixelRect> {
        if (image.width < 40 || image.height < 100) return emptyList()
        val limit = minOf(maxBoxes, 22)
        val upper = image.height / 4
        val detector = TileDetector(config)
        var best = emptyList<PixelRect>()
        var bestScore = 0L

        fun consider(tiles: List<PixelRect>, top: Int) {
            if (tiles.size !in 4..limit) return
            val height = median(tiles.map { it.height })
            val score = tiles.size * 1_000_000L + height * 2_000L + top
            if (score > bestScore) {
                best = tiles.map { it.copy(y = it.y + top) }
                bestScore = score
            }
        }

        fun scanBand(band: PixelImage, top: Int, candidates: List<PixelRect>) {
            val rows = rowsFor(candidates, band, config)
            for ((i, first) in rows.withIndex()) {
                consider(first.tiles, top)
                for (j in i + 1 until rows.size) {
                    val second = rows[j]
                    if (isNeighbor(first, second)) consider(first.tiles + second.tiles, top)
                }
            }
        }

        for (ratio in doubleArrayOf(0.06, 0.09, 0.13, 0.20, 0.28, 0.35)) {
            val height = (image.height * ratio).toInt().coerceIn(72, image.height - upper)
            val step = (height / 4).coerceAtLeast(18)
            for (top in image.height - height downTo upper step step) {
                val band = image.crop(PixelRect(0, top, image.width, height))
                val polarities = detector.detectPolarities(band) ?: continue
                scanBand(band, top, polarities.first)
                scanBand(band, top, polarities.second)
            }
        }
        if (best.size < 8 && config.expectedTileWidth == null) {
            for (ratio in doubleArrayOf(0.06, 0.09, 0.13)) {
                val height = (image.height * ratio).toInt().coerceIn(72, image.height - upper)
                for (top in image.height - height downTo upper step (height / 3).coerceAtLeast(24)) {
                    val band = image.crop(PixelRect(0, top, image.width, height))
                    val hist = band.luminanceHistogram()
                    if ((hist.maxOrNull() ?: 0) > band.width * band.height * 0.90) continue
                    for (estimate in doubleArrayOf(0.12, 0.20, 0.30)) {
                        val width = (height * estimate).toInt().coerceAtLeast(config.minTileWidth)
                        val boxes = TileDetector(config.copy(expectedTileWidth = width)).detect(band)
                        scanBand(band, top, boxes)
                    }
                }
            }
        }
        return best
    }

    private fun rowsFor(boxes: List<PixelRect>, band: PixelImage, config: DetectionConfig): List<Row> {
        val plausible = boxes.filter { box ->
            box.y > 0 && box.bottom < band.height && box.width >= config.minTileWidth &&
                box.width < band.width / 6 && box.height >= 15
        }.sortedBy { it.y + it.height / 2 }
        val bands = ArrayList<MutableList<PixelRect>>()
        for (box in plausible) {
            val row = bands.lastOrNull()
            val anchor = row?.firstOrNull()
            val sameHeightBand = anchor != null &&
                abs((anchor.y + anchor.height / 2) - (box.y + box.height / 2)) <= minOf(anchor.height, box.height) / 3
            if (sameHeightBand) checkNotNull(row).add(box) else bands.add(mutableListOf(box))
        }
        return buildList {
            for (row in bands) {
                if (row.size < 4) continue
                val width = median(row.map { it.width })
                val height = median(row.map { it.height })
                val sameSize = row.filter {
                    it.width in (width * 2 / 3)..(width * 3 / 2) &&
                        it.height in (height * 3 / 4)..(height * 5 / 4)
                }.sortedBy { it.x }
                var span = ArrayList<PixelRect>()
                for (tile in sameSize) {
                    if (span.lastOrNull()?.let { tile.x - it.right > width * 2 } == true) {
                        if (span.size >= 4) add(Row(span))
                        span = ArrayList()
                    }
                    span.add(tile)
                }
                if (span.size >= 4) add(Row(span))
            }
        }
    }

    private fun isNeighbor(first: Row, second: Row): Boolean {
        val width = minOf(first.width, second.width)
        val height = minOf(first.height, second.height)
        val separation = second.center - first.center
        val commonWidth = minOf(first.right, second.right) - maxOf(first.left, second.left)
        return maxOf(first.width, second.width) * 2 <= width * 3 &&
            maxOf(first.height, second.height) * 2 <= height * 3 &&
            separation in (height * 3 / 4)..(height * 2) &&
            commonWidth * 2 >= minOf(first.right - first.left, second.right - second.left)
    }

    private fun median(values: List<Int>): Int = values.sorted()[values.size / 2]
}
