package com.okey101.assistant.ai

import com.okey101.assistant.engine.MoveKind
import com.okey101.assistant.engine.RawTile
import com.okey101.assistant.engine.Tile
import com.okey101.assistant.engine.TileColor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiMoveValidatorTest {
    private val discard = Tile.Concrete(TileColor.BLACK, 7)
    private val discardTop = RawTile.Concrete(TileColor.BLUE, 8)

    @Test
    fun rejectsNegatedAndInventedOpeningActions() {
        assertTrue(matches(" 101  aç ", MoveKind.OPEN))
        assertFalse(matches("101 AÇMA", MoveKind.OPEN))
        assertFalse(matches("AT: S7 çünkü 101 mümkün", MoveKind.OPEN))
        assertFalse(matches("101 AÇ: K5-K6-K7", MoveKind.OPEN))
    }

    @Test
    fun discardMustBeExactlyTheTileChosenByTheEngine() {
        assertTrue(matches("AT: S7", MoveKind.DISCARD))
        assertFalse(matches("AT: ★", MoveKind.DISCARD))
        assertFalse(matches("AT: Y13", MoveKind.DISCARD))
        assertFalse(matches("AT: S7 veya Y13", MoveKind.DISCARD))
    }

    @Test
    fun drawMustMatchTheSelectedSourceAndExactVisibleTile() {
        assertTrue(matches("YERDEN AL: M8", MoveKind.TAKE_DISCARD))
        assertFalse(matches("YERDEN AL", MoveKind.TAKE_DISCARD))
        assertFalse(matches("YERDEN AL: M8, sonra at", MoveKind.TAKE_DISCARD))
        assertFalse(matches("YERDEN AL: M8", MoveKind.DRAW_PILE))
        assertTrue(matches("dağdan çek", MoveKind.DRAW_PILE))
        assertFalse(matches("DAĞDAN ÇEKME", MoveKind.DRAW_PILE))
        assertFalse(matches("DAĞDAN ÇEK", MoveKind.PLACE))
    }

    private fun matches(action: String, kind: MoveKind) =
        AiMoveValidator.agreesWith(action, kind, discard, discardTop)
}
