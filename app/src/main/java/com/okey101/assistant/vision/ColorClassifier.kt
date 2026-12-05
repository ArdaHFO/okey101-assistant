package com.okey101.assistant.vision

import com.okey101.assistant.engine.TileColor

/** Taş rengi sınıfları. */
enum class ColorBucket { RED, BLACK, BLUE, YELLOW, UNKNOWN }

/**
 * Taş üzerindeki sayının rengini stroke piksellerinden sınıflandırır.
 *
 * Yüz (krem) parlak-düşük doygunluktur; stroke (sayı) koyu VEYA doygun renklidir.
 * Siyah sayılar: doygunluğu düşük + parlaklığı düşük pikseller.
 */
object ColorClassifier {

    fun classify(image: PixelImage): ColorBucket {
        val hsv = FloatArray(3)
        var red = 0
        var yellow = 0
        var blue = 0
        var dark = 0

        // Küçük görüntülerde her pikseli örnekle; büyüklerde step=2
        val step = if (image.width * image.height < 2000) 1 else 2
        val face = faceBrightness(image)
        val darkFace = face < 0.36f
        val darkInkLimit = minOf(0.6f, face * 0.75f)
        var previousRgb = -1
        var vote = ColorBucket.UNKNOWN
        for (y in 0 until image.height step step) {
            for (x in 0 until image.width step step) {
                val rgb = image[x, y] and 0xFFFFFF
                if (rgb != previousRgb) {
                    previousRgb = rgb
                    image.hsvAt(x, y, hsv)
                    val h = hsv[0]
                    val s = hsv[1]
                    val v = hsv[2]
                    val isStroke = if (darkFace) v >= face + 0.15f || (s >= 0.45f && v >= face + 0.05f)
                        else v < darkInkLimit || s >= 0.45f
                    vote = when {
                        (!darkFace && v > 0.9f && s < 0.3f) || !isStroke -> ColorBucket.UNKNOWN
                        s < 0.35f || v < 0.12f -> ColorBucket.BLACK
                        h < 20f || h >= 340f -> ColorBucket.RED
                        h in 30f..75f -> ColorBucket.YELLOW
                        h in 190f..255f -> ColorBucket.BLUE
                        else -> ColorBucket.BLACK
                    }
                }
                when (vote) {
                    ColorBucket.RED -> red++
                    ColorBucket.YELLOW -> yellow++
                    ColorBucket.BLUE -> blue++
                    ColorBucket.BLACK -> dark++
                    ColorBucket.UNKNOWN -> Unit
                }
            }
        }

        val total = red + yellow + blue + dark
        if (total < 3) return ColorBucket.UNKNOWN

        // Siyah taşlarda sayı etrafında koyu gölge/outline çok olur; eski %50 kuralı
        // kırmızı/sarı taşları siyaha düşürüyordu. Renkli piksellerin PAYI %25'i
        // geçiyorsa ve renkler içinde baskın olan varsa o rengi seç.
        val colored = red + yellow + blue
        val maxColored = maxOf(red, yellow, blue)
        return when {
            colored > 0 && colored * 4 >= total && maxColored * 2 >= colored -> when (maxColored) {
                red -> ColorBucket.RED
                yellow -> ColorBucket.YELLOW
                else -> ColorBucket.BLUE
            }
            else -> ColorBucket.BLACK
        }
    }

    /** The upper brightness quartile estimates the face even when Android dims the capture. */
    private fun faceBrightness(image: PixelImage): Float {
        val histogram = IntArray(32)
        var samples = 0
        for (y in 0 until image.height step 4) {
            for (x in 0 until image.width step 4) {
                val pixel = image[x, y]
                val value = maxOf((pixel ushr 16) and 255, (pixel ushr 8) and 255, pixel and 255)
                histogram[value ushr 3]++
                samples++
            }
        }
        var accumulated = 0
        for (bucket in histogram.indices.reversed()) {
            accumulated += histogram[bucket]
            if (accumulated > samples / 4) return (bucket * 8 + 4) / 255f
        }
        return 0f
    }

    fun toEngineColor(bucket: ColorBucket): TileColor? = when (bucket) {
        ColorBucket.RED -> TileColor.RED
        ColorBucket.BLACK -> TileColor.BLACK
        ColorBucket.BLUE -> TileColor.BLUE
        ColorBucket.YELLOW -> TileColor.YELLOW
        ColorBucket.UNKNOWN -> null
    }
}
