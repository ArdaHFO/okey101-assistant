package com.okey101.assistant.vision

import com.okey101.assistant.engine.TileColor
import com.okey101.assistant.vision.HandStripFinder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Görüntü işleme testleri — sentetik "oyun ekranı" görüntüleriyle JVM'de çalışır.
 * (Gerçek oyun ekranı kalitesi saha testinde ölçülür; burada algoritma doğruluğu kanıtlanır.)
 */
class VisionTest {

    // --------------------------------------------------- sentetik görüntüler

    private object SyntheticBoard {
        const val BG_COLOR = 0xFF0D3B11.toInt()
        const val FACE = 0xFFF5E9C8.toInt()
        const val RED = 0xFFC62828.toInt()
        const val BLACK = 0xFF222222.toInt()
        const val BLUE = 0xFF1565C0.toInt()
        const val YELLOW = 0xFFF9A825.toInt()

        /** Tek taş: krem yüz + ortada renkli sayı bloğu. */
        fun tile(w: Int = 60, h: Int = 90, stroke: Int = RED, strokeTop: Int = 25, strokeBottom: Int = 45): PixelImage {
            val img = PixelImage.ofSize(w, h, FACE)
            for (y in h * strokeTop / 100 until h * strokeBottom / 100) {
                for (x in w * 30 / 100 until w * 70 / 100) {
                    img.set(x, y, stroke)
                }
            }
            return img
        }

        /** El şeridi: count taş, gap piksel aralıkla. */
        fun strip(
            count: Int,
            tileW: Int = 60,
            tileH: Int = 90,
            gap: Int = 8,
            tiles: List<PixelImage> = (0 until count).map { tile() },
        ): PixelImage {
            val totalW = tiles.sumOf { tileW } + (count + 1) * gap
            val stripH = tileH + 2 * gap
            val img = PixelImage.ofSize(totalW, stripH, BG_COLOR)
            var x = gap
            for (t in tiles) {
                for (y in 0 until tileH) {
                    for (xx in 0 until tileW) {
                        img.set(x + xx, gap + y, t[xx, y])
                    }
                }
                x += tileW + gap
            }
            return img
        }
    }

    private class FakeOcr(
        private val responses: List<OcrText>,
        /** Yanıt kutularının ait olduğu orijinal görüntü genişliği (ölçek eşlemesi için). */
        private val baseWidth: Int = 0,
    ) : OcrGateway {
        var calls = 0
        var lastWidth = 0
        override suspend fun recognize(image: PixelImage): List<OcrText> {
            calls++
            lastWidth = image.width
            if (baseWidth <= 0 || image.width == baseWidth) return responses
            val k = image.width.toFloat() / baseWidth
            return responses.map {
                OcrText(
                    it.text,
                    PixelRect(
                        (it.box.x * k).toInt(),
                        (it.box.y * k).toInt(),
                        (it.box.width * k).toInt(),
                        (it.box.height * k).toInt(),
                    ),
                    it.confidence,
                )
            }
        }
    }

    // ----------------------------------------------------------- segmentasyon

    @Test
    fun `aralikli yedi tasin kutulari bulunur`() {
        val strip = SyntheticBoard.strip(7)
        val boxes = TileDetector().detect(strip)

        assertEquals(7, boxes.size)
        for ((i, box) in boxes.withIndex()) {
            val expectedX = 8 + i * 68
            assertTrue("kutu $i x=${box.x} beklenen ~$expectedX", kotlin.math.abs(box.x - expectedX) <= 4)
            assertTrue(box.width in 50..60)
            assertTrue(box.height in 84..90)
        }
    }

    @Test
    fun `birbirine degen taslar bilinen genislige gore bolunur`() {
        val strip = SyntheticBoard.strip(7, gap = 0)
        val detector = TileDetector(DetectionConfig(expectedTileWidth = 60))
        val boxes = detector.detect(strip)

        assertEquals(7, boxes.size)
        assertTrue(boxes.all { it.width in 55..62 })
    }

