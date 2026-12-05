package com.okey101.assistant.vision

import com.okey101.assistant.engine.GameState
import com.okey101.assistant.engine.OkeyEngine
import com.okey101.assistant.engine.Phase
import com.okey101.assistant.engine.RawTile
import com.okey101.assistant.engine.TileColor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TAM EKRAN uçtan uca test: 1080×2400 oyun ekranı (üst bar, rakip perleri,
 * çöp, gösterge + 22 taşlık el) → el şeridini bul → bölgeyi kırp → 22 taşı
 * tek OCR çağrısıyla oku → motor analizine ver.
 *
 * Gerçek oyun ekranındaki ölçekleri taklit eder: 22 taş tek satırda, 3 px
 * aralıkla (yapışık sayılabilecek kadar dar) ve ekranın en altında.
 */
class FullScreenScanTest {

    private companion object {
        const val SCREEN_W = 1080
        const val SCREEN_H = 2400
        const val TILE_W = 46
        const val TILE_H = 70
        const val TILE_GAP = 3
        const val HAND_X = 2
        const val HAND_Y = 2210
        const val HAND_COUNT = 22

        const val BG = 0xFF0D3B11.toInt()
        const val FACE = 0xFFF5E9C8.toInt()
        const val RED = 0xFFC62828.toInt()
        const val BLACK = 0xFF222222.toInt()
        const val BLUE = 0xFF1565C0.toInt()
        const val YELLOW = 0xFFF9A825.toInt()

        val STROKES = intArrayOf(RED, BLACK, BLUE, YELLOW)
        val ENGINE_COLORS = arrayOf(
            TileColor.RED, TileColor.BLACK, TileColor.BLUE, TileColor.YELLOW,
        )
    }

    private data class ExpectedTile(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val number: Int,
        val color: TileColor,
    )

    private fun expectedHand(): List<ExpectedTile> = (0 until HAND_COUNT).map { i ->
        ExpectedTile(
            x = HAND_X + i * (TILE_W + TILE_GAP),
            y = HAND_Y,
            w = TILE_W,
            h = TILE_H,
            number = (i % 13) + 1,
            color = ENGINE_COLORS[i % 4],
        )
    }

    /** Krem yüz + ortada renk bloğu (gerçek taş görünümü). */
    private fun drawTile(img: PixelImage, x: Int, y: Int, w: Int, h: Int, stroke: Int, face: Int = FACE) {
        for (yy in 0 until h) {
            for (xx in 0 until w) img.set(x + xx, y + yy, face)
        }
        val x0 = x + w * 30 / 100
        val x1 = x + w * 70 / 100
        val y0 = y + h * 25 / 100
        val y1 = y + h * 45 / 100
        for (yy in y0 until y1) {
            for (xx in x0 until x1) img.set(xx, yy, stroke)
        }
    }

    private fun buildFullScreen(): PixelImage {
        val img = PixelImage.ofSize(SCREEN_W, SCREEN_H, BG)

        // Üst uygulama barı (dikkat dağıtıcı parlak alan)
        for (y in 0 until 130) {
            for (x in 0 until SCREEN_W) img.set(x, y, 0xFF263238.toInt())
        }
        for (y in 40 until 90) {
            for (x in 40 until 320) img.set(x, y, 0xFFE0E0E0.toInt())
        }

        // Masadaki rakip perleri (dikkat dağıtıcı: 3 taş)
        for (i in 0 until 3) {
            drawTile(img, 300 + i * 64, 700, 58, 88, STROKES[i])
        }

        // Çöp yığını (tek üst taş)
        drawTile(img, 100, 1050, 58, 88, RED)

        // Gösterge (sağ üst)
        drawTile(img, 940, 180, 58, 88, BLUE)

        // Oyuncunun 22 taşlık eli — ekranın en altında, dar aralıklı
        for ((i, t) in expectedHand().withIndex()) {
            drawTile(img, t.x, t.y, t.w, t.h, STROKES[i % 4])
        }
        return img
    }

    private class FakeOcr(private val responses: List<OcrText>) : OcrGateway {
        var calls = 0
        override suspend fun recognize(image: PixelImage): List<OcrText> {
            calls++
            return responses
        }
    }

    private fun atlasResponses(hand: PixelImage): List<OcrText> {
        val atlas = TileOcrAtlas.build(TileDetector().detect(hand).map(hand::crop))
        return expectedHand().zip(atlas.cells) { tile, cell ->
            OcrText(tile.number.toString(), PixelRect(cell.x + cell.width / 2 - 6, cell.y + 24, 12, 12), 0.95f)
        }
    }

    // ------------------------------------------------------------------ tests

