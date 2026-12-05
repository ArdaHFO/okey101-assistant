package com.okey101.assistant.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** Sınır durumları ve performans. */
class EngineEdgeAndPerfTest {

    private val engine = OkeyEngine()

    private fun rt(spec: String): RawTile = when (spec) {
        "O" -> RawTile.OkeyFace
        "F" -> RawTile.FalseOkeyFace
        else -> {
            val color = TileColor.values().first { it.letter == spec[0].toString() }
            RawTile.Concrete(color, spec.substring(1).toInt())
        }
    }

    @Test
    fun `bos el cokmez`() {
        val analysis = engine.analyze(GameState(emptyList(), null))
        assertTrue(analysis.ok)
        assertEquals(Phase.IRREGULAR, analysis.phase)
        assertEquals(0, analysis.handSize)
        assertNull(analysis.discard)
        assertNotNull(analysis.warning) // gösterge yok
    }

    @Test
    fun `gosterge yoksa ve sahte okey varsa analiz basarisiz raporlanir`() {
        val analysis = engine.analyze(GameState(listOf(rt("F"), rt("K5")), null))
        assertFalse(analysis.ok)
        assertNotNull(analysis.warning)
    }

    @Test
    fun `tamamen okeyden olusan elde okey atilamaz`() {
        val hand = List(22) { rt("O") }
        val analysis = engine.analyze(GameState(hand, rt("M5")))
        assertTrue(analysis.ok)
        assertEquals(Phase.PLAY, analysis.phase)
        assertNull(analysis.discard)
        assertEquals(DiscardReason.JokerNeverDiscarded, analysis.discardReason)
    }

    @Test
    fun `duzensiz el buyusu bayraklanir`() {
        // 15 taş: 21/22 değil → IRREGULAR
        val junk15 = listOf(
            "M1", "M3", "M9", "M11", "M13",
            "S1", "S3", "S9", "S11", "S13",
            "Y2", "Y4", "Y6", "Y8", "Y10",
        )
        val analysis = engine.analyze(GameState(junk15.map { rt(it) }, rt("M5")))
        assertEquals(Phase.IRREGULAR, analysis.phase)
    }

    @Test
    fun `iki kopya ayni elde ayri perlerde kullanilabilir`() {
        // K5-K6-K7 iki kez: iki ayrı seri (aynı taştan 2 kopya farklı perlerde).
        // Junk 5-6-7 sayılarını içermez → kopyalar grup kurmak için kullanılamaz.
        val junk15 = listOf(
            "M1", "M3", "M9", "M11", "M13",
            "S1", "S3", "S9", "S11", "S13",
            "Y2", "Y4", "Y6", "Y8", "Y10",
        )
        val hand = rts("K5", "K6", "K7", "K5", "K6", "K7") + junk15.map { rt(it) }
        val analysis = engine.analyze(GameState(hand, rt("M5"))) // okey = M6 (elde yok)
        assertEquals(6, analysis.bestSets.sumOf { it.laid })
        assertEquals(2, analysis.bestSets.count { it is ResolvedSet.Run && it.toString() == "K5-K6-K7" })
    }

    private fun rts(vararg specs: String): List<RawTile> = specs.map { rt(it) }

    // ------------------------------------------------------------ performans

    @Test
    fun `200 rastgele el makul surede cozulur`() {
        // 106 taşlık gerçek havuz: her (renk,sayı) 2 kez + 2 sahte okey
        val pool = ArrayList<RawTile>()
        for (c in TileColor.values()) {
            for (n in 1..13) {
                pool.add(RawTile.Concrete(c, n))
                pool.add(RawTile.Concrete(c, n))
            }
        }
        pool.add(RawTile.FalseOkeyFace)
        pool.add(RawTile.FalseOkeyFace)

        val rnd = Random(42)
        val t0 = System.currentTimeMillis()
        repeat(200) { i ->
            val shuffled = pool.shuffled(rnd)
            val hand = shuffled.take(22)
            val indicator = shuffled.drop(22).first { it is RawTile.Concrete } as RawTile.Concrete
            val state = GameState(
                hand = hand,
                indicator = indicator,
                opened = rnd.nextBoolean(),
                discardTop = if (i % 2 == 0) shuffled[30] else null,
            )
            val analysis = engine.analyze(state)
            assertTrue("El $i çözülemedi", analysis.ok)
        }
        val totalMs = System.currentTimeMillis() - t0
        val avgMs = totalMs / 200
        assertTrue("200 el toplam ${totalMs}ms sürdü (sınır 60s)", totalMs < 60_000)
        assertTrue("Ortalama ${avgMs}ms/el (sınır 250ms)", avgMs < 250)
    }
}
