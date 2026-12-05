package com.okey101.assistant.engine

import java.util.Locale
enum class MoveKind { DRAW_PILE, TAKE_DISCARD, OPEN, PLACE, DISCARD }

data class LocalMoveSuggestion(
    val text: String,
    val colorArgb: Int,
    val kind: MoveKind,
    val detail: String? = null,
    val sets: List<ResolvedSet> = emptyList(),
)

/** The panel and tile markers share the same next action. */
object LocalMove {
    const val COLOR_OPEN = 0xFFA8EDC1.toInt()
    const val COLOR_DRAW = 0xFFFFDD82.toInt()
    const val COLOR_DISCARD = 0xFFFFC4B4.toInt()

    private val turkish = Locale.forLanguageTag("tr")

    fun build(analysis: Analysis, discardTop: RawTile?): LocalMoveSuggestion? {
        if (!analysis.ok) return null
        if (analysis.phase == Phase.DRAW) {
            return if (analysis.drawFromDiscard == true && discardTop != null) {
                val tile = when (discardTop) {
                    is RawTile.Concrete -> "${discardTop.color.label} ${discardTop.number}"
                    RawTile.OkeyFace -> "Okey"
                    RawTile.FalseOkeyFace -> "Sahte Okey"
                }
                LocalMoveSuggestion("YERDEN ${tile.uppercase(turkish)} AL", COLOR_DRAW, MoveKind.TAKE_DISCARD)
            } else {
                LocalMoveSuggestion("DAĞDAN ÇEK", COLOR_DRAW, MoveKind.DRAW_PILE)
            }
        }
        if (analysis.phase != Phase.PLAY) return null

        val opening = analysis.openingPlan
        if (analysis.canOpen && opening != null) {
            return LocalMoveSuggestion(
                "101 AÇ · ${opening.points} PUAN", COLOR_OPEN, MoveKind.OPEN,
                formatSets(opening.sets, analysis.okeyTile), opening.sets,
            )
        }
        if (analysis.opened && analysis.bestSets.isNotEmpty()) {
            return LocalMoveSuggestion(
                "PERLERİ KOY", COLOR_OPEN, MoveKind.PLACE,
                formatSets(analysis.bestSets, analysis.okeyTile), analysis.bestSets,
            )
        }
        val discard = analysis.discard ?: return null
        val name = when (discard) {
            Tile.Joker -> "Okey"
            is Tile.Concrete -> if (discard == analysis.okeyTile) "Sahte Okey"
                else "${discard.color.label} ${discard.number}"
        }.uppercase(turkish)
        val command = if (analysis.handSize == 1) "$name AT VE BİT" else "$name AT"
        return LocalMoveSuggestion(command, COLOR_DISCARD, MoveKind.DISCARD)
    }

    private fun formatSets(sets: List<ResolvedSet>, okey: Tile.Concrete?): String =
        sets.mapIndexed { i, set ->
            val first = set.tiles.first().represents
            val isRun = set is ResolvedSet.Run
            val members = set.tiles.joinToString(if (isRun) "–" else " · ") { tile ->
                val face = if (isRun) tile.represents.number.toString() else tile.represents.color.label
                when {
                    tile.underlying == Tile.Joker -> "Okey ($face)"
                    tile.underlying == okey -> "Sahte Okey ($face)"
                    else -> face
                }
            }
            if (isRun) "${i + 1}. ${first.color.label} $members" else "${i + 1}. ${first.number} · $members"
        }.joinToString("\n")
}
