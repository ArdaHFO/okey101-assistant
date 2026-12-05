package com.okey101.assistant.engine

/**
 * El çokluğu: 52 somut taş (4 renk × 13 sayı) sayıları + okey sayısı.
 *
 * Arama sırasında geri-almeli (backtracking) mutate/restore edilir;
 * gerektiğinde [copyOf] ile bağımsız kopya alınır.
 */
class TileCounts private constructor(
    private val counts: IntArray,
    internal var jokers: Int,
) {
    constructor() : this(IntArray(TILE_KINDS), 0)

    /** Eldeki toplam taş sayısı. */
    val total: Int get() = counts.sum() + jokers

    fun count(color: TileColor, number: Int): Int = counts[index(color, number)]

    fun count(tile: Tile): Int = when (tile) {
        is Tile.Concrete -> count(tile.color, tile.number)
        Tile.Joker -> jokers
    }

    fun countAt(idx: Int): Int = counts[idx]

    fun addAt(idx: Int, delta: Int) {
        counts[idx] += delta
    }

    fun addJokers(delta: Int) {
        jokers += delta
    }

    internal fun adjust(tile: Tile, delta: Int) {
        when (tile) {
            is Tile.Concrete -> addAt(index(tile.color, tile.number), delta)
            Tile.Joker -> addJokers(delta)
        }
    }

    fun copyOf(): TileCounts = TileCounts(counts.copyOf(), jokers)

    /** Memo anahtarı: sayı dizisinin sıkıştırılmış gösterimi. */
    fun key(): String {
        val sb = StringBuilder(TILE_KINDS + 2)
        for (c in counts) sb.append(c.toChar())
        sb.append(jokers.toChar())
        return sb.toString()
    }

    /** Görüntüleme için taş listesi (renk ve sayı sırasıyla). */
    fun tiles(): List<Tile> {
        val out = ArrayList<Tile>(total)
        for (color in TileColor.values()) {
            for (n in 1..13) {
                repeat(count(color, n)) { out.add(Tile.concrete(color, n)) }
            }
        }
        repeat(jokers) { out.add(Tile.Joker) }
        return out
    }

    /** Tekrarları olmayan taş listesi (atış adayları için). */
    fun uniqueTiles(): List<Tile> {
        val out = LinkedHashSet<Tile>()
        for (color in TileColor.values()) {
            for (n in 1..13) {
                if (count(color, n) > 0) out.add(Tile.concrete(color, n))
            }
        }
        if (jokers > 0) out.add(Tile.Joker)
        return out.toList()
    }

    companion object {
        const val TILE_KINDS = 52
        const val JOKER_INDEX = TILE_KINDS // aramada okey için sanal indeks

        fun index(color: TileColor, number: Int): Int = color.ordinal * 13 + (number - 1)

        fun of(tiles: List<Tile>): TileCounts {
            val tc = TileCounts()
            for (t in tiles) {
                when (t) {
                    is Tile.Concrete -> tc.counts[index(t.color, t.number)]++
                    Tile.Joker -> tc.jokers++
                }
            }
            return tc
        }
    }
}
