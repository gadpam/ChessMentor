package com.example.chessmentor.domain.analysis

import com.example.chessmentor.data.engine.AnalysisLine
import com.example.chessmentor.data.engine.ChessEngine
import com.github.bhlangonijr.chesslib.Board
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RetryPositionScoreTest {
    private val depth = 10
    private fun fakeEngine(search: (String, Int) -> AnalysisLine?) = object : ChessEngine {
        var calls = 0
        override suspend fun init() = true
        override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? {
            calls++
            return search(fen, depthLimit)
        }
        override suspend fun evaluate(fen: String, depthLimit: Int): Int = error("Unexpected evaluate")
        override suspend fun getBestMove(fen: String, depthLimit: Int): String? = error("Unexpected getBestMove")
        override suspend fun setOption(name: String, value: String) = Unit
        override fun stop() = Unit
        override fun destroy() = Unit
    }

    @Test fun terminalMateAndDrawUseRulesWithoutEngineSearch() = runBlocking {
        val engine = fakeEngine { _, _ -> error("No search for a terminal position") }
        val mate = Board().apply { loadFromFen("7k/6Q1/6K1/8/8/8/8/8 b - - 0 1") }
        val stalemate = Board().apply { loadFromFen("7k/5K2/6Q1/8/8/8/8/8 b - - 0 1") }
        val insufficient = Board().apply { loadFromFen("7k/8/5K2/8/8/8/8/8 b - - 0 1") }
        val mateWithDrawClock = Board().apply { loadFromFen("7k/6Q1/6K1/8/8/8/8/8 b - - 100 1") }
        assertEquals(-ChessEngine.MATE_VALUE, retryPositionScore(engine, mate, depth))
        assertEquals(0, retryPositionScore(engine, stalemate, depth))
        assertEquals(0, retryPositionScore(engine, insufficient, depth))
        assertEquals(-ChessEngine.MATE_VALUE, retryPositionScore(engine, mateWithDrawClock, depth))
        assertEquals(0, engine.calls)
    }

    @Test fun nonterminalPositionRequiresCompletedUnboundedEngineResult() = runBlocking {
        val board = Board()
        val cp = AnalysisLine("e2e4", 20, null, listOf("e2e4"), depth = depth)
        assertNull(terminalRetryScore(board))
        val engine = fakeEngine { fen, requested ->
            assertEquals(board.fen, fen)
            assertEquals(depth, requested)
            cp
        }
        assertEquals(20, retryPositionScore(engine, board, depth))
        assertEquals(1, engine.calls)
        assertNull(retryPositionScore(engine, board, 0))
        assertEquals(1, engine.calls)
        for (line in listOf(
            cp.copy(depth = depth - 1),
            cp.copy(bound = "lowerbound"),
            cp.copy(bestMove = ""),
            cp.copy(principalVariation = emptyList()),
            cp.copy(bestMove = "e2e5", principalVariation = listOf("e2e5")),
            cp.copy(principalVariation = listOf("e2e4", "e7e4")),
            cp.copy(principalVariation = listOf("d2d4")),
            cp.copy(score = Int.MIN_VALUE),
            cp.copy(score = ChessEngine.MATE_VALUE + 1)
        )) {
            assertNull(retryPositionScore(fakeEngine { _, _ -> line }, board, depth))
        }
        assertNull(retryPositionScore(fakeEngine { _, _ -> null }, board, depth))
    }

    @Test fun mateScoreNeedsAFullVerifiedVariation() = runBlocking {
        val board = Board().apply { loadFromFen("4r1k1/5ppp/8/8/8/P7/5PPP/6K1 b - - 0 1") }
        val complete = AnalysisLine("e8e1", 99900, 1, listOf("e8e1"), depth = depth)
        assertEquals(99900, retryPositionScore(fakeEngine { _, _ -> complete }, board, depth))
        for (line in listOf(
            complete.copy(principalVariation = emptyList()),
            complete.copy(bestMove = "e8e2", principalVariation = listOf("e8e2")),
            complete.copy(mateIn = -1),
            complete.copy(bound = "upperbound")
        )) {
            assertNull(retryPositionScore(fakeEngine { _, _ -> line }, board, depth))
        }
    }

    @Test(expected = CancellationException::class) fun cancellationPropagates(): Unit = runBlocking {
        retryPositionScore(fakeEngine { _, _ -> throw CancellationException() }, Board(), depth)
        Unit
    }
}
