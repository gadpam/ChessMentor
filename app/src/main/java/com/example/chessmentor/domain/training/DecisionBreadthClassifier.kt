package com.example.chessmentor.domain.training

import com.example.chessmentor.data.engine.AnalysisLine
import com.example.chessmentor.data.engine.ChessEngine
import java.util.Locale

/**
 * Conservative description of the engine's returned candidate shortlist.
 * These values are not a verdict about a player's move or a proof of pedagogical equivalence.
 */
enum class DecisionBreadth {
    /** The response is missing, incomplete, inconsistent, bounded, or otherwise not comparable. */
    INSUFFICIENT_DATA,

    /** The supplied complete legal-move set has one move; this is not an engine inference. */
    SINGLE_LEGAL_MOVE,

    /** The top two returned candidates are within the provisional centipawn proximity threshold. */
    MULTIPLE_NEAR_EQUAL_ENGINE_CANDIDATES,

    /** The top candidate leads the second by the provisional clear-gap threshold. */
    CLEAR_ENGINE_LEADER,

    /** Comparable candidates exist, but the score gap is between the configured thresholds. */
    UNRESOLVED_SCORE_GAP
}

enum class DecisionBreadthIssue {
    INVALID_LEGAL_MOVE_SET,
    INVALID_REQUESTED_COUNT,
    INVALID_MINIMUM_DEPTH,
    MISSING_CANDIDATES,
    INCOMPLETE_RESPONSE,
    TOO_FEW_CANDIDATES,
    BLANK_CANDIDATE_MOVE,
    DUPLICATE_CANDIDATE_MOVE,
    ILLEGAL_CANDIDATE_MOVE,
    INVALID_DEPTH,
    INSUFFICIENT_DEPTH,
    MIXED_DEPTHS,
    BOUNDED_SCORE,
    MATE_SCORE_NOT_CLASSIFIED
}

data class DecisionBreadthAssessment(
    val breadth: DecisionBreadth,
    /** Candidate moves sorted by their reported score, all in root side-to-move perspective. */
    val candidateMovesUci: List<String> = emptyList(),
    /** Difference between the top two scores; null when fewer than two candidates are comparable. */
    val topGapCp: Int? = null,
    /** True only when the returned engine candidates cover every legal root move. */
    val coversAllLegalMoves: Boolean = false,
    /** Present only when no comparison is safe to make. */
    val issue: DecisionBreadthIssue? = null
)

/**
 * Classifies only the returned engine shortlist, except that a validated singleton legal-move
 * set is reported as an exact legality fact without requiring engine data. It deliberately does
 * not infer `ONLY_MOVE`, plan equivalence, or puzzle acceptance from MultiPV count or centipawn
 * proximity.
 *
 * Provisional score thresholds are design heuristics, not calibrated training criteria. Before
 * this result affects UI, ratings, retries, or analytics, the thresholds need a labeled benchmark
 * and the caller must retain the `coversAllLegalMoves` completeness signal.
 */
object DecisionBreadthClassifier {
    const val NEAR_EQUAL_MAX_GAP_CP = 25
    const val CLEAR_ENGINE_LEADER_MIN_GAP_CP = 100
    const val MAX_REQUESTED_CANDIDATES = ChessEngine.MAX_MULTI_PV_COUNT
    private val UCI_MOVE_REGEX = Regex("^[a-h][1-8][a-h][1-8][qrbn]?$")

