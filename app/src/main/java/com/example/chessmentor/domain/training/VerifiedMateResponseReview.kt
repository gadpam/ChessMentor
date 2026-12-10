package com.example.chessmentor.domain.training

import com.example.chessmentor.domain.analysis.VerifiedMateResponse
import com.github.bhlangonijr.chesslib.Board

/**
 * Builds an isolated board review of a previously verified opponent response.
 * Return no steps for corrupted, truncated or inconsistent evidence. This is a
 * single variation, not proof against other defenses; FEN has no repetition history.
 */
internal fun verifiedMateResponseReview(response: VerifiedMateResponse): List<SolutionReviewStep> {
    if (response.movesUci.isEmpty()) return emptyList()
    return try {
        val initial = Board().apply { loadFromFen(response.startFen) }
        if (initial.isMated || initial.isStaleMate || initial.isDraw) return emptyList()
        val steps = SolutionReviewHelper.buildReviewSteps(response.startFen, response.movesUci)
        if (steps.size != response.movesUci.size + 1) return emptyList()
        for (step in steps.dropLast(1)) {
            val board = Board().apply { loadFromFen(step.fen) }
            if (board.isMated || board.isStaleMate || board.isDraw) return emptyList()
        }
        val finalBoard = Board().apply { loadFromFen(steps.last().fen) }
        if (!finalBoard.isMated || finalBoard.sideToMove == initial.sideToMove) return emptyList()
        if (SolutionReviewHelper.formatNumberedSanLine(response.startFen, response.movesUci) != response.numberedSan) {
            return emptyList()
        }
        steps
    } catch (_: Exception) {
        emptyList()
    }
}
