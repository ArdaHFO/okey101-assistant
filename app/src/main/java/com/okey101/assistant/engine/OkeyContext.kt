package com.okey101.assistant.engine

/**
 * Gösterge bağlamı: okey taşını belirler ve ham okumaları normalize eder.
 *
 *  - okey = göstergenin BİR fazlası, aynı renk (gösterge 13 → okey 1)
 *  - gerçek okey taşları (görünüşü okey değerinde olan taşlar) → [Tile.Joker]
 *  - sahte okeyler → somut okey taşı (ör. gösterge K5 → sahte okey = somut K6)
 *
 * Dikkat: göstergenin 13→1 sarması her zaman geçerlidir; bu, serideki 12-13-1
 * kuralından ([RuleConfig.allowWrap131]) farklı bir kuraldır.
 */
class OkeyContext private constructor(
    val indicator: Tile.Concrete,
    val okeyTile: Tile.Concrete,
) {
    fun normalize(raw: RawTile): Tile = when (raw) {
        is RawTile.Concrete -> {
            val t = Tile.concrete(raw.color, raw.number)
            if (t == okeyTile) Tile.Joker else t
        }
        RawTile.OkeyFace -> Tile.Joker
        RawTile.FalseOkeyFace -> okeyTile
    }

    fun normalizeAll(raws: List<RawTile>): List<Tile> = raws.map { normalize(it) }

    companion object {
        /** Göstergeden bağlam üret. */
        fun fromIndicator(indicator: Tile.Concrete): OkeyContext {
            val nextNumber = if (indicator.number == 13) 1 else indicator.number + 1
            return OkeyContext(indicator, Tile.concrete(indicator.color, nextNumber))
        }

        /** Ham gösterge okumasından bağlam üret; gösterge somut taş değilse null. */
        fun fromRawIndicator(raw: RawTile?): OkeyContext? =
            (raw as? RawTile.Concrete)?.let { fromIndicator(Tile.concrete(it.color, it.number)) }
    }
}
