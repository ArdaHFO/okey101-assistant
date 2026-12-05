package com.okey101.assistant.vision

import java.nio.ByteBuffer
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LiveFrameTest {
    @Test
    fun rgbaPlaneUsesItsPositionAndStrides() {
        // Starts at 2. There are two extra bytes per row and none after the last pixel.
        val source = ByteBuffer.allocate(20)
        source.position(2)
        source.put(byteArrayOf(
            127, 33, 6, -1, 21, 107, -37, -1, 44, 44,
            11, -53, 47, -1, 6, 8, 77, -1,
        ))
        source.position(2)
        val decoded = RgbaFrame.decode(2, 2, source, rowStride = 10, pixelStride = 4)
        assertArrayEquals(
            intArrayOf(0xFF7F2106.toInt(), 0xFF156BDB.toInt(), 0xFF0BCB2F.toInt(), 0xFF06084D.toInt()),
            decoded.pixels,
        )
        val rightColumn = RgbaFrame.decode(2, 2, source, 10, 4, PixelRect(1, -2, 3, 5))
        assertEquals(1, rightColumn.width)
        assertEquals(2, rightColumn.height)
        assertArrayEquals(intArrayOf(0xFF156BDB.toInt(), 0xFF06084D.toInt()), rightColumn.pixels)
        assertEquals(2, source.position())
    }

    @Test
    fun packedDirectPlaneReadsOnlyTheRequestedPixels() {
        val source = ByteBuffer.allocateDirect(40)
        source.position(4)
        source.put(byteArrayOf(
            1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 0, 0, 0, 0,
            13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24,
        ))
        source.limit(source.position())
        source.position(4)
        val decoded = RgbaFrame.decode(3, 2, source, 16, 4, PixelRect(1, 0, 2, 2))
        assertEquals(2, decoded.width)
        assertEquals(2, decoded.height)
        assertArrayEquals(intArrayOf(0x08050607, 0x0C090A0B, 0x14111213, 0x18151617), decoded.pixels)
        assertEquals(4, source.position())
    }

    @Test
    fun packedFingerprintIncludesEveryPixelAndIgnoresPaddingAndOtherColumns() {
        val source = ByteBuffer.allocateDirect(40)
        source.position(4)
        val digest = MessageDigest.getInstance("SHA-256")
        val region = PixelRect(1, 0, 2, 2)

        fun fingerprint() = requireNotNull(RgbaFrame.packedFingerprint(3, 2, source, 16, 4, region, digest))

        val original = fingerprint()
        source.put(7, 37)
        source.put(18, 83)
        assertArrayEquals(original, fingerprint())
        source.put(27, 21)
        assertFalse(original.contentEquals(fingerprint()))
        assertEquals(4, source.position())
    }

    @Test
    fun cueSupportsMatchMismatchAndAmbiguity() {
        val reference = TurnCue.sample(image(0xFF909090.toInt()))
        assertEquals(true, TurnCue.matches(reference, image(0xFF999999.toInt())))
        assertEquals(false, TurnCue.matches(reference, image(0xFF535353.toInt())))
        assertNull(TurnCue.matches(reference, image(0xFF7C7C7C.toInt())))
        assertNull(TurnCue.matches(emptyList(), image(0xFF909090.toInt())))
    }

    @Test
    fun clearCueRequiresBothCloseColorAndConsistentSamples() {
        val reference = TurnCue.sample(image(0xFF909090.toInt()))
        assertEquals(TurnCue.Match.CLEAR, TurnCue.assess(reference, image(0xFF949494.toInt())))
        assertEquals(TurnCue.Match.MATCH, TurnCue.assess(reference, image(0xFF999999.toInt())))
        val partlyObscured = image(0xFF909090.toInt()).apply { set(1, 1, 0xFF404040.toInt()) }
        assertEquals(TurnCue.Match.MATCH, TurnCue.assess(reference, partlyObscured))
    }

    private fun image(color: Int) = PixelImage(16, 16, IntArray(16 * 16) { color })
}
