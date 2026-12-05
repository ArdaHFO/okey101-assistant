package com.okey101.assistant.vision

/** Classifies a single tile using calibration templates and OCR. */
class TileClassifier(
    private val ocr: OcrGateway,
    private val templates: List<TileTemplate> = emptyList(),
    private val minTemplateScore: Float = 0.82f,
    private val localNumber: ((PixelImage) -> Int?)? = null,
) {
    suspend fun classify(crop: PixelImage): TileReading =
        readTemplate(crop) ?: readLocal(crop) ?: readNumber(crop)

    internal fun readLocal(crop: PixelImage): TileReading.Numbered? {
        val number = localNumber?.invoke(crop) ?: return null
        val color = ColorClassifier.toEngineColor(ColorClassifier.classify(crop)) ?: return null
        return TileReading.Numbered(color, number, 0.8f)
    }

    internal fun readTemplate(crop: PixelImage): TileReading? {
        val (template, score) = TemplateMatcher.bestMatch(crop, templates, minTemplateScore) ?: return null
        return when (val label = template.label) {
            is TemplateLabel.NumberTile -> {
                val bucket = ColorClassifier.toEngineColor(ColorClassifier.classify(crop))
                when {
                    bucket == null -> TileReading.Numbered(label.color, label.number, score * 0.8f)
                    bucket == label.color -> TileReading.Numbered(label.color, label.number, score)
                    else -> null
                }
            }
            TemplateLabel.JokerFace -> TileReading.JokerFace(score)
            TemplateLabel.FalseOkeyFace -> TileReading.FalseOkeyFace(score)
        }
    }

    internal suspend fun readNumber(crop: PixelImage): TileReading {
        val texts = ocr.recognize(crop.scaledUp(OCR_SCALE))
        val number = tileNumber(texts) ?: return TileReading.Unknown("sayı okunamadı")
        val bucket = ColorClassifier.classify(crop)
        val color = ColorClassifier.toEngineColor(bucket) ?: return TileReading.Unknown("renk belirsiz: $bucket")
        val confidence = (texts.map { it.confidence }.average().toFloat() * 0.9f).coerceIn(0f, 1f)
        return TileReading.Numbered(color, number, confidence)
    }

    companion object {
        const val OCR_SCALE = 4
    }
}

/** A small decorative glyph should not replace a larger number on the tile. */
internal fun tileNumber(texts: List<OcrText>): Int? {
    val candidates = texts.mapNotNull { text ->
        val digits = text.text.replace('O', '0').replace('o', '0').replace('I', '1')
            .replace('l', '1').replace('|', '1').filter(Char::isDigit)
        val number = digits.toIntOrNull()?.takeIf { it in 1..13 } ?: return@mapNotNull null
        number to (text.box.width.toLong() * text.box.height)
    }
    return candidates.maxWithOrNull(compareBy<Pair<Int, Long>> { it.second }.thenByDescending { it.first })?.first
}