    @Test
    fun `yapisik 12 tas da bilinen genislikle bolunur`() {
        // 22'li sık ellerde blok 8 parçaya sığmıyordu → maxTiles'a kadar bölünmeli
        val strip = SyntheticBoard.strip(12, tileW = 40, tileH = 60, gap = 0)
        val detector = TileDetector(DetectionConfig(expectedTileWidth = 40))
        val boxes = detector.detect(strip)

        assertEquals(12, boxes.size)
        assertTrue("genişlikler: ${boxes.map { it.width }}", boxes.all { it.width in 36..42 })
    }

    @Test
    fun `bos bolgede tas bulunmaz`() {
        val empty = PixelImage.ofSize(400, 100, SyntheticBoard.BG_COLOR)
        assertTrue(TileDetector().detect(empty).isEmpty())
    }

    @Test
    fun detectsDarkTilesInSeparateRowsAndReadsLightInk() {
        val image = PixelImage.ofSize(160, 212, 0xFFE0DACA.toInt())
        val tileFace = 0xFF282C3B.toInt()
        val coordinates = listOf(10 to 9, 86 to 9, 10 to 111, 86 to 111)
        for ((left, top) in coordinates) {
            for (y in top until top + 90) for (x in left until left + 60) image.set(x, y, tileFace)
            for (y in top + 28 until top + 42) for (x in left + 22 until left + 38) {
                image.set(x, y, 0xFFF0F1F4.toInt())
            }
        }
        val boxes = TileDetector(DetectionConfig(expectedTileWidth = 60)).detect(image)
        assertEquals(coordinates, boxes.map { it.x to it.y })
        assertTrue(boxes.all { ColorClassifier.classify(image.crop(it)) == ColorBucket.BLACK })
    }

    @Test
    fun identicalTileCropsStayCachedAcrossRackChanges() = runBlocking {
        val ocr = FakeOcr(emptyList())
        var localReads = 0
        val reader = HandReader(ocr, localNumber = { ++localReads })
        val original = SyntheticBoard.strip(1)
        val first = reader.readHand(original, allowGeneralOcr = false).single().reading
        reader.readHand(PixelImage.ofSize(original.width, original.height), allowGeneralOcr = false)
        assertEquals(first, reader.readHand(original, allowGeneralOcr = false).single().reading)
        assertEquals(1, localReads)
        original.set(27, 38, SyntheticBoard.BLACK)
        reader.readHand(original, allowGeneralOcr = false)
        assertEquals(2, localReads)
        assertEquals(0, ocr.calls)
    }

    @Test
    fun aSparseRackDoesNotTurnItsBackgroundIntoTiles() {
        for ((face, table) in listOf(
            0xFF7B7567.toInt() to 0xFF061D08.toInt(),
            0xFF17191D.toInt() to 0xFFDDD6CA.toInt(),
        )) {
            val region = PixelImage.ofSize(1600, 130, table)
            for (tile in 0..1) {
                val left = 12 + tile * 88
                for (y in 12 until 116) {
                    for (x in left until left + 72) region.set(x, y, face)
                }
                for (y in 40 until 57) {
                    for (x in left + 22 until left + 48) region.set(x, y, 0xFF5C534C.toInt())
                }
            }
            val boxes = TileDetector(DetectionConfig(expectedTileWidth = 72)).detect(region)
            assertEquals(listOf(12, 100), boxes.map { it.x })
            assertTrue(boxes.all { it.y == 12 && it.height == 104 })
        }
    }

    // -------------------------------------------------------------- renkler

    private fun assertBucket(stroke: Int, expected: ColorBucket) {
        val img = SyntheticBoard.tile(stroke = stroke)
        assertEquals(expected, ColorClassifier.classify(img))
    }

    @Test
    fun `renk siniflandirma dort rengi ayirir`() {
        assertBucket(SyntheticBoard.RED, ColorBucket.RED)
        assertBucket(SyntheticBoard.BLACK, ColorBucket.BLACK)
        assertBucket(SyntheticBoard.BLUE, ColorBucket.BLUE)
        assertBucket(SyntheticBoard.YELLOW, ColorBucket.YELLOW)
    }

