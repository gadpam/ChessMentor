package com.example.chessmentor.domain.training

import com.example.chessmentor.data.engine.AnalysisLine
import com.example.chessmentor.data.engine.ChessEngine
import com.example.chessmentor.domain.engine.EngineAnalysisProfile
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class TrainingMoveVerifierTest {
    private val fen = Board().fen
    private val move = Move(Square.D2, Square.D4)
    private fun line(
        uci: String,
        cp: Int,
        depth: Int = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH
    ) = AnalysisLine(uci, cp, null, listOf(uci), depth = depth)
    private fun engine(ready: Boolean = true, search: (String) -> AnalysisLine?) = object : ChessEngine {
        override suspend fun init() = ready
        override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int) = search(fen)
        override suspend fun evaluate(fen: String, depthLimit: Int): Int = error("Need a verified score")
        override suspend fun getBestMove(fen: String, depthLimit: Int): String? = error("Need a line")
        override suspend fun setOption(name: String, value: String) = Unit
        override fun stop() = Unit
        override fun destroy() = Unit
    }

    @Test fun unavailableIsNeitherAMistakeNorAnEqualPosition() = runBlocking {
        val cases = listOf(engine(false) { null }, engine { null }, engine { error("engine stopped") },
            engine { if (it == fen) line("e2e4", 0) else null })
        for (engine in cases) {
            assertEquals(TrainingMoveQuality.UNAVAILABLE, verifyTrainingMove(engine, fen, move, false))
        }
    }

    @Test fun boundedEngineScoresAreUnavailableAtRootAndAfterTheAttempt() = runBlocking {
        val boundedRoot = engine {
            AnalysisLine("e2e4", 0, null, listOf("e2e4"), bound = "lowerbound")
        }
        assertEquals(
            "Even an exact best-move match must not turn a bound into a verified verdict",
            TrainingMoveQuality.UNAVAILABLE,
            verifyTrainingMove(boundedRoot, fen, Move(Square.E2, Square.E4), false)
        )

        val boundedAttempt = engine { qFen ->
            if (qFen == fen) line("e2e4", 100)
            else AnalysisLine("d7d5", -80, null, listOf("d7d5"), bound = "upperbound")
        }
        assertEquals(
            "A bound after the user's move is not an exact score for classifying the move",
            TrainingMoveQuality.UNAVAILABLE,
            verifyTrainingMove(boundedAttempt, fen, move, false)
        )

        val unknownBound = engine { qFen ->
            if (qFen == fen) line("e2e4", 100)
            else AnalysisLine("d7d5", -80, null, listOf("d7d5"), bound = "future-bound-kind")
        }
        assertEquals(
            "Unknown bound markers must fail closed too",
            TrainingMoveQuality.UNAVAILABLE,
            verifyTrainingMove(unknownBound, fen, move, false)
        )
    }

    @Test fun shallowEngineScoresAreUnavailableAtRootAndAfterTheAttempt() = runBlocking {
        val shallowRoot = engine { line("e2e4", 50, depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH - 1) }
        assertEquals(
            TrainingMoveQuality.UNAVAILABLE,
            verifyTrainingMove(shallowRoot, fen, Move(Square.E2, Square.E4), false)
        )

        val shallowAfterAttempt = engine { qFen ->
            if (qFen == fen) line("e2e4", 100)
            else line("d7d5", -80, depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH - 1)
        }
        assertEquals(
            TrainingMoveQuality.UNAVAILABLE,
            verifyTrainingMove(shallowAfterAttempt, fen, move, false)
        )
    }

    @Test fun illegalOrInconsistentNonMateLinesAreUnavailable() = runBlocking {
        val root = line("e2e4", 100)
        val after = line("d7d5", 80)
        val badRootLines = listOf(
            root.copy(bestMove = "e2e5", principalVariation = listOf("e2e5")),
            root.copy(principalVariation = emptyList()),
            root.copy(principalVariation = listOf("d2d4")),
            root.copy(principalVariation = listOf("e2e4", "e7e4")),
            root.copy(score = Int.MIN_VALUE),
            root.copy(score = ChessEngine.MATE_VALUE + 1)
        )
        for (bad in badRootLines) {
            assertEquals(TrainingMoveQuality.UNAVAILABLE, verifyTrainingMove(engine { bad }, fen, move, false))
        }
        // A best-move match must not bypass validation of the rest of the PV.
        val badBest = root.copy(principalVariation = listOf("e2e4", "e7e4"))
        assertEquals(
            TrainingMoveQuality.UNAVAILABLE,
            verifyTrainingMove(engine { badBest }, fen, Move(Square.E2, Square.E4), false)
        )
        for (bad in listOf(
            after.copy(bestMove = "d7d3", principalVariation = listOf("d7d3")),
            after.copy(principalVariation = emptyList()),
            after.copy(principalVariation = listOf("d7d5", "e7e5")),
            after.copy(score = Int.MIN_VALUE)
        )) {
            assertEquals(
                TrainingMoveQuality.UNAVAILABLE,
                verifyTrainingMove(engine { if (it == fen) root else bad }, fen, move, false)
            )
        }
    }

    @Test fun illegalUserMoveAndTerminalRootAreUnavailableWithoutEngine() = runBlocking {
        var searches = 0
        val engine = engine { searches++; line("e2e4", 0) }
        assertEquals(TrainingMoveQuality.UNAVAILABLE, verifyTrainingMove(engine, fen, Move(Square.E2, Square.E5), false))
        val mateFen = "7k/6Q1/6K1/8/8/8/8/8 b - - 0 1"
        assertEquals(TrainingMoveQuality.UNAVAILABLE, verifyTrainingMove(engine, mateFen, Move(Square.H8, Square.H7), false))
        assertEquals(0, searches)
    }

    @Test fun compareVerifiedOpponentScoreFromPlayersPerspective() = runBlocking {
        for ((opponentScore, expected) in listOf(-80 to TrainingMoveQuality.EXCELLENT, 80 to TrainingMoveQuality.MISTAKE)) {
            val requestedDepths = mutableListOf<Int>()
            val engine = object : ChessEngine {
                override suspend fun init() = true
                override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? {
                    requestedDepths.add(depthLimit)
                    return if (fen == this@TrainingMoveVerifierTest.fen) {
                        line("e2e4", 100)
                    } else {
                        line("d7d5", opponentScore)
                    }
                }
                override suspend fun evaluate(fen: String, depthLimit: Int): Int = error("Need a verified score")
                override suspend fun getBestMove(fen: String, depthLimit: Int): String? = error("Need a line")
                override suspend fun setOption(name: String, value: String) = Unit
                override fun stop() = Unit
                override fun destroy() = Unit
            }
            assertEquals(expected, verifyTrainingMove(engine, fen, move, false))
            assertEquals(
                listOf(EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH, EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH),
                requestedDepths
            )
        }
    }

    @Test(expected = CancellationException::class) fun cancellationIsNotAVerdict(): Unit = runBlocking {
        verifyTrainingMove(engine { throw CancellationException() }, fen, move, false)
        Unit
    }

    @Test fun incompleteMateLineCannotPenalizeAlternativeInPhilidor() = runBlocking {
        val fen = "6k1/pp3ppp/1q6/3Q4/8/8/PPP2nPP/4R1K1 b - - 1 1"
        val optimalCheck = Move(Square.F2, Square.H3) // 1... Nh3+
        val slowerCheck = Move(Square.F2, Square.D3)  // Alternative; the mock's mate claim is intentionally unverified.
        val boardOptimal = Board().apply { loadFromFen(fen); doMove(optimalCheck) }
        val boardSlower = Board().apply { loadFromFen(fen); doMove(slowerCheck) }

        val m3Score = ChessEngine.MATE_VALUE - 300
        val oppM2Score = -(ChessEngine.MATE_VALUE - 200)
        val oppM3Score = -(ChessEngine.MATE_VALUE - 300)

        val engine = engine { qFen ->
            when (qFen) {
                fen -> AnalysisLine(
                    "f2h3", m3Score, 3, listOf("f2h3"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH
                )
                boardOptimal.fen -> AnalysisLine(
                    "g1h1", oppM2Score, -2, listOf("g1h1"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH
                )
                boardSlower.fen -> AnalysisLine(
                    "g1h1", oppM3Score, -3, listOf("g1h1"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH
                )
                else -> null
            }
        }

        // Exact best-move match is accepted without a mate-based penalty; truncated PV is
        // insufficient to reject a different move or infer the mating tempo.
        assertEquals(TrainingMoveQuality.BEST, verifyTrainingMove(engine, fen, optimalCheck, false))
        assertEquals(TrainingMoveQuality.UNAVAILABLE, verifyTrainingMove(engine, fen, slowerCheck, false))
    }

    @Test fun completedMateLinesCompareTempoFromThePlayersPerspective() = runBlocking {
        // The root has mate in two. 1.Kg3 retains that tempo; 1.Qe2 leads to mate in three.
        // PVs are legal mating variations found with Stockfish 19, not proofs over all defenses.
        val root = Board().apply { loadFromFen("8/8/8/8/6K1/8/Q7/6k1 w - - 0 1") }
        val sameTempo = Move(Square.G4, Square.G3)
        val slower = Move(Square.A2, Square.E2)
        val afterSame = Board().apply { loadFromFen(root.fen); doMove(sameTempo) }
        val afterSlower = Board().apply { loadFromFen(root.fen); doMove(slower) }
        val depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH
        val rootLine = AnalysisLine("g4f3", 99800, 2, listOf("g4f3", "g1h1", "a2g2"), depth = depth)
        val sameLine = AnalysisLine("g1h1", -99900, -1, listOf("g1h1", "a2a1"), depth = depth)
        val slowerLine = AnalysisLine("g1h1", -99800, -2, listOf("g1h1", "g4f3", "h1g1", "e2g2"), depth = depth)
        val engine = engine { qFen ->
            when (qFen) {
                root.fen -> rootLine
                afterSame.fen -> sameLine
                afterSlower.fen -> slowerLine
                else -> null
            }
        }
        assertEquals(TrainingMoveQuality.BEST, verifyTrainingMove(engine, root.fen, sameTempo, false))
        assertEquals(TrainingMoveQuality.MISTAKE, verifyTrainingMove(engine, root.fen, slower, false))
    }

    @Test fun mateBasedRejectionNeedsACompleteLegalMateLine() = runBlocking {
        val board = Board().apply { loadFromFen("4r1k1/5ppp/8/8/8/8/P4PPP/6K1 w - - 0 1") }
        val best = line("g1f1", -400)
        val mate = AnalysisLine("e8e1", 99900, 1, listOf("e8e1"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH)
        val move = Move(Square.A2, Square.A3)
        val complete = engine { if (it == board.fen) best else mate }
        assertEquals(TrainingMoveQuality.MISTAKE, verifyTrainingMove(complete, board.fen, move, false))

        val badLines = listOf(
            mate.copy(principalVariation = emptyList()),
            mate.copy(bestMove = "e8e2", principalVariation = listOf("e8e2")),
            mate.copy(mateIn = -1),
            mate.copy(score = 99800, mateIn = 2),
            mate.copy(bound = "lowerbound"),
            mate.copy(depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH - 1)
        )
        for (bad in badLines) {
            val incomplete = engine { if (it == board.fen) best else bad }
            assertEquals(TrainingMoveQuality.UNAVAILABLE, verifyTrainingMove(incomplete, board.fen, move, false))
        }
        val badBest = best.copy(score = 99900, mateIn = 1)
        val invalidRoot = engine { if (it == board.fen) badBest else mate }
        assertEquals(TrainingMoveQuality.UNAVAILABLE, verifyTrainingMove(invalidRoot, board.fen, move, false))
    }

    @Test fun crushingAdvantageTolerance_requiresFivePawnEdgeAndTightLoss() = runBlocking {
        val boardAfter = Board().apply { loadFromFen(fen); doMove(move) }

        // При +4.00 (400 сП) потеря 60 сП уже не прощается
        val subFiveEngine = engine { qFen ->
            if (qFen == fen) line("e2e4", 460) else line("d7d5", -400)
        }
        assertEquals(TrainingMoveQuality.MISTAKE, verifyTrainingMove(subFiveEngine, fen, move, false))

        // При >= +5.00 (550 сП) и потере <= 55 сП равноценный выигрывающий путь допускается
        val crushingEngine = engine { qFen ->
            if (qFen == fen) line("e2e4", 600) else if (qFen == boardAfter.fen) line("d7d5", -550) else null
        }
        assertEquals(TrainingMoveQuality.EXCELLENT, verifyTrainingMove(crushingEngine, fen, move, false))
    }
}
