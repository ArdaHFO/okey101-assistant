package com.okey101.assistant.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Motor tavsiyelerinin uçtan uca testleri:
 * 101 açılış, en iyi dizilim, AT önerisi, çöp/dağ kararı.
 *
 * Eller özenle kurulmuştur: "junk" taşlar hiçbir komple per/grup oluşturmaz,
 * okeyler her testte bilinçli yerleştirilmiştir.
 */
class EngineAnalysisTest {

    private val engine = OkeyEngine()

    // ---------------------------------------------------------------- helpers

    private fun rt(spec: String): RawTile = when (spec) {
        "O" -> RawTile.OkeyFace
        "F" -> RawTile.FalseOkeyFace
        else -> RawTile.Concrete(colorOf(spec[0]), spec.substring(1).toInt())
    }

    private fun colorOf(ch: Char): TileColor = TileColor.values().first { it.letter == ch.toString() }

    private fun rts(vararg specs: String): List<RawTile> = specs.map { rt(it) }

    /** Etkileşimsiz junk: per/grup oluşturmayan eşli bloklar. */
    private val junk18 = listOf(
        "M1", "M2", "M5", "M6", "M9", "M10",
        "S3", "S4", "S8", "S9", "S11", "S12",
        "Y3", "Y4",
        "K1", "K2", "K11", "K12",
    )

    /** Okey etkileşimsiz junk (tek okeyle bile ekstra per oluşturmaz). */
    private val junk19Joker = listOf(
        "K1", "K10", "K13", "M2", "M6", "M9",
        "S4", "S8", "S11", "Y3", "Y12",
        "K1", "M2", "S4", "Y3", "K10", "M6", "S8", "Y12", // güvenli kopyalar
    )

    /**
     * 10 taşlık etkileşimsiz junk (açılış testleri için).
     * Kurallı: junk içi 3'lü seri yok, aynı sayıda en fazla 2 renk,
     * el serilerine (10-12) en yakın junk sayı 6 (uzatma imkânsız).
     */
    private val junk10 = listOf("M1", "M2", "M5", "M6", "S3", "S4", "K5", "K6", "Y3", "Y4")

    /**
     * Çekme-bonus testi için junk: çöpteki Y3, eldeki Y1-Y2 ile 4. seriyi tamamlar.
     */
    private val junk10Boost = listOf("M1", "M2", "K4", "K5", "S5", "S6", "Y6", "Y7", "S3", "K7")

    // ---------------------------------------------------------------- açılış

    @Test
    fun `101 acilis dort seriden bulunur`() {
        // 4 renk 10-11-12 = 4 × 33 = 132 puan; junk tamamıyla etkileşimsiz
        val hand = rts(
            "K10", "K11", "K12",
            "M10", "M11", "M12",
            "S10", "S11", "S12",
            "Y10", "Y11", "Y12",
        ) + junk10.map { rt(it) }

        val analysis = engine.analyze(GameState(hand, rt("M8"))) // okey = M9 (elde yok)

        assertTrue(analysis.canOpen)
        assertEquals(132, analysis.bestOpeningPoints)
        val plan = analysis.openingPlan!!
        assertEquals(4, plan.sets.size)
        assertEquals(12, plan.laidCount)
        assertEquals(132, plan.points)
        assertEquals(Phase.PLAY, analysis.phase)
        // AT, açılış planının dışındaki junk taşlarından biridir
        assertTrue(junk10.contains(analysis.discard.toString()))
    }

    @Test
    fun `101 acilamayan el raporlanir`() {
        // 3 seri = 99 puan → 101'e 2 puan eksik; Y7-Y8 çifti açılış puanı vermez
        // (junk'taki Y3-Y4 ile arasında en az 2 boşluk var → seri uzatması imkânsız)
        val hand = rts(
            "K10", "K11", "K12",
            "M10", "M11", "M12",
            "S10", "S11", "S12",
            "Y7", "Y8",
        ) + junk10.map { rt(it) }

        val analysis = engine.analyze(GameState(hand, rt("M7"))) // okey = M8 (elde yok)

        assertFalse(analysis.canOpen)
        assertEquals(99, analysis.bestOpeningPoints)
        assertNull(analysis.openingPlan)
        // Sıra henüz gelmedi (21 taş): AT önerilmez
        assertEquals(Phase.WAITING_TURN, analysis.phase)
        assertNull(analysis.discard)
    }