    /** Renkli blok + kalın siyah gölge/outline: eski %50 kuralı siyaha düşürüyordu. */
    private fun outlinedTile(stroke: Int): PixelImage {
        val img = PixelImage.ofSize(60, 90, SyntheticBoard.FACE)
        for (y in 25..38) {
            for (x in 18..32) img.set(x, y, stroke)
        }
        for (t in 0..4) {
            for (x in 13..37) {
                img.set(x, 20 + t, SyntheticBoard.BLACK)
                img.set(x, 43 - t, SyntheticBoard.BLACK)
            }
            for (y in 20..43) {
                img.set(13 + t, y, SyntheticBoard.BLACK)
                img.set(42 - t, y, SyntheticBoard.BLACK)
            }
        }
        return img
    }

    @Test
    fun `kalin siyah golge renkli tasi siyaha dusurmez`() {
        assertEquals(ColorBucket.RED, ColorClassifier.classify(outlinedTile(SyntheticBoard.RED)))
        assertEquals(ColorBucket.BLUE, ColorClassifier.classify(outlinedTile(SyntheticBoard.BLUE)))
        assertEquals(ColorBucket.YELLOW, ColorClassifier.classify(outlinedTile(SyntheticBoard.YELLOW)))
        assertEquals(ColorBucket.BLACK, ColorClassifier.classify(outlinedTile(SyntheticBoard.BLACK)))
    }

    // -------------------------------------------------------------- şablonlar

    @Test
    fun `ayni tas sablonda yuksek, farkli tas dusuk puan alir`() {
        val tileA = SyntheticBoard.tile(stroke = SyntheticBoard.RED)
        val tileAShifted = SyntheticBoard.tile(stroke = SyntheticBoard.RED, strokeTop = 55, strokeBottom = 75)
        val template = TemplateMatcher.makeTemplate(
            TemplateLabel.NumberTile(TileColor.RED, 5), tileA
        )

        val same = TemplateMatcher.correlation(
            TemplateMatcher.normalizeGray(tileA), template.normalized
        )
        val different = TemplateMatcher.correlation(
            TemplateMatcher.normalizeGray(tileAShifted), template.normalized
        )
        assertTrue("aynı taş puanı $same", same > 0.9f)
        assertTrue("farklı taş puanı $different < aynı - 0.1", different < same - 0.1f)
    }

    @Test
    fun `sablon eslesmesi esik altinda null doner`() {
        val tileA = SyntheticBoard.tile(stroke = SyntheticBoard.RED)
        val tileB = SyntheticBoard.tile(stroke = SyntheticBoard.RED, strokeTop = 55, strokeBottom = 75)
        val templates = listOf(
            TemplateMatcher.makeTemplate(TemplateLabel.NumberTile(TileColor.RED, 5), tileA)
        )
        assertNotNull(TemplateMatcher.bestMatch(tileA, templates, 0.82f))
        assertTrue(TemplateMatcher.bestMatch(tileB, templates, 0.82f) == null)
    }

    // ---------------------------------------------------------- sınıflandırma

    @Test
    fun `ocr ve renk analizinden tasi okur`() = runBlocking {
        // Kırmızı sayı "5": sahte OCR kutusu sayı bloğunun üstünde (×3 ölçek uzayı)
        val tile = SyntheticBoard.tile(stroke = SyntheticBoard.RED)
        val ocrText = OcrText("5", PixelRect(54, 66, 72, 54), 0.9f)
        val classifier = TileClassifier(FakeOcr(listOf(ocrText)), templates = emptyList())

        val reading = classifier.classify(tile)
        val numbered = reading as TileReading.Numbered
        assertEquals(TileColor.RED, numbered.color)
        assertEquals(5, numbered.number)
    }

    @Test
    fun `ocr okuyamazsa unknown doner`() = runBlocking {
        val tile = SyntheticBoard.tile(stroke = SyntheticBoard.RED)
        val classifier = TileClassifier(FakeOcr(emptyList()), templates = emptyList())
        val reading = classifier.classify(tile)
        assertTrue(reading is TileReading.Unknown)
    }

