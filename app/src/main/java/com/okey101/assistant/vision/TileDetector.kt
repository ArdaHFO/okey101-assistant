package com.okey101.assistant.vision

/**
 * El şeridindeki taş kutularını bulur.
 *
 * Yaklaşım: Otsu parlaklık eşiği → sütun projeksiyonu → satır projeksiyonu →
 * en-boy filtresi → birbirine değen taşları bilinen genişliğe göre bölme.
 *
 * KUTUP DUYARLI: bazı okey uygulamaları açık renkli masa (koyu taş, parlak zemin)
 * kullanır — bu yüzden HER İKİ kutup denenir (parlak-taş ve koyu-taş) ve daha
 * dolgu zeminiyle karışmayan, çerçeve içindeki taşları üreten kutup önceliklidir.
 */
data class DetectionConfig(
    val minTileWidth: Int = 10,
    val aspectMin: Double = 0.45,
    /** Bölme öncesi kabul aralığı (birleşik çiftler için geniş). */
    val mergeAspectMax: Double = 1.6,
    /** Nihai en-boy üst sınırı (tek taş). */
    val finalAspectMax: Double = 1.1,
    /** Sütunun "taşlı" sayılması için kaplama oranı. */
    val brightColumnRatio: Double = 0.22,
    /** Bu kadar piksel boşluk toleransı (yumuşatma). */
    val gapTolerancePx: Int = 2,
    val maxTiles: Int = 30,
    /** Kalibrasyondan bilinen taş genişliği (varsa birleşik taşları böler). */
    val expectedTileWidth: Int? = null,
)

class TileDetector(private val config: DetectionConfig = DetectionConfig()) {

    /** Kutup duyarsız tespit: iki kutubu dener, iyi olanı döndürür. */
    fun detect(region: PixelImage): List<PixelRect> {
        val (bright, dark) = detectPolarities(region) ?: return emptyList()
        val h = region.height
        // When the rack is sparse, its background fills a whole band. In the wrong
        // polarity that band can look like many touching tiles with the expected width.
        val inset = (h / 32).coerceIn(1, 4)
        val expected = config.expectedTileWidth
        fun insideRack(box: PixelRect): Boolean =
            box.y >= inset && box.bottom <= h - inset &&
                if (expected != null) box.height >= expected && box.width * 3 >= expected * 2
                else box.height * 5 >= h * 3
        val brightInterior = bright.any(::insideRack)
        val darkInterior = dark.any(::insideRack)
        val brightFillsBand = bright.isNotEmpty() && bright.all { it.y < inset && it.bottom > h - inset }
        val darkFillsBand = dark.isNotEmpty() && dark.all { it.y < inset && it.bottom > h - inset }
        return when {
            brightInterior && darkFillsBand -> bright
            darkInterior && brightFillsBand -> dark
            dark.size > bright.size -> dark
            else -> bright
        }
    }

    internal fun detectPolarities(region: PixelImage): Pair<List<PixelRect>, List<PixelRect>>? {
        if (region.width < config.minTileWidth || region.height < 12) return null

        val w = region.width
        val h = region.height
        val hist = IntArray(256)
        val rowValues = IntArray(w * h)
        for ((i, pixel) in region.pixels.withIndex()) {
            val r = (pixel ushr 16) and 255
            val g = (pixel ushr 8) and 255
            val b = pixel and 255
            val value = (299 * r + 587 * g + 114 * b) / 1000
            rowValues[i] = value
            hist[value]++
        }
        if (hist.count { it > 0 } < 2) return null
        val threshold = otsuThreshold(hist, rowValues.size)
        val brightColumns = IntArray(w)
        // Reuse the luminance buffer for row prefix sums shared by both polarities.
        for (y in 0 until h) {
            val row = y * w
            var brightInRow = 0
            for (x in 0 until w) {
                val index = row + x
                if (rowValues[index] > threshold) {
                    brightColumns[x]++
                    brightInRow++
                }
                rowValues[index] = brightInRow
            }
        }
        val darkColumns = IntArray(w) { h - brightColumns[it] }
        val bright = detectRows(w, h, rowValues, brightColumns, brightAsTile = true)
        val dark = detectRows(w, h, rowValues, darkColumns, brightAsTile = false)
        return bright to dark
    }

