package com.okey101.assistant.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Per/grup geçerlilik kuralları ve aday üretimi testleri. */
class SetRulesTest {

    private val cfg = RuleConfig.DEFAULT

    private fun hand(vararg specs: String): TileCounts =
        TileCounts.of(specs.map { if (it == "O") Tile.Joker else concrete(it) })

    private fun concrete(spec: String): Tile.Concrete =
        Tile.concrete(colorOf(spec[0]), spec.substring(1).toInt())

    private fun colorOf(ch: Char): TileColor = TileColor.values().first { it.letter == ch.toString() }

    // ------------------------------------------------------------- seriler

    @Test
    fun `ayni renk uclu seri uretilir`() {
        val sets = SetGenerator(cfg).completeSets(hand("K5", "K6", "K7"))
        assertTrue(sets.any { it is ResolvedSet.Run && it.toString() == "K5-K6-K7" })
    }

    @Test
    fun `aradaki eksik tasi okey doldurur ve puan temsil edilen tastir`() {
        val sets = SetGenerator(cfg).completeSets(hand("K5", "O", "K7"))
        val run = sets.filterIsInstance<ResolvedSet.Run>().first { it.toString() == "K5-K6-K7" }
        assertEquals(18, run.points) // 5 + 6(okey temsili) + 7
        assertTrue(run.validate(cfg))
        assertEquals(1, run.tiles.count { it.underlying == Tile.Joker })
    }

    @Test
    fun `on ucten bire sarma varsayilan olarak kapalidir`() {
        val sets = SetGenerator(cfg).completeSets(hand("K12", "K13", "K1"))
        assertTrue(sets.none { it is ResolvedSet.Run })

        val wrapped = SetGenerator(RuleConfig(allowWrap131 = true))
            .completeSets(hand("K12", "K13", "K1"))
        assertTrue(wrapped.filterIsInstance<ResolvedSet.Run>().any { it.toString() == "K12-K13-K1" })
    }

    @Test
    fun `iki okey arka arkaya seride kullanilabilir`() {
        // J J K7 → J=K5, J=K6
        val sets = SetGenerator(cfg).completeSets(hand("O", "O", "K7"))
        val run = sets.filterIsInstance<ResolvedSet.Run>().first { it.toString() == "K5-K6-K7" }
        assertTrue(run.validate(cfg))
        assertEquals(2, run.tiles.count { it.underlying == Tile.Joker })
    }

    // ------------------------------------------------------------- gruplar

    @Test
    fun `ayni sayi farkli renk grup uretilir`() {
        val sets = SetGenerator(cfg).completeSets(hand("K7", "M7", "S7"))
        // Grup gösterimi renk enum sırasıyla: Kırmızı, Siyah, Mavi, Sarı
        assertTrue(sets.filterIsInstance<ResolvedSet.Group>().any { it.toString() == "K7-S7-M7" })
    }

    @Test
    fun `ayni renkten ikisi grup olamaz`() {
        val sets = SetGenerator(cfg).completeSets(hand("K7", "K7", "M7"))
        assertTrue(sets.none { it is ResolvedSet.Group })
    }

    @Test
    fun `grupta okey siniri ayarlanabilir`() {
        // Varsayılan: grupta en fazla 1 okey
        val one = SetGenerator(cfg).completeSets(hand("K7", "O", "O"))
        assertTrue(one.filterIsInstance<ResolvedSet.Group>().none {
            it.tiles.count { t -> t.underlying == Tile.Joker } >= 2
        })

        val two = SetGenerator(RuleConfig(maxJokersInGroup = 2)).completeSets(hand("K7", "O", "O"))
        assertTrue(two.filterIsInstance<ResolvedSet.Group>().any {
            it.tiles.count { t -> t.underlying == Tile.Joker } == 2
        })
    }

    @Test
    fun `dortlu grupta bir okey eksiği renk olarak kullanilir`() {
        val sets = SetGenerator(cfg).completeSets(hand("K7", "M7", "S7", "O"))
        val group = sets.filterIsInstance<ResolvedSet.Group>().first { it.tiles.size == 4 }
        assertTrue(group.validate(cfg))
        assertEquals(28, group.points) // 7 × 4
    }

    // ----------------------------------------------------- sadece okeyler

    @Test
    fun `sadece okeyden per varsayilan olarak acilmaz`() {
        val sets = SetGenerator(cfg).completeSets(hand("O", "O", "O"))
        assertTrue(sets.isEmpty())
    }

    @Test
    fun `sadece okey per izinliyse uretilir`() {
        val sets = SetGenerator(RuleConfig(allowJokersOnlySet = true)).completeSets(hand("O", "O", "O"))
        assertTrue(sets.isNotEmpty())
        assertTrue(sets.all { it.validate(RuleConfig(allowJokersOnlySet = true)) })
    }

    // ------------------------------------------------------ validate fonksiyonu

    @Test
    fun `validate gecersiz yapilari reddeder`() {
        fun resolved(spec: String, representsSpec: String): ResolvedTile {
            val underlying = if (spec == "O") Tile.Joker else Tile.concrete(colorOf(spec[0]), spec.substring(1).toInt())
            return ResolvedTile(underlying, Tile.concrete(colorOf(representsSpec[0]), representsSpec.substring(1).toInt()))
        }

        // Ardışık olmayan seri
        val gapRun = ResolvedSet.Run(listOf(resolved("K5", "K5"), resolved("K6", "K6"), resolved("K8", "K8")))
        assertFalse(gapRun.validate(cfg))

        // Aynı taştan iki kez içeren seri
        val dupRun = ResolvedSet.Run(listOf(resolved("K5", "K5"), resolved("K5", "K5"), resolved("K6", "K6")))
        assertFalse(dupRun.validate(cfg))

        // Aynı renkten iki taşlı grup
        val dupGroup = ResolvedSet.Group(listOf(resolved("K7", "K7"), resolved("K7", "K7"), resolved("M7", "M7")))
        assertFalse(dupGroup.validate(cfg))

        // Tamamen okeyden seri
        val allJoker = ResolvedSet.Run(listOf(resolved("O", "K5"), resolved("O", "K6"), resolved("O", "K7")))
        assertFalse(allJoker.validate(cfg))
        assertTrue(allJoker.validate(RuleConfig(allowJokersOnlySet = true)))
    }
}