    @Test
    fun `ocr 1O okursa 10 olarak duzeltilir`() = runBlocking {
        val tile = SyntheticBoard.tile(stroke = SyntheticBoard.BLUE)
        val ocrText = OcrText("1O", PixelRect(54, 66, 72, 54), 0.9f)
        val classifier = TileClassifier(FakeOcr(listOf(ocrText)), templates = emptyList())
        val numbered = classifier.classify(tile) as TileReading.Numbered
        assertEquals(TileColor.BLUE, numbered.color)
        assertEquals(10, numbered.number)
    }

    @Test
    fun `kucuk sembol gercek rakamin onune gecmez`() = runBlocking {
        val tile = SyntheticBoard.tile(stroke = SyntheticBoard.RED)
        val texts = listOf(
            OcrText("1", PixelRect(12, 20, 8, 8), 0.9f),
            OcrText("5", PixelRect(30, 45, 40, 40), 0.9f),
        )
        val classifier = TileClassifier(FakeOcr(texts), templates = emptyList())
        val numbered = classifier.classify(tile) as TileReading.Numbered
        assertEquals(5, numbered.number)
    }

    @Test
    fun `sablon eslesmesi okey yuzunu tanir`() = runBlocking {
        val jokerTile = SyntheticBoard.tile(stroke = SyntheticBoard.BLACK, strokeTop = 10, strokeBottom = 90)
        val templates = listOf(
            TemplateMatcher.makeTemplate(TemplateLabel.JokerFace, jokerTile)
        )
        val classifier = TileClassifier(FakeOcr(emptyList()), templates = templates)
        val reading = classifier.classify(jokerTile)
        assertTrue("okunan: $reading", reading is TileReading.JokerFace)
    }

    @Test
    fun `renk uyusmayan sablon ocr yoluna dusmezse unknown degil dogru renk`() = runBlocking {
        // Şablon KIRMIZI 5 için ama taş MAVİ — şablon eşleşir (gri benzer), renk teyidi reddetmeli
        val redTile = SyntheticBoard.tile(stroke = SyntheticBoard.RED)
        val blueTile = SyntheticBoard.tile(stroke = SyntheticBoard.BLUE)
        val templates = listOf(
            TemplateMatcher.makeTemplate(TemplateLabel.NumberTile(TileColor.RED, 5), redTile)
        )
        val ocrText = OcrText("5", PixelRect(54, 66, 72, 54), 0.9f)
        val classifier = TileClassifier(FakeOcr(listOf(ocrText)), templates = templates)

        val reading = classifier.classify(blueTile)
        val numbered = reading as TileReading.Numbered
        assertEquals(TileColor.BLUE, numbered.color) // şablon RED dedi ama renk teyidi OCR'ı doğruladı → MAVİ 5
    }

    // ------------------------------------------------------------- el okuma

    @Test
    fun `el seridi bastan sona okunur`() = runBlocking {
        val strip = SyntheticBoard.strip(3)
        val cells = TileOcrAtlas.build(TileDetector().detect(strip).map(strip::crop)).cells
        val fake = object : OcrGateway {
            var calls = 0
            override suspend fun recognize(image: PixelImage): List<OcrText> {
                calls++
                return if (calls == 1) cells.take(2).map {
                    OcrText("7", PixelRect(it.x + 24, it.y + 30, 12, 12), 0.9f)
                } else listOf(OcrText("8", PixelRect(54, 66, 72, 54), 0.9f))
            }
        }
        val tiles = HandReader(fake).readHand(strip)

        assertEquals(listOf(7, 7, 8), tiles.map { (it.reading as TileReading.Numbered).number })
        assertTrue(tiles.all { (it.reading as TileReading.Numbered).color == TileColor.RED })
        assertEquals(2, fake.calls)
    }

