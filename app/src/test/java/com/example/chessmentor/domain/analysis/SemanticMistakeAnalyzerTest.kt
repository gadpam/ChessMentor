package com.example.chessmentor.domain.analysis

import com.example.chessmentor.data.engine.AnalysisLine
import com.example.chessmentor.data.engine.ChessEngine
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticMistakeAnalyzerTest {

    private class FakeEngine : ChessEngine {
        override suspend fun init(): Boolean = true
        override suspend fun evaluate(fen: String, depthLimit: Int): Int = 0
        override suspend fun getBestMove(fen: String, depthLimit: Int): String? = null
        override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? = null
        override suspend fun setOption(name: String, value: String) = Unit
        override fun stop() = Unit
        override fun destroy() = Unit
    }

    private val analyzer = SemanticMistakeAnalyzer(FakeEngine())

    @Test
    fun detectMotif_recognizesKnightForkOnKingAndRook() {
        // Конь с d5 идёт на c7 с вилкой на короля e8 и ладью a8
        val board = Board().apply {
            loadFromFen("r3k3/8/8/3N4/8/8/8/4K3 w - - 0 1")
        }

        val motif = analyzer.detectMotif(board, "d5c7")
        assertEquals(TacticalMotif.FORK, motif)
    }

    @Test
    fun analyzeComprehensive_reportsMateInVerifiedVariation() {
        // Белые ходят a2-a3 и получают мат на 1-й горизонтали ...Re1#
        val board = Board().apply {
            loadFromFen("4r1k1/5ppp/8/8/8/8/P4PPP/6K1 w - - 0 1")
        }

        val bestLine = AnalysisLine(
            bestMove = "g1f1",
            score = -400,
            mateIn = null,
            principalVariation = listOf("g1f1"), depth = 10
        )
        val punishmentLine = AnalysisLine(
            bestMove = "e8e1",
            score = ChessEngine.MATE_VALUE - 100,
            mateIn = 1,
            principalVariation = listOf("e8e1"), depth = 10
        )

        val result = requireNotNull(analyzer.analyzeComprehensive(
            boardBefore = board,
            playerMove = Move(Square.A2, Square.A3),
            bestMoveLine = bestLine,
            punishmentLine = punishmentLine,
            requiredDepth = 10
        ))

        assertEquals(MistakeCategory.MATE_THREAT, result.category)
        assertEquals(TacticalMotif.BACK_RANK, result.tacticalMotif)
        assertTrue(result.explanation.contains("проверенной линии"))
        assertTrue(!result.explanation.contains("форсирован"))
        assertTrue(result.betterMoveInfo?.explanation?.contains("ход, предложенный движком") == true)
        assertTrue(result.shouldShowBetterMove())
        assertNotNull(result.betterMoveInfo)
        assertEquals(listOf("e8e1"), result.verifiedMateResponse?.movesUci)
    }

    @Test
    fun mateResponseExposesTheEntireVerifiedLineFromAfterThePlayersMove() {
        val board = Board()
        val fenBefore = board.fen
        val played = Move(Square.F2, Square.F3)
        val best = AnalysisLine("e2e4", 0, null, listOf("e2e4"), depth = 12)
        // One legal sequence to mate, not proof against other white replies.
        val pv = listOf("a7a6", "a2a3", "e7e5", "g2g4", "d8h4")
        val response = AnalysisLine("a7a6", 99700, 3, pv, depth = 12)
        val afterPlayer = Board().apply { loadFromFen(fenBefore); check(doMove(played)) }
        val analysis = requireNotNull(analyzer.analyzeComprehensive(board, played, best, response, 12))
        assertEquals(MistakeCategory.MATE_THREAT, analysis.category)
        val evidence = requireNotNull(analysis.verifiedMateResponse)
        assertEquals("f3", evidence.attemptedMoveSan)
        assertEquals(afterPlayer.fen, evidence.startFen)
        assertEquals(pv, evidence.movesUci)
        assertEquals("1... a6 2. a3 e5 3. g4 Qh4#", evidence.numberedSan)
        assertEquals(fenBefore, board.fen)
        assertNull(verifiedMateResponse(board, played, response.copy(principalVariation = pv.dropLast(1)), 12))
        assertNull(verifiedMateResponse(board, played, response.copy(bound = "upperbound"), 12))
        assertNull(verifiedMateResponse(board, played, response.copy(depth = 11), 12))
        assertNull(verifiedMateResponse(board, played, response.copy(mateIn = -3, score = -99700), 12))
        assertNull(verifiedMateResponse(board, Move(Square.F2, Square.F5), response, 12))

        // A checked line ending in mate by the player is not an opponent response.
        val playerMate = AnalysisLine("e7e5", -99700, -3,
            listOf("e7e5", "f1c4", "b8c6", "d1h5", "g8f6", "h5f7"), depth = 12)
        val afterE4 = Board().apply { check(doMove(Move(Square.E2, Square.E4))) }
        assertNotNull(verifyMateLine(afterE4, playerMate, 12))
        assertNull(verifiedMateResponse(board, Move(Square.E2, Square.E4), playerMate, 12))
    }

    @Test
    fun analyzeComprehensive_rejectsUnverifiedMateAndIncompleteInputs() {
        val board = Board().apply { loadFromFen("4r1k1/5ppp/8/8/8/8/P4PPP/6K1 w - - 0 1") }
        val best = AnalysisLine("g1f1", -400, null, listOf("g1f1"), depth = 10)
        val mate = AnalysisLine("e8e1", 99900, 1, listOf("e8e1"), depth = 10)
        val bad = listOf(
            mate.copy(principalVariation = emptyList()),
            mate.copy(bestMove = "e8e2", principalVariation = listOf("e8e2")),
            mate.copy(score = 99800, mateIn = 2),
            mate.copy(depth = 9),
            mate.copy(bound = "lowerbound"),
            mate.copy(bound = "upperbound"),
            mate.copy(score = -99900, mateIn = -1)
        )
        for (line in bad) {
            assertNull(analyzer.analyzeComprehensive(board, Move(Square.A2, Square.A3), best, line, 10))
        }
        assertNull(analyzer.analyzeComprehensive(board, Move(Square.A2, Square.A3), best.copy(depth = 9), mate, 10))
        assertNull(analyzer.analyzeComprehensive(board, Move(Square.A2, Square.A3), best.copy(bound = "upperbound"), mate, 10))
        assertNull(analyzer.analyzeComprehensive(board, Move(Square.A2, Square.A5), best, mate, 10))
        assertNull(analyzer.analyzeComprehensive(board, Move(Square.A2, Square.A3), best, mate, 0))
    }

    @Test
    fun analyzeComprehensive_onlyReportsMissedMateForVerifiedBestVariation() {
        val board = Board().apply { loadFromFen("7k/8/5KQ1/8/8/8/8/8 w - - 0 1") }
        val best = AnalysisLine("g6g7", 99900, 1, listOf("g6g7"), depth = 10)
        val response = AnalysisLine("h8g8", 0, null, listOf("h8g8"), depth = 10)
        val move = Move(Square.G6, Square.G8)
        val result = requireNotNull(analyzer.analyzeComprehensive(board, move, best, response, 10))
        assertEquals(MistakeCategory.MISSED_TACTIC, result.category)
        // Opening ordinary feedback must not reveal the alternative solution line.
        assertNull(result.verifiedMateResponse)
        assertTrue(result.patternTags.contains("MISSED_MATE"))
        assertTrue(result.explanation.contains("проверенной линии"))
        assertTrue(!result.explanation.contains("форсирован"))
        assertNull(analyzer.analyzeComprehensive(board, move, best.copy(principalVariation = emptyList()), response, 10))
        assertNull(analyzer.analyzeComprehensive(board, move, best.copy(mateIn = 2), response, 10))
    }

    @Test
    fun analyzeComprehensive_reportsMissedWinningTactic() {
        // Белые упускают вилку Nc7+ и ходят Ke2
        val board = Board().apply {
            loadFromFen("r3k3/8/8/3N4/8/8/8/4K3 w - - 0 1")
        }

        val bestLine = AnalysisLine(
            bestMove = "d5c7",
            score = 520,
            mateIn = null,
            principalVariation = listOf("d5c7", "e8d7", "c7a8"), depth = 10
        )
        val punishmentLine = AnalysisLine(
            bestMove = "a8a5",
            score = 180,
            mateIn = null,
            principalVariation = listOf("a8a5"), depth = 10
        )

        val result = requireNotNull(analyzer.analyzeComprehensive(
            boardBefore = board,
            playerMove = Move(Square.E1, Square.E2),
            bestMoveLine = bestLine,
            punishmentLine = punishmentLine,
            requiredDepth = 10
        ))

        assertEquals(MistakeCategory.MISSED_TACTIC, result.category)
        assertEquals(TacticalMotif.FORK, result.tacticalMotif)
        assertEquals("d5c7", result.betterMoveInfo?.moveUci)
    }

    @Test
    fun detectMotif_recognizesDeflectionAndOverloading() {
        // Отвлечение: 1. Qxd5! отвлекает чёрного ферзя d8 от защиты поля e8 под 2. Re8#
        val deflectionBoard = Board().apply {
            loadFromFen("3q2k1/5ppp/8/3n4/3Q4/8/8/4R1K1 w - - 0 1")
        }
        assertEquals(TacticalMotif.DEFLECTION, analyzer.detectMotif(deflectionBoard, "d4d5"))

        // Перегрузка: чёрный ферзь b7 одновременно защищает ладью a8 и слона e7; 1. Rxe7!
        val overloadingBoard = Board().apply {
            loadFromFen("r5k1/1q2bppp/8/8/8/8/8/R3R1K1 w - - 0 1")
        }
        assertEquals(TacticalMotif.OVERLOADING, analyzer.detectMotif(overloadingBoard, "e1e7"))
    }
}