    @Test
    fun `okey acilista temsil ettigi tasin puanini alir`() {
        // K5 + Okey(K6 temsili) + K7 = 18 puan; junk okeyle bile per oluşturmaz
        val hand = rts("K5", "O", "K7") + junk19Joker.map { rt(it) }

        val analysis = engine.analyze(GameState(hand, rt("M2"))) // okey = M3 (elde yok)

        assertEquals(18, analysis.bestOpeningPoints)
        assertFalse(analysis.canOpen)
        val run = analysis.bestSets.single() as ResolvedSet.Run
        assertEquals(18, run.points)
        assertEquals("K5-K6-K7", run.toString())
    }

    @Test
    fun `sahte okey somut okey tasi olarak seri kurar`() {
        // Gösterge K5 → sahte okey = somut K6; K5-K6-K7 serisi okey HARCAMADAN kurulur
        val hand = rts("K5", "F", "K7") + junk19Joker.map { rt(it) }

        val analysis = engine.analyze(GameState(hand, rt("K5"))) // okey = K6

        assertEquals(18, analysis.bestOpeningPoints)
        val run = analysis.bestSets.single() as ResolvedSet.Run
        // Ortadaki taş somut K6 — okey değil!
        assertEquals(Tile.Concrete(TileColor.RED, 6), run.tiles[1].underlying)
        assertEquals(0, analysis.handTiles.count { it == Tile.Joker })
    }

    // --------------------------------------------------------------- dizilim

    @Test
    fun `en iyi dizilim seri ve grubu birlikte kullanir`() {
        val hand = rts("K5", "K6", "K7", "M7", "S7", "Y7")
        val analysis = engine.analyze(GameState(hand, rt("S13"))) // okey = S1 (elde yok)

        assertEquals(6, analysis.bestSets.sumOf { it.laid })
        assertTrue(analysis.bestSets.any { it is ResolvedSet.Run && it.toString() == "K5-K6-K7" })
        assertTrue(analysis.bestSets.any { it is ResolvedSet.Group })
        assertTrue(analysis.leftovers.isEmpty())
    }

    // ----------------------------------------------------------------- atış

    @Test
    fun `atilan tas seriyi bozmaz ve yalniz tasi secer`() {
        // Y13 hiçbir şeyle eşleşmez; tüm junk taşlar eşli bloklarda → en değersiz taş Y13
        val hand = rts("K5", "K6", "K7") + junk18.map { rt(it) } + rt("Y13")

        val analysis = engine.analyze(GameState(hand, rt("Y7"))) // okey = Y8 (elde yok)

        assertEquals(Phase.PLAY, analysis.phase)
        assertEquals("Y13", analysis.discard.toString())
        // Seri taşları asla önerilmez
        assertNotEquals("K5", analysis.discard.toString())
        assertNotEquals("K6", analysis.discard.toString())
        assertNotEquals("K7", analysis.discard.toString())
    }

    @Test
    fun `eksik okunan tas olsa da ipucu ile hamle fazi korunur`() {
        // 22 kutudan 1 taş okunamadı → normalize el 21 görünür; ipucu fazı düzeltir
        val hand = rts("K5", "K6", "K7") + junk18.map { rt(it) } // 21 normalize taş
        val analysis = engine.analyze(GameState(hand, rt("Y7"), handSizeHint = 22))

        assertEquals(Phase.PLAY, analysis.phase)
        assertNotNull(analysis.discard)
    }

    @Test
    fun `okey tasi asla atma onerisi olmaz`() {
        val hand = rts("O", "K5", "K6", "K7") +
            junk18.drop(1).map { rt(it) } + rt("Y13") // 22 taş

        val analysis = engine.analyze(GameState(hand, rt("Y7")))

        assertNotEquals(Tile.Joker, analysis.discard)
        assertTrue(analysis.discard !== Tile.Joker)
    }

