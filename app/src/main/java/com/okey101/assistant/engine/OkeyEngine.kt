package com.okey101.assistant.engine

/** Motor girdisi: ekran okumasından üretilen oyun durumu. */
data class GameState(
    /** Ham okumalar (normalizasyon öncesi). */
    val hand: List<RawTile>,
    /** Gösterge okuması. Somut taş olmalı; değilse motor uyarı verir. */
    val indicator: RawTile?,
    /** Açılış yapıldı mı? (panel düğmesiyle güncellenir; yeni masada sıfırlanır) */
    val opened: Boolean = false,
    /** Çöpteki en üst taş (okunabildiyse). */
    val discardTop: RawTile? = null,
    /**
     * Bu turdaki HAM kutu sayısı (okunamayan "?" taşlar için faz telafisi).
     * Bazı taşlar okunamadığında normalize el 21 görünse de gerçekte 22 olabilir.
     */
    val handSizeHint: Int? = null,
    /**
     * Sıra ipucu: görüntüdeki taş sayısı değişimlerinden [TurnTracker] üretir.
     * Verilirse taş sayısı sezgiseli yerine bu kullanılır (açılış sonrası el
     * 21'in altına inse de sıra doğru kalır).
     */
    val phaseHint: Phase? = null,
    val requiredPlacement: RawTile? = null,
)

/** WAITING_TURN bekleme, DRAW doğrulanmış çekiş sırası, PLAY eldeki hamle sırası. */
enum class Phase { WAITING_TURN, DRAW, PLAY, IRREGULAR }

/** 101 açılış planı: konulacak setler + toplam puan. */
data class OpeningPlan(
    val sets: List<ResolvedSet>,
    val points: Int,
    val laidCount: Int,
)

/** Atış önerisinin gerekçesi (panelde metne çevrilir). */
sealed class DiscardReason {
    object OpeningPlanKept : DiscardReason()
    object KeepsBestPotential : DiscardReason()
    object OpenedMaximizeLaid : DiscardReason()
    object JokerNeverDiscarded : DiscardReason()
    object None : DiscardReason()
}

/** Motor çıktısı: tüm tavsiyeler. */
data class Analysis(
    val ok: Boolean,
    val warning: String? = null,
    val okeyTile: Tile.Concrete? = null,
    val handTiles: List<Tile> = emptyList(),
    val handSize: Int = 0,
    val phase: Phase = Phase.IRREGULAR,
    /** Bilgi: elin en iyi dizilimi (en çok taş + en yüksek puan). */
    val bestSets: List<ResolvedSet> = emptyList(),
    val leftovers: List<Tile> = emptyList(),
    /** Eli potansiyel puanı (atış/çekme kararlarının ölçüsü). */
    val potential: Int = 0,
    /** Açılış durumu. */
    val opened: Boolean = false,
    val canOpen: Boolean = false,
    /** Açılmamışken ulaşılabilen en yüksek açılış puanı. */
    val bestOpeningPoints: Int = 0,
    val openingPlan: OpeningPlan? = null,
    /** Hamle önerileri. */
    val discard: Tile? = null,
    val discardReason: DiscardReason = DiscardReason.None,
    /** null = çöp üstü okunamadı / şu an uygulanamaz. */
    val drawFromDiscard: Boolean? = null,
    /** Çöpü almanın kazancı (101 tetiklenirse 1.000.000+). */
    val drawGain: Int = 0,
)

/**
 * Okey 101 tavsiye motoru — tamamen deterministik, çevrimdışı.
 *
 * Akış: gösterge → normalizasyon → aday üretimi → paketleme araması → tavsiye.
 *
 * Tavsiyeler:
 *  - 22 taşta (hamle sırası): 101 açılışı varsa açılış planı + AT; yoksa potansiyeli
 *    en çok koruyan AT. Açılmışsa en çok taş koyma + AT.
 *  - 21 taşta (sıra beklenir): çöp üst taşını alma kazancı ≥ eşikse "ÇÖPTEN AL".
 */
class OkeyEngine(val config: RuleConfig = RuleConfig.DEFAULT) {

    /** Çöpü almak için gereken minimum potansiyel kazanç. */
    private val drawGainThreshold = 6

    fun analyze(state: GameState): Analysis = analyze(state, includeDetails = true)

    /** Compute the same move without the optional explanation and alternative partitions. */
    fun analyzeLive(state: GameState): Analysis = analyze(state, includeDetails = false)

    internal fun analyzeLive(state: GameState, checkCurrent: () -> Unit): Analysis =
        analyze(state, includeDetails = false, checkCurrent = checkCurrent)

