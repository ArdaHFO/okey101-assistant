package com.okey101.assistant.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/** Small numeric templates rendered once from standard fonts on this device. */
internal object AndroidTileNumbers {
    private const val CELL_WIDTH = 84
    private const val CELL_HEIGHT = 78
    private const val COLUMNS = 4

    private val reader by lazy {
        val fonts = listOf(
            "sans-serif" to Typeface.NORMAL,
            "sans-serif" to Typeface.BOLD,
            "sans-serif-condensed" to Typeface.NORMAL,
            "sans-serif-condensed" to Typeface.BOLD,
            "sans-serif-medium" to Typeface.NORMAL,
            "serif" to Typeface.BOLD,
            "monospace" to Typeface.BOLD,
        )
        val samples = fonts.flatMap { (family, style) -> render(Typeface.create(family, style)) }
        TileNumberReader(samples)
    }

    fun warm() {
        reader
    }

    fun read(image: PixelImage): Int? = reader.read(image)

    private fun render(typeface: Typeface): List<Pair<Int, PixelImage>> {
        val sheet = Bitmap.createBitmap(COLUMNS * CELL_WIDTH, CELL_HEIGHT * 4, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(sheet)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.typeface = typeface
                color = Color.BLACK
                textSize = 53f
                textAlign = Paint.Align.CENTER
            }
            val metrics = paint.fontMetrics
            for (index in 0 until 13) {
                val x = index % COLUMNS * CELL_WIDTH + CELL_WIDTH / 2f
                val y = index / COLUMNS * CELL_HEIGHT + CELL_HEIGHT / 2f - (metrics.ascent + metrics.descent) / 2f
                canvas.drawText((index + 1).toString(), x, y, paint)
            }
            val image = sheet.toPixelImage()
            List(13) { index ->
                val region = PixelRect(index % COLUMNS * CELL_WIDTH, index / COLUMNS * CELL_HEIGHT, CELL_WIDTH, CELL_HEIGHT)
                index + 1 to image.crop(region)
            }
        } finally {
            sheet.recycle()
        }
    }
}