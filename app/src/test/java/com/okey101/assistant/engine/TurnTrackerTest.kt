package com.okey101.assistant.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnTrackerTest {
    private val base = (1..13).map { tile(TileColor.RED, it) } + (1..8).map { tile(TileColor.BLACK, it) }
    private val drawn = tile(TileColor.BLUE, 8)
    private val indicator = tile(TileColor.YELLOW, 12)

    @Test
    fun cueConfirmsDrawThenPlayAndDiscard() {
        val tracker = TurnTracker()
        assertEquals(Phase.WAITING_TURN, settle(tracker, base, false).phase)
        assertFalse(tracker.observe(base, true, opened = false) { false }.settled)
        assertEquals(Phase.DRAW, tracker.observe(base, true, opened = false) { false }.phase)

        val afterDraw = settle(tracker, base + drawn, true)
        assertEquals(Phase.PLAY, afterDraw.phase)
        assertEquals(TurnAction.Drew(drawn), afterDraw.action)

        val away = base.last()
        val afterDiscard = settle(tracker, base.dropLast(1) + drawn, false)
        assertEquals(Phase.WAITING_TURN, afterDiscard.phase)
        assertEquals(TurnAction.Discarded(away), afterDiscard.action)
    }

    @Test
    fun waitingWithoutCueOnlyBecomesActiveOnceThereIsAnExtraTile() {
        val tracker = TurnTracker()
        assertEquals(Phase.WAITING_TURN, settle(tracker, base, null).phase)
        assertEquals(TurnAction.Drew(drawn), settle(tracker, base + drawn, null).action)
        assertEquals(Phase.WAITING_TURN, settle(tracker, base, null).phase)
    }

    @Test
    fun clearTurnCueStartsDrawImmediatelyWhenTheWaitingRackMatches() {
        val tracker = TurnTracker()
        settle(tracker, base, false)
        val draw = tracker.observe(base.reversed(), true, false, clearTurnCue = true) { false }
        assertEquals(TurnReading(Phase.DRAW, true), draw)
        assertFalse(tracker.needsConfirmation)
    }

    @Test
    fun clearCueCannotConfirmAnUnverifiedOrChangedWaitingRack() {
        val tracker = TurnTracker()
        assertFalse(tracker.observe(base, true, false, clearTurnCue = true) { false }.settled)
        settle(tracker, base, false)
        val replaced = base.dropLast(1) + drawn
        assertFalse(tracker.observe(replaced, true, false, clearTurnCue = true) { false }.settled)
    }

    @Test
    fun anUnobstructedNewRackAndClearCueResolveTheStandardTurn() {
        val draw = TurnTracker().observe(base, true, false, clearTurnCue = true, verifiedFreshRack = true) { false }
        val play = TurnTracker().observe(base + drawn, true, false, clearTurnCue = true, verifiedFreshRack = true) { false }
        assertEquals(TurnReading(Phase.DRAW, true), draw)
        assertEquals(TurnReading(Phase.PLAY, true), play)
    }

    @Test
    fun aClearCueDoesNotTreatAReplacementAsANewRackDuringPlay() {
        val tracker = TurnTracker()
        settle(tracker, base + drawn, true)
        val altered = base.dropLast(1) + drawn
        assertFalse(tracker.observe(altered, true, false, clearTurnCue = true, verifiedFreshRack = true) { false }.settled)
    }

    @Test
    fun clearCueCanConfirmTwoMatchingRacksAcrossTheTurnChange() {
        val tracker = TurnTracker()
        assertFalse(tracker.observe(base, false, false) { false }.settled)
        assertEquals(
            TurnReading(Phase.DRAW, true),
            tracker.observe(base, true, false, clearTurnCue = true) { false },
        )
    }

    @Test
    fun clearCueAndOneAddedTileConfirmADrawEvenWhenTheDrawFrameWasMissed() {
        val tracker = TurnTracker()
        settle(tracker, base, false)
        assertEquals(
            TurnReading(Phase.PLAY, true, TurnAction.Drew(drawn)),
            tracker.observe(base + drawn, true, false, clearTurnCue = true) { false },
        )
    }

    @Test
    fun clearCueCanAcceptALegalPlacementBeforeABoardRepeat() {
        val tracker = TurnTracker()
        val full = base + drawn
        val opening = (5..13).map { tile(TileColor.RED, it) } + (6..8).map { tile(TileColor.BLACK, it) }
        val remainder = full.filterNot { it in opening }
        settle(tracker, full, true)
        assertFalse(tracker.observe(full.dropLast(3), true, false, clearTurnCue = true) { false }.settled)
        val reading = tracker.observe(remainder, true, false, clearTurnCue = true) { removed ->
            OkeyEngine().isLegalPlacement(removed, indicator, false)
        }
        assertEquals(TurnReading(Phase.PLAY, true, TurnAction.Placed(12, opened = true)), reading)
    }

    @Test
    fun aConfirmedDrawAcceptsOneAddedTileWhileTheTurnCueStaysActive() {
        val tracker = TurnTracker()
        settle(tracker, base, true)
        val draw = tracker.observe((base + drawn).reversed(), true, false) { false }
        assertEquals(TurnReading(Phase.PLAY, true, TurnAction.Drew(drawn)), draw)
        assertFalse(tracker.needsConfirmation)
    }

    @Test
    fun anAmbiguousCueOrReplacedTileStillNeedsConfirmation() {
        val tracker = TurnTracker()
        settle(tracker, base, true)
        assertFalse(tracker.observe(base + drawn, null, false) { false }.settled)
        val changedRack = base.dropLast(1) + drawn + tile(TileColor.BLUE, 9)
        assertFalse(tracker.observe(changedRack, true, false) { false }.settled)
    }

    @Test
    fun aTransientMissingOrExtraTileAndRackSortingDoNotInventMoves() {
        val tracker = TurnTracker()
        settle(tracker, base, false)
        assertFalse(tracker.observe(base + drawn, false, opened = false) { false }.settled)
        val sorted = tracker.observe(base.reversed(), false, opened = false) { false }
        assertEquals(TurnReading(Phase.WAITING_TURN, true), sorted)
        assertFalse(tracker.needsConfirmation)

        val playing = settle(tracker, base + drawn, true)
        assertEquals(Phase.PLAY, playing.phase)
        assertFalse(tracker.observe(base, true, opened = false) { false }.settled)
        assertEquals(TurnReading(Phase.PLAY, true), tracker.observe((base + drawn).reversed(), true, false) { false })
    }

    @Test
    fun contradictoryCueKeepsAFullRackInactive() {
        val tracker = TurnTracker()
        assertEquals(Phase.IRREGULAR, settle(tracker, base + drawn, false).phase)
        assertEquals(Phase.PLAY, settle(tracker, base + drawn, true).phase)
    }

    @Test
    fun unreadableRackClearsPendingConfirmation() {
        val tracker = TurnTracker()
        settle(tracker, base, false)
        assertFalse(tracker.observe(base, true, false) { false }.settled)
        val threeCopies = base.dropLast(2) + listOf(base.first(), base.first())
        assertFalse(tracker.observe(threeCopies, true, false) { false }.settled)
        assertFalse(tracker.needsConfirmation)
        assertFalse(tracker.observe(base, true, false) { false }.settled)
    }

    @Test
    fun recognizesOpeningThenDrawsAgainAtTheSmallerRackSize() {
        val tracker = TurnTracker()
        val openSets = (5..13).map { tile(TileColor.RED, it) } + (6..8).map { tile(TileColor.BLACK, it) }
        val remaining = (base + drawn).filterNot { it in openSets }
        val canOpen = { removed: List<RawTile> -> OkeyEngine().isLegalPlacement(removed, indicator, false) }
        assertTrue(canOpen(openSets))
        settle(tracker, base + drawn, true)
        val opening = settle(tracker, remaining, true, canPlace = canOpen)
        assertEquals(Phase.PLAY, opening.phase)
        assertEquals(TurnAction.Placed(12, opened = true), opening.action)

        val smallerRack = remaining.dropLast(1)
        assertEquals(TurnAction.Discarded(drawn), settle(tracker, smallerRack, false, true).action)
        assertEquals(Phase.DRAW, settle(tracker, smallerRack, true, true).phase)
        assertEquals(TurnAction.Drew(drawn), settle(tracker, smallerRack + drawn, true, true).action)
    }

    @Test
    fun oneTileLeavingAnOpenRackNeedsTheCueToDisambiguate() {
        val tracker = TurnTracker()
        val hand = base.take(8)
        settle(tracker, hand, null, true)
        assertEquals(Phase.PLAY, settle(tracker, hand + drawn, null, true).phase)
        val unresolved = settle(tracker, hand, null, true)
        assertEquals(Phase.IRREGULAR, unresolved.phase)
        assertNull(unresolved.action)

        assertEquals(Phase.DRAW, settle(tracker, hand, true, true).phase)
        assertEquals(Phase.PLAY, settle(tracker, hand + drawn, true, true).phase)
        assertEquals(TurnAction.Placed(1, opened = false), settle(tracker, hand, true, true).action)
    }

    @Test
    fun anUnverifiedDropCannotOpenTheHand() {
        val tracker = TurnTracker()
        settle(tracker, base + drawn, true)
        val result = settle(tracker, base.dropLast(4), true)
        assertEquals(Phase.IRREGULAR, result.phase)
        assertNull(result.action)
    }

    @Test
    fun combinedPlacementAndDiscardDoesNotRequestAnotherDiscardWithoutEvidence() {
        val tracker = TurnTracker()
        val removed = (6..9).map { tile(TileColor.YELLOW, it) }
        val hand = base.take(18)
        val starting = hand + removed
        val canPlace = { tiles: List<RawTile> ->
            OkeyEngine().isLegalPlacement(tiles, indicator, opened = true)
        }
        assertTrue(canPlace(removed))
        assertTrue(canPlace(removed.dropLast(1)))
        settle(tracker, starting, true, opened = true)

        assertEquals(TurnReading(Phase.IRREGULAR, true), settle(tracker, hand, null, true, canPlace))
        val confirmed = tracker.observe(hand, null, opened = true, newDiscard = removed.last(), canPlace = canPlace)
        assertEquals(TurnReading(Phase.WAITING_TURN, true, TurnAction.Placed(3, false)), confirmed)
        assertEquals(Phase.DRAW, settle(tracker, hand, true, true).phase)
    }

    @Test
    fun visibleDiscardCanConfirmAnOpenHandDiscardWithoutATurnCue() {
        val tracker = TurnTracker()
        val hand = base.take(8)
        settle(tracker, hand, false, opened = true)
        settle(tracker, hand + drawn, true, opened = true)
        val observed = tracker.observe(hand, null, opened = true, independentlyConfirmed = true, newDiscard = drawn) { false }
        assertEquals(TurnReading(Phase.WAITING_TURN, true, TurnAction.Discarded(drawn)), observed)
    }

    @Test
    fun manuallyMarkingAnUnchangedSmallRackOpenedSetsItsDrawBaseline() {
        val tracker = TurnTracker()
        val hand = base.take(8)
        assertEquals(Phase.WAITING_TURN, settle(tracker, hand, false).phase)
        assertEquals(Phase.WAITING_TURN, settle(tracker, hand.reversed(), false, true).phase)
        assertEquals(Phase.DRAW, settle(tracker, hand, true, true).phase)
        assertEquals(TurnAction.Drew(drawn), settle(tracker, hand + drawn, true, true).action)
    }

    @Test
    fun aNewDealResetsTheSizeAndDoesNotInventADraw() {
        val tracker = TurnTracker()
        settle(tracker, base.take(8), false, true)
        val next = settle(tracker, base, true, false)
        assertEquals(TurnReading(Phase.DRAW, true), next)
        tracker.reset()
        assertEquals(Phase.IRREGULAR, tracker.phase)
        assertFalse(tracker.needsConfirmation)
    }

    @Test
    fun aConfirmedTurnCanPlayAfterAnOpeningWithFewerThan21Tiles() {
        val hand = base.take(10) + drawn
        val engine = OkeyEngine()
        assertEquals(Phase.IRREGULAR, engine.analyze(GameState(hand, indicator, opened = true)).phase)
        val analysis = engine.analyze(GameState(hand, indicator, opened = true, phaseHint = Phase.PLAY))
        assertEquals(Phase.PLAY, analysis.phase)
        assertNotNull(analysis.discard)
    }

    @Test
    fun aPairOfCapturedFramesCanConfirmAnObservationOnTheFirstRead() {
        val tracker = TurnTracker()
        assertEquals(Phase.WAITING_TURN,
            tracker.observe(base, false, false, independentlyConfirmed = true) { false }.phase)
        assertEquals(Phase.DRAW,
            tracker.observe(base, true, false, independentlyConfirmed = true) { false }.phase)
        val draw = tracker.observe(base + drawn, true, false, independentlyConfirmed = true) { false }
        assertEquals(TurnAction.Drew(drawn), draw.action)
        assertFalse(tracker.needsConfirmation)
    }

    private fun tile(color: TileColor, number: Int) = RawTile.Concrete(color, number)

    private fun settle(
        tracker: TurnTracker,
        hand: List<RawTile>,
        cue: Boolean?,
        opened: Boolean = false,
        canPlace: (List<RawTile>) -> Boolean = { false },
    ): TurnReading {
        val first = tracker.observe(hand, cue, opened, canPlace = canPlace)
        if (first.settled) return first
        return tracker.observe(hand, cue, opened, canPlace = canPlace).also { assertTrue(it.settled) }
    }
}