    private fun analyze(state: GameState, includeDetails: Boolean, checkCurrent: (() -> Unit)? = null): Analysis {
        val ctx = OkeyContext.fromRawIndicator(state.indicator)
        val hasFalseOkey = state.hand.any { it == RawTile.FalseOkeyFace }

        // Sahte okey + gösterge yok → kesin çözüm imkânsız
        if (ctx == null && hasFalseOkey) {
            return Analysis(
                ok = false,
                warning = "Gösterge okunamadı; sahte okey taşı çözümlenemedi. Gösterge bölgesini kontrol edin.",
                handSize = state.hand.size,
            )
        }

        val handTiles = state.hand.map { raw ->
            ctx?.normalize(raw)
                ?: when (raw) {
                    is RawTile.Concrete -> Tile.concrete(raw.color, raw.number)
                    RawTile.OkeyFace -> Tile.Joker
                    RawTile.FalseOkeyFace -> Tile.Joker // ctx yoksa buraya ulaşılmaz; savunmacı
                }
        }
        val counts = TileCounts.of(handTiles)
        val gen = SetGenerator(config)

        val phase = state.phaseHint ?: when {
            // Ham kutu ipucu önceliklidir: okunamayan "?" taşlar normalize sayıyı düşürebilir
            state.handSizeHint == 22 -> Phase.PLAY
            state.handSizeHint == 21 -> Phase.WAITING_TURN
            counts.total == 21 -> Phase.WAITING_TURN
            counts.total == 22 -> Phase.PLAY
            else -> Phase.IRREGULAR
        }

        if (!includeDetails && phase == Phase.DRAW) return liveDraw(state, ctx, handTiles, counts, gen, checkCurrent)

        val complete = gen.completeSets(counts).map { it.toCandidate() }
        val potential = if (includeDetails || phase != Phase.PLAY) potentialOf(counts, complete) else 0
        val search = PartitionSearch(counts, complete, checkCurrent)
        val discards = legalDiscards(counts)
        val required = state.requiredPlacement?.let { ctx?.normalize(it) }.takeIf { phase == Phase.PLAY }
        val liveOpening = if (!includeDetails && phase == Phase.PLAY && !state.opened) {
            search.openingWithDiscard(discards, config.minOpeningPoints, required)
        } else null
        val bestOpeningPoints = if (state.opened) 0 else liveOpening?.bestPoints ?: search.maxScore { it.points }
        val play = when {
            liveOpening != null -> liveOpening.plan
            phase == Phase.PLAY && (state.opened || bestOpeningPoints >= config.minOpeningPoints) ->
                search.planAfterDiscard(discards, if (state.opened) 0 else config.minOpeningPoints, required)
            else -> null
        }

        val bestCandidates = if (phase == Phase.PLAY && (state.opened || !includeDetails)) {
            play?.candidates.orEmpty()
        } else {
            search.maxWeight { c -> c.laid * 1000 + c.points }.second
        }
        val bestSets = bestCandidates.mapNotNull { it.set }
        val leftovers = if (includeDetails) leftoversOf(counts, bestCandidates) else emptyList()
        val openingPlan = play?.takeUnless { state.opened }?.let {
            val sets = it.candidates.mapNotNull { candidate -> candidate.set }
            OpeningPlan(sets, sets.sumOf { set -> set.points }, sets.sumOf { set -> set.laid })
        }
        val canOpen = openingPlan != null
        val warning = when {
            ctx == null -> "Gösterge okunamadı."
            required != null && play == null -> "Yerden alınan $required taşıyla geçerli per bulunamadı."
            !state.opened && phase == Phase.PLAY && bestOpeningPoints >= config.minOpeningPoints && !canOpen ->
                "Atışa yer bırakan bir açılış planı bulunamadı."
            else -> null
        }
        val discard = when {
            phase != Phase.PLAY -> null
            play != null -> play.discard
            required != null -> null
            else -> PartitionSearch(counts, complete + gen.partialUnits(counts).map { it.toCandidate() }, checkCurrent)
                .bestDiscard(discards, ::potentialWeight)
        }
        val discardReason = when {
            phase != Phase.PLAY || (required != null && play == null) -> DiscardReason.None
            discards.isEmpty() -> DiscardReason.JokerNeverDiscarded
            canOpen -> DiscardReason.OpeningPlanKept
            state.opened -> DiscardReason.OpenedMaximizeLaid
            else -> DiscardReason.KeepsBestPotential
        }

        val discardTop = state.discardTop
        var drawFromDiscard: Boolean? = if (phase == Phase.DRAW) false else null
        var drawGain = 0
        if ((phase == Phase.DRAW || phase == Phase.WAITING_TURN) && discardTop != null) {
            val drawnTile = normalizeDiscard(discardTop, ctx)
            if (drawnTile != null && (phase != Phase.DRAW || counts.count(drawnTile) < 2)) {
                val hPlus = counts.copyOf()
                hPlus.adjust(drawnTile, 1)
                val plusComplete = gen.completeSets(hPlus).map { it.toCandidate() }
                val plusSearch = PartitionSearch(hPlus, plusComplete)
                val gain = potentialOf(hPlus, plusComplete) - potential
                if (phase == Phase.DRAW) {
                    val minimum = if (state.opened) 0 else config.minOpeningPoints
                    val canUse = plusSearch.canPlayDrawnTile(drawnTile, legalDiscards(hPlus), minimum)
                    drawFromDiscard = canUse && (!state.opened || gain >= drawGainThreshold)
                    drawGain = if (drawFromDiscard && !state.opened) gain + 1_000_000 else gain
                } else {
                    // Before the turn is confirmed this estimate is only informational.
                    val improvesOpening = !state.opened && bestOpeningPoints < config.minOpeningPoints &&
                        plusSearch.maxScore { it.points } >= config.minOpeningPoints
                    drawGain = gain + if (improvesOpening) 1_000_000 else 0
                    drawFromDiscard = drawGain >= drawGainThreshold
                }
            }
        }

        return Analysis(
            ok = true,
            warning = warning,
            okeyTile = ctx?.okeyTile,
            handTiles = handTiles,
            handSize = counts.total,
            phase = phase,
            bestSets = bestSets,
            leftovers = leftovers,
            potential = potential,
            opened = state.opened,
            canOpen = canOpen,
            bestOpeningPoints = bestOpeningPoints,
            openingPlan = openingPlan,
            discard = discard,
            discardReason = discardReason,
            drawFromDiscard = drawFromDiscard,
            drawGain = drawGain,
        )
    }

