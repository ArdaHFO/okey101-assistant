package com.okey101.assistant.overlay

import com.okey101.assistant.vision.PixelRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class OverlayPlacementTest {
    @Test
    fun panelLeavesBothRowsOfAnnotationsAndReadingRegionsVisible() {
        val screen = PixelRect(0, 0, 2400, 1080)
        val regions = listOf(
            PixelRect(300, 688, 954, 276),
            PixelRect(270, 525, 48, 48),
            PixelRect(1620, 411, 100, 140),
            PixelRect(1920, 190, 100, 140),
            PixelRect(310, 610, 950, 73),
            PixelRect(310, 969, 950, 75),
        )
        val fit = requireNotNull(OverlayPlacement.fit(screen, regions, 798, 625, 346, 0, 455))
        assertEquals(798, fit.width)
        assertFalse(regions.any { fit.overlaps(it) })
    }

    @Test
    fun panelShrinksToTheAvailableSpaceAroundTheRack() {
        val screen = PixelRect(0, 0, 1000, 600)
        val reserved = listOf(PixelRect(0, 0, 1000, 180), PixelRect(0, 405, 1000, 195))
        assertEquals(PixelRect(200, 180, 400, 225),
            OverlayPlacement.fit(screen, reserved, 400, 400, 140, 200, 300))
        assertNull(OverlayPlacement.fit(screen, reserved, 400, 400, 230, 200, 300))
    }

    private fun PixelRect.overlaps(other: PixelRect): Boolean =
        x < other.right && other.x < right && y < other.bottom && other.y < bottom
}
