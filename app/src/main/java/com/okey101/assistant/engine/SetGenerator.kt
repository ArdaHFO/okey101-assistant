package com.okey101.assistant.engine

/**
 * Arama adayı: bir komple per/grup veya yarı birim + kullandığı taş çoklukları.
 */
class Candidate(
    val set: ResolvedSet?,
    val unit: PartialUnit?,
    val usedTiles: IntArray, // 52 somut yuva
    val usedJokers: Int,
    val laid: Int,
    val points: Int,
) {
    internal val usedTileIndices: IntArray = usedTiles.indices.filter { usedTiles[it] > 0 }.toIntArray()
}

/**
 * Potansiyel puanlama için yarı birimler (atış/çekme kararlarının ölçüsü).
 * Tamamlanabilir ama henüz per olmayan yapılar küçük kredi alır.
 */
sealed class PartialUnit {
    abstract val tiles: List<Tile.Concrete>
    abstract val weight: Int

    /** Ardışık aynı renk ikili (n, n+1). */
    data class RunPair(val a: Tile.Concrete, val b: Tile.Concrete) : PartialUnit() {
        override val tiles: List<Tile.Concrete> get() = listOf(a, b)
        override val weight: Int get() = 6
        override fun toString(): String = "$a-$b"
    }

    /** Aynı renk bir atımlık ikili (n, n+2). */
    data class RunGap(val a: Tile.Concrete, val b: Tile.Concrete) : PartialUnit() {
        override val tiles: List<Tile.Concrete> get() = listOf(a, b)
        override val weight: Int get() = 4
        override fun toString(): String = "$a..$b"
    }

    /** Aynı sayı farklı renk ikili. */
    data class GroupPair(val a: Tile.Concrete, val b: Tile.Concrete) : PartialUnit() {
        override val tiles: List<Tile.Concrete> get() = listOf(a, b)
        override val weight: Int get() = 6
        override fun toString(): String = "$a+$b"
    }

    /** Boşta duran okey taşı — esneklik kredisi. */
    object JokerUnit : PartialUnit() {
        override val tiles: List<Tile.Concrete> get() = emptyList()
        override val weight: Int get() = 12
        override fun toString(): String = "★"
    }
}

/** Bir komple seti arama adayına çevirir. */
fun ResolvedSet.toCandidate(): Candidate {
    val used = IntArray(52)
    var usedJokers = 0
    for (t in tiles) {
        when (val u = t.underlying) {
            is Tile.Concrete -> used[TileCounts.index(u.color, u.number)]++
            Tile.Joker -> usedJokers++
        }
    }
    return Candidate(this, null, used, usedJokers, laid, points)
}

/** Bir yarı birimi arama adayına çevirir. */
fun PartialUnit.toCandidate(): Candidate {
    val used = IntArray(52)
    for (t in tiles) used[TileCounts.index(t.color, t.number)]++
    val usedJokers = if (this is PartialUnit.JokerUnit) 1 else 0
    return Candidate(null, this, used, usedJokers, 0, 0)
}

/**
 * Eldeki tüm geçerli per/grup adaylarını ve yarı birimlerini üretir.
 *
 * Seri üretimi: her (renk, başlangıç, uzunluk) aralığı için eksik taşlar
 * okeylerle doldurulur ve mevcut bir taş gerektiğinde başka bir per için ayrılabilir.
 *
 * Grup üretimi: sayı × mevcut renklerin alt kümeleri + sınırda okey.
 */
class SetGenerator(private val config: RuleConfig) {
    private companion object {
        private fun spans(wrap: Boolean): List<List<Int>> = buildList {
            for (start in 1..13) {
                val maxLength = if (wrap) 13 else 14 - start
                for (length in 3..maxLength) {
                    add(List(length) { i -> (start - 1 + i) % 13 + 1 })
                }
            }
        }

        val orderedSpans = spans(wrap = false)
        val wrappedSpans = spans(wrap = true)
    }

    /** Eldeki tüm geçerli komple per/grup adayları. */
    fun completeSets(hand: TileCounts): List<ResolvedSet> {
        if (hand.total < 3) return emptyList()
        val out = ArrayList<ResolvedSet>()
        out.addAll(runs(hand))
        out.addAll(groups(hand))
        return out
    }

