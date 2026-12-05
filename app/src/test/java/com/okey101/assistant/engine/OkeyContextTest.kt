package com.okey101.assistant.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gösterge → okey çözümleme ve sahte okey normalizasyonu testleri. */
class OkeyContextTest {

    private fun concrete(spec: String): Tile.Concrete =
        Tile.concrete(colorOf(spec[0]), spec.substring(1).toInt())

    private fun colorOf(ch: Char): TileColor = TileColor.values().first { it.letter == ch.toString() }

    @Test
    fun `okey gostergenin bir fazlasi ayni renktir`() {
        assertEquals(concrete("K6"), OkeyContext.fromIndicator(concrete("K5")).okeyTile)
        assertEquals(concrete("S1"), OkeyContext.fromIndicator(concrete("S13")).okeyTile)
        assertEquals(concrete("M9"), OkeyContext.fromIndicator(concrete("M8")).okeyTile)
    }

    @Test
    fun `gosterge tasi gozukmelidir`() {
        val ctx = OkeyContext.fromIndicator(concrete("K5"))
        assertEquals(concrete("K5"), ctx.indicator)
    }

    @Test
    fun `gercek okey tasi joker olur`() {
        val ctx = OkeyContext.fromIndicator(concrete("K5")) // okey = K6
        assertEquals(Tile.Joker, ctx.normalize(RawTile.Concrete(TileColor.RED, 6)))
        assertEquals(Tile.Joker, ctx.normalize(RawTile.OkeyFace))
    }

    @Test
    fun `sahte okey somut okey tasina donusur`() {
        val ctx = OkeyContext.fromIndicator(concrete("K5")) // okey = K6
        assertEquals(concrete("K6"), ctx.normalize(RawTile.FalseOkeyFace))
    }

    @Test
    fun `normal tas degismeden kalir`() {
        val ctx = OkeyContext.fromIndicator(concrete("K5"))
        assertEquals(concrete("K3"), ctx.normalize(RawTile.Concrete(TileColor.RED, 3)))
        assertEquals(concrete("M13"), ctx.normalize(RawTile.Concrete(TileColor.BLUE, 13)))
    }

    @Test
    fun `normalizeAll elin tamamini donusturur`() {
        val ctx = OkeyContext.fromIndicator(concrete("M8")) // okey = M9
        val tiles = ctx.normalizeAll(
            listOf(
                RawTile.Concrete(TileColor.RED, 5),
                RawTile.Concrete(TileColor.BLUE, 9), // gerçek okey → joker
                RawTile.FalseOkeyFace,                // → somut M9
                RawTile.OkeyFace,                     // → joker
            )
        )
        assertEquals(concrete("K5"), tiles[0])
        assertEquals(Tile.Joker, tiles[1])
        assertEquals(concrete("M9"), tiles[2])
        assertEquals(Tile.Joker, tiles[3])
    }

    @Test
    fun `ham gosterge somut tas degilse baglam uretilemez`() {
        assertNotNull(OkeyContext.fromRawIndicator(RawTile.Concrete(TileColor.RED, 5)))
        assertNull(OkeyContext.fromRawIndicator(RawTile.FalseOkeyFace))
        assertNull(OkeyContext.fromRawIndicator(RawTile.OkeyFace))
        assertNull(OkeyContext.fromRawIndicator(null))
        assertTrue(OkeyContext.fromRawIndicator(RawTile.Concrete(TileColor.RED, 5))!!.okeyTile == concrete("K6"))
    }
}
