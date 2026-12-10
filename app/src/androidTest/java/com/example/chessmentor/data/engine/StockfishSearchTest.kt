package com.example.chessmentor.data.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.chessmentor.domain.analysis.verifyMateLine
import com.example.chessmentor.domain.engine.EngineStatus
import com.example.chessmentor.domain.training.TrainingMoveQuality
import com.example.chessmentor.domain.training.verifyTrainingMove
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import com.example.chessmentor.domain.util.ChessMoveUtils
import com.github.bhlangonijr.chesslib.Board
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StockfishSearchTest {
    @Test fun multiPvRejectsInvalidCountBeforeInitializingOrSearching() = runBlocking {
        val engine = StockfishEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            assertNull(engine.getMultiPvLines("not a FEN", depthLimit = 4, count = 0))
            assertNull(engine.getMultiPvLines("not a FEN", depthLimit = 4, count = 6))
            assertEquals(
                "Invalid requests must return before touching native engine state",
                EngineStatus.Idle,
                engine.status.value
            )
        } finally {
            engine.destroy()
        }
    }

    @Test fun analysisAndMoveEvaluationFinishInTheAndroidProcess() = runBlocking {
        val engine = StockfishEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val ready = engine.init()
            assertTrue("Stockfish init: ${engine.status.value}", ready)
            val board = Board()
            val line = requireNotNull(engine.getBestMoveWithLine(board.fen, 3))
            assertEquals(line.bestMove, line.principalVariation.first())
            assertTrue("Reported depth should meet the request", line.depth >= 3)
            assertTrue("A completed fixed-depth result should not be bounded", line.bound.isNullOrBlank())
            assertTrue(board.legalMoves().any { it.toString() == line.bestMove })

            // Training evaluates the position after the player's non-solution move.
            assertTrue(ChessMoveUtils.applyUciMove(board, "f2f3"))
            assertFalse(ChessEngine.isMateScore(engine.evaluate(board.fen, 3)))
        } finally {
            engine.destroy()
        }
    }

    @Test fun mateScoresUseSideToMoveAndWinningSidesMoveCount() = runBlocking {
        val engine = StockfishEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            assertTrue("Stockfish init: ${engine.status.value}", engine.init())
            val depth = 5
            val winning = Board().apply {
                loadFromFen("4r1k1/5ppp/8/8/8/P7/5PPP/6K1 b - - 0 1")
            }
            val winningLine = requireNotNull(engine.getBestMoveWithLine(winning.fen, depth))
            assertEquals(1, winningLine.mateIn)
            assertEquals(ChessEngine.MATE_VALUE - 100, winningLine.score)
            assertEquals(Side.BLACK, requireNotNull(verifyMateLine(winning, winningLine, depth)).winner)

            // Black has only Ka2, followed by Qb2 mate. The root score is negative,
            // but the mating side still makes one move in this two-ply variation.
            val losing = Board().apply {
                loadFromFen("8/8/8/8/8/2Q5/8/k1K5 b - - 0 1")
            }
            val losingLine = requireNotNull(engine.getBestMoveWithLine(losing.fen, depth))
            assertEquals(-1, losingLine.mateIn)
            assertEquals(-(ChessEngine.MATE_VALUE - 100), losingLine.score)
            assertEquals(Side.WHITE, requireNotNull(verifyMateLine(losing, losingLine, depth)).winner)

            val twoMoveDepth = 7
            val mateInTwo = Board().apply {
                loadFromFen("7k/8/8/6K1/8/8/6Q1/8 w - - 0 1")
            }
            val winningTwo = requireNotNull(engine.getBestMoveWithLine(mateInTwo.fen, twoMoveDepth))
            assertEquals(2, winningTwo.mateIn)
            assertEquals(ChessEngine.MATE_VALUE - 200, winningTwo.score)
            assertEquals(3, winningTwo.principalVariation.size)
            assertEquals(Side.WHITE, requireNotNull(verifyMateLine(mateInTwo, winningTwo, twoMoveDepth)).winner)

            val matedInTwo = Board().apply {
                loadFromFen("8/4K3/6k1/8/6Q1/8/8/8 b - - 0 1")
            }
            val losingTwo = requireNotNull(engine.getBestMoveWithLine(matedInTwo.fen, twoMoveDepth))
            assertEquals(-2, losingTwo.mateIn)
            assertEquals(-(ChessEngine.MATE_VALUE - 200), losingTwo.score)
            assertEquals(4, losingTwo.principalVariation.size)
            assertEquals(Side.WHITE, requireNotNull(verifyMateLine(matedInTwo, losingTwo, twoMoveDepth)).winner)
        } finally {
            engine.destroy()
        }
    }

    @Test fun verifiedMateTempoSupportsTrainingComparison() = runBlocking {
        val engine = StockfishEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            assertTrue("Stockfish init: ${engine.status.value}", engine.init())
            val fen = "8/8/8/8/6K1/8/Q7/6k1 w - - 0 1"
            assertEquals(
                TrainingMoveQuality.BEST,
                verifyTrainingMove(engine, fen, Move(Square.G4, Square.G3), isDefensive = false)
            )
            assertEquals(
                TrainingMoveQuality.MISTAKE,
                verifyTrainingMove(engine, fen, Move(Square.A2, Square.E2), isDefensive = false)
            )
        } finally {
            engine.destroy()
        }
    }

    @Test fun multiPvReturnsDistinctLegalCandidatesWithWdlAndRestoresSinglePv() = runBlocking {
        val engine = StockfishEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            assertTrue("Stockfish init: ${engine.status.value}", engine.init())
            val board = Board()
            val lines = requireNotNull(engine.getMultiPvLines(board.fen, depthLimit = 4, count = 3))

            assertEquals("Stockfish should return the requested candidate count", 3, lines.size)
            assertEquals("Candidates should be unique", 3, lines.map { it.bestMove }.toSet().size)
            assertEquals(
                "All candidates must come from one completed search depth",
                1,
                lines.map { it.depth }.distinct().size
            )
            val legalMoves = board.legalMoves().map { it.toString() }.toSet()
            lines.forEach { line ->
                assertTrue("Candidate must be legal: ${line.bestMove}", line.bestMove in legalMoves)
                assertTrue("Candidate depth should be reported", line.depth >= 4)
                val wdl = requireNotNull(line.wdl) { "Stockfish WDL should be present for MultiPV" }
                assertTrue("W/D/L must sum to 1000 permille", wdl.isValid())
            }

            // MultiPV and UCI_ShowWDL are request-scoped; ordinary analysis must remain usable.
            val single = requireNotNull(engine.getBestMoveWithLine(board.fen, depthLimit = 3))
            assertTrue("Single-PV follow-up should return a legal move", single.bestMove in legalMoves)
        } finally {
            engine.destroy()
        }
    }

    @Test fun multiPvReturnsNoCandidatesForTerminalOrInvalidPositions() = runBlocking {
        val engine = StockfishEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            assertTrue("Stockfish init: ${engine.status.value}", engine.init())

            val checkmateFen = "7k/6Q1/6K1/8/8/8/8/8 b - - 0 1"
            val stalemateFen = "7k/5K2/6Q1/8/8/8/8/8 b - - 0 1"
            assertNull("Checkmate has no candidate moves", engine.getMultiPvLines(checkmateFen, 4, 3))
            assertNull("Stalemate has no candidate moves", engine.getMultiPvLines(stalemateFen, 4, 3))
            assertNull("Invalid FEN must not produce candidate moves", engine.getMultiPvLines("not a FEN", 4, 3))

            // Invalid/terminal input must not leave request-scoped UCI options behind.
            val board = Board()
            val single = requireNotNull(engine.getBestMoveWithLine(board.fen, depthLimit = 3))
            assertTrue("Ordinary search remains usable", single.bestMove in board.legalMoves().map { it.toString() })
        } finally {
            engine.destroy()
        }
    }

    @Test fun stopDuringSearchDoesNotReturnTruncatedResult() = runBlocking {
        val engine = StockfishEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            val ready = engine.init()
            assertTrue("Stockfish init: ${engine.status.value}", ready)
            val fen = Board().fen
            val deepSearch = async(Dispatchers.IO) {
                engine.getBestMoveWithLine(fen, 30)
            }
            delay(250)
            withTimeout(10_000L) {
                while (deepSearch.isActive) {
                    engine.stop()
                    delay(20)
                }
            }
            assertNull("Stopped search must not return partial depth-1 result", deepSearch.await())

            val followUp = engine.getBestMoveWithLine(fen, 3)
            assertNotNull("Subsequent search after stop() must succeed", followUp)
        } finally {
            engine.destroy()
        }
    }

    @Test fun stopDuringMultiPvDoesNotReturnPartialCandidateSet() = runBlocking {
        val engine = StockfishEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            assertTrue("Stockfish init: ${engine.status.value}", engine.init())
            val fen = Board().fen
            val deepSearch = async(Dispatchers.IO) {
                engine.getMultiPvLines(fen, depthLimit = 30, count = 5)
            }
            delay(250)
            engine.stop()
            withTimeout(10_000L) {
                while (deepSearch.isActive) delay(20)
            }
            assertNull("Stopped MultiPV must not return a partial candidate set", deepSearch.await())

            val followUp = engine.getBestMoveWithLine(fen, depthLimit = 3)
            assertNotNull("Single-PV search after stopping MultiPV should succeed", followUp)
        } finally {
            engine.destroy()
        }
    }

    @Test fun destroyDuringSearchInterruptsAndAllowsCleanReinit() = runBlocking {
        val engine = StockfishEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            assertTrue("Stockfish init: ${engine.status.value}", engine.init())
            val fen = Board().fen
            val deepSearch = async(Dispatchers.IO) {
                engine.getBestMoveWithLine(fen, 30)
            }
            delay(250)

            // destroy() сам вызывает stop() и безопасно сбрасывает статус в Idle
            withTimeout(10_000L) {
                engine.destroy()
                deepSearch.await()
            }
            assertEquals(EngineStatus.Idle, engine.status.value)

            // Последующий init() должен повторно поднять рабочий движок
            assertTrue("Stockfish re-init: ${engine.status.value}", engine.init())
            val followUp = engine.getBestMoveWithLine(fen, 3)
            assertNotNull("Search after destroy() + re-init() must succeed", followUp)
        } finally {
            engine.destroy()
        }
    }
}