    @Test
    fun findsBothRowsOfADarkRackWithoutSelectingTheBrightStrip() {
        val screen = PixelImage.ofSize(1600, 720, 0xFF81A258.toInt())
        val firstY = 478
        val secondY = 573
        for (y in 418..447) for (x in 0 until screen.width) screen.set(x, y, FACE)
        for (i in 0..10) drawTile(screen, 260 + i * 58, firstY, 48, 74, FACE, BLACK)
        for (i in 0..9) drawTile(screen, 270 + i * 58, secondY, 48, 74, FACE, BLACK)

        val rack = HandStripFinder.findRack(screen)
        assertNotNull(rack)
        assertEquals(21, rack!!.boxes.size)
        assertEquals(mapOf(firstY to 11, secondY to 10), rack.boxes.groupingBy { it.y }.eachCount())
        assertTrue(rack.bounds.y in 448..firstY)
        assertTrue(rack.bounds.bottom >= secondY + 74)
    }

    @Test
    fun `tam ekran 1080p taramasinda 22 taslik el bulunur`() {
        val screen = buildFullScreen()

        val t0 = System.nanoTime()
        val boxes = HandStripFinder.findTileBoxes(screen)
        val ms = (System.nanoTime() - t0) / 1_000_000

        println("TAM EKRAN: ${boxes.size} kutu, ${ms} ms")
        assertEquals("tam ekranda bulunan kutu sayısı", HAND_COUNT, boxes.size)
        assertTrue(
            "tüm kutular el bölgesinde olmalı (y>2100): ${boxes.map { it.y }.distinct()}",
            boxes.all { it.y > 2100 },
        )
    }

    @Test
    fun `tam ekrandan bulunan bolge 22 tasi tek ocr cagrisiyla okur`() = runBlocking {
        val screen = buildFullScreen()
        val boxes = HandStripFinder.findTileBoxes(screen)
        assertEquals("önce el bulunmalı", HAND_COUNT, boxes.size)

        val left = boxes.minOf { it.x }
        val top = boxes.minOf { it.y }
        val right = boxes.maxOf { it.x + it.width }
        val bottom = boxes.maxOf { it.y + it.height }
        val pad = 8
        val hand = screen.crop(
            PixelRect(left - pad, top - pad, right - left + 2 * pad, bottom - top + 2 * pad)
        )

        val ocr = FakeOcr(atlasResponses(hand))
        val reader = HandReader(ocr)
        val tiles = reader.readHand(hand)

        println("OKUNAN: ${tiles.size} / ${expectedHand().size}")
        assertEquals("okunan taş sayısı", HAND_COUNT, tiles.size)
        assertEquals("tek toplu OCR çağrısı beklenir", 1, ocr.calls)

        tiles.forEachIndexed { i, labeled ->
            val reading = labeled.reading
            assertTrue("taş $i okunamadı: $reading", reading is TileReading.Numbered)
            reading as TileReading.Numbered
            assertEquals("taş $i sayı", expectedHand()[i].number, reading.number)
            assertEquals("taş $i renk", expectedHand()[i].color, reading.color)
        }
    }

    @Test
    fun `tam ekrandan okunan el motora gider ve atis onerisi uretir`() = runBlocking {
        val screen = buildFullScreen()
        val boxes = HandStripFinder.findTileBoxes(screen)
        assertEquals(HAND_COUNT, boxes.size)

        val left = boxes.minOf { it.x }
        val top = boxes.minOf { it.y }
        val right = boxes.maxOf { it.x + it.width }
        val bottom = boxes.maxOf { it.y + it.height }
        val pad = 8
        val hand = screen.crop(
            PixelRect(left - pad, top - pad, right - left + 2 * pad, bottom - top + 2 * pad)
        )

        val tiles = HandReader(FakeOcr(atlasResponses(hand))).readHand(hand)
        val handRaw = tiles.mapNotNull { it.reading.toRawTile() }
        assertEquals("motora giden taş", HAND_COUNT, handRaw.size)

        // Gösterge: M7 → okey M8 (elde yok)
        val analysis = OkeyEngine().analyze(
            GameState(
                hand = handRaw,
                indicator = RawTile.Concrete(TileColor.RED, 7),
                opened = false,
                handSizeHint = HAND_COUNT,
                phaseHint = Phase.PLAY,
            )
        )

        assertTrue("analiz başarısız: ${analysis.warning}", analysis.ok)
        assertEquals(Phase.PLAY, analysis.phase)
        assertEquals(HAND_COUNT, analysis.handTiles.size)
        assertNotNull("22 taşta AT önerisi gelmeli", analysis.discard)
        println("MOTOR: AT=${analysis.discard} · 101=${analysis.bestOpeningPoints} · per=${analysis.bestSets}")
    }
}
