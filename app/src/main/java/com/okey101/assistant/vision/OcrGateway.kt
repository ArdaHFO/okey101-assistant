package com.okey101.assistant.vision

import com.okey101.assistant.engine.RawTile
import com.okey101.assistant.engine.TileColor

/**
 * OCR arayüzü — ML Kit uygulaması AndroidVision.kt içinde;
 * JVM testlerinde sahte (fake) uygulama kullanılır.
 */
interface OcrGateway {
    suspend fun recognize(image: PixelImage): List<OcrText>
}

data class OcrText(val text: String, val box: PixelRect, val confidence: Float)

/** Tek taş okuması. */
sealed class TileReading {
    data class Numbered(val color: TileColor, val number: Int, val confidence: Float) : TileReading()
    data class JokerFace(val confidence: Float) : TileReading()
    data class FalseOkeyFace(val confidence: Float) : TileReading()
    data class Unknown(val reason: String) : TileReading()

    fun toRawTile(): RawTile? = when (this) {
        is Numbered -> RawTile.Concrete(color, number)
        is JokerFace -> RawTile.OkeyFace
        is FalseOkeyFace -> RawTile.FalseOkeyFace
        is Unknown -> null
    }
}
