package com.example.chessmentor.domain.analysis

import com.example.chessmentor.data.engine.ChessEngine
import com.github.bhlangonijr.chesslib.Board

/** Score from the side-to-move perspective, or null for a nonterminal position. */
internal fun terminalRetryScore(board: Board): Int? = when {
    // A mating last move takes precedence over a draw claim on the same move.
    board.isMated -> -ChessEngine.MATE_VALUE
    board.isStaleMate || board.isDraw -> 0
    else -> null
}

/**
 * Score for a retry position, using chess rules for terminal states and a completed engine line
 * otherwise. The caller must initialize the engine before querying a nonterminal position.
 * Null means the score is unavailable, not a verdict about the attempted move.
 */
internal suspend fun retryPositionScore(engine: ChessEngine, board: Board, requiredDepth: Int): Int? {
    terminalRetryScore(board)?.let { return it }
    if (requiredDepth <= 0) return null
    val line = engine.getBestMoveWithLine(board.fen, requiredDepth)
        ?.takeIf { isLegalCompletedPv(board, it, requiredDepth) }
        ?: return null
    if (line.claimsMate() && verifyMateLine(board, line, requiredDepth) == null) return null
    return line.score
}