    @Test
    fun `tam ekranda alt seritteki taslar bulunur`() {
        // 540×1200 tam ekran; el şeridi en altta — taşlar ekranın ~%5'i.
        // Eski tek-dev-bant yaklaşığı bu senaryoda 0 kutu bulurdu (eşik %22 asla tutmaz);
        // kayan bantlı bulucu yakalamalı.
        val w = 540
        val h = 1200
        val img = PixelImage.ofSize(w, h, SyntheticBoard.BG_COLOR)
        val tile = SyntheticBoard.tile(w = 40, h = 60)
        for (i in 0 until 7) {
            val x0 = 8 + i * 48
            for (y in 0 until 60) {
                for (x in 0 until 40) {
                    img.set(x0 + x, 1040 + y, tile[x, y])
                }
            }
        }
        val boxes = HandStripFinder.findTileBoxes(img)
        assertTrue("bulunan kutu: ${boxes.size}", boxes.size >= 6)
    }

    @Test
    fun `tam ekran bos alanda kutu bulunmaz`() {
        val img = PixelImage.ofSize(540, 1200, SyntheticBoard.BG_COLOR)
        val boxes = HandStripFinder.findTileBoxes(img)
        assertTrue("bulunan kutu: ${boxes.size}", boxes.size < 6)
    }

    @Test
    fun `el seridi tek ocr cagrisiyla okunur`() = runBlocking {
        val strip = SyntheticBoard.strip(3)
        val atlas = TileOcrAtlas.build(TileDetector().detect(strip).map(strip::crop))
        val responses = atlas.cells.map {
            OcrText("7", PixelRect(it.x + 24, it.y + 30, 12, 12), 0.9f)
        }
        val fake = FakeOcr(responses)
        val reader = HandReader(fake)

        val tiles = reader.readHand(strip)
        val moved = reader.readHand(SyntheticBoard.strip(3, gap = 12))

        assertEquals(3, tiles.size)
        assertTrue(tiles.all { (it.reading as? TileReading.Numbered)?.number == 7 })
        assertEquals(tiles.map { it.reading }, moved.map { it.reading })
        assertEquals(1, fake.calls)
        assertEquals(atlas.image.width, fake.lastWidth)
    }

    @Test
    fun keepsTileColorsWhenScreenCaptureIsDimmed() {
        val inks = listOf(
            SyntheticBoard.RED to ColorBucket.RED, SyntheticBoard.YELLOW to ColorBucket.YELLOW,
            SyntheticBoard.BLUE to ColorBucket.BLUE, SyntheticBoard.BLACK to ColorBucket.BLACK,
        )
        for ((ink, expected) in inks) {
            val tile = SyntheticBoard.tile(stroke = ink)
            for (i in tile.pixels.indices) {
                tile.pixels[i] = 0xFF000000.toInt() or ((tile.pixels[i] and 0x00FEFEFE) ushr 1)
            }
            assertEquals(expected, ColorClassifier.classify(tile))
        }
    }

    @Test
    fun rejectsImpossibleRackBeforeStartingGeneralOcr() = runBlocking {
        val fake = FakeOcr(emptyList())
        val tiles = HandReader(fake).readHand(SyntheticBoard.strip(24))
        assertEquals(24, tiles.size)
        assertTrue(tiles.all { it.reading is TileReading.Unknown })
        assertEquals(0, fake.calls)
    }

    @Test
    fun limitsNativeCallsWhenAllTilesAreUnreadable() = runBlocking {
        val fake = FakeOcr(emptyList())
        val tiles = HandReader(fake).readHand(SyntheticBoard.strip(22))
        assertEquals(22, tiles.size)
        assertTrue(tiles.all { it.reading is TileReading.Unknown })
        assertEquals(2, fake.calls)
    }

    @Test
    fun `tek tas bolgesi okunur`() = runBlocking {
        val ocrText = OcrText("12", PixelRect(54, 66, 72, 54), 0.9f)
        val reader = HandReader(FakeOcr(listOf(ocrText)))
        val region = SyntheticBoard.strip(1)

        val reading = reader.readSingleTile(region)
        val numbered = reading as TileReading.Numbered
        assertEquals(12, numbered.number)
    }
}
