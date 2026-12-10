package com.example.chessmentor.domain.analysis

import com.example.chessmentor.data.engine.AnalysisLine
import com.example.chessmentor.data.engine.ChessEngine
import com.example.chessmentor.domain.util.ChessMoveUtils
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Side

/** A particular PV ends in checkmate; this does not prove mate against other defenses. */
internal data class VerifiedMateLine(val winner: Side, val movesToMate: Int)

internal fun AnalysisLine.claimsMate(): Boolean =
    mateIn != null || ChessEngine.isMateScore(score)

/** Validate a full PV without treating its non-mate score as a proven chess fact. */
internal fun isLegalCompletedPv(root: Board, line: AnalysisLine, requiredDepth: Int): Boolean {
    if (requiredDepth <= 0 || !line.isUnboundedAtDepth(requiredDepth)) return false
    if (line.score !in -ChessEngine.MATE_VALUE..ChessEngine.MATE_VALUE) return false
    if (line.bestMove.isBlank() || line.principalVariation.isEmpty()) return false
    if (!line.bestMove.trim().equals(line.principalVariation.first().trim(), ignoreCase = true)) return false
    return try {
        val replay = Board().apply { loadFromFen(root.fen) }
        for (uci in line.principalVariation) {
            if (replay.isMated || replay.isStaleMate || replay.isDraw) return false
            val move = ChessMoveUtils.parseUciMove(replay, uci) ?: return false
            if (!replay.doMove(move)) return false
        }
        true
    } catch (_: Exception) {
        false
    }
}

/**
 * Replays a completed, unbounded PV from [root]. The score and mateIn must use the bridge's
 * +/- (100000 - 100 * moves) encoding and agree with the actual winning side and move count.
 * A null result means unavailable, not that there is no mate. This checks one variation only,
 * not that mate is forced. FEN carries the halfmove clock but not earlier repetition history.
 */
internal fun verifyMateLine(root: Board, line: AnalysisLine, requiredDepth: Int): VerifiedMateLine? {
    if (requiredDepth <= 0 || !line.isUnboundedAtDepth(requiredDepth)) return null
    val mateIn = line.mateIn ?: return null
    // The bridge clamps UCI distances >= 100 to 100, so that value is ambiguous.
    if (mateIn !in -99..99 || mateIn == 0) return null
    val expectedScore = (if (mateIn > 0) 1 else -1) *
        (ChessEngine.MATE_VALUE - kotlin.math.abs(mateIn) * 100)
    if (line.score != expectedScore) return null
    if (line.bestMove.isBlank() || line.principalVariation.isEmpty()) return null
    if (!line.bestMove.trim().equals(line.principalVariation.first().trim(), ignoreCase = true)) return null

    return try {
        if (root.isMated || root.isStaleMate || root.isDraw) return null
        val winner = if (mateIn > 0) root.sideToMove else root.sideToMove.flip()
        val replay = Board().apply { loadFromFen(root.fen) }
        var winnerMoves = 0
        for ((index, uci) in line.principalVariation.withIndex()) {
            if (replay.isMated || replay.isStaleMate || replay.isDraw) return null
            val move = ChessMoveUtils.parseUciMove(replay, uci) ?: return null
            if (replay.sideToMove == winner) winnerMoves++
            if (!replay.doMove(move)) return null
            if (replay.isMated && index != line.principalVariation.lastIndex) return null
        }
        if (!replay.isMated || replay.sideToMove != winner.flip()) return null
        if (winnerMoves != kotlin.math.abs(mateIn)) return null
        VerifiedMateLine(winner, winnerMoves)
    } catch (_: Exception) {
        null
    }
}
