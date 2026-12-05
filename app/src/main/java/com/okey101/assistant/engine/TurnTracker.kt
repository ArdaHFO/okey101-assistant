package com.okey101.assistant.engine

sealed interface TurnAction {
    data class Drew(val tile: RawTile) : TurnAction
    data class Discarded(val tile: RawTile) : TurnAction
    data class Placed(val count: Int, val opened: Boolean) : TurnAction
}

data class TurnReading(val phase: Phase, val settled: Boolean, val action: TurnAction? = null)

/** Confirms rack changes using repeat observations or a draw corroborated by the turn cue. */
class TurnTracker {
    private data class Snapshot(val tiles: Map<RawTile, Int>, val myTurn: Boolean?) {
        val size: Int get() = tiles.values.sum()
    }

    var phase: Phase = Phase.IRREGULAR
        private set
    private var baseline: Int? = null
    private var stable: Snapshot? = null
    private var pending: Snapshot? = null
    private var wasOpened = false
    private var ambiguousRemoval: List<RawTile>? = null

    val needsConfirmation: Boolean get() = pending != null

    fun reset() {
        phase = Phase.IRREGULAR
        baseline = null
        stable = null
        pending = null
        wasOpened = false
        ambiguousRemoval = null
    }

    fun unreadable() {
        pending = null
    }

    fun observe(
        tiles: List<RawTile>,
        myTurn: Boolean?,
        opened: Boolean,
        independentlyConfirmed: Boolean = false,
        clearTurnCue: Boolean = false,
        verifiedFreshRack: Boolean = false,
        newDiscard: RawTile? = null,
        canPlace: (List<RawTile>) -> Boolean,
    ): TurnReading {
        val counts = tiles.groupingBy { it }.eachCount()
        if (tiles.size !in 1..22 || counts.values.any { it > 2 }) {
            unreadable()
            return TurnReading(Phase.IRREGULAR, false)
        }

        val frame = Snapshot(counts, myTurn)
        val previous = stable
        if (opened && !wasOpened && phase == Phase.WAITING_TURN && previous != null && previous.size < 21) {
            baseline = previous.size
        }
        wasOpened = opened
        val removal = ambiguousRemoval
        if (removal != null && previous != null && frame.tiles == previous.tiles &&
            (newDiscard in removal || (clearTurnCue && myTurn != null))
        ) {
            ambiguousRemoval = null
            pending = null
            stable = frame
            val action = settleRemoval(frame, removal, opened, false, newDiscard, canPlace)
            return TurnReading(phase, true, action)
        }
        if (frame == previous) {
            pending = null
            return TurnReading(phase, true)
        }
        val drawPhase = phase == Phase.DRAW && previous?.myTurn == true
        val missedCue = phase == Phase.WAITING_TURN && previous?.myTurn == false && clearTurnCue
        val followsDraw = previous != null && (drawPhase || missedCue) && myTurn == true &&
            frame.size == previous.size + 1 &&
            previous.tiles.all { (tile, count) -> frame.tiles.getOrDefault(tile, 0) >= count }
        val waitingRack = phase == Phase.WAITING_TURN && previous?.myTurn == false &&
            previous.size == baseline && frame.tiles == previous.tiles
        val matchingFirstRack = phase != Phase.PLAY && frame.size == 21 &&
            pending?.myTurn == false && pending?.tiles == frame.tiles
        val startsDraw = clearTurnCue && myTurn == true && (waitingRack || matchingFirstRack)
        val startsStandardTurn = clearTurnCue && myTurn == true && verifiedFreshRack &&
            phase != Phase.PLAY && (previous?.size ?: 0) <= 19 && frame.size in 21..22
        var verifiedPlacement = false
        if (frame != pending && !independentlyConfirmed && !followsDraw && !startsDraw && !startsStandardTurn) {
            verifiedPlacement = clearTurnCue && phase == Phase.PLAY && previous?.myTurn == true && myTurn == true &&
                previous.size - frame.size >= 3 &&
                frame.tiles.all { (tile, count) -> previous.tiles.getOrDefault(tile, 0) >= count } &&
                canPlace(difference(previous.tiles, frame.tiles))
            if (!verifiedPlacement) {
                pending = frame
                return TurnReading(Phase.IRREGULAR, false)
            }
        }
        pending = null
        stable = frame
        if (previous?.tiles != frame.tiles) ambiguousRemoval = null

        if (previous == null || (previous.size <= 19 && frame.size >= 21)) {
            baseline = if (frame.size >= 21) 21 else frame.size.takeIf { opened && myTurn != true }
            phase = resolveCue(frame, Phase.IRREGULAR)
            return TurnReading(phase, true)
        }

        val added = difference(frame.tiles, previous.tiles)
        val removed = difference(previous.tiles, frame.tiles)
        val action = when {
            added.isEmpty() && removed.isEmpty() -> {
                phase = resolveCue(frame, phase)
                null
            }
            added.size == 1 && removed.isEmpty() && phase != Phase.PLAY -> {
                baseline = previous.size
                phase = if (myTurn == false) Phase.WAITING_TURN else Phase.PLAY
                if (phase == Phase.PLAY) TurnAction.Drew(added.single()) else null
            }
            removed.isNotEmpty() && added.isEmpty() && phase == Phase.PLAY ->
                settleRemoval(frame, removed, opened, verifiedPlacement, newDiscard, canPlace)
            else -> {
                phase = Phase.IRREGULAR
                null
            }
        }
        return TurnReading(phase, true, action)
    }