    private fun liveDraw(
        state: GameState,
        context: OkeyContext?,
        hand: List<Tile>,
        counts: TileCounts,
        generator: SetGenerator,
        checkCurrent: (() -> Unit)?,
    ): Analysis {
        val drawn = state.discardTop?.let { normalizeDiscard(it, context) }
        val take = if (drawn == null || counts.count(drawn) >= 2) false else {
            val withDraw = counts.copyOf().apply { adjust(drawn, 1) }
            val candidates = generator.completeSets(withDraw).map { it.toCandidate() }
            val minimum = if (state.opened) 0 else config.minOpeningPoints
            PartitionSearch(withDraw, candidates, checkCurrent).canPlayDrawnTile(drawn, legalDiscards(withDraw), minimum) &&
                (!state.opened || potentialOf(withDraw, candidates) - potentialOf(counts) >= drawGainThreshold)
        }
        return Analysis(
            ok = true,
            warning = "Gösterge okunamadı.".takeIf { context == null },
            okeyTile = context?.okeyTile,
            handTiles = hand,
            handSize = hand.size,
            phase = Phase.DRAW,
            opened = state.opened,
            drawFromDiscard = take,
        )
    }

    private fun normalizeDiscard(discard: RawTile, context: OkeyContext?): Tile? =
        context?.normalize(discard) ?: when (discard) {
            is RawTile.Concrete -> Tile.concrete(discard.color, discard.number)
            RawTile.OkeyFace -> Tile.Joker
            RawTile.FalseOkeyFace -> null
        }

    /** Check whether the cards removed from the rack could have been placed as complete sets. */
    fun isLegalPlacement(tiles: List<RawTile>, indicator: RawTile.Concrete?, opened: Boolean): Boolean {
        val context = OkeyContext.fromRawIndicator(indicator) ?: return false
        if (tiles.size !in 3..21) return false
        val hand = TileCounts.of(context.normalizeAll(tiles))
        val candidates = SetGenerator(config).completeSets(hand).map { it.toCandidate() }
        val score = PartitionSearch(hand, candidates).maxScore { it.laid * 1000 + it.points }
        return score / 1000 == tiles.size && (opened || score % 1000 >= config.minOpeningPoints)
    }

    private fun legalDiscards(hand: TileCounts): List<Tile> =
        hand.uniqueTiles().filter { it != Tile.Joker || hand.total == 1 }

    private fun potentialWeight(candidate: Candidate): Int =
        if (candidate.set != null) candidate.laid * 10 + 5 else checkNotNull(candidate.unit).weight

    private fun potentialOf(hand: TileCounts, complete: List<Candidate>? = null): Int {
        val gen = SetGenerator(config)
        val sets = complete ?: gen.completeSets(hand).map { it.toCandidate() }
        val partials = gen.partialUnits(hand).map { it.toCandidate() }
        return PartitionSearch(hand, sets + partials).maxScore(::potentialWeight)
    }

    private fun leftoversOf(counts: TileCounts, chosen: List<Candidate>): List<Tile> {
        val rest = counts.copyOf()
        for (c in chosen) {
            for (t in 0 until 52) {
                if (c.usedTiles[t] > 0) rest.addAt(t, -c.usedTiles[t])
            }
            if (c.usedJokers > 0) rest.addJokers(-c.usedJokers)
        }
        return rest.tiles()
    }
}
