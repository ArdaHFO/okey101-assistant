package com.okey101.assistant.vision

import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import android.graphics.Bitmap
import java.util.concurrent.Executor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Bitmap → PixelImage (satır kopyalamalı, güvenli). */
fun Bitmap.toPixelImage(): PixelImage {
    val w = width
    val h = height
    val pixels = IntArray(w * h)
    getPixels(pixels, 0, w, 0, 0, w, h)
    return PixelImage(w, h, pixels)
}

/** PixelImage → Bitmap. */
fun PixelImage.toBitmap(config: Bitmap.Config = Bitmap.Config.ARGB_8888): Bitmap {
    val bmp = Bitmap.createBitmap(width, height, config)
    bmp.setPixels(pixels, 0, width, 0, 0, width, height)
    return bmp
}

/** ML Kit (bundled, çevrimdışı) Latin OCR uygulaması. */
class MlKitOcrGateway : OcrGateway {

    private val lock = Any()
    private var recognizer: TextRecognizer? = null
    private var closed = false

    override suspend fun recognize(image: PixelImage): List<OcrText> {
        val bitmap = image.toBitmap()
        val task = try {
            val input = InputImage.fromBitmap(bitmap, 0)
            synchronized(lock) {
                check(!closed) { "OCR gateway is closed" }
                val client = recognizer ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                    .also { recognizer = it }
                client.process(input)
            }
        } catch (e: Exception) {
            bitmap.recycle()
            throw e
        }
        val text: Text = suspendCancellableCoroutine { continuation ->
            task.addOnCompleteListener(callbackExecutor) { completed ->
                // The native recognizer can still use the bitmap even if its caller was cancelled.
                bitmap.recycle()
                when {
                    completed.isCanceled -> continuation.cancel()
                    completed.isSuccessful -> continuation.resume(completed.result)
                    else -> continuation.resumeWithException(
                        completed.exception ?: IllegalStateException("OCR failed")
                    )
                }
            }
        }
        return buildList {
            for (block in text.textBlocks) {
                for (line in block.lines) {
                    for (element in line.elements) {
                        val box = element.boundingBox ?: continue
                        val value = element.text.trim()
                        if (value.isNotEmpty()) {
                            add(OcrText(value, PixelRect(box.left, box.top, box.width(), box.height()), 0.6f))
                        }
                    }
                }
            }
        }
    }

    fun close() {
        val client = synchronized(lock) {
            closed = true
            recognizer.also { recognizer = null }
        }
        client?.close()
    }

    private companion object {
        val callbackExecutor = Executor { it.run() }
    }
}
