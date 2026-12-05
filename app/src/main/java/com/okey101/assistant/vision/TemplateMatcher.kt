package com.okey101.assistant.vision

import com.okey101.assistant.engine.TileColor
import kotlin.math.sqrt

/**
 * Kalibrasyonda kullanıcı tarafından doğrulanmış taş kimliği.
 */
sealed class TemplateLabel {
    data class NumberTile(val color: TileColor, val number: Int) : TemplateLabel()
    object JokerFace : TemplateLabel()
    object FalseOkeyFace : TemplateLabel()
}

/**
 * Normalize edilmiş gri şablon: sabit boyuta ölçeklenmiş + kontrast normalize
 * (zero-mean, unit-L2) vektör. Karşılaştırma birim vektör nokta çarpımıdır.
 */
class TileTemplate(
    val label: TemplateLabel,
    val width: Int,
    val height: Int,
    val normalized: FloatArray,
)

object TemplateMatcher {
    const val TEMPLATE_W = 48
    const val TEMPLATE_H = 72

    /** Grayscale + boyut normalize + kontrast normalize. */
    fun normalizeGray(image: PixelImage, w: Int = TEMPLATE_W, h: Int = TEMPLATE_H): FloatArray {
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val sy = y * image.height / h
            for (x in 0 until w) {
                val sx = x * image.width / w
                out[y * w + x] = image.luminanceAt(sx, sy).toFloat()
            }
        }
        var mean = 0f
        for (v in out) mean += v
        mean /= out.size
        var norm = 0f
        for (i in out.indices) {
            val d = out[i] - mean
            out[i] = d
            norm += d * d
        }
        norm = sqrt(norm)
        if (norm > 1e-6f) {
            for (i in out.indices) out[i] /= norm
        }
        return out
    }

    fun makeTemplate(label: TemplateLabel, image: PixelImage): TileTemplate =
        TileTemplate(label, TEMPLATE_W, TEMPLATE_H, normalizeGray(image))

    /** Birim vektörlerin nokta çarpımı: aynı görüntü 1.0, bağımsız ~0. */
    fun correlation(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size) return -1f
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return dot
    }

    /** En iyi şablon eşleşmesi; minScore altındaysa null. */
    fun bestMatch(
        image: PixelImage,
        templates: List<TileTemplate>,
        minScore: Float,
    ): Pair<TileTemplate, Float>? {
        if (templates.isEmpty()) return null
        val v = normalizeGray(image)
        var best: TileTemplate? = null
        var bestScore = Float.NEGATIVE_INFINITY
        for (t in templates) {
            val s = correlation(v, t.normalized)
            if (s > bestScore) {
                bestScore = s
                best = t
            }
        }
        if (best == null || bestScore < minScore) return null
        return best to bestScore
    }
}
