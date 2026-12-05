package com.okey101.assistant.engine

/**
 * Materialize edilmiş per/grup: jokerlerin NEYİ temsil ettiği kesinleşmiş hâl.
 *
 * [ResolvedTile.represents] hem geçerlilik hem puanlamanın temelidir:
 * açılışta okey, temsil ettiği taşın puanını alır.
 */
data class ResolvedTile(val underlying: Tile, val represents: Tile.Concrete) {
    override fun toString(): String = if (underlying == Tile.Joker) "★(${represents})" else represents.toString()
}

sealed class ResolvedSet {
    abstract val tiles: List<ResolvedTile>

    /** Konan taş sayısı. */
    open val laid: Int get() = tiles.size

    /** Açılış puanı: temsil edilen değerlerin toplamı. */
    abstract val points: Int

    data class Run(override val tiles: List<ResolvedTile>) : ResolvedSet() {
        override val points: Int get() = tiles.sumOf { it.represents.number }

        override fun toString(): String = tiles.joinToString("-") { it.represents.toString() }
    }

    data class Group(override val tiles: List<ResolvedTile>) : ResolvedSet() {
        override val points: Int get() = tiles.sumOf { it.represents.number }

        override fun toString(): String = tiles.joinToString("-") { it.represents.toString() }
    }

    /** Panel için okunur açıklama: joker yerine koyduğu taşla birlikte. */
    fun describe(): String = "${toString()} (${points}p)"
}

/**
 * Kural kontrolü — jeneratör çıktısını ve elle kurulan setleri doğrulamak için.
 */
fun ResolvedSet.validate(config: RuleConfig): Boolean {
    if (tiles.size < 3) return false
    val jokerCount = tiles.count { it.underlying == Tile.Joker }
    if (jokerCount == tiles.size && !config.allowJokersOnlySet) return false
    return when (this) {
        is ResolvedSet.Run -> {
            val color = tiles.first().represents.color
            if (tiles.any { it.represents.color != color }) return false
            val nums = tiles.map { it.represents.number }
            if (nums.toSet().size != nums.size) return false
            if (!config.allowWrap131) {
                val first = nums.first()
                nums == (first until first + nums.size).toList()
            } else {
                // Dairesel ardışıklık: her ardışık çift 1 artar (13→1 sarar)
                nums.zipWithNext().all { (a, b) -> b == (a % 13) + 1 }
            }
        }
        is ResolvedSet.Group -> {
            if (tiles.size > 4) return false
            val n = tiles.first().represents.number
            if (tiles.any { it.represents.number != n }) return false
            if (jokerCount > config.maxJokersInGroup) return false
            tiles.map { it.represents.color }.toSet().size == tiles.size
        }
    }
}
