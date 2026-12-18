package com.example.chessmentor.domain.analysis

import com.example.chessmentor.data.engine.AnalysisLine
import com.example.chessmentor.data.engine.ChessEngine
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Side
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VerifiedMateLineTest {
    private val depth = 12

    private fun blackMateInOne() = Board().apply {
        loadFromFen("4r1k1/5ppp/8/8/8/P7/5PPP/6K1 b - - 0 1")
    }

    private fun mateOne() = AnalysisLine(
        bestMove = "e8e1",
        score = ChessEngine.MATE_VALUE - 100,
        mateIn = 1,
        principalVariation = listOf("e8e1"),
        depth = depth
    )

    @Test fun verifiesBothColorsAndDoesNotMutateRoot() {
        val black = blackMateInOne()
        val before = black.fen
        assertEquals(VerifiedMateLine(Side.BLACK, 1), verifyMateLine(black, mateOne(), depth))
        assertEquals(before, black.fen)

        val white = Board().apply { loadFromFen("7k/8/5KQ1/8/8/8/8/8 w - - 0 1") }
        val line = mateOne().copy(bestMove = "g6g7", principalVariation = listOf("g6g7"))
        assertEquals(VerifiedMateLine(Side.WHITE, 1), verifyMateLine(white, line, depth))
    }

    @Test fun negativeScoreChecksWinnerAndCountsWinnersMovesNotPlies() {
        // This is a single legal variation ending in Fool's Mate, not a forced mate from the start.
        val line = AnalysisLine(
            bestMove = "f2f3", score = -(ChessEngine.MATE_VALUE - 200), mateIn = -2,
            principalVariation = listOf("f2f3", "e7e5", "g2g4", "d8h4"), depth = depth
        )
        assertEquals(VerifiedMateLine(Side.BLACK, 2), verifyMateLine(Board(), line, depth))
        assertNull(verifyMateLine(Board(), line.copy(score = -99900, mateIn = -1), depth))
        assertNull(verifyMateLine(Board(), line.copy(score = 99800, mateIn = 2), depth))
    }

    @Test fun incompleteIllegalAndInconsistentVariationsAreUnavailable() {
        val board = blackMateInOne()
        val line = mateOne()
        val badLines = listOf(
            line.copy(principalVariation = emptyList()),
            line.copy(bestMove = "", principalVariation = listOf("e8e1")),
            line.copy(bestMove = "e8e2"),
            line.copy(bestMove = "e8e7", principalVariation = listOf("e8e7")),
            line.copy(bestMove = "e8e3", principalVariation = listOf("e8e3")),
            line.copy(principalVariation = listOf("e8e1", "g1h2")),
            line.copy(score = 100),
            line.copy(mateIn = null),
            line.copy(mateIn = -1),
            line.copy(score = -99900, mateIn = -1),
            line.copy(score = 99901),
            line.copy(score = 99800, mateIn = 2),
            line.copy(mateIn = 0, score = 100000),
            line.copy(mateIn = 100, score = 90000),
            line.copy(depth = depth - 1),
            line.copy(bound = "lowerbound"),
            line.copy(bound = "upperbound")
        )
        badLines.forEach { assertNull("Must reject $it", verifyMateLine(board, it, depth)) }
        assertNull(verifyMateLine(board, line, 0))
    }

    @Test fun terminalPositionIsUnavailable() {
        val mate = Board().apply { loadFromFen("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1") }
        val stalemate = Board().apply { loadFromFen("7k/5K2/6Q1/8/8/8/8/8 b - - 0 1") }
        assertNull(verifyMateLine(mate, mateOne(), depth))
        assertNull(verifyMateLine(stalemate, mateOne(), depth))
    }
}