    // ------------------------------------------------------------ çöp / dağ

    @Test
    fun `cop seriyi buyuten tasi vermeli`() {
        // 21 taş bekliyor; çöpteki K8 seriyi 4 taş yapar (+10 kazanç) → ÇÖPTEN AL
        val base = rts("K5", "K6", "K7") + junk18.map { rt(it) }
        val analysis = engine.analyze(GameState(base, rt("Y7"), false, rt("K8")))

        assertEquals(Phase.WAITING_TURN, analysis.phase)
        assertTrue(analysis.drawFromDiscard == true)
        assertTrue(analysis.drawGain >= 10)
    }

    @Test
    fun `kop yarim kalsada degeri dusukse dagdan cekilir`() {
        // Çöpteki S6 iki yerden yarım per yapabilir (S4-S6, S6-S8 aralıkları)
        // ama en iyi paketlemeye katkısı 0 → kazanç eşik altı → DAĞDAN
        val base = rts("K5", "K6", "K7") + junk18.map { rt(it) }
        val analysis = engine.analyze(GameState(base, rt("Y7"), false, rt("S6")))

        assertTrue(analysis.drawFromDiscard == false)
        assertTrue("kazanç ${analysis.drawGain}", analysis.drawGain < 6)
    }

    @Test
    fun `cop okeyse kesinlikle alinir`() {
        val base = rts("K5", "K6", "K7") + junk18.map { rt(it) }
        val analysis = engine.analyze(GameState(base, rt("Y7"), false, rt("O")))

        assertTrue(analysis.drawFromDiscard == true)
        assertTrue(analysis.drawGain >= 12)
    }

    @Test
    fun `cop tek tasla 101 acilisi tetikliyorsa alinir`() {
        // 3 seri = 99; çöpteki Y3 → Y1-Y2-Y3 serisi → 105 ≥ 101 → kesin AL (1M bonus)
        val hand = rts(
            "K10", "K11", "K12",
            "M10", "M11", "M12",
            "S10", "S11", "S12",
            "Y1", "Y2",
        ) + junk10Boost.map { rt(it) }

        val analysis = engine.analyze(GameState(hand, rt("M7"), false, rt("Y3")))

        assertEquals(99, analysis.bestOpeningPoints)
        assertTrue(analysis.drawFromDiscard == true)
        assertTrue("Çöp kazancı: ${analysis.drawGain}", analysis.drawGain > 1_000_000)
    }

    @Test
    fun reservesARealDiscardBeforeChoosingAnOpening() {
        val hand = listOf("K", "M").flatMap { prefix -> (3..13).map { rt(prefix + it) } }
        val analysis = engine.analyze(GameState(hand, rt("Y12")))
        val plan = requireNotNull(analysis.openingPlan)
        val used = plan.sets.flatMap { it.tiles }.map { it.underlying } + requireNotNull(analysis.discard)
        assertEquals(22, used.size)
        assertEquals(analysis.handTiles.groupingBy { it }.eachCount(), used.groupingBy { it }.eachCount())
        assertTrue(plan.points >= 101)
    }

    @Test
    fun drawFromDiscardRequiresAnOpeningThatLeavesATileToDiscard() {
        val hand = rts(
            "K1", "K2", "K3", "K4", "S2", "S3", "S4", "S5", "M3", "M4", "M5", "M6",
            "Y5", "Y6", "Y7", "Y8", "K4", "K5", "K6", "M5", "M6", "M7",
        ).drop(1)
        val analysis = engine.analyze(GameState(hand, rt("Y12"), discardTop = rt("K1"), phaseHint = Phase.DRAW))
        val afterDrawState = GameState(hand + rt("K1"), rt("Y12"))
        val afterDraw = engine.analyze(afterDrawState)
        val liveAfterDraw = engine.analyzeLive(afterDrawState)
        assertEquals(101, afterDraw.bestOpeningPoints)
        assertFalse(afterDraw.canOpen)
        assertEquals(101, liveAfterDraw.bestOpeningPoints)
        assertFalse(liveAfterDraw.canOpen)
        assertEquals(afterDraw.discard, liveAfterDraw.discard)
        assertEquals(Phase.DRAW, analysis.phase)
        assertEquals(false, analysis.drawFromDiscard)
    }

