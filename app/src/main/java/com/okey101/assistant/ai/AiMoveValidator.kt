package com.okey101.assistant.ai

import com.okey101.assistant.engine.MoveKind
import com.okey101.assistant.engine.RawTile
import com.okey101.assistant.engine.Tile

/** AI commentary is displayed only for the exact move already selected by the local engine. */
internal object AiMoveValidator {
    private val spaces = Regex("\\s+")

    fun agreesWith(action: String, kind: MoveKind, discard: Tile?, discardTop: RawTile?): Boolean {
        val expected = when (kind) {
            MoveKind.OPEN -> "101 AÇ"
            MoveKind.DISCARD -> discard?.let { "AT: $it" }
            MoveKind.TAKE_DISCARD -> discardTop?.let { "YERDEN AL: $it" }
            MoveKind.DRAW_PILE -> "DAĞDAN ÇEK"
            MoveKind.PLACE -> null
        } ?: return false
        return action.trim().replace(spaces, " ").equals(expected, ignoreCase = true)
    }
}