    private fun detectRows(
        w: Int,
        h: Int,
        rowBrightCounts: IntArray,
        fullColumns: IntArray,
        brightAsTile: Boolean,
    ): List<PixelRect> {
        val tileWidth = config.expectedTileWidth ?: config.minTileWidth
        val minHeight = maxOf(12, if (config.expectedTileWidth != null) tileWidth * 2 / 3 else h / 7)
        val minPixels = maxOf(3, tileWidth / 2)
        val bands = ArrayList<IntRange>(2)
        var top = -1
        var last = -1
        if (h >= minHeight * 2 + 4) {
            for (y in 0..h) {
                val occupied = if (y < h) {
                    val bright = rowBrightCounts[y * w + w - 1]
                    (if (brightAsTile) bright else w - bright) >= minPixels
                } else false
                if (occupied) {
                    if (top < 0) top = y
                    last = y
                } else if (top >= 0 && (y - last >= 4 || y == h)) {
                    if (last - top + 1 >= minHeight) bands.add(top..last)
                    top = -1
                }
            }
        }
        if (bands.size >= 2) {
            val rows = bands.map { band ->
                val columns = IntArray(w)
                for (y in band) {
                    val row = y * w
                    var previous = 0
                    for (x in 0 until w) {
                        val count = rowBrightCounts[row + x]
                        if ((count != previous) == brightAsTile) columns[x]++
                        previous = count
                    }
                }
                detectPolarity(w, band.first, band.last + 1, rowBrightCounts, columns, brightAsTile)
            }
            if (rows.all { it.isNotEmpty() }) return rows.flatten().take(config.maxTiles)
        }
        return detectPolarity(w, 0, h, rowBrightCounts, fullColumns, brightAsTile)
    }

    /** Tek kutup tespiti: brightAsTile=true → parlaklar taş, false → koyular taş. */
    private fun detectPolarity(
        w: Int,
        rowStart: Int,
        rowEnd: Int,
        rowBrightCounts: IntArray,
        colCount: IntArray,
        brightAsTile: Boolean,
    ): List<PixelRect> {
        val colThresh = maxOf(3, ((rowEnd - rowStart) * config.brightColumnRatio).toInt())

        // 2) sütun koşuları (küçük boşluklar tolere edilir)
        val runs = ArrayList<Pair<Int, Int>>() // (x0, x1) dâhil
        var start = -1
        var lastBright = -1
        var gap = 0
        for (x in 0 until w) {
            if (colCount[x] >= colThresh) {
                if (start < 0) start = x
                lastBright = x
                gap = 0
            } else if (start >= 0) {
                gap++
                if (gap > config.gapTolerancePx) {
                    runs.add(start to lastBright)
                    start = -1
                    lastBright = -1
                    gap = 0
                }
            }
        }
        if (start >= 0 && lastBright >= start) runs.add(start to lastBright)

        // 3) her koşu için dikey kapsam + ön filtre
        val boxes = ArrayList<PixelRect>()
        for ((x0, x1) in runs) {
            val bw = x1 - x0 + 1
            if (bw < config.minTileWidth) continue
            val rowThresh = maxOf(3, (bw * 0.25).toInt())
            var yMin = -1
            var yMax = -1
            for (y in rowStart until rowEnd) {
                val row = y * w
                val brightBefore = if (x0 == 0) 0 else rowBrightCounts[row + x0 - 1]
                val brightInRun = rowBrightCounts[row + x1] - brightBefore
                val tilePixels = if (brightAsTile) brightInRun else bw - brightInRun
                if (tilePixels >= rowThresh) {
                    if (yMin < 0) yMin = y
                    yMax = y
                }
            }
            if (yMin < 0) continue
            val bh = yMax - yMin + 1
            if (bh < 12) continue
            val aspect = bw.toDouble() / bh
            if (aspect < config.aspectMin) continue
            if (aspect > config.mergeAspectMax && config.expectedTileWidth == null) continue
            boxes.add(PixelRect(x0, yMin, bw, bh))
        }
        if (boxes.isEmpty()) return emptyList()

        // 4) birleşik segmentleri böl
        val widths = boxes.map { it.width }
        val expectedW = config.expectedTileWidth ?: widths.minOrNull() ?: return emptyList()
        val split = ArrayList<PixelRect>()
        for (b in boxes) {
            val ratio = b.width.toDouble() / expectedW
            if (ratio > 1.7) {
                // 8 sınırı 22'li yapışık elleri bölemiyordu → maxTiles'a kadar izin ver
                val k = (ratio + 0.5).toInt().coerceIn(2, config.maxTiles)
                if (b.width / k >= config.minTileWidth) {
                    val wPart = b.width / k
                    for (i in 0 until k) {
                        split.add(PixelRect(b.x + i * wPart, b.y, wPart, b.height))
                    }
                    continue
                }
            }
            split.add(b)
        }

        // 5) nihai filtre
        return split.filter {
            val a = it.width.toDouble() / it.height
            a in config.aspectMin..config.finalAspectMax
        }
            .take(config.maxTiles)
            .sortedBy { it.x }
    }
}
