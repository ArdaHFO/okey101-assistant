package com.okey101.assistant.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalMoveTest {
    private val blueEight = RawTile.Concrete(TileColor.BLUE, 8)
    private val run = ResolvedSet.Run(
        (5..7).map { number ->
            val tile = Tile.Concrete(TileColor.RED, number)
            ResolvedTile(tile, tile)
        }
    )

    @Test
    fun discardNamesTheTileAndVerb() {
        val tile = Tile.Concrete(TileColor.RED, 13)
        val analysis = Analysis(ok = true, phase = Phase.PLAY, discard = tile, handSize = 22)
        val move = LocalMove.build(analysis, blueEight)
        assertEquals("KIRMIZI 13 AT", move?.text)
        assertEquals(MoveKind.DISCARD, move?.kind)
        assertEquals(LocalMove.COLOR_DISCARD, move?.colorArgb)
        assertEquals("KIRMIZI 13 AT VE BİT", LocalMove.build(analysis.copy(handSize = 1), null)?.text)
    }

    @Test
    fun onlyAConfirmedDrawTurnShowsACommand() {
        val analysis = Analysis(ok = true, phase = Phase.DRAW, drawFromDiscard = true)
        val move = LocalMove.build(analysis, blueEight)
        assertEquals("YERDEN MAVİ 8 AL", move?.text)
        assertEquals(MoveKind.TAKE_DISCARD, move?.kind)
        assertEquals(LocalMove.COLOR_DRAW, move?.colorArgb)
        assertNull(LocalMove.build(analysis.copy(phase = Phase.WAITING_TURN), blueEight))
    }

    @Test
    fun drawsFromThePileWhenTheDiscardCannotBeTaken() {
        val analysis = Analysis(ok = true, phase = Phase.DRAW, drawFromDiscard = false)
        assertEquals("DAĞDAN ÇEK", LocalMove.build(analysis, blueEight)?.text)
        assertEquals(MoveKind.DRAW_PILE, LocalMove.build(analysis.copy(drawFromDiscard = true), null)?.kind)
    }

    @Test
    fun openingIsShownBeforeTheDiscard() {
        val analysis = Analysis(
            ok = true,
            phase = Phase.PLAY,
            canOpen = true,
            openingPlan = OpeningPlan(listOf(run), points = 102, laidCount = 9),
            discard = Tile.Concrete(TileColor.BLUE, 8),
            handSize = 22,
        )
        val move = LocalMove.build(analysis, null)
        assertEquals("101 AÇ · 102 PUAN", move?.text)
        assertEquals(listOf(run), move?.sets)
        assertEquals("1. Kırmızı 5–6–7", move?.detail)
        assertEquals(LocalMove.COLOR_OPEN, move?.colorArgb)
    }

    @Test
    fun openedHandShowsPlacementAndThenTheDiscard() {
        val analysis = Analysis(
            ok = true, opened = true, phase = Phase.PLAY,
            bestSets = listOf(run), discard = Tile.Concrete(TileColor.BLUE, 8), handSize = 4,
        )
        assertEquals(MoveKind.PLACE, LocalMove.build(analysis, null)?.kind)
        val afterPlacement = analysis.copy(bestSets = emptyList(), handSize = 1)
        assertEquals("MAVİ 8 AT VE BİT", LocalMove.build(afterPlacement, null)?.text)
    }

    @Test
    fun unreadableOrUnconfirmedHandsDoNotShowACommand() {
        val analysis = Analysis(ok = true, phase = Phase.IRREGULAR, handSize = 14)
        assertNull(LocalMove.build(analysis, blueEight))
        assertNull(LocalMove.build(analysis.copy(ok = false, phase = Phase.PLAY), null))
    }

    @Test
    fun jokerAndFalseOkeyAreVisibleInTheInstructions() {
        val face = Tile.Concrete(TileColor.RED, 7)
        val jokerRun = ResolvedSet.Run(run.tiles.dropLast(1) + ResolvedTile(Tile.Joker, face))
        val analysis = Analysis(ok = true, opened = true, phase = Phase.PLAY, okeyTile = face)
        assertEquals("1. Kırmızı 5–6–Okey (7)", LocalMove.build(analysis.copy(bestSets = listOf(jokerRun)), null)?.detail)
        assertEquals("SAHTE OKEY AT", LocalMove.build(analysis.copy(discard = face), null)?.text)
    }
}