    /**
     * @param legalMovesUci the complete legal root-move set from a rules-valid position. This
     *   caller-supplied completeness is the only basis for the exact `SINGLE_LEGAL_MOVE` result.
     * @param candidates engine lines for the same root position, all in the root side-to-move
     *   score perspective. The classifier cannot detect mixed score perspectives.
     * @param requestedCount MultiPV count actually requested from the engine.
     * @param minimumDepth minimum completed depth required before comparing candidate scores.
     */
    fun classify(
        legalMovesUci: Collection<String>,
        candidates: List<AnalysisLine>?,
        requestedCount: Int,
        minimumDepth: Int
    ): DecisionBreadthAssessment {
        if (legalMovesUci.isEmpty()) return insufficient(DecisionBreadthIssue.INVALID_LEGAL_MOVE_SET)
        val legalMoves = legalMovesUci.map(::normalizeUci)
        if (legalMoves.any { !UCI_MOVE_REGEX.matches(it) }) {
            return insufficient(DecisionBreadthIssue.INVALID_LEGAL_MOVE_SET)
        }
        if (legalMoves.toSet().size != legalMoves.size) {
            return insufficient(DecisionBreadthIssue.INVALID_LEGAL_MOVE_SET)
        }
        if (legalMoves.size == 1) {
            return DecisionBreadthAssessment(breadth = DecisionBreadth.SINGLE_LEGAL_MOVE)
        }
        if (requestedCount !in 1..MAX_REQUESTED_CANDIDATES) {
            return insufficient(DecisionBreadthIssue.INVALID_REQUESTED_COUNT)
        }
        if (minimumDepth <= 0) return insufficient(DecisionBreadthIssue.INVALID_MINIMUM_DEPTH)
        if (candidates.isNullOrEmpty()) return insufficient(DecisionBreadthIssue.MISSING_CANDIDATES)

        val expectedCount = minOf(requestedCount, legalMoves.size)
        if (candidates.size < expectedCount) return insufficient(DecisionBreadthIssue.INCOMPLETE_RESPONSE)
        if (candidates.size > expectedCount) return insufficient(DecisionBreadthIssue.INCOMPLETE_RESPONSE)

        val normalizedMoves = candidates.map { it.bestMove.trim().lowercase(Locale.ROOT) }
        if (normalizedMoves.any(String::isBlank)) return insufficient(DecisionBreadthIssue.BLANK_CANDIDATE_MOVE)
        if (normalizedMoves.toSet().size != normalizedMoves.size) {
            return insufficient(DecisionBreadthIssue.DUPLICATE_CANDIDATE_MOVE)
        }
        if (normalizedMoves.any { it !in legalMoves }) {
            return insufficient(DecisionBreadthIssue.ILLEGAL_CANDIDATE_MOVE)
        }
        if (candidates.any { it.depth <= 0 }) return insufficient(DecisionBreadthIssue.INVALID_DEPTH)
        if (candidates.any { it.depth < minimumDepth }) {
            return insufficient(DecisionBreadthIssue.INSUFFICIENT_DEPTH)
        }
        if (candidates.map { it.depth }.distinct().size != 1) {
            return insufficient(DecisionBreadthIssue.MIXED_DEPTHS)
        }
        if (candidates.any { !it.bound.isNullOrBlank() }) {
            return insufficient(DecisionBreadthIssue.BOUNDED_SCORE)
        }
        val containsMateScore = candidates.any { line ->
            line.mateIn != null ||
                line.score <= -ChessEngine.MATE_THRESHOLD ||
                line.score >= ChessEngine.MATE_THRESHOLD
        }
        if (containsMateScore) return insufficient(DecisionBreadthIssue.MATE_SCORE_NOT_CLASSIFIED)

        val ranked = candidates
            .zip(normalizedMoves)
            .sortedByDescending { (line, _) -> line.score }
        val sortedMoves = ranked.map { (_, move) -> move }
        val complete = expectedCount == legalMoves.size

        if (ranked.size < 2) return insufficient(DecisionBreadthIssue.TOO_FEW_CANDIDATES)

        val gap = ranked[0].first.score - ranked[1].first.score
        val breadth = when {
            gap <= NEAR_EQUAL_MAX_GAP_CP -> DecisionBreadth.MULTIPLE_NEAR_EQUAL_ENGINE_CANDIDATES
            gap >= CLEAR_ENGINE_LEADER_MIN_GAP_CP -> DecisionBreadth.CLEAR_ENGINE_LEADER
            else -> DecisionBreadth.UNRESOLVED_SCORE_GAP
        }
        return DecisionBreadthAssessment(
            breadth = breadth,
            candidateMovesUci = sortedMoves,
            topGapCp = gap,
            coversAllLegalMoves = complete
        )
    }

    private fun insufficient(issue: DecisionBreadthIssue) =
        DecisionBreadthAssessment(DecisionBreadth.INSUFFICIENT_DATA, issue = issue)

    private fun normalizeUci(move: String): String = move.trim().lowercase(Locale.ROOT)
}
