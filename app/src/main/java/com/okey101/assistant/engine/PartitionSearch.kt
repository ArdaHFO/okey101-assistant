package com.okey101.assistant.engine

/**
 * El çokluğu üzerinde aday setlerin en iyi paketlenmesi (exact-cover tarzı DFS + memo).
 *
 * İki arama modu:
 *  - [maxWeight]: tek hedef maksimizasyonu (ör. potansiyel puan, maks. açılış puanı)
 *  - [planAfterDiscard]: Her konan taş sayısı için en yüksek puan — 101 kısıtı
 *    altında en çok taş koyma planı için
 *
 * Doğruluk: her durumda "ilk müsait taş" ya bir adayda kullanılır ya da kullanılmaz;
 * bu dallanma tüm bölüştürmeleri eksiksiz örter.
 */
class PartitionSearch(
    private val hand: TileCounts,
    private val candidates: List<Candidate>,
    private val checkCurrent: (() -> Unit)? = null,
) {

    private companion object {
        const val UNREACHABLE_SCORE = Int.MIN_VALUE
        val EMPTY_SCORES = intArrayOf(0)
    }

    private val activeTiles = (0 until TileCounts.TILE_KINDS).filter { hand.countAt(it) > 0 }.toIntArray()
    private val byTile: Array<ArrayList<Candidate>> = buildIndex()
    private var expanded = 0
    private val packedWeights = if (activeTiles.size < Long.SIZE_BITS / 2 &&
        hand.jokers in 0..3 && activeTiles.all { hand.countAt(it) in 1..3 }
    ) LongArray(TileCounts.TILE_KINDS + 1).also { weights ->
        for ((position, index) in activeTiles.withIndex()) weights[index] = 1L shl (position * 2)
        weights[TileCounts.JOKER_INDEX] = 1L shl (activeTiles.size * 2)
    } else null

    private inner class SearchRack {
        private val counts = hand.copyOf()
        private val weights = packedWeights
        private var packed = weights?.let {
            activeTiles.sumOf { i -> it[i] * counts.countAt(i) } + it[TileCounts.JOKER_INDEX] * counts.jokers
        } ?: 0L

        val jokers: Int get() = counts.jokers

        fun countAt(index: Int): Int = counts.countAt(index)

        fun change(index: Int, delta: Int) {
            if (index == TileCounts.JOKER_INDEX) counts.addJokers(delta) else counts.addAt(index, delta)
            if (weights != null) packed += weights[index] * delta
        }

        fun key(): Any {
            if (weights != null) return packed
            val signature = StringBuilder(activeTiles.size + 1)
            for (tile in activeTiles) signature.append(counts.countAt(tile).toChar())
            signature.append(jokers.toChar())
            return signature.toString()
        }

        fun firstAvailable(): Int {
            if (weights != null) {
                if (packed == 0L) return -1
                val slot = java.lang.Long.numberOfTrailingZeros(packed) / 2
                return if (slot < activeTiles.size) activeTiles[slot] else TileCounts.JOKER_INDEX
            }
            for (tile in activeTiles) {
                if (counts.countAt(tile) > 0) return tile
            }
            return if (jokers > 0) TileCounts.JOKER_INDEX else -1
        }
    }

    private fun buildIndex(): Array<ArrayList<Candidate>> {
        val idx = Array(53) { ArrayList<Candidate>() }
        for (c in candidates) {
            for (t in c.usedTileIndices) idx[t].add(c)
            if (c.usedJokers > 0) idx[52].add(c)
        }
        return idx
    }

    private fun fits(state: SearchRack, c: Candidate): Boolean {
        for (t in c.usedTileIndices) {
            if (c.usedTiles[t] > state.countAt(t)) return false
        }
        return c.usedJokers <= state.jokers
    }

    private fun apply(state: SearchRack, c: Candidate, sign: Int) {
        for (t in c.usedTileIndices) state.change(t, sign * c.usedTiles[t])
        if (c.usedJokers > 0) state.change(TileCounts.JOKER_INDEX, sign * c.usedJokers)
    }

    private fun checkSearch() {
        if (checkCurrent != null && (++expanded and 63) == 0) checkCurrent.invoke()
    }

    // ---------------------------------------------------------- max weight

    /** Maksimum ağırlıklı bölüştürme: (toplam ağırlık, seçilen adaylar). */
    fun maxWeight(weightOf: (Candidate) -> Int): Pair<Int, List<Candidate>> {
        val state = SearchRack()
        val memo = HashMap<Any, Int>()
        val best = dfsMax(state, weightOf, memo)
        return best to reconstructMax(state, best, weightOf, memo)
    }

    /** The best value, for decisions that don't need the selected sets. */
    fun maxScore(weightOf: (Candidate) -> Int): Int =
        dfsMax(SearchRack(), weightOf, HashMap())

    private fun dfsMax(
        state: SearchRack,
        weightOf: (Candidate) -> Int,
        memo: HashMap<Any, Int>,
    ): Int {
        val t = state.firstAvailable()
        if (t < 0) return 0
        val k = state.key()
        memo[k]?.let { return it }
        checkSearch()

        // 1) Bu taş kopyasını kullanmadan (elde bırak)
        state.change(t, -1)
        var best = dfsMax(state, weightOf, memo)
        state.change(t, 1)

        // 2) Bu taşı içeren her aday
        for (c in byTile[t]) {
            if (!fits(state, c)) continue
            apply(state, c, -1)
            val v = weightOf(c) + dfsMax(state, weightOf, memo)
            apply(state, c, +1)
            if (v > best) best = v
        }
        memo[k] = best
        return best
    }

    /** Kök değeri bilinen aramayı karar karar geri oynar ve seçilen adayları çıkarır. */
    private fun reconstructMax(
        state: SearchRack,
        target: Int,
        weightOf: (Candidate) -> Int,
        memo: HashMap<Any, Int>,
    ): List<Candidate> {
        val chosen = ArrayList<Candidate>()
        var remaining = target
        while (true) {
            val t = state.firstAvailable()
            if (t < 0) break
            // "Kullanma" dalı hedefi karşılıyor mu? (memo yaprakta boş olabilir → yeniden hesap)
            state.change(t, -1)
            val skipVal = memo[state.key()] ?: dfsMax(state, weightOf, memo)
            if (skipVal == remaining) continue
            state.change(t, 1)
            // Aday dalı: ağırlık + çocukdurum en iyi değeri == kalan hedef
            var used = false
            for (c in byTile[t]) {
                if (!fits(state, c)) continue
                apply(state, c, -1)
                val childBest = memo[state.key()] ?: dfsMax(state, weightOf, memo)
                if (weightOf(c) + childBest == remaining) {
                    chosen.add(c)
                    remaining -= weightOf(c)
                    used = true
                    break
                } else {
                    apply(state, c, +1)
                }
            }
            if (!used) {
                // Teorik olarak ulaşılmaz; savunmacı geri alma
                state.change(t, -1)
            }
        }
        return chosen
    }

    // ------------------------------------------------------ placement plan

    data class PlayPlan(val discard: Tile, val candidates: List<Candidate>)
    internal data class OpeningChoice(val bestPoints: Int, val plan: PlayPlan?)

    internal fun openingWithDiscard(discards: List<Tile>, minimumPoints: Int, required: Tile?): OpeningChoice {
        if (candidates.isEmpty()) return OpeningChoice(0, null)
        if (required == null) bestUnconstrainedOpening(discards, minimumPoints)?.let { return it }
        val memo = HashMap<Any, IntArray>()
        val scores = placementScores(SearchRack(), memo)
        val bestPoints = scores.max()
        // Every legal placement is in these scores and must leave at least one tile for discard.
        val upperCount = (scores.lastIndex - 1 downTo 1).firstOrNull { scores[it] >= minimumPoints }
        val upperBound = upperCount?.let { scores[it] to it }
        val plan = upperBound?.let { planAfterDiscard(discards, minimumPoints, required, memo, it) }
        return OpeningChoice(bestPoints, plan)
    }

    private fun bestUnconstrainedOpening(discards: List<Tile>, minimumPoints: Int): OpeningChoice? {
        if (discards.isEmpty()) return null
        val pointsBase = hand.total * 13 + 1
        val weight: (Candidate) -> Int = { it.laid * pointsBase + it.points }
        val memo = HashMap<Any, Int>()
        val state = SearchRack()
        val full = dfsMax(state, weight, memo)
        val fullPoints = full % pointsBase
        val bestPoints = if (fullPoints == maximumTilePoints(full / pointsBase)) fullPoints
            else maxScore { it.points }
        if (bestPoints < minimumPoints) return OpeningChoice(bestPoints, null)
        var best = 0
        var discard: Tile? = null
        for (tile in discards) {
            val index = indexOf(tile)
            state.change(index, -1)
            val candidate = dfsMax(state, weight, memo)
            state.change(index, 1)
            if (candidate > best) {
                best = candidate
                discard = tile
            }
            if (best == full) break
        }
        if (discard == null || best % pointsBase < minimumPoints) return null

        // The best discard leaves a plan that already meets the opening minimum.
        state.change(indexOf(discard), -1)
        return OpeningChoice(bestPoints, PlayPlan(discard, reconstructMax(state, best, weight, memo)))
    }

    private fun maximumTilePoints(laid: Int): Int {
        var remaining = laid
        var points = 0
        for (number in 13 downTo 1) {
            val concrete = TileColor.entries.sumOf { color -> hand.count(color, number) }
            val available = concrete + if (number == 13) hand.jokers else 0
            val used = minOf(remaining, available)
            points += used * number
            remaining -= used
            if (remaining == 0) break
        }
        return points
    }

    /** Reserve an actual discard, optionally committing the tile taken from the table. */
    fun planAfterDiscard(discards: List<Tile>, minimumPoints: Int, required: Tile? = null): PlayPlan? =
        planAfterDiscard(discards, minimumPoints, required, HashMap())

    private fun planAfterDiscard(
        discards: List<Tile>,
        minimumPoints: Int,
        required: Tile?,
        memo: HashMap<Any, IntArray>,
        upperBound: Pair<Int, Int>? = null,
    ): PlayPlan? {
        val state = SearchRack()
        var best: Pair<Int, Int>? = null
        var discard: Tile? = null
        var committed: Candidate? = null
        val requiredCandidates = required?.let { byTile[indexOf(it)] }

        fun consider(tile: Tile, fixed: Candidate?) {
            val fixedPoints = fixed?.points ?: 0
            val fixedCount = fixed?.laid ?: 0
            val scores = placementScores(state, memo)
            for (count in scores.lastIndex downTo 0) {
                val totalCount = count + fixedCount
                val points = scores[count]
                if (points == UNREACHABLE_SCORE || totalCount == 0) continue
                val totalPoints = points + fixedPoints
                if (totalPoints < minimumPoints) continue
                val current = best
                if (current == null || totalCount > current.second ||
                    (totalCount == current.second && totalPoints > current.first)
                ) {
                    best = totalPoints to totalCount
                    discard = tile
                    committed = fixed
                }
                break
            }
        }

        for (tile in discards) {
            val index = indexOf(tile)
            state.change(index, -1)
            if (requiredCandidates == null) {
                consider(tile, null)
            } else {
                for (candidate in requiredCandidates) {
                    if (!fits(state, candidate)) continue
                    apply(state, candidate, -1)
                    consider(tile, candidate)
                    apply(state, candidate, 1)
                }
            }
            state.change(index, 1)
            if (upperBound != null && best == upperBound) break
        }
        val tile = discard ?: return null
        val target = checkNotNull(best)
        state.change(indexOf(tile), -1)
        val fixed = committed ?: return PlayPlan(tile, reconstructPlacement(state, target, memo))
        apply(state, fixed, -1)
        val remaining = (target.first - fixed.points) to (target.second - fixed.laid)
        return PlayPlan(tile, listOf(fixed) + reconstructPlacement(state, remaining, memo))
    }

    private fun indexOf(tile: Tile): Int = when (tile) {
        is Tile.Concrete -> TileCounts.index(tile.color, tile.number)
        Tile.Joker -> TileCounts.JOKER_INDEX
    }

    /** Test whether the drawn tile can be used in a set while leaving a legal discard. */
    fun canPlayDrawnTile(drawn: Tile, discards: List<Tile>, minimumPoints: Int): Boolean {
        val state = SearchRack()
        val memo = HashMap<Any, Int>()
        val score: (Candidate) -> Int = { it.points }
        val index = indexOf(drawn)
        for (discard in discards) {
            val discardIndex = indexOf(discard)
            state.change(discardIndex, -1)
            for (candidate in byTile[index]) {
                if (!fits(state, candidate)) continue
                apply(state, candidate, -1)
                val total = candidate.points + dfsMax(state, score, memo)
                apply(state, candidate, 1)
                if (total >= minimumPoints) return true
            }
            state.change(discardIndex, 1)
        }
        return false
    }

    fun bestDiscard(discards: List<Tile>, weight: (Candidate) -> Int): Tile? {
        val state = SearchRack()
        val memo = HashMap<Any, Int>()
        return discards.maxByOrNull { discard ->
            val index = indexOf(discard)
            state.change(index, -1)
            val score = dfsMax(state, weight, memo)
            state.change(index, 1)
            score
        }
    }

    /** For a fixed number of tiles laid, any lower score can never improve the placement. */
    private fun placementScores(state: SearchRack, memo: HashMap<Any, IntArray>): IntArray {
        val t = state.firstAvailable()
        if (t < 0) return EMPTY_SCORES
        val k = state.key()
        memo[k]?.let { return it }
        checkSearch()

        state.change(t, -1)
        val skipped = placementScores(state, memo)
        val scores = skipped.copyOf(skipped.size + 1)
        scores[scores.lastIndex] = UNREACHABLE_SCORE
        state.change(t, 1)
        for (c in byTile[t]) {
            if (!fits(state, c)) continue
            apply(state, c, -1)
            val child = placementScores(state, memo)
            for (laid in child.indices) {
                val points = child[laid]
                if (points != UNREACHABLE_SCORE) {
                    val totalLaid = laid + c.laid
                    scores[totalLaid] = maxOf(scores[totalLaid], points + c.points)
                }
            }
            apply(state, c, +1)
        }
        memo[k] = scores
        return scores
    }

    /** Reconstruct the chosen score and tile count in the same order as the search. */
    private fun reconstructPlacement(
        state: SearchRack,
        target: Pair<Int, Int>,
        memo: HashMap<Any, IntArray>,
    ): List<Candidate> {
        val chosen = ArrayList<Candidate>()
        var p = target.first
        var l = target.second
        while (true) {
            val t = state.firstAvailable()
            if (t < 0) break
            // "Kullanma" dalı (memo yaprakta boş olabilir → yeniden hesap)
            state.change(t, -1)
            val skipScore = placementScores(state, memo).getOrElse(l) { UNREACHABLE_SCORE }
            if (skipScore == p) continue
            state.change(t, 1)
            var used = false
            for (c in byTile[t]) {
                if (!fits(state, c)) continue
                apply(state, c, -1)
                val remaining = placementScores(state, memo).getOrElse(l - c.laid) { UNREACHABLE_SCORE }
                if (remaining == p - c.points) {
                    chosen.add(c)
                    p -= c.points
                    l -= c.laid
                    used = true
                    break
                } else {
                    apply(state, c, +1)
                }
            }
            if (!used) {
                state.change(t, -1)
            }
        }
        return chosen
    }

}
