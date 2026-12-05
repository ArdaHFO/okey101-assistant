package com.okey101.assistant.vision

import kotlinx.coroutines.CancellationException
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Reads the rack, indicator and top discard from their calibrated regions. */
class HandReader(
    private val ocr: OcrGateway,
    templates: List<TileTemplate> = emptyList(),
    private val detector: TileDetector = TileDetector(),
    localNumber: ((PixelImage) -> Int?)? = null,
) {
    private val classifier = TileClassifier(ocr, templates, localNumber = localNumber)

    data class LabeledTile(val rect: PixelRect, val reading: TileReading)

    private data class TileKey(val width: Int, val height: Int, val fingerprint: String)
    private val knownTiles = LinkedHashMap<TileKey, TileReading>(128, 0.75f, true)
    private val digest = MessageDigest.getInstance("SHA-256")
    private var tileBytes = ByteBuffer.allocateDirect(0)

    /**
     * Reuse exact tile crops, then read the remaining tiles as a grid. If OCR misses any,
     * one small retry reads only those tiles. The work is bounded even when a whole row is unreadable.
     */
    suspend fun readHand(region: PixelImage, allowGeneralOcr: Boolean = true): List<LabeledTile> {
        val boxes = detector.detect(region)
        if (boxes.size > 22) return boxes.map { LabeledTile(it, TileReading.Unknown("ıstaka tekrar okunuyor")) }
        val crops = boxes.map(region::crop)
        val keys = crops.map(::tileKey)
        val readings = crops.mapIndexed { index, crop ->
            knownTiles[keys[index]] ?: classifier.readTemplate(crop) ?: classifier.readLocal(crop)
        }.toMutableList()

        if (allowGeneralOcr) {
            readMissing(crops, readings, retry = false)
            if (readings.size > 1) readMissing(crops, readings, retry = true)
        }

        for (i in readings.indices) {
            val reading = readings[i] ?: continue
            knownTiles[keys[i]] = reading
            if (knownTiles.size > 128) knownTiles.remove(knownTiles.keys.first())
        }

        return boxes.mapIndexed { i, box ->
            LabeledTile(box, readings[i] ?: TileReading.Unknown("sayı veya renk okunamadı"))
        }
    }

    private fun tileKey(crop: PixelImage): TileKey {
        val byteCount = crop.pixels.size * Int.SIZE_BYTES
        if (tileBytes.capacity() < byteCount) tileBytes = ByteBuffer.allocateDirect(byteCount)
        tileBytes.clear()
        tileBytes.limit(byteCount)
        tileBytes.asIntBuffer().put(crop.pixels)
        digest.update(tileBytes)
        return TileKey(crop.width, crop.height, digest.digest().toString(Charsets.ISO_8859_1))
    }

    private suspend fun readMissing(
        crops: List<PixelImage>,
        readings: MutableList<TileReading?>,
        retry: Boolean,
    ) {
        val missing = readings.indices.filter { readings[it] == null }
        if (missing.isEmpty()) return
        try {
            if (missing.size == 1) {
                val index = missing.single()
                readings[index] = classifier.readNumber(crops[index]).takeUnless { it is TileReading.Unknown }
                return
            }

            val atlas = TileOcrAtlas.build(missing.map { crops[it] }, retry)
            val hits = Array(missing.size) { mutableListOf<OcrText>() }
            for (text in ocr.recognize(atlas.image)) {
                atlas.slot(text.box)?.let { hits[it].add(text) }
            }
            for ((slot, index) in missing.withIndex()) {
                val number = tileNumber(hits[slot]) ?: continue
                val color = ColorClassifier.toEngineColor(ColorClassifier.classify(crops[index])) ?: continue
                readings[index] = TileReading.Numbered(color, number, 0.6f)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A recognizer failure leaves these tiles eligible for the next frame.
        }
    }

    suspend fun readSingleTile(region: PixelImage, allowGeneralOcr: Boolean = true): TileReading {
        val box = detector.detect(region).maxByOrNull { it.width * it.height }
        val crop = box?.let(region::crop) ?: region
        return classifier.readTemplate(crop) ?: classifier.readLocal(crop)
            ?: if (allowGeneralOcr) classifier.readNumber(crop) else TileReading.Unknown("taş doğrulanıyor")
    }

    fun confidenceOf(tiles: List<LabeledTile>): Float {
        if (tiles.isEmpty()) return 0f
        return tiles.map {
            when (val reading = it.reading) {
                is TileReading.Numbered -> reading.confidence
                is TileReading.JokerFace -> reading.confidence
                is TileReading.FalseOkeyFace -> reading.confidence
                is TileReading.Unknown -> 0f
            }
        }.average().toFloat()
    }
}