    /** Potansiyel puanlama için yarı birimler. */
    fun partialUnits(hand: TileCounts): List<PartialUnit> {
        val out = ArrayList<PartialUnit>()
        if (hand.jokers > 0) out.add(PartialUnit.JokerUnit)
        for (color in TileColor.values()) {
            for (n in 1..12) {
                if (hand.count(color, n) > 0 && hand.count(color, n + 1) > 0) {
                    out.add(PartialUnit.RunPair(Tile.concrete(color, n), Tile.concrete(color, n + 1)))
                }
                if (n <= 11 && hand.count(color, n) > 0 && hand.count(color, n + 2) > 0) {
                    out.add(PartialUnit.RunGap(Tile.concrete(color, n), Tile.concrete(color, n + 2)))
                }
            }
        }
        for (n in 1..13) {
            val present = TileColor.values().filter { hand.count(it, n) > 0 }
            for (i in present.indices) {
                for (j in i + 1 until present.size) {
                    out.add(PartialUnit.GroupPair(Tile.concrete(present[i], n), Tile.concrete(present[j], n)))
                }
            }
        }
        return out
    }

    // ---------------------------------------------------------------- runs

    private fun runs(hand: TileCounts): List<ResolvedSet> {
        val out = ArrayList<ResolvedSet>()
        val jokerAvail = hand.jokers
        val spans = if (config.allowWrap131) wrappedSpans else orderedSpans
        for (color in TileColor.values()) {
            for (span in spans) tryAddRun(hand, color, span, jokerAvail, out)
        }
        return out
    }

    private fun tryAddRun(
        hand: TileCounts,
        color: TileColor,
        span: List<Int>,
        jokerAvail: Int,
        out: MutableList<ResolvedSet>,
    ) {
        var missingMask = 0
        var missingCount = 0
        for (number in span) {
            if (hand.count(color, number) != 0) continue
            missingCount++
            if (missingCount > jokerAvail) return
            missingMask = missingMask or (1 shl number)
        }

        fun addRun(firstSubstitute: Int = 0, secondSubstitute: Int = 0) {
            if (missingCount + (if (firstSubstitute == 0) 0 else 1) +
                (if (secondSubstitute == 0) 0 else 1) == span.size && !config.allowJokersOnlySet
            ) return
            val tiles = span.map { number ->
                val represented = Tile.concrete(color, number)
                val useJoker = (missingMask and (1 shl number)) != 0 ||
                    number == firstSubstitute || number == secondSubstitute
                ResolvedTile(if (useJoker) Tile.Joker else represented, represented)
            }
            out.add(ResolvedSet.Run(tiles))
        }

        addRun()
        // There are two real jokers in a physical hand. A joker can also replace a held
        // number so that the physical copy remains available for another set.
        val flexible = minOf(jokerAvail, 2) - missingCount
        if (flexible <= 0) return
        val present = span.filter { (missingMask and (1 shl it)) == 0 }
        for ((i, number) in present.withIndex()) {
            addRun(number)
            if (flexible == 2) {
                for (j in i + 1 until present.size) addRun(number, present[j])
            }
        }
    }

    // -------------------------------------------------------------- groups

    private fun groups(hand: TileCounts): List<ResolvedSet> {
        val out = ArrayList<ResolvedSet>()
        val colors = TileColor.values()
        val jokerMax = minOf(hand.jokers, config.maxJokersInGroup)
        for (n in 1..13) {
            val present = colors.filter { hand.count(it, n) > 0 }
            if (present.isEmpty()) continue
            val maskCount = 1 shl present.size
            for (mask in 1 until maskCount) { // 0 mask = sadece okey → jenerasyon dışı
                val chosen = present.filterIndexed { i, _ -> (mask shr i) and 1 == 1 }
                if (chosen.isEmpty()) continue
                for (j in 0..jokerMax) {
                    val size = chosen.size + j
                    if (size < 3) continue
                    if (size > 4) break
                    val missingColors = colors.filter { c -> chosen.none { it == c } }
                    if (missingColors.size < j) continue
                    val jokerColors = missingColors.take(j)
                    val tiles = ArrayList<ResolvedTile>(size)
                    for (c in chosen) {
                        val t = Tile.concrete(c, n)
                        tiles.add(ResolvedTile(t, t))
                    }
                    for (c in jokerColors) {
                        tiles.add(ResolvedTile(Tile.Joker, Tile.concrete(c, n)))
                    }
                    out.add(ResolvedSet.Group(tiles))
                }
            }
        }
        return out
    }
}
