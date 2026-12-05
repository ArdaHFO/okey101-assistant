package com.okey101.assistant.vision

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Reads an RGBA_8888 ImageReader plane, excluding row padding. */
object RgbaFrame {
    fun decode(
        width: Int,
        height: Int,
        source: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        region: PixelRect = PixelRect(0, 0, width, height),
    ): PixelImage {
        validatePlane(width, height, source, rowStride, pixelStride)
        val (left, top, cropWidth, cropHeight) = clippedRegion(width, height, region)
        val rgba = source.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val pixels = IntArray(cropWidth * cropHeight)
        if (pixels.isEmpty()) return PixelImage(cropWidth, cropHeight, pixels)

        if (pixelStride == Int.SIZE_BYTES && rowStride % Int.SIZE_BYTES == 0) {
            val words = rgba.asIntBuffer()
            val rowWords = rowStride / Int.SIZE_BYTES
            for (y in 0 until cropHeight) {
                words.position((top + y) * rowWords + left)
                words.get(pixels, y * cropWidth, cropWidth)
            }
        } else {
            val base = rgba.position()
            for (y in 0 until cropHeight) {
                var offset = base + (top + y) * rowStride + left * pixelStride
                val row = y * cropWidth
                for (x in 0 until cropWidth) {
                    pixels[row + x] = rgba.getInt(offset)
                    offset += pixelStride
                }
            }
        }
        for (i in pixels.indices) {
            val packed = pixels[i]
            val red = (packed and 0xff) shl 16
            val blue = (packed ushr 16) and 0xff
            pixels[i] = (packed and 0xff00ff00.toInt()) or red or blue
        }
        return PixelImage(cropWidth, cropHeight, pixels)
    }

    /**
     * Fingerprint every captured pixel in the crop while excluding row padding.
     * Non-packed planes can still use exact equality on the decoded pixels.
     */
    internal fun packedFingerprint(
        width: Int,
        height: Int,
        source: ByteBuffer,
        rowStride: Int,
        pixelStride: Int,
        region: PixelRect,
        digest: MessageDigest,
    ): ByteArray? {
        if (pixelStride != Int.SIZE_BYTES || !source.isDirect) return null
        validatePlane(width, height, source, rowStride, pixelStride)
        val (left, top, cropWidth, cropHeight) = clippedRegion(width, height, region)
        digest.reset()
        if (cropWidth > 0) {
            val row = source.duplicate()
            val base = row.position()
            for (y in top until top + cropHeight) {
                val offset = base + y * rowStride + left * pixelStride
                row.limit(offset + cropWidth * pixelStride)
                row.position(offset)
                digest.update(row)
            }
        }
        return digest.digest()
    }

    private fun validatePlane(width: Int, height: Int, source: ByteBuffer, rowStride: Int, pixelStride: Int) {
        require(width > 0 && height > 0 && pixelStride >= 4)
        val rowBytes = (width - 1L) * pixelStride + 4
        require(rowBytes <= rowStride && (height - 1L) * rowStride + rowBytes <= source.remaining())
    }

    private fun clippedRegion(width: Int, height: Int, region: PixelRect): PixelRect {
        val left = region.x.coerceIn(0, width)
        val top = region.y.coerceIn(0, height)
        return PixelRect(
            left, top, region.right.coerceIn(left, width) - left, region.bottom.coerceIn(top, height) - top,
        )
    }
}