    @Test
    fun drawCanTakeTheExactTileThatMakesAValidOpeningPossible() {
        val hand = rts(
            "K10", "K11", "K12", "M10", "M11", "M12", "S10", "S11", "S12", "Y1", "Y2",
        ) + junk10Boost.map { rt(it) }
        val analysis = engine.analyze(GameState(hand, rt("M7"), discardTop = rt("Y3"), phaseHint = Phase.DRAW))
        assertEquals(true, analysis.drawFromDiscard)
    }

    @Test
    fun observedDiscardMustBeInThePlacementPlan() {
        val hand = rts("K1", "K2", "K3", "M3", "S3", "M11", "M12", "M13")
        val state = GameState(hand, rt("Y12"), opened = true, phaseHint = Phase.PLAY)
        val free = engine.analyze(state)
        val required = engine.analyze(state.copy(requiredPlacement = rt("K1")))
        assertFalse(free.bestSets.flatMap { it.tiles }.any { it.underlying.toString() == "K1" })
        assertTrue(required.bestSets.flatMap { it.tiles }.any { it.underlying.toString() == "K1" })
        assertNotNull(required.discard)
        assertNotEquals("K1", required.discard.toString())
    }

    @Test
    fun aTakenDiscardWithoutAValidPlacementDoesNotProduceAnIllegalDiscardSuggestion() {
        val state = GameState(
            rts("K1", "K2", "K3", "S8", "Y9"),
            rt("Y12"),
            opened = true,
            phaseHint = Phase.PLAY,
            requiredPlacement = rt("Y9"),
        )
        val analysis = engine.analyze(state)
        assertNotNull(analysis.warning)
        assertNull(analysis.discard)
        assertNull(LocalMove.build(analysis, null))
    }

    @Test
    fun fastLiveAnalysisKeepsTheSameDrawAndPlayDecisions() {
        val hand = (7..13).map { rt("K" + it) } + (8..13).map { rt("M" + it) } +
            (6..10).map { rt("S" + it) } + rts("Y2", "Y4", "Y6")
        val starting = GameState(hand, rt("Y12"), discardTop = rt("S1"), phaseHint = Phase.DRAW)
        val states = listOf(
            starting,
            starting.copy(discardTop = rt("K6")),
            starting.copy(opened = true, discardTop = rt("K6")),
            starting.copy(hand = hand + rt("K6"), phaseHint = Phase.PLAY),
            starting.copy(hand = hand + rt("K6"), phaseHint = Phase.PLAY, requiredPlacement = rt("K6")),
            starting.copy(hand = rts("Y2", "Y4"), opened = true, phaseHint = Phase.PLAY),
        )
        for (state in states) {
            val full = engine.analyze(state)
            val live = engine.analyzeLive(state)
            assertEquals(full.drawFromDiscard, live.drawFromDiscard)
            assertEquals(full.discard, live.discard)
            assertEquals(full.openingPlan, live.openingPlan)
            if (state.phaseHint == Phase.PLAY) assertEquals(full.bestOpeningPoints, live.bestOpeningPoints)
            assertEquals(LocalMove.build(full, state.discardTop), LocalMove.build(live, state.discardTop))
        }
    }

    @Test
    fun aSupersededFrameCanInterruptTheOpeningSearch() {
        val hand = (6..13).map { rt("K" + it) } + (8..13).map { rt("M" + it) } +
            (6..10).map { rt("S" + it) } + rts("Y2", "Y4", "Y6")
        val state = GameState(hand, rt("Y12"), phaseHint = Phase.PLAY)
        val obsolete = IllegalStateException("Frame superseded")
        val interrupted = runCatching { engine.analyzeLive(state) { throw obsolete } }
        assertEquals(obsolete, interrupted.exceptionOrNull())
        assertEquals(185, engine.analyzeLive(state).bestOpeningPoints)
    }
}
