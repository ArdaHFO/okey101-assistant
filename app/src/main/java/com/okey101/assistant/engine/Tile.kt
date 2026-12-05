package com.okey101.assistant.engine

/**
 * Okey taşı modeli.
 *
 * - [Tile.Concrete]: renk + sayı (1..13)
 * - [Tile.Joker]:    gerçek okey taşı (göstergenin bir fazlası) — her taşı temsil edebilir
 *
 * Sahte okey burada YOK: [OkeyContext] sahte okeyleri normalizasyonda
 * somut okey taşına çevirir (ör. gösterge K5 → sahte okey = somut K6).
 */
sealed class Tile {

    /** Somut taş: renk + sayı (1..13). */
    data class Concrete(val color: TileColor, val number: Int) : Tile() {
        init {
            require(number in 1..13) { "Taş sayısı 1..13 aralığında olmalı: $number" }
        }

        override fun toString(): String = "${color.letter}$number"
    }

    /** Gerçek okey taşı — joker. */
    object Joker : Tile() {
        override fun toString(): String = "★"
    }

    companion object {
        fun concrete(color: TileColor, number: Int): Concrete = Concrete(color, number)
    }
}

/** Taş renkleri. [TileColor.letter] panel gösterimi için Türkçe kısaltmadır. */
enum class TileColor(val letter: String, val label: String) {
    RED("K", "Kırmızı"),
    BLACK("S", "Siyah"),
    BLUE("M", "Mavi"),
    YELLOW("Y", "Sarı");
}

/**
 * Ekrandan okunan HAM taş — [OkeyContext] normalizasyonundan önce bu tipte gelir.
 */
sealed class RawTile {
    data class Concrete(val color: TileColor, val number: Int) : RawTile() {
        override fun toString(): String = "${color.letter}$number"
    }

    /** Okey (joker) yüzü gören taş. */
    object OkeyFace : RawTile() {
        override fun toString(): String = "Okey"
    }

    /** Sahte okey yüzü gören taş. */
    object FalseOkeyFace : RawTile() {
        override fun toString(): String = "Sahte"
    }
}