    private fun resolveCue(frame: Snapshot, previous: Phase): Phase = when {
        frame.myTurn == false && frame.size == baseline?.plus(1) -> Phase.IRREGULAR
        frame.myTurn == false -> Phase.WAITING_TURN
        previous == Phase.PLAY || frame.size == baseline?.plus(1) -> Phase.PLAY
        frame.myTurn == true && frame.size == baseline -> Phase.DRAW
        frame.size == baseline -> Phase.WAITING_TURN
        previous == Phase.DRAW -> Phase.WAITING_TURN
        else -> Phase.IRREGULAR
    }

    private fun settleRemoval(
        frame: Snapshot,
        removed: List<RawTile>,
        opened: Boolean,
        verifiedPlacement: Boolean,
        newDiscard: RawTile?,
        canPlace: (List<RawTile>) -> Boolean,
    ): TurnAction? {
        if (frame.myTurn != true && newDiscard != null && newDiscard in removed) {
            val placedTiles = removed.toMutableList().apply { remove(newDiscard) }
            phase = Phase.WAITING_TURN
            baseline = frame.size
            return if (placedTiles.size >= 3 && canPlace(placedTiles)) {
                TurnAction.Placed(placedTiles.size, opened = !opened)
            } else TurnAction.Discarded(newDiscard)
        }

        val placed = verifiedPlacement || (removed.size >= 3 && canPlace(removed)) || (opened && frame.myTurn == true)
        val placedThenDiscarded = removed.size >= 4 && frame.myTurn != true &&
            removed.indices.any { discard -> canPlace(removed.filterIndexed { index, _ -> index != discard }) }
        if (placedThenDiscarded) {
            baseline = frame.size
            if (placed && frame.myTurn == null) {
                // Both actions explain this rack. Wait for turn or discard evidence before showing another card.
                ambiguousRemoval = removed
                phase = Phase.IRREGULAR
                return null
            }
            phase = Phase.WAITING_TURN
            return TurnAction.Placed(removed.size - 1, opened = !opened)
        }
        if (placed) {
            phase = if (frame.myTurn == false) Phase.WAITING_TURN else Phase.PLAY
            baseline = if (phase == Phase.PLAY) frame.size - 1 else frame.size
            return TurnAction.Placed(removed.size, opened = !opened)
        }

        baseline = frame.size
        return if (removed.size == 1 && (!opened || frame.myTurn == false)) {
            phase = Phase.WAITING_TURN
            TurnAction.Discarded(removed.single())
        } else {
            // After opening, one missing tile can mean either adding it to a set or discarding it.
            phase = Phase.IRREGULAR
            null
        }
    }

    private fun difference(current: Map<RawTile, Int>, previous: Map<RawTile, Int>): List<RawTile> =
        buildList {
            for ((tile, count) in current) {
                repeat((count - previous.getOrDefault(tile, 0)).coerceAtLeast(0)) { add(tile) }
            }
        }
}
