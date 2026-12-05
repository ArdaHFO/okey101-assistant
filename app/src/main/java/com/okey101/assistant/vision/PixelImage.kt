package com.okey101.assistant.vision

/** Dikdörtgen bölge (piksel koordinatları). */
data class PixelRect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val right: Int get() = x + width
    val bottom: Int get() = y + height
}

/**
 * Saf piksel görüntüsü (ARGB IntArray) — Android'e bağımsız, JVM'de test edilir.
 * Bitmap dönüşümleri AndroidVision.kt içinde ince bir katman olarak durur.
 */
class PixelImage(val width: Int, val height: Int, val pixels: IntArray) {

    init {
        require(pixels.size == width * height) { "Piksel dizisi boyutu uyumsuz: ${pixels.size} != ${width * height}" }
    }

    operator fun get(x: Int, y: Int): Int = pixels[y * width + x]

    fun set(x: Int, y: Int, value: Int) {
        pixels[y * width + x] = value
    }

    /** Güvenli kırpma: sınır dışı koordinatlar kenara sıkıştırılır. */
    fun crop(rect: PixelRect): PixelImage {
        val x0 = rect.x.coerceIn(0, width)
        val y0 = rect.y.coerceIn(0, height)
        val x1 = rect.right.coerceIn(0, width)
        val y1 = rect.bottom.coerceIn(0, height)
        val w = (x1 - x0).coerceAtLeast(0)
        val h = (y1 - y0).coerceAtLeast(0)
        val out = IntArray(w * h)
        for (row in 0 until h) {
            if (w > 0) {
                System.arraycopy(pixels, (y0 + row) * width + x0, out, row * w, w)
            }
        }
        return PixelImage(w, h, out)
    }

    /** Kenarlardan yüzde olarak içeri girmiş merkez bölge (kenarlık/gölge atar). */
    fun cropCenter(innerRatio: Double): PixelImage {
        require(innerRatio in 0.1..1.0)
        val dw = (width * (1 - innerRatio) / 2).toInt()
        val dh = (height * (1 - innerRatio) / 2).toInt()
        return crop(PixelRect(dw, dh, width - 2 * dw, height - 2 * dh))
    }

    fun luminanceAt(x: Int, y: Int): Int {
        val p = get(x, y)
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    /** HSV: h ∈ [0,360), s ∈ [0,1], v ∈ [0,1]. */
    fun hsvAt(x: Int, y: Int, out: FloatArray) {
        val p = get(x, y)
        val r = ((p shr 16) and 0xFF) / 255f
        val g = ((p shr 8) and 0xFF) / 255f
        val b = (p and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val h = when {
            d == 0f -> 0f
            max == r -> 60f * (((g - b) / d) % 6f)
            max == g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }
        val hue = if (h < 0f) h + 360f else h
        val s = if (max == 0f) 0f else d / max
        out[0] = hue
        out[1] = s
        out[2] = max
    }

    /** Genişliği maxWidth'a düşür (en yakın komşu); zaten küçükse kopya döndür. */
    fun scaledTo(maxWidth: Int): PixelImage {
        if (width <= maxWidth) return this
        val targetW = maxWidth
        val targetH = (height * (targetW.toDouble() / width)).toInt().coerceAtLeast(1)
        val out = IntArray(targetW * targetH)
        for (y in 0 until targetH) {
            val sy = y * height / targetH
            val rowBase = sy * width
            for (x in 0 until targetW) {
                out[y * targetW + x] = pixels[rowBase + x * width / targetW]
            }
        }
        return PixelImage(targetW, targetH, out)
    }

    /** En yakın komşuyla büyüt (OCR/AI için küçük taşları netleştirir). */
    fun scaledUp(factor: Int): PixelImage {
        if (factor <= 1) return this
        val targetW = width * factor
        val targetH = height * factor
        val out = IntArray(targetW * targetH)
        for (y in 0 until targetH) {
            val srcRow = (y / factor) * width
            val outRow = y * targetW
            for (x in 0 until targetW) {
                out[outRow + x] = pixels[srcRow + x / factor]
            }
        }
        return PixelImage(targetW, targetH, out)
    }

    companion object {
        /** Test ve varsayılan dolgu için görüntü üretir. */
        fun ofSize(width: Int, height: Int, fill: Int = 0xFF0D3B11.toInt()): PixelImage =
            PixelImage(width, height, IntArray(width * height) { fill })

        fun fromArgb(width: Int, height: Int, pixels: IntArray): PixelImage =
            PixelImage(width, height, pixels)
    }
}

/** Parlaklık histogramı. */
fun PixelImage.luminanceHistogram(): IntArray {
    val hist = IntArray(256)
    for (p in pixels) {
        val lum = (((p shr 16) and 0xFF) * 299 + ((p shr 8) and 0xFF) * 587 + (p and 0xFF) * 114) / 1000
        hist[lum]++
    }
    return hist
}

/** Otsu eşiği: histogramdan optimal parlaklık ayrımı. */
fun otsuThreshold(hist: IntArray, total: Int): Int {
    if (total <= 0) return 128
    var sum = 0.0
    for (i in hist.indices) sum += i.toDouble() * hist[i]
    var sumB = 0.0
    var wB = 0L
    var maxVar = -1.0
    var threshold = 128
    for (i in hist.indices) {
        wB += hist[i]
        if (wB == 0L) continue
        val wF = total - wB
        if (wF <= 0) break
        sumB += i.toDouble() * hist[i]
        val mB = sumB / wB
        val mF = (sum - sumB) / wF
        val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
        if (between > maxVar) {
            maxVar = between
            threshold = i
        }
    }
    return threshold
}
