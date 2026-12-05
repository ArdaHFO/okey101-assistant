package com.okey101.assistant.vision

import kotlin.math.abs

/** A compact, local reference to a stable part of the player's turn indicator. */
object TurnCue {
    private const val GRID = 8
    internal enum class Match(val active: Boolean?) {
        CLEAR(true), MATCH(true), AWAY(false), AMBIGUOUS(null),
    }

    fun sample(image: PixelImage): List<Int> {
        if (image.width < GRID || image.height < GRID) return emptyList()
        return List(GRID * GRID) { i ->
            val x = ((i % GRID) * 2 + 1) * image.width / (GRID * 2)
            val y = ((i / GRID) * 2 + 1) * image.height / (GRID * 2)
            image[x, y] and 0xFFFFFF
        }
    }

    /** null means the change is ambiguous or there is no reference. */
    fun matches(reference: List<Int>, image: PixelImage): Boolean? = assess(reference, image).active

    internal fun assess(reference: List<Int>, image: PixelImage): Match {
        if (reference.size != GRID * GRID) return Match.AMBIGUOUS
        val current = sample(image)
        if (current.size != reference.size) return Match.AMBIGUOUS
        var distance = 0
        var worstChannel = 0
        for (i in reference.indices) {
            val a = reference[i]
            val b = current[i]
            val red = abs((a shr 16) - (b shr 16))
            val green = abs(((a shr 8) and 255) - ((b shr 8) and 255))
            val blue = abs((a and 255) - (b and 255))
            distance += red + green + blue
            worstChannel = maxOf(worstChannel, maxOf(red, green, blue))
        }
        return when {
            distance <= reference.size * 3 * 6 && worstChannel <= 16 -> Match.CLEAR
            distance <= reference.size * 3 * 13 -> Match.MATCH
            distance >= reference.size * 3 * 27 -> Match.AWAY
            else -> Match.AMBIGUOUS
        }
    }
}
