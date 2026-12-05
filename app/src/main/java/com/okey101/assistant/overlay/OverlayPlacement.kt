package com.okey101.assistant.overlay

import com.okey101.assistant.vision.PixelRect
import kotlin.math.abs

/** Finds a scrollable window beside the game regions and the tile annotations. */
internal object OverlayPlacement {
    fun fit(
        screen: PixelRect,
        reserved: List<PixelRect>,
        width: Int,
        preferredHeight: Int,
        minimumHeight: Int,
        anchorX: Int,
        anchorY: Int,
    ): PixelRect? {
        if (width !in 1..screen.width || minimumHeight !in 1..preferredHeight ||
            minimumHeight > screen.height
        ) return null

        val maxX = screen.right - width
        val xPositions = buildSet {
            add(anchorX.coerceIn(screen.x, maxX))
            add(screen.x)
            add(maxX)
            for (area in reserved) {
                add(area.right.coerceIn(screen.x, maxX))
                add((area.x - width).coerceIn(screen.x, maxX))
            }
        }
        var best: PixelRect? = null
        var distance = Long.MAX_VALUE
        for (x in xPositions) {
            val blockers = reserved.filter { x < it.right && it.x < x + width }.sortedBy { it.y }
            var top = screen.y
            fun consider(bottom: Int) {
                val height = minOf(preferredHeight, bottom - top)
                if (height < minimumHeight) return
                val y = anchorY.coerceIn(top, bottom - height)
                val offset = abs(x.toLong() - anchorX) + abs(y.toLong() - anchorY)
                val bestHeight = best?.height ?: 0
                if (height > bestHeight || (height == bestHeight && offset < distance)) {
                    best = PixelRect(x, y, width, height)
                    distance = offset
                }
            }
            for (area in blockers) {
                if (area.bottom <= top || area.y >= screen.bottom) continue
                consider(area.y.coerceAtLeast(top))
                top = maxOf(top, area.bottom.coerceAtMost(screen.bottom))
            }
            consider(screen.bottom)
        }
        return best
    }
}
