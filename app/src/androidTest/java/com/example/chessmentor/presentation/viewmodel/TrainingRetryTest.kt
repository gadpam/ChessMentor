package com.example.chessmentor.presentation.viewmodel

import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import com.example.chessmentor.data.engine.AnalysisLine
import com.example.chessmentor.data.engine.ChessEngine
import com.example.chessmentor.di.AppContainer
import com.example.chessmentor.domain.entity.AnalysisStatus
import com.example.chessmentor.domain.entity.AnalyzedMove
import com.example.chessmentor.domain.entity.ChessColor
import com.example.chessmentor.domain.entity.Exercise
import com.example.chessmentor.domain.entity.ExerciseSource
import com.example.chessmentor.domain.entity.Game
import com.example.chessmentor.domain.entity.MoveQuality
import com.example.chessmentor.domain.entity.TacticalPattern
import com.example.chessmentor.domain.entity.TacticalTheme
import com.example.chessmentor.domain.entity.User
import com.example.chessmentor.domain.engine.EngineAnalysisProfile
import com.example.chessmentor.domain.repository.ExerciseRepository
import com.example.chessmentor.domain.repository.TransactionRunner
import com.example.chessmentor.domain.training.AttemptMetadata
import com.example.chessmentor.domain.training.CuratedExerciseBank
import com.example.chessmentor.domain.training.ExerciseMetadata
import com.example.chessmentor.domain.training.TrainingMode
import com.example.chessmentor.domain.usecase.PersistTrainingAttemptUseCase
import com.example.chessmentor.domain.usecase.PersistRetryPositionUseCase
import com.example.chessmentor.domain.util.ChessMoveUtils
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingRetryTest {
    private fun currentJob(instance: Any, fieldName: String): Job =
        instance.javaClass.getDeclaredField(fieldName).let { field ->
            field.isAccessible = true
            field.get(instance) as Job
        }

    @Test fun sameMoveCanBeRecheckedWithoutPenaltyOrDuplicateAttempt() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "RetryTest", email = "retry${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        // A scripted verdict for a legal non-book move; no JNI or network dependency.
        val engine = object : ChessEngine by container.chessEngine {
            var searches = 0
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? {
                assertEquals(puzzle.fen, fen)
                return if (++searches < 3) null else AnalysisLine("a2a3", 0, null, listOf("a2a3"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH)
            }
        }
        val vm = TrainingViewModel(container, engine)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked }
            val move = Move(Square.A2, Square.A3)
            withContext(Dispatchers.Main) { vm.onMoveMade(move) }
            awaitState { it.checkUnavailable }
            withContext(Dispatchers.Main) {
                vm.returnFromMoveCheck()
                assertEquals(puzzle.fen, vm.uiState.value.board.fen)
                vm.onMoveMade(move)
            }
            awaitState { it.checkUnavailable }
            assertEquals(user.rating, container.userRepository.findById(uid)?.rating)
            assertTrue(repo.getAttemptsByUserId(uid).isEmpty())
            withContext(Dispatchers.Main) {
                vm.retryMoveCheck()
                vm.retryMoveCheck() // duplicate tap while evaluating
            }
            awaitState { it.isSolved && it.nextReviewNote != null }
            val attempt = repo.getAttemptsByUserId(uid).single()
            assertTrue(attempt.solved)
            assertEquals(listOf("a2a3"), AttemptMetadata.extractActualMoves(attempt))
            assertEquals(0, AttemptMetadata.extractRetryCount(attempt))
            val committedDelta = requireNotNull(container.userRepository.findById(uid)).rating - user.rating
            assertTrue(committedDelta > 0)
            withContext(Dispatchers.Main) {
                assertEquals(committedDelta, vm.uiState.value.lastRatingDelta)
                assertEquals(committedDelta, vm.uiState.value.sessionStats.netRatingDelta)
            }
            assertEquals(3, engine.searches)
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun incompleteMateVerificationDoesNotPenalizeAndCanBeRetried() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "MateRetry", email = "materetry${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val engine = object : ChessEngine by container.chessEngine {
            @Volatile var complete = false
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine =
                if (fen == puzzle.fen) {
                    AnalysisLine("d1d8", 99900, 1, if (complete) listOf("d1d8") else emptyList(), depth = depthLimit)
                } else {
                    AnalysisLine("a7a6", 0, null, listOf("a7a6"), depth = depthLimit)
                }
        }
        val vm = TrainingViewModel(container, engine)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked }
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A3)) }
            awaitState { it.checkUnavailable }
            val unavailable = withContext(Dispatchers.Main) { vm.uiState.value }
            assertEquals(0, unavailable.sessionStats.failed)
            assertEquals(user.rating, container.userRepository.findById(uid)?.rating)
            assertTrue(repo.getAttemptsByUserId(uid).isEmpty())
            engine.complete = true
            withContext(Dispatchers.Main) { vm.retryMoveCheck() }
            awaitState { !it.checkUnavailable && it.sessionStats.failed == 1 }
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun trainingIgnoresLateCheckAfterReloadingSameExercise() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "LateCheck", email = "latecheck${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val engine = object : ChessEngine by container.chessEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? {
                started.complete(Unit)
                return try {
                    withContext(NonCancellable) { release.await() }
                    throw IllegalStateException("late engine failure")
                } finally {
                    finished.complete(Unit)
                }
            }
        }
        val vm = TrainingViewModel(container, engine)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked }
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A3)) }
            withTimeout(10_000) { started.await() }
            val oldCheck = withContext(Dispatchers.Main) { currentJob(vm, "currentJob") }
            withContext(Dispatchers.Main) { vm.selectMode(TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked && it.board.fen == puzzle.fen }
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.D1, Square.D8)) }
            awaitState { it.isSolved }
            release.complete(Unit)
            withTimeout(10_000) { finished.await(); oldCheck.join() }
            val current = withContext(Dispatchers.Main) { vm.uiState.value }
            assertTrue(current.isSolved)
            assertFalse(current.checkUnavailable)
            assertEquals(0, current.sessionStats.failed)
            assertEquals(Square.D1 to Square.D8, current.lastMove)
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun initAfterSessionSummaryWithExplicitModeClearsSummaryAndLoadsNewMode() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "ModeSwitch", email = "modeswitch${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val vm = TrainingViewModel(container)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.SmartSession) }
            awaitState { !it.isLoading && it.hasActiveExercise }
            repeat(10) {
                withContext(Dispatchers.Main) { vm.onSkipExercise() }
                awaitState { !it.isLoading }
            }
            awaitState { it.sessionSummary != null }
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.Daily) }
            awaitState { !it.isLoading && it.sessionSummary == null && it.mode == TrainingMode.Daily }
            assertEquals(TrainingMode.Daily, vm.uiState.value.mode)
            assertTrue(vm.uiState.value.hasActiveExercise)

            withContext(Dispatchers.Main) { vm.showInitializationError("Ошибка теста") }
            val errState = withContext(Dispatchers.Main) { vm.uiState.value }
            assertTrue(errState.isInitializationError)
            assertTrue(!errState.isLoading)
            assertEquals("Ошибка теста", errState.feedbackMessage)
        } finally {
            vm.viewModelScope.cancel()
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun immediateNextExerciseAfterSolveStillPersistsSolvedAttemptMoves() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "FastNext", email = "fastnext${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val vm = TrainingViewModel(container)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(10)
        }
        try {
            val savedEx = repo.saveExercise(
                puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1)
            )
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked }
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.D1, Square.D8)) }
            awaitState { it.isSolved }
            // Simulate tapping "Следующая" immediately on the same frame `isSolved` becomes true.
            withContext(Dispatchers.Main) { vm.loadNextExercise() }
            awaitState { !it.isLoading }
            withTimeout(15_000L) {
                while (repo.getAttemptsByUserId(uid).isEmpty()) delay(20)
            }
            val attempt = repo.getAttemptsByUserId(uid).single()
            assertEquals(savedEx.id, attempt.exerciseId)
            assertTrue(attempt.solved)
            assertEquals(listOf("d1d8"), AttemptMetadata.extractActualMoves(attempt))
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun switchingModeAfterSolvedAndFreeAnalysisClearsTransientFlags() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "TransientReset", email = "treset${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val vm = TrainingViewModel(container)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(15)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked }
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.D1, Square.D8)) }
            awaitState { it.isSolved }
            withContext(Dispatchers.Main) { vm.onToggleFreeAnalysis() }
            awaitState { it.isFreeAnalysisMode && !it.isSavingResult }

            // Delete the source game mistakes/exercises then switch to MyMistakes so it hits NoSuitableExercises.
            repo.deleteBySourceGameId(gid)
            withContext(Dispatchers.Main) { vm.selectMode(TrainingMode.MyMistakes) }
            awaitState { !it.isLoading && it.mode == TrainingMode.MyMistakes }

            val after = withContext(Dispatchers.Main) { vm.uiState.value }
            assertTrue(!after.isSolved)
            assertTrue(!after.isSolutionRevealed)
            assertTrue(!after.isFreeAnalysisMode)
            assertTrue(!after.isAnalyzingPosition)
            assertTrue(!after.isAnimatingPunishment)
            assertTrue(!after.checkUnavailable)
            assertTrue(after.reviewSteps.isEmpty())
            assertTrue(after.lastRatingDelta == null)
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun revealSolutionClearsCheckUnavailableAndPendingRetry() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "RevealRetry", email = "revretry${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val unavailableEngine = object : ChessEngine by container.chessEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? = null
        }
        val vm = TrainingViewModel(container, unavailableEngine)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(15)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked }
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A3)) }
            awaitState { it.checkUnavailable }

            withContext(Dispatchers.Main) { vm.onRevealSolution() }
            awaitState { it.isSolutionRevealed }
            val revealed = withContext(Dispatchers.Main) { vm.uiState.value }
            assertTrue(!revealed.checkUnavailable)
            assertTrue(revealed.isSolutionRevealed)

            // No-op because pendingCheck was cleared on reveal.
            withContext(Dispatchers.Main) { vm.returnFromMoveCheck() }
            assertTrue(withContext(Dispatchers.Main) { vm.uiState.value.isSolutionRevealed })
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun verifiedMateResponseRemainsAvailableAfterTruncatedAnimation() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "MateEvidence", email = "mate_evidence_${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val startFen = Board().fen
        val badMove = Move(Square.F2, Square.F3)
        val afterFen = Board().apply { loadFromFen(startFen); check(doMove(badMove)) }.fen
        val responseMoves = listOf("a7a6", "a2a3", "e7e5", "g2g4", "d8h4")
        val engine = object : ChessEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? = when (fen) {
                startFen -> AnalysisLine("e2e4", 0, null, listOf("e2e4"), depth = depthLimit)
                afterFen -> AnalysisLine("a7a6", 99700, 3, responseMoves, depth = depthLimit)
                else -> null
            }
            override suspend fun getBestMove(fen: String, depthLimit: Int): String? = null
            override suspend fun evaluate(fen: String, depthLimit: Int) = 0
            override suspend fun setOption(name: String, value: String) = Unit
            override fun stop() = Unit
            override fun destroy() = Unit
        }
        val clock = AtomicLong(1_000L)
        val vm = TrainingViewModel(container, engine) { clock.get() }
        val repo = container.exerciseRepository
        try {
            repo.saveExercise(Exercise(
                fenPosition = startFen,
                solutionMoves = listOf("e2e4"),
                tacticalPattern = TacticalPattern.BACK_RANK_MATE,
                patternClusterId = "BACK_RANK_MATE_MEDIUM",
                difficultyRating = 45,
                theme = TacticalTheme.TACTIC,
                createdFrom = ExerciseSource.MISTAKE,
                sourceGameId = gid,
                sourceMoveNumber = 1
            ))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            withTimeout(15_000L) {
                while (!withContext(Dispatchers.Main) { vm.uiState.value.hasActiveExercise && !vm.uiState.value.isInputLocked }) delay(20)
            }
            assertEquals(null, withContext(Dispatchers.Main) { vm.uiState.value.currentMistakeAnalysis })
            withContext(Dispatchers.Main) { clock.set(11_000L); vm.onMoveMade(badMove) }
            withTimeout(20_000L) {
                while (withContext(Dispatchers.Main) {
                    vm.uiState.value.currentMistakeAnalysis?.verifiedMateResponse == null ||
                        !vm.uiState.value.isAnimatingPunishment
                }) delay(20)
            }
            withContext(Dispatchers.Main) { clock.set(131_000L); vm.onPauseTraining() }
            withTimeout(20_000L) {
                while (withContext(Dispatchers.Main) { vm.uiState.value.isAnimatingPunishment }) delay(20)
            }
            withContext(Dispatchers.Main) {
                assertTrue(vm.uiState.value.isPaused)
                assertTrue(vm.uiState.value.isInputLocked)
                clock.set(151_000L); vm.onResumeTraining()
                assertFalse(vm.uiState.value.isInputLocked)
                assertEquals(141_000L, vm.javaClass.getDeclaredField("startTime").apply { isAccessible = true }.getLong(vm))
                assertEquals(151_000L, vm.javaClass.getDeclaredField("plyTurnStartedAt").apply { isAccessible = true }.getLong(vm))
            }
            val state = withContext(Dispatchers.Main) { vm.uiState.value }
            val evidence = requireNotNull(state.currentMistakeAnalysis?.verifiedMateResponse)
            assertEquals(startFen, state.board.fen)
            assertEquals("f3", evidence.attemptedMoveSan)
            assertEquals(afterFen, evidence.startFen)
            assertEquals(responseMoves, evidence.movesUci)
            assertEquals("1... a6 2. a3 e5 3. g4 Qh4#", evidence.numberedSan)
            assertFalse(state.moveRevealedInExercise)
            assertEquals(1, state.sessionStats.failed)
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun invalidExplanationLinesDoNotCreateAnUnverifiedOpponentResponse() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val startFen = "4r1k1/5pp1/7p/8/Q7/8/4RPPP/4R1K1 w - - 0 1"
        val move = Move(Square.H2, Square.H3)
        val afterFen = Board().apply { loadFromFen(startFen); check(doMove(move)) }.fen
        val depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH
        val validResponse = AnalysisLine("e8e2", 500, null, listOf("e8e2"), depth = depth)
        val cases = listOf(
            "bound" to validResponse.copy(bound = "lowerbound"),
            "illegal PV" to validResponse.copy(principalVariation = listOf("e8e2", "a1a8")),
            "unfinished mate" to validResponse.copy(score = 99900, mateIn = 1)
        )

        for ((name, badExplanation) in cases) {
            val user = container.userRepository.save(
                User(nickname = "Explanation", email = "explain_${System.nanoTime()}@test.local", passwordHash = "test")
            )
            val uid = requireNotNull(user.id)
            val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
            val gid = requireNotNull(game.id)
            var responseCalls = 0
            var unverifiedCalls = 0
            val fake = object : ChessEngine {
                override suspend fun init() = true
                override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? = when (fen) {
                    startFen -> AnalysisLine("e2e8", 900, null, listOf("e2e8", "g8h7", "a4c2"), depth = depthLimit)
                    afterFen -> if (++responseCalls == 1) validResponse else badExplanation
                    else -> null
                }
                override suspend fun getBestMove(fen: String, depthLimit: Int): String? {
                    unverifiedCalls++
                    return "e8e2"
                }
                override suspend fun evaluate(fen: String, depthLimit: Int) = 0
                override suspend fun setOption(name: String, value: String) = Unit
                override fun stop() = Unit
                override fun destroy() = Unit
            }
            val vm = TrainingViewModel(container, fake)
            val repo = container.exerciseRepository
            try {
                repo.saveExercise(Exercise(
                    fenPosition = startFen,
                    solutionMoves = listOf("e2e8", "g8h7", "a4c2"),
                    tacticalPattern = TacticalPattern.BACK_RANK_MATE,
                    patternClusterId = "BACK_RANK_MATE_MEDIUM",
                    difficultyRating = 45,
                    theme = TacticalTheme.TACTIC,
                    createdFrom = ExerciseSource.MISTAKE,
                    sourceGameId = gid,
                    sourceMoveNumber = 1
                ))
                withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
                withTimeout(15_000L) {
                    while (!withContext(Dispatchers.Main) { vm.uiState.value.hasActiveExercise && !vm.uiState.value.isInputLocked }) delay(20)
                }
                withContext(Dispatchers.Main) { vm.onMoveMade(move) }
                withTimeout(15_000L) {
                    while (withContext(Dispatchers.Main) { vm.uiState.value.feedbackMessage != "Ход не принят. Объяснение сейчас недоступно." }) delay(20)
                }
                val state = withContext(Dispatchers.Main) { vm.uiState.value }
                assertEquals(name, afterFen, state.board.fen)
                assertTrue(name, state.arrows.isEmpty())
                assertEquals(name, null, state.currentMistakeAnalysis)
                assertEquals(name, 1, state.sessionStats.failed)
                assertFalse(name, state.checkUnavailable)
                assertEquals(name, 2, responseCalls)
                assertEquals(name, 0, unverifiedCalls)
                assertEquals(name, 1, repo.getAttemptsByUserId(uid).size)
            } finally {
                vm.viewModelScope.cancel()
                repo.deleteBySourceGameId(gid)
                container.gameRepository.deleteById(gid)
                container.userRepository.deleteById(uid)
            }
        }
    }

    @Test fun unavailableExplanationDoesNotInventResponseOrUndoVerdictAndContinuationStillWorks() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "VerifyEngine", email = "vengine${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val startFen = "4r1k1/5pp1/7p/8/Q7/8/4RPPP/4R1K1 w - - 0 1"
        val repo = container.exerciseRepository

        val badMove = Move(Square.H2, Square.H3)
        val badFen = Board().apply {
            loadFromFen(startFen)
            assertTrue(ChessMoveUtils.isStrictlyLegal(this, badMove))
            assertTrue(doMove(badMove))
        }.fen
        val altMove = Move(Square.A4, Square.E8)
        val altFen = Board().apply {
            loadFromFen(startFen)
            assertTrue(ChessMoveUtils.isStrictlyLegal(this, altMove))
            assertTrue(doMove(altMove))
        }.fen

        var badFenLineCalls = 0
        var fallbackGetBestMoveCalls = 0
        var altContinuationCalls = 0
        var freeAnalysisCalls = 0

        val fakeEngine = object : ChessEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? = when (fen) {
                startFen -> {
                    freeAnalysisCalls++
                    AnalysisLine("e2e8", 900, null, listOf("e2e8", "g8h7", "a4c2"), depth = depthLimit)
                }
                badFen -> {
                    badFenLineCalls++
                    // First call verifies the mistake; returning null on the second routes into fallbackMistakeHandling.
                    if (badFenLineCalls == 1) AnalysisLine("e8e2", 500, null, listOf("e8e2"), depth = depthLimit) else null
                }
                altFen -> {
                    altContinuationCalls++
                    AnalysisLine("g8h7", -880, null, listOf("g8h7", "e8e4"), depth = depthLimit)
                }
                else -> null
            }
            override suspend fun evaluate(fen: String, depthLimit: Int): Int = 0
            override suspend fun getBestMove(fen: String, depthLimit: Int): String? {
                if (fen == badFen) {
                    fallbackGetBestMoveCalls++
                    return "e8e2"
                }
                return null
            }
            override suspend fun setOption(name: String, value: String) = Unit
            override fun stop() = Unit
            override fun destroy() = Unit
        }
        val vm = TrainingViewModel(container, fakeEngine)
        suspend fun awaitState(stage: String, predicate: (TrainingUiState) -> Boolean) {
            try {
                withTimeout(30_000L) {
                    while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
                }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                val snapshot = withContext(Dispatchers.Main) { vm.uiState.value }
                throw AssertionError(
                    "Timed out at '$stage': loading=${snapshot.isLoading}, active=${snapshot.hasActiveExercise}, " +
                        "locked=${snapshot.isInputLocked}, solved=${snapshot.isSolved}, " +
                        "punishment=${snapshot.isAnimatingPunishment}, freeAnalysis=${snapshot.isFreeAnalysisMode}, " +
                        "analyzing=${snapshot.isAnalyzingPosition}, bestMove=${snapshot.analysisBestMoveUci}, " +
                        "lastMove=${snapshot.lastMove}, fen=${snapshot.board.fen}",
                    timeout
                )
            }
        }
        try {
            repo.saveExercise(
                Exercise(
                    fenPosition = startFen,
                    solutionMoves = listOf("e2e8", "g8h7", "a4c2"),
                    tacticalPattern = TacticalPattern.BACK_RANK_MATE,
                    patternClusterId = "BACK_RANK_MATE_MEDIUM",
                    difficultyRating = 45,
                    theme = TacticalTheme.TACTIC,
                    createdFrom = ExerciseSource.MISTAKE,
                    sourceGameId = gid,
                    sourceMoveNumber = 1
                )
            )
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState("exercise loaded") { it.hasActiveExercise && !it.isInputLocked }

            // The move is independently rejected, but the later explanation search is unavailable.
            // No unverified fallback move should be searched for or shown as an opponent response.
            withContext(Dispatchers.Main) { vm.onMoveMade(badMove) }
            awaitState("explanation unavailable") {
                it.isAnimatingPunishment && it.feedbackMessage == "Ход не принят. Объяснение сейчас недоступно."
            }
            val unavailable = withContext(Dispatchers.Main) { vm.uiState.value }
            assertEquals(badFen, unavailable.board.fen)
            assertTrue(unavailable.arrows.isEmpty())
            assertEquals(null, unavailable.currentMistakeAnalysis)
            assertEquals(1, unavailable.sessionStats.failed)
            assertFalse(unavailable.checkUnavailable)
            assertEquals(1, repo.getAttemptsByUserId(uid).size)
            assertFalse(repo.getAttemptsByUserId(uid).single().solved)
            awaitState("mistake handling reset") { !it.isAnimatingPunishment && !it.isInputLocked && it.board.fen == startFen }
            val reset = withContext(Dispatchers.Main) { vm.uiState.value }
            assertTrue(reset.feedbackMessage.orEmpty().contains("Объяснение сейчас недоступно"))
            assertEquals(1, reset.sessionStats.failed)
            assertEquals(2, badFenLineCalls)
            assertEquals(0, fallbackGetBestMoveCalls)

            // 2. Alternative move a4e8 -> verifyTrainingMove + fetchEvenContinuationForOpponent via verificationEngine
            withContext(Dispatchers.Main) { vm.onMoveMade(altMove) }
            awaitState("alternative continuation applied") { !it.isInputLocked && it.lastMove == (Square.G8 to Square.H7) }
            assertTrue(altContinuationCalls >= 2)

            // 3. Finish line & trigger free analysis on starting position via verificationEngine
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.E8, Square.E4)) }
            awaitState("alternative line solved") { it.isSolved }
            val callsBeforeFreeAnalysis = freeAnalysisCalls
            withContext(Dispatchers.Main) {
                vm.onReviewFirst()
                vm.onToggleFreeAnalysis()
            }
            awaitState("free analysis completed") { it.isFreeAnalysisMode && !it.isAnalyzingPosition && it.analysisBestMoveUci == "e2e8" }
            assertTrue(freeAnalysisCalls > callsBeforeFreeAnalysis)
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun verificationEngineExtendsShortNonCuratedSolution() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "ExtendEngine", email = "ext${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val startFen = "r5k1/5ppp/8/8/8/8/3R1PPP/3R2K1 w - - 0 1"
        val repo = container.exerciseRepository
        var extensionCalls = 0
        val fakeEngine = object : ChessEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? {
                if (fen == startFen) {
                    extensionCalls++
                    return AnalysisLine("d2d8", ChessEngine.MATE_VALUE, 2, listOf("d2d8", "a8d8", "d1d8"), depth = EngineAnalysisProfile.PUZZLE_GENERATION_DEPTH)
                }
                return null
            }
            override suspend fun evaluate(fen: String, depthLimit: Int): Int = 0
            override suspend fun getBestMove(fen: String, depthLimit: Int): String? = null
            override suspend fun setOption(name: String, value: String) = Unit
            override fun stop() = Unit
            override fun destroy() = Unit
        }
        val vm = TrainingViewModel(container, fakeEngine)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            repo.saveExercise(
                Exercise(
                    fenPosition = startFen,
                    solutionMoves = listOf("d2d8"),
                    tacticalPattern = TacticalPattern.BACK_RANK_MATE,
                    patternClusterId = "BACK_RANK_MATE_EASY",
                    difficultyRating = 25,
                    theme = TacticalTheme.MATE,
                    createdFrom = ExerciseSource.MISTAKE,
                    sourceGameId = gid,
                    sourceMoveNumber = 1
                )
            )
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked }
            assertEquals(1, extensionCalls)
            assertEquals(2, withContext(Dispatchers.Main) { vm.uiState.value.totalPlayerSteps })
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun corruptedOpponentStepRollsBackWithoutFalseWinOrRating() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "CorruptSeq", email = "corrupt${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.BLACK, playedAt = 1L, pgnData = "1. a3 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_black_2" }
        val repo = container.exerciseRepository
        val clock = AtomicLong(1_000L)
        val vm = TrainingViewModel(container, clock = { clock.get() })
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isAnimatingIntro && !it.isInputLocked }

            withContext(Dispatchers.Main) {
                vm.overrideTargetSequenceForTest(listOf("d7d1", "e1e8", "d8d1"))
                clock.set(11_000L)
                vm.onMoveMade(Move(Square.D7, Square.D1))
                clock.set(13_000L); vm.onPauseTraining()
                clock.set(16_000L); vm.onResumeTraining()
                assertTrue(vm.uiState.value.isInputLocked)
                clock.set(21_000L)
            }
            awaitState { !it.isInputLocked && it.board.fen == puzzle.fen && it.feedbackMessage?.contains("Не удалось применить ответ соперника") == true }

            val state = withContext(Dispatchers.Main) { vm.uiState.value }
            assertTrue(!state.isSolved)
            assertEquals(puzzle.fen, state.board.fen)
            assertEquals(11_000L, vm.javaClass.getDeclaredField("startTime").apply { isAccessible = true }.getLong(vm))
            assertEquals(11_000L, vm.javaClass.getDeclaredField("plyTurnStartedAt").apply { isAccessible = true }.getLong(vm))
            assertEquals(user.rating, container.userRepository.findById(uid)?.rating)
            assertTrue(repo.getAttemptsByUserId(uid).isEmpty())
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun pauseDuringIntroAnimationPreservesPausedAndLockedStateAfterIntro() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "IntroPause", email = "intropause${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.BLACK, playedAt = 1L, pgnData = "1. a3 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_black_2" }
        val repo = container.exerciseRepository
        val vm = TrainingViewModel(container)
        suspend fun awaitFast(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(5)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitFast { it.isAnimatingIntro }
            withContext(Dispatchers.Main) { vm.onPauseTraining(nowMs = 1_000_000L) }
            awaitFast { !it.isAnimatingIntro }

            val pausedState = withContext(Dispatchers.Main) { vm.uiState.value }
            assertTrue(pausedState.isPaused)
            assertTrue(pausedState.isInputLocked)
            assertEquals(puzzle.fen, pausedState.board.fen)

            withContext(Dispatchers.Main) { vm.onResumeTraining(nowMs = 1_120_000L) }
            val resumedState = withContext(Dispatchers.Main) { vm.uiState.value }
            assertTrue(!resumedState.isPaused)
            assertTrue(!resumedState.isInputLocked)
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun skillTransferExhaustedUnseenPoolDoesNotFallbackToGeneralQueue() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "TransferVM", email = "transfervm${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val sourceGame = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val otherGame = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 2L, pgnData = "1. d4 *"))
        val sourceGid = requireNotNull(sourceGame.id)
        val otherGid = requireNotNull(otherGame.id)
        val repo = container.exerciseRepository
        val vm = TrainingViewModel(container)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            CuratedExerciseBank.ensureSeeded(repo)
            val allAccessible = repo.findAccessibleByUserId(uid)
            for (ex in allAccessible.filter { it.theme == TacticalTheme.FORK }) {
                val id = ex.id ?: continue
                repo.saveAttempt(
                    com.example.chessmentor.domain.entity.ExerciseAttempt(
                        userId = uid,
                        exerciseId = id,
                        solved = true,
                        timeSpentSeconds = 4,
                        movesMade = listOf(ex.solutionMoves.firstOrNull() ?: "a1a2"),
                        attemptedAt = 10_000L
                    )
                )
            }
            val unseenOtherFork = repo.saveExercise(
                Exercise(
                    fenPosition = "r5k1/5ppp/8/8/8/8/4RPPP/6K1 w - - 0 1",
                    solutionMoves = listOf("e2e8"),
                    tacticalPattern = TacticalPattern.FORK_KNIGHT,
                    patternClusterId = "FORK_KNIGHT_EASY",
                    difficultyRating = 35,
                    theme = TacticalTheme.FORK,
                    createdFrom = ExerciseSource.MISTAKE,
                    sourceGameId = otherGid,
                    sourceMoveNumber = 4
                )
            )
            // Даже при наличии нетронутых задач в общем банке (MATE/PIN/DEFENSE) перенос должен
            // отдать только незнакомую задачу этого навыка (unseenOtherFork), а при next — завершиться честно.
            val mode = TrainingMode.SkillTransfer(
                pattern = TacticalPattern.FORK_KNIGHT,
                theme = TacticalTheme.FORK,
                isDefensive = false,
                excludeSourceGameId = sourceGid
            )
            withContext(Dispatchers.Main) { vm.init(user, mode) }
            awaitState { !it.isLoading && it.hasActiveExercise && !it.isInputLocked }

            val loaded = withContext(Dispatchers.Main) { vm.uiState.value }
            assertEquals(mode, loaded.mode)
            assertEquals(unseenOtherFork.fenPosition, loaded.board.fen)

            withContext(Dispatchers.Main) { vm.loadNextExercise() }
            awaitState { !it.isLoading }

            val afterExhausted = withContext(Dispatchers.Main) { vm.uiState.value }
            assertTrue(!afterExhausted.hasActiveExercise)
            assertTrue(afterExhausted.feedbackMessage?.contains("проверили навык") == true)
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(sourceGid)
            repo.deleteBySourceGameId(otherGid)
            container.gameRepository.deleteById(sourceGid)
            container.gameRepository.deleteById(otherGid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun threeWrongMoves_capsZeroPenaltyGuessingAndRevealsSolution() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "CapGuess", email = "capguess${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val wrongEngine = object : ChessEngine by container.chessEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? =
                if (fen == puzzle.fen) {
                    AnalysisLine("d1d8", ChessEngine.MATE_VALUE - 100, 1, listOf("d1d8"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH)
                } else {
                    AnalysisLine("a7d7", 50, null, listOf("a7d7"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH)
                }
            override suspend fun getBestMove(fen: String, depthLimit: Int): String? = "a7d7"
        }
        val vm = TrainingViewModel(container, wrongEngine)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(25_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked }

            // 1-я и 2-я ошибки оставляют доску открытой для повторного расчёта
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A3)) }
            awaitState { !it.isAnimatingPunishment && !it.isInputLocked }
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A4)) }
            awaitState { !it.isAnimatingPunishment && !it.isInputLocked }

            // 3-я ошибка останавливает бесконечный перебор и раскрывает решение с блокировкой доски
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.H2, Square.H3)) }
            awaitState { it.isSolutionRevealed && !it.isAnimatingPunishment }

            val capped = withContext(Dispatchers.Main) { vm.uiState.value }
            assertTrue(capped.isSolutionRevealed)
            assertTrue(capped.isInputLocked)
            assertFalse(capped.isSolved)
            assertEquals(3, capped.sessionStats.failed)
            assertEquals(0, capped.sessionStats.solved)
            // Попытка сыграть 4-й ход после раскрытия игнорируется
            val boardFenBeforeExtra = capped.board.fen
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.D1, Square.D8)) }
            assertEquals(boardFenBeforeExtra, withContext(Dispatchers.Main) { vm.uiState.value.board.fen })
            assertFalse(withContext(Dispatchers.Main) { vm.uiState.value.isSolved })
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun fullHintCompletion_doesNotIncrementSolvedOrEmitSolvedSound() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "FullHintHonest", email = "fhh${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val vm = TrainingViewModel(container)
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(15)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked }

            withContext(Dispatchers.Main) {
                vm.onHintClicked()
                vm.onHintClicked() // FULL_SOLUTION arrow
                vm.onMoveMade(Move(Square.D1, Square.D8))
            }
            awaitState { it.isSolved }

            val state = withContext(Dispatchers.Main) { vm.uiState.value }
            assertEquals(0, state.sessionStats.solved)
            assertEquals(1, state.sessionStats.failed)
            assertNotEquals(TrainingSoundEvent.SOLVED, state.soundEvent)

            withTimeout(10_000L) {
                while (repo.getAttemptsByUserId(uid).isEmpty()) delay(20)
            }
            val saved = repo.getAttemptsByUserId(uid).single()
            assertFalse(saved.solved)
            assertFalse(AttemptMetadata.isIndependentSolve(saved))
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun boardViewModel_unavailableAndIncompleteMateDoNotIncrementAttempts() = runBlocking {
        val vm = BoardViewModel()
        val pgn = "1. e4 e5 2. Nf3 Nc6 3. a3 Bc5 *"
        val analyzed = AnalyzedMove(
            gameId = 1L,
            moveIndex = 4,
            moveNumber = 3,
            color = ChessColor.WHITE,
            quality = MoveQuality.MISTAKE,
            san = "a3",
            bestMove = "Bb5",
            evalBefore = 30,
            evalAfter = -20,
            evalLoss = 50,
            comment = "Неточность. Сильнее: 3. Bb5."
        )
        val game = Game(
            id = 1L,
            userId = 1L,
            pgnData = pgn,
            playerColor = ChessColor.WHITE,
            playedAt = 1L,
            analysisStatus = AnalysisStatus.COMPLETED
        )

        suspend fun awaitIdleRetry() = withTimeout(10_000L) {
            while (withContext(Dispatchers.Main) { vm.retryState.value?.isCheckingEngine == true }) {
                delay(15)
            }
        }

        val unavailableEngine = object : ChessEngine {
            override suspend fun init() = false
            override suspend fun evaluate(fen: String, depthLimit: Int) = 0
            override suspend fun getBestMove(fen: String, depthLimit: Int): String? = null
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? = null
            override suspend fun setOption(name: String, value: String) = Unit
            override fun stop() = Unit
            override fun destroy() = Unit
        }
        val shallowEngine = object : ChessEngine by unavailableEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int) =
                AnalysisLine(
                    "a7a6",
                    0,
                    null,
                    listOf("a7a6"),
                    depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH - 1
                )
        }
        val boundedEngine = object : ChessEngine by unavailableEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int) =
                AnalysisLine(
                    "a7a6",
                    0,
                    null,
                    listOf("a7a6"),
                    depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH,
                    bound = "upperbound"
                )
        }
        val illegalPvEngine = object : ChessEngine by unavailableEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int) =
                AnalysisLine("a7a4", 0, null, listOf("a7a4"), depth = depthLimit)
        }
        val slowerMateEngine = object : ChessEngine by unavailableEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine {
                // These mate scores intentionally have truncated PVs: neither is proof of mate.
                return if (fen.contains("/1B2p3/")) {
                    AnalysisLine("a7a6", -(ChessEngine.MATE_VALUE - 100), -1, listOf("a7a6"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH)
                } else {
                    AnalysisLine("a7a6", -(ChessEngine.MATE_VALUE - 200), -2, listOf("a7a6"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH)
                }
            }
        }

        try {
            withContext(Dispatchers.Main) {
                vm.loadGame(game, emptyList(), listOf(analyzed), listOf(20, 20, 25, 25, 30, -20, -20))
                vm.goToMove(4)
                vm.startRetryCurrentMove()
                vm.submitRetryMove(Move(Square.F1, Square.C4), engine = unavailableEngine)
            }
            awaitIdleRetry()
            val afterUnavailable = withContext(Dispatchers.Main) { vm.retryState.value!! }
            assertEquals(0, afterUnavailable.attemptsCount)
            assertFalse(afterUnavailable.isSolved)
            assertTrue(afterUnavailable.feedback.contains("попытка не засчитана"))

            withContext(Dispatchers.Main) { vm.submitRetryMove(Move(Square.F1, Square.C4)) }
            val withoutEngine = withContext(Dispatchers.Main) { vm.retryState.value!! }
            assertEquals(0, withoutEngine.attemptsCount)
            assertTrue(withoutEngine.feedback.contains("попытка не засчитана"))

            for (untrustedEngine in listOf(shallowEngine, boundedEngine, illegalPvEngine)) {
                withContext(Dispatchers.Main) {
                    vm.submitRetryMove(Move(Square.F1, Square.C4), engine = untrustedEngine)
                }
                awaitIdleRetry()
                val afterUntrusted = withContext(Dispatchers.Main) { vm.retryState.value!! }
                assertEquals("Shallow, bounded or illegal PVs must not count as an attempt", 0, afterUntrusted.attemptsCount)
                assertFalse(afterUntrusted.isSolved)
            }

            withContext(Dispatchers.Main) {
                vm.submitRetryMove(Move(Square.F1, Square.C4), engine = slowerMateEngine)
            }
            awaitIdleRetry()
            val afterSlowerMate = withContext(Dispatchers.Main) { vm.retryState.value!! }
            assertEquals("An incomplete mate PV must not count as an attempt", 0, afterSlowerMate.attemptsCount)
            assertFalse(afterSlowerMate.isSolved)
            assertTrue(afterSlowerMate.feedback.contains("попытка не засчитана"))
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun boardRetryUsesKnownCheckmateWithoutSearchingTerminalPosition() = runBlocking {
        val vm = BoardViewModel()
        val fen = "6k1/r4ppp/8/8/8/8/P4PPP/3R2K1 w - - 0 1"
        val game = Game(
            id = 1L, userId = 1L,
            pgnData = "[SetUp \"1\"]\n[FEN \"$fen\"]\n\n1. a3 *",
            playerColor = ChessColor.WHITE, playedAt = 1L, analysisStatus = AnalysisStatus.COMPLETED
        )
        val analyzed = AnalyzedMove(
            gameId = 1L, moveIndex = 0, moveNumber = 1, color = ChessColor.WHITE,
            quality = MoveQuality.MISTAKE, san = "a3", bestMove = "Rd8#",
            evalBefore = 99900, evalAfter = 0, evalLoss = 500, comment = "Сильнее: 1. Rd8#."
        )
        val engine = object : ChessEngine {
            var searches = 0
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine {
                val board = Board().apply { loadFromFen(fen) }
                check(!board.isMated && !board.isDraw) { "Terminal position must not be searched" }
                searches++
                return AnalysisLine("a7a6", 0, null, listOf("a7a6"), depth = depthLimit)
            }
            override suspend fun evaluate(fen: String, depthLimit: Int) = error("Unexpected evaluate")
            override suspend fun getBestMove(fen: String, depthLimit: Int): String? = error("Unexpected getBestMove")
            override suspend fun setOption(name: String, value: String) = Unit
            override fun stop() = Unit
            override fun destroy() = Unit
        }
        try {
            withContext(Dispatchers.Main) {
                vm.loadGame(game, emptyList(), listOf(analyzed), listOf(99900, 0))
                vm.goToMove(0)
                vm.startRetryCurrentMove()
                vm.submitRetryMove(Move(Square.H2, Square.H3), engine = engine)
            }
            withTimeout(10_000) {
                while (withContext(Dispatchers.Main) { vm.retryState.value?.isCheckingEngine == true }) delay(15)
            }
            val result = withContext(Dispatchers.Main) { vm.retryState.value!! }
            assertFalse(result.isSolved)
            assertEquals(1, result.attemptsCount)
            assertFalse(result.feedback.contains("попытка не засчитана"))
            assertEquals(1, engine.searches)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun boardRetryIgnoresLateEngineFailureAfterReenteringSameMove() = runBlocking {
        val vm = BoardViewModel()
        val game = Game(
            id = 1L, userId = 1L, pgnData = "1. e4 e5 2. Nf3 Nc6 3. a3 Bc5 *",
            playerColor = ChessColor.WHITE, playedAt = 1L, analysisStatus = AnalysisStatus.COMPLETED
        )
        val analyzed = AnalyzedMove(
            gameId = 1L, moveIndex = 4, moveNumber = 3, color = ChessColor.WHITE,
            quality = MoveQuality.MISTAKE, san = "a3", bestMove = "Bb5",
            evalBefore = 30, evalAfter = -20, evalLoss = 50, comment = "Неточность. Сильнее: 3. Bb5."
        )
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val engine = object : ChessEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? {
                started.complete(Unit)
                return try {
                    withContext(NonCancellable) { release.await() }
                    throw IllegalStateException("late engine failure")
                } finally {
                    finished.complete(Unit)
                }
            }
            override suspend fun evaluate(fen: String, depthLimit: Int) = 0
            override suspend fun getBestMove(fen: String, depthLimit: Int): String? = null
            override suspend fun setOption(name: String, value: String) = Unit
            override fun stop() = Unit
            override fun destroy() = Unit
        }
        try {
            withContext(Dispatchers.Main) {
                vm.loadGame(game, emptyList(), listOf(analyzed), listOf(20, 20, 25, 25, 30, -20, -20))
                vm.goToMove(4)
                vm.startRetryCurrentMove()
                vm.submitRetryMove(Move(Square.F1, Square.C4), engine = engine)
            }
            withTimeout(10_000) { started.await() }
            val oldCheck = withContext(Dispatchers.Main) { currentJob(vm, "retryCheckJob") }
            withContext(Dispatchers.Main) {
                vm.exitRetryMode()
                vm.startRetryCurrentMove()
                vm.submitRetryMove(Move(Square.F1, Square.B5))
                assertTrue(vm.retryState.value!!.isSolved)
            }
            release.complete(Unit)
            // Wait for the old job itself, not just the fake engine callback.
            withTimeout(10_000) { finished.await(); oldCheck.join() }
            val current = withContext(Dispatchers.Main) { vm.retryState.value!! }
            assertTrue(current.isSolved)
            assertEquals(1, current.attemptsCount)
            assertFalse(current.feedback.contains("попытка не засчитана"))
            assertEquals(Square.F1 to Square.B5, withContext(Dispatchers.Main) { vm.lastMove.value })
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
        }
    }

    @Test fun boardRetryLateSaveDoesNotMarkReopenedSameMoveAsSaved() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        for (oldSaveFails in listOf(false, true)) {
            val game = Game(
                id = 1L, userId = 1L, pgnData = "1. e4 e5 2. Nf3 Nc6 3. a3 Bc5 *",
                playerColor = ChessColor.WHITE, playedAt = 1L, analysisStatus = AnalysisStatus.COMPLETED
            )
            val analyzed = AnalyzedMove(
                gameId = 1L, moveIndex = 4, moveNumber = 3, color = ChessColor.WHITE,
                quality = MoveQuality.MISTAKE, san = "a3", bestMove = "Bb5",
                evalBefore = 30, evalAfter = -20, evalLoss = 50, comment = "Сильнее: 3. Bb5."
            )
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val queries = AtomicInteger()
            val stored = AtomicReference<Exercise?>(null)
            val repo = object : ExerciseRepository by container.exerciseRepository {
                override suspend fun findBySourceGameAndMove(gameId: Long, moveNumber: Int): Exercise? {
                    if (queries.incrementAndGet() == 1) {
                        started.complete(Unit)
                        release.await()
                        if (oldSaveFails) throw IllegalStateException("late save failure")
                    }
                    return stored.get()
                }
                override suspend fun findUserExerciseByFen(userId: Long, fen: String): Exercise? = null
                override suspend fun saveExercise(exercise: Exercise): Exercise =
                    exercise.copy(id = 7001L).also { stored.set(it) }
            }
            // This fake only tests session isolation; Room rollback is tested separately.
            val transactions = object : TransactionRunner {
                override suspend fun <T> run(block: suspend () -> T): T = block()
            }
            val vm = BoardViewModel(PersistRetryPositionUseCase(repo, transactions))
            try {
                withContext(Dispatchers.Main) {
                    vm.loadGame(game, emptyList(), listOf(analyzed), listOf(20, 20, 25, 25, 30, -20, -20))
                    vm.goToMove(4)
                    vm.startRetryCurrentMove()
                    vm.submitRetryMove(Move(Square.F1, Square.B5))
                    assertTrue(vm.retryState.value!!.isSolved)
                    vm.saveSolvedRetryToRepetition(1L)
                    assertTrue(vm.retryState.value!!.isSavingRepetition)
                }
                withTimeout(10_000) { started.await() }
                val oldSave = withContext(Dispatchers.Main) {
                    vm.viewModelScope.coroutineContext[Job]!!.children.single()
                }
                withContext(Dispatchers.Main) {
                    vm.exitRetryMode()
                    vm.startRetryCurrentMove()
                    vm.submitRetryMove(Move(Square.F1, Square.B5))
                    assertTrue(vm.retryState.value!!.isSolved)
                }
                release.complete(Unit)
                withTimeout(10_000) { oldSave.join() }
                withContext(Dispatchers.Main) {
                    val current = vm.retryState.value!!
                    assertTrue(current.isSolved)
                    assertEquals(1, current.attemptsCount)
                    assertFalse(current.isSavingRepetition)
                    assertNull(current.savedRepetitionMessage)
                    assertNull(current.savedExerciseId)
                    if (oldSaveFails) assertNull(stored.get()) else assertNotNull(stored.get())
                    vm.saveSolvedRetryToRepetition(1L)
                }
                withTimeout(10_000) {
                    while (withContext(Dispatchers.Main) { vm.retryState.value?.savedRepetitionMessage == null }) {
                        delay(15)
                    }
                }
                withContext(Dispatchers.Main) {
                    val current = vm.retryState.value!!
                    assertFalse(current.isSavingRepetition)
                    assertEquals(7001L, requireNotNull(current.savedExerciseId))
                    val expectedMessage = if (oldSaveFails) "сохранена" else "уже есть"
                    assertTrue(current.savedRepetitionMessage!!.contains(expectedMessage))
                    assertEquals(2, queries.get())
                }
            } finally {
                release.complete(Unit)
                vm.viewModelScope.cancel()
            }
        }
    }

    @Test fun smartSession_tracksSkippedStepsAndResetsCountersOnRestart_andMultiPlyDetectsImpulsiveBlunder() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "SmartW10", email = "sw10_${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.BLACK, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val repo = container.exerciseRepository

        // 1. SmartSession tracking: skip step 1 -> step 2 reflects SKIPPED + CURRENT, restart clears counters
        val sessionVm = TrainingViewModel(container)
        suspend fun awaitSession(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(sessionVm.uiState.value) }) delay(15)
        }
        try {
            withContext(Dispatchers.Main) { sessionVm.init(user, TrainingMode.SmartSession) }
            awaitSession { it.hasActiveExercise && !it.isInputLocked && it.sessionStepNumber == 1 }
            val step1Initial = withContext(Dispatchers.Main) { sessionVm.uiState.value }
            assertEquals(0, step1Initial.sessionCleanCount)
            assertEquals(0, step1Initial.sessionSkippedCount)
            assertEquals(SmartSessionStepStatus.CURRENT, step1Initial.sessionStepStatuses.firstOrNull())

            withContext(Dispatchers.Main) { sessionVm.onSkipExercise() }
            awaitSession { it.hasActiveExercise && !it.isInputLocked && it.sessionStepNumber == 2 }
            val step2State = withContext(Dispatchers.Main) { sessionVm.uiState.value }
            assertEquals(0, step2State.sessionCleanCount)
            assertEquals(1, step2State.sessionSkippedCount)
            assertEquals(SmartSessionStepStatus.SKIPPED, step2State.sessionStepStatuses[0])
            assertEquals(SmartSessionStepStatus.CURRENT, step2State.sessionStepStatuses[1])

            withContext(Dispatchers.Main) { sessionVm.restartSmartSession() }
            awaitSession { it.hasActiveExercise && !it.isInputLocked && it.sessionStepNumber == 1 }
            val restarted = withContext(Dispatchers.Main) { sessionVm.uiState.value }
            assertEquals(0, restarted.sessionCleanCount)
            assertEquals(0, restarted.sessionFailedCount)
            assertEquals(0, restarted.sessionSkippedCount)
            assertEquals(SmartSessionStepStatus.CURRENT, restarted.sessionStepStatuses[0])
        } finally {
            sessionVm.viewModelScope.cancel()
        }

        // 2. Multi-ply impulsive blunder detection on ply 2 after deliberate ply 0
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_black_2" }
        val blunderEngine = object : ChessEngine by container.chessEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine {
                return if (fen.contains(" w ")) {
                    AnalysisLine("a3a4", 500, null, listOf("a3a4"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH)
                } else {
                    AnalysisLine("d8d1", ChessEngine.MATE_VALUE - 100, 1, listOf("d8d1"), depth = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH)
                }
            }
        }
        val plyVm = TrainingViewModel(container, blunderEngine)
        suspend fun awaitPly(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(plyVm.uiState.value) }) delay(10)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { plyVm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitPly { it.hasActiveExercise && !it.isInputLocked && it.currentStepNumber == 1 }

            withContext(Dispatchers.Main) { plyVm.onMoveMade(Move(Square.D7, Square.D1)) }
            awaitPly { it.currentStepNumber == 2 && !it.isInputLocked }

            // Wait past the 150ms accidental-tap guard while staying well under the ~2.75s impulsive ply threshold
            delay(300)
            withContext(Dispatchers.Main) { plyVm.onMoveMade(Move(Square.H7, Square.H6)) }
            awaitPly { it.sessionStats.failed == 1 && !it.isAnimatingPunishment }

            val afterBlunder = withContext(Dispatchers.Main) { plyVm.uiState.value }
            assertEquals(1, afterBlunder.sessionStats.impulsiveMistakes)

            withTimeout(10_000L) {
                while (repo.getAttemptsByUserId(uid).isEmpty()) delay(20)
            }
            val saved = repo.getAttemptsByUserId(uid).single()
            assertFalse(saved.solved)
            assertTrue(AttemptMetadata.isImpulsive(saved))
        } finally {
            plyVm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }
    @Test fun explanationReviewClockOverlapsPauseAndIgnoresStaleDisposal() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "ReviewClock", email = "reviewclock${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val repo = container.exerciseRepository
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val vm = TrainingViewModel(container)
        fun field(name: String) = vm.javaClass.getDeclaredField(name).apply { isAccessible = true }
        fun getLong(name: String) = field(name).getLong(vm)
        fun elapsed(now: Long): Int = vm.javaClass.getDeclaredMethod("effectiveElapsedSeconds", Long::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(vm, now) as Int
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            withTimeout(15_000L) {
                while (!withContext(Dispatchers.Main) { vm.uiState.value.let { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro } }) delay(20)
            }
            withContext(Dispatchers.Main) {
                field("startTime").setLong(vm, 1_000L)
                field("plyTurnStartedAt").setLong(vm, 1_500L)
                val snapshot = vm.uiState.value
                val first = requireNotNull(vm.beginExplanationReview(snapshot, 4_000L))
                assertEquals(3, elapsed(9_000L))
                vm.onPauseTraining(6_000L)
                vm.endExplanationReview(first, 8_000L)
                assertEquals(3, elapsed(10_000L))
                vm.onResumeTraining(11_000L)
                assertEquals(8_000L, getLong("startTime"))
                assertEquals(8_500L, getLong("plyTurnStartedAt"))
                assertEquals(5, elapsed(13_000L))

                val second = requireNotNull(vm.beginExplanationReview(vm.uiState.value, 14_000L))
                vm.onPauseTraining(15_000L)
                vm.onResumeTraining(17_000L) // Review still owns the clock.
                assertEquals(6, elapsed(18_000L))
                vm.endExplanationReview(second, 19_000L)
                assertEquals(13_000L, getLong("startTime"))
                assertEquals(13_500L, getLong("plyTurnStartedAt"))
                assertEquals(7, elapsed(20_000L))
                assertEquals(null, vm.beginExplanationReview(snapshot, 20_000L)) // stale UI snapshot

                val stale = requireNotNull(vm.beginExplanationReview(vm.uiState.value, 21_000L))
                vm.onSkipExercise()
                val newStart = getLong("startTime")
                vm.endExplanationReview(stale, 99_000L)
                assertEquals(newStart, getLong("startTime"))
            }
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun reviewedTimeIsExcludedFromSavedAttemptAndFirstMoveThinkTime() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "ReviewSave", email = "reviewsave${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val repo = container.exerciseRepository
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val vm = TrainingViewModel(container)
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            withTimeout(15_000L) {
                while (!withContext(Dispatchers.Main) { vm.uiState.value.let { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro } }) delay(20)
            }
            withContext(Dispatchers.Main) {
                val now = System.currentTimeMillis()
                for (name in listOf("startTime", "plyTurnStartedAt")) {
                    vm.javaClass.getDeclaredField(name).apply { isAccessible = true }.setLong(vm, now - 70_000L)
                }
                val token = requireNotNull(vm.beginExplanationReview(vm.uiState.value, now - 60_000L))
                // An attempted training move while the dialog owns the clock is ignored.
                vm.onMoveMade(Move(Square.D1, Square.D8))
                assertFalse(vm.uiState.value.isSolved)
                vm.endExplanationReview(token, now)
                vm.onMoveMade(Move(Square.D1, Square.D8))
            }
            val saved = withTimeout(15_000L) {
                var attempts = repo.getAttemptsByUserId(uid)
                while (attempts.isEmpty()) { delay(20); attempts = repo.getAttemptsByUserId(uid) }
                attempts.single()
            }
            assertTrue(saved.solved)
            assertTrue(saved.timeSpentSeconds in 10..15)
            assertTrue(requireNotNull(AttemptMetadata.extractFirstMoveThinkMs(saved)) in 10_000L..15_000L)
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun pauseAndUnavailableCheckShareOneClockAndKeepBoardLocked() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "CheckPause", email = "checkpause${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val clock = AtomicLong(1_000L)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = object : ChessEngine by container.chessEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? {
                entered.complete(Unit)
                release.await()
                return null
            }
        }
        val vm = TrainingViewModel(container, engine) { clock.get() }
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        fun field(name: String) = vm.javaClass.getDeclaredField(name).apply { isAccessible = true }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro }
            withContext(Dispatchers.Main) {
                clock.set(11_000L)
                vm.onMoveMade(Move(Square.A2, Square.A3))
            }
            withTimeout(15_000L) { entered.await() }
            withContext(Dispatchers.Main) {
                clock.set(13_000L); vm.onPauseTraining()
                clock.set(16_000L); vm.onResumeTraining()
                assertTrue(vm.uiState.value.isInputLocked)
                val checkingFen = vm.uiState.value.board.fen
                vm.onMoveMade(Move(Square.D1, Square.D8))
                assertEquals(checkingFen, vm.uiState.value.board.fen)
                assertFalse(vm.uiState.value.isSolved)
                clock.set(17_000L); vm.onPauseTraining()
                clock.set(22_000L); release.complete(Unit)
            }
            awaitState { it.checkUnavailable && it.isPaused }
            withContext(Dispatchers.Main) {
                vm.returnFromMoveCheck()
                vm.retryMoveCheck()
                assertTrue(vm.uiState.value.checkUnavailable)
                assertTrue(vm.uiState.value.isPaused)
                clock.set(25_000L); vm.onResumeTraining()
                assertTrue(vm.uiState.value.isInputLocked)
                clock.set(30_000L); vm.returnFromMoveCheck()
                assertEquals(puzzle.fen, vm.uiState.value.board.fen)
                assertFalse(vm.uiState.value.isInputLocked)
                assertEquals(20_000L, field("startTime").getLong(vm))
                assertEquals(20_000L, field("plyTurnStartedAt").getLong(vm))
                clock.set(32_000L); vm.onMoveMade(Move(Square.D1, Square.D8))
            }
            val saved = withTimeout(15_000L) {
                var attempts = repo.getAttemptsByUserId(uid)
                while (attempts.isEmpty()) { delay(20); attempts = repo.getAttemptsByUserId(uid) }
                attempts.single()
            }
            assertTrue(saved.solved)
            assertEquals(12, saved.timeSpentSeconds)
            assertEquals(12_000L, AttemptMetadata.extractFirstMoveThinkMs(saved))
            assertEquals(0, AttemptMetadata.extractRetryCount(saved))
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun retryAfterUnavailableKeepsOriginalCheckingIntervalExcluded() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "CheckRetryClock", email = "checkretryclock${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val clock = AtomicLong(1_000L)
        val release = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        val engine = object : ChessEngine by container.chessEngine {
            var searches = 0
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? {
                if (++searches == 1) return null
                entered.complete(Unit)
                release.await()
                return AnalysisLine("a2a3", 0, null, listOf("a2a3"), depth = depthLimit)
            }
        }
        val vm = TrainingViewModel(container, engine) { clock.get() }
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro }
            withContext(Dispatchers.Main) { clock.set(11_000L); vm.onMoveMade(Move(Square.A2, Square.A3)) }
            awaitState { it.checkUnavailable }
            withContext(Dispatchers.Main) { clock.set(20_000L); vm.retryMoveCheck() }
            withTimeout(15_000L) { entered.await() }
            withContext(Dispatchers.Main) {
                clock.set(22_000L); vm.onPauseTraining()
                clock.set(25_000L); vm.onResumeTraining()
                assertTrue(vm.uiState.value.isInputLocked)
                clock.set(30_000L); release.complete(Unit)
            }
            val saved = withTimeout(15_000L) {
                var attempts = repo.getAttemptsByUserId(uid)
                while (attempts.isEmpty()) { delay(20); attempts = repo.getAttemptsByUserId(uid) }
                attempts.single()
            }
            assertTrue(saved.solved)
            assertEquals(10, saved.timeSpentSeconds)
            assertEquals(10_000L, AttemptMetadata.extractFirstMoveThinkMs(saved))
            assertEquals(0, AttemptMetadata.extractRetryCount(saved))
            assertEquals(2, engine.searches)
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun automaticMistakeExplanationAndPauseDoNotInflateRetryTime() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "MistakeClock", email = "mistakeclock${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val repo = container.exerciseRepository
        val fen = "4r1k1/5pp1/7p/8/Q7/8/4RPPP/4R1K1 w - - 0 1"
        val badMove = Move(Square.H2, Square.H3)
        val badFen = Board().apply { loadFromFen(fen); check(doMove(badMove)) }.fen
        val clock = AtomicLong(1_000L)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = object : ChessEngine by container.chessEngine {
            var responseSearches = 0
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(position: String, depthLimit: Int): AnalysisLine? = when (position) {
                fen -> AnalysisLine("e2e8", 900, null, listOf("e2e8"), depth = depthLimit)
                badFen -> if (++responseSearches == 1) {
                    AnalysisLine("e8e2", 500, null, listOf("e8e2"), depth = depthLimit)
                } else {
                    entered.complete(Unit)
                    release.await()
                    null // Verdict already established; explanation is unavailable.
                }
                else -> null
            }
        }
        val vm = TrainingViewModel(container, engine) { clock.get() }
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(20_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            repo.saveExercise(Exercise(
                fenPosition = fen, solutionMoves = listOf("e2e8"),
                tacticalPattern = TacticalPattern.BACK_RANK_MATE, patternClusterId = "BACK_RANK_MATE_MEDIUM",
                difficultyRating = 45, theme = TacticalTheme.TACTIC, createdFrom = ExerciseSource.MISTAKE,
                sourceGameId = gid, sourceMoveNumber = 1
            ))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro }
            withContext(Dispatchers.Main) { clock.set(11_000L); vm.onMoveMade(badMove) }
            withTimeout(15_000L) { entered.await() }
            withContext(Dispatchers.Main) {
                assertEquals(1, vm.uiState.value.sessionStats.failed)
                clock.set(31_000L); vm.onPauseTraining()
                clock.set(91_000L); vm.onResumeTraining()
                assertTrue(vm.uiState.value.isInputLocked)
                clock.set(131_000L); release.complete(Unit)
            }
            awaitState { !it.isAnimatingPunishment && !it.isInputLocked && it.board.fen == fen }
            withContext(Dispatchers.Main) {
                val start = vm.javaClass.getDeclaredField("startTime").apply { isAccessible = true }.getLong(vm)
                val ply = vm.javaClass.getDeclaredField("plyTurnStartedAt").apply { isAccessible = true }.getLong(vm)
                assertEquals(121_000L, start)
                assertEquals(131_000L, ply)
                clock.set(134_000L); vm.onMoveMade(Move(Square.E2, Square.E8))
            }
            val attempts = withTimeout(15_000L) {
                var result = repo.getAttemptsByUserId(uid)
                while (result.size < 2) { delay(20); result = repo.getAttemptsByUserId(uid) }
                result
            }
            val failed = attempts.single { !it.solved }
            val solved = attempts.single { it.solved }
            assertEquals(10, failed.timeSpentSeconds)
            assertEquals(13, solved.timeSpentSeconds)
            assertEquals(1, AttemptMetadata.extractRetryCount(solved))
            assertTrue(withContext(Dispatchers.Main) { vm.uiState.value.feedbackMessage.orEmpty().isNotEmpty() })
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun automaticSolutionAtMistakeLimitDoesNotDiscardBackgroundPause() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "MistakeLimitPause", email = "limitpause${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val repo = container.exerciseRepository
        val fen = "4r1k1/5pp1/7p/8/Q7/8/4RPPP/4R1K1 w - - 0 1"
        val badMove = Move(Square.H2, Square.H3)
        val badFen = Board().apply { loadFromFen(fen); check(doMove(badMove)) }.fen
        val clock = AtomicLong(1_000L)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = object : ChessEngine by container.chessEngine {
            var responseSearches = 0
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(position: String, depthLimit: Int): AnalysisLine? = when (position) {
                fen -> AnalysisLine("e2e8", 900, null, listOf("e2e8"), depth = depthLimit)
                badFen -> if (++responseSearches == 1) {
                    AnalysisLine("e8e2", 500, null, listOf("e8e2"), depth = depthLimit)
                } else {
                    entered.complete(Unit)
                    release.await()
                    null
                }
                else -> null
            }
        }
        val vm = TrainingViewModel(container, engine) { clock.get() }
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(20_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            repo.saveExercise(Exercise(
                fenPosition = fen, solutionMoves = listOf("e2e8"),
                tacticalPattern = TacticalPattern.BACK_RANK_MATE, patternClusterId = "BACK_RANK_MATE_MEDIUM",
                difficultyRating = 45, theme = TacticalTheme.TACTIC, createdFrom = ExerciseSource.MISTAKE,
                sourceGameId = gid, sourceMoveNumber = 1
            ))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro }
            withContext(Dispatchers.Main) {
                // Exercise the limit transition without waiting through two prior animations.
                vm.javaClass.getDeclaredField("attemptMistakeCount").apply { isAccessible = true }.setInt(vm, 2)
                clock.set(11_000L); vm.onMoveMade(badMove)
            }
            withTimeout(15_000L) { entered.await() }
            withContext(Dispatchers.Main) {
                clock.set(21_000L); vm.onPauseTraining()
                clock.set(31_000L); release.complete(Unit)
            }
            awaitState { it.isSolutionRevealed }
            withContext(Dispatchers.Main) {
                assertTrue(vm.uiState.value.isPaused)
                assertTrue(vm.uiState.value.isInputLocked)
                assertEquals(11_000L, vm.javaClass.getDeclaredField("pauseStartedAt").apply { isAccessible = true }.get(vm))
                assertEquals(false, vm.javaClass.getDeclaredField("moveCheckClockHeld").apply { isAccessible = true }.get(vm))
            }
            assertEquals(10, repo.getAttemptsByUserId(uid).single().timeSpentSeconds)
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun revealingSolutionRemainsLockedAcrossPauseAndRejectsDuplicateActions() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "RevealPause", email = "revealpause${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val persisted = CompletableDeferred<Unit>()
        val vm = TrainingViewModel(container, attemptWriter = { attempt ->
            entered.complete(Unit)
            release.await()
            repo.saveAttempt(attempt)
            persisted.complete(Unit)
        })
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(20_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro }
            withContext(Dispatchers.Main) {
                vm.onRevealSolution()
                assertTrue(vm.uiState.value.isRevealingSolution)
                vm.onPauseTraining() // ON_STOP while the presentation is still pending.
            }
            withTimeout(15_000L) { entered.await() }
            withContext(Dispatchers.Main) {
                assertTrue(vm.uiState.value.isPaused)
                vm.onResumeTraining()
                assertTrue(vm.uiState.value.isInputLocked)
                assertTrue(vm.uiState.value.isRevealingSolution)
                assertEquals("Показываем решение", vm.uiState.value.feedbackMessage)
                val fenBefore = vm.uiState.value.board.fen
                vm.onMoveMade(Move(Square.D1, Square.D8))
                vm.onRevealSolution()
                vm.onSkipExercise()
                assertEquals(fenBefore, vm.uiState.value.board.fen)
                assertTrue(vm.uiState.value.isRevealingSolution)
                assertFalse(vm.uiState.value.isSolved)
                release.complete(Unit)
            }
            withTimeout(15_000L) { persisted.await() }
            awaitState { it.isSolutionRevealed }
            val state = withContext(Dispatchers.Main) { vm.uiState.value }
            assertFalse(state.isRevealingSolution)
            assertTrue(state.isInputLocked)
            assertEquals(1, state.sessionStats.failed)
            val saved = repo.getAttemptsByUserId(uid).single()
            assertFalse(saved.solved)
            assertTrue(AttemptMetadata.isSolutionRevealed(saved))
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun revealSaveSurvivesTaskChangeAndViewModelCancellationWithoutStaleUi() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "RevealLeave", email = "revealleave${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val clock = AtomicLong(1_000L)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val persisted = CompletableDeferred<Unit>()
        val vm = TrainingViewModel(container, attemptWriter = { attempt ->
            entered.complete(Unit)
            release.await()
            repo.saveAttempt(attempt)
            persisted.complete(Unit)
        }, clock = { clock.get() })
        try {
            val savedExercise = repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            withTimeout(15_000L) {
                while (!withContext(Dispatchers.Main) { vm.uiState.value.let { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro } }) delay(20)
            }
            withContext(Dispatchers.Main) { clock.set(11_000L); vm.onRevealSolution() }
            withTimeout(15_000L) { entered.await() }
            withContext(Dispatchers.Main) {
                vm.selectMode(TrainingMode.All) // cancels the old task while its save is blocked
                assertEquals(TrainingMode.All, vm.uiState.value.mode)
                vm.showInitializationError("Новая страница") // then leave the new page as well
                assertFalse(vm.uiState.value.isRevealingSolution)
                vm.viewModelScope.cancel()
                clock.set(100_000L)
                release.complete(Unit)
            }
            withTimeout(15_000L) { persisted.await() }
            val saved = repo.getAttemptsByUserId(uid).single()
            assertEquals(savedExercise.id, saved.exerciseId)
            assertEquals(10, saved.timeSpentSeconds)
            assertTrue(AttemptMetadata.isSolutionRevealed(saved))
            withContext(Dispatchers.Main) {
                assertEquals("Новая страница", vm.uiState.value.feedbackMessage)
                assertFalse(vm.uiState.value.isSolutionRevealed)
                assertFalse(vm.uiState.value.hasActiveExercise)
            }
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun revealedSmartSessionTimeIsRecordedBeforeAnimationAndOnlyOnce() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "RevealSession", email = "revealsession${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val clock = AtomicLong(1_000L)
        val vm = TrainingViewModel(container, clock = { clock.get() })
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(30_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        fun field(name: String) = vm.javaClass.getDeclaredField(name).apply { isAccessible = true }
        try {
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.SmartSession) }
            awaitState { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro && it.sessionStepNumber == 1 }
            withContext(Dispatchers.Main) {
                clock.set(11_000L); vm.onRevealSolution()
                assertTrue(vm.uiState.value.isRevealingSolution)
                assertEquals(10, field("smartSessionTotalSeconds").getInt(vm))
                assertEquals(1, vm.uiState.value.sessionFailedCount)
                clock.set(131_000L)
            }
            awaitState { it.isSolutionRevealed }
            withContext(Dispatchers.Main) { vm.loadNextExercise() }
            awaitState { it.hasActiveExercise && !it.isInputLocked && it.sessionStepNumber == 2 }
            withContext(Dispatchers.Main) {
                assertEquals(10, field("smartSessionTotalSeconds").getInt(vm))
                assertEquals(1, vm.uiState.value.sessionFailedCount)
            }
        } finally {
            vm.viewModelScope.cancel()
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun solveWriteFailureRollsBackRatingAttemptAndCounterAndWarns() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "SolveRollback", email = "rollback${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val repo = container.exerciseRepository
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val callbacks = AtomicInteger()
        val failingRepo = object : ExerciseRepository by repo {
            override suspend fun saveAttempt(attempt: com.example.chessmentor.domain.entity.ExerciseAttempt): com.example.chessmentor.domain.entity.ExerciseAttempt {
                repo.saveAttempt(attempt)
                throw IllegalStateException("failure after attempt insert")
            }
        }
        val writer = PersistTrainingAttemptUseCase(container.userRepository, failingRepo, container.transactionRunner)
        val vm = TrainingViewModel(container, completedAttemptWriter = { attempt, delta, clean -> writer.execute(attempt, delta, clean) })
        try {
            val saved = repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            val exerciseId = requireNotNull(saved.id)
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1), onUserUpdated = { callbacks.incrementAndGet() }) }
            withTimeout(15_000L) {
                while (!withContext(Dispatchers.Main) { vm.uiState.value.let { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro } }) delay(20)
            }
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.D1, Square.D8)) }
            withTimeout(15_000L) {
                while (!withContext(Dispatchers.Main) { vm.uiState.value.saveWarningMessage != null && !vm.uiState.value.isSavingResult }) delay(20)
            }
            withContext(Dispatchers.Main) {
                assertTrue(vm.uiState.value.isSolved)
                assertNull(vm.uiState.value.lastRatingDelta)
                assertEquals(0, vm.uiState.value.sessionStats.netRatingDelta)
            }
            assertEquals(0, callbacks.get())
            assertEquals(user.rating, container.userRepository.findById(uid)?.rating)
            assertEquals(saved.timesSolved, requireNotNull(repo.findById(exerciseId)).timesSolved)
            assertTrue(repo.getAttemptsByUserId(uid).isEmpty())
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun cancellingViewModelDuringSolveTransactionRollsBackAllWrites() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "SolveCancel", email = "solvecancel${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val repo = container.exerciseRepository
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val inserted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        val blockingRepo = object : ExerciseRepository by repo {
            override suspend fun saveAttempt(attempt: com.example.chessmentor.domain.entity.ExerciseAttempt): com.example.chessmentor.domain.entity.ExerciseAttempt {
                val saved = repo.saveAttempt(attempt)
                inserted.complete(Unit)
                release.await() // cancellation interrupts the still-uncommitted transaction
                return saved
            }
        }
        val writer = PersistTrainingAttemptUseCase(container.userRepository, blockingRepo, container.transactionRunner)
        val vm = TrainingViewModel(container, completedAttemptWriter = { attempt, delta, clean ->
            try { writer.execute(attempt, delta, clean) } finally { finished.complete(Unit) }
        })
        try {
            val exercise = repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            withTimeout(15_000L) {
                while (!withContext(Dispatchers.Main) { vm.uiState.value.let { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro } }) delay(20)
            }
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.D1, Square.D8)) }
            withTimeout(15_000L) { inserted.await() }
            withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
            withTimeout(15_000L) { finished.await() }
            assertEquals(user.rating, container.userRepository.findById(uid)?.rating)
            assertEquals(exercise.timesSolved, requireNotNull(repo.findById(requireNotNull(exercise.id))).timesSolved)
            assertTrue(repo.getAttemptsByUserId(uid).isEmpty())
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun nextRequestedDuringSolveSaveWaitsForSingleCommittedSnapshot() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "SolveWait", email = "solvewait${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val repo = container.exerciseRepository
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val vm = TrainingViewModel(container, completedAttemptWriter = { attempt, delta, clean ->
            calls.incrementAndGet()
            entered.complete(Unit)
            release.await() // intentionally outside the Room transaction
            container.persistTrainingAttemptUseCase.execute(attempt, delta, clean)
        })
        suspend fun awaitState(predicate: (TrainingUiState) -> Boolean) = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
        }
        try {
            val exercise = repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            awaitState { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro }
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.D1, Square.D8)) }
            withTimeout(15_000L) { entered.await() }
            withContext(Dispatchers.Main) {
                assertTrue(vm.uiState.value.isSavingResult)
                assertNull(vm.uiState.value.lastRatingDelta)
                vm.loadNextExercise()
                vm.loadNextExercise()
                assertTrue(vm.uiState.value.isSolved)
            }
            assertTrue(repo.getAttemptsByUserId(uid).isEmpty())
            assertEquals(user.rating, container.userRepository.findById(uid)?.rating)
            release.complete(Unit)
            awaitState { !it.isSavingResult && !it.isLoading && it.hasActiveExercise && !it.isSolved }
            val attempts = repo.getAttemptsByUserId(uid)
            assertEquals(1, calls.get())
            assertEquals(1, attempts.size)
            assertEquals(exercise.id, attempts.single().exerciseId)
            assertEquals(listOf("d1d8"), AttemptMetadata.extractActualMoves(attempts.single()))
            assertEquals(exercise.timesSolved + 1, requireNotNull(repo.findById(requireNotNull(exercise.id))).timesSolved)
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun failedSolveWriteWarnsTheCurrentExerciseSession() = runBlocking {
        checkFailedSolveWriteWarning(reopenSameExercise = false)
    }

    @Test fun failedSolveWriteDoesNotWarnAReopenedExerciseSession() = runBlocking {
        checkFailedSolveWriteWarning(reopenSameExercise = true)
    }

    private suspend fun checkFailedSolveWriteWarning(reopenSameExercise: Boolean) {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "SolveWriteFail", email = "solvewrite${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val entered = CompletableDeferred<Job>()
        val release = CompletableDeferred<Unit>()
        val writes = AtomicInteger()
        val vm = TrainingViewModel(container, completedAttemptWriter = { _, _, _ ->
            writes.incrementAndGet()
            entered.complete(requireNotNull(currentCoroutineContext()[Job]))
            release.await()
            throw IllegalStateException("simulated delayed write failure")
        })
        suspend fun awaitReady() = withTimeout(15_000L) {
            while (!withContext(Dispatchers.Main) {
                vm.uiState.value.let { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro }
            }) delay(20)
        }
        try {
            val exercise = repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            val mode = TrainingMode.FromGame(gid, 1)
            withContext(Dispatchers.Main) { vm.init(user, mode) }
            awaitReady()
            withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.D1, Square.D8)) }
            val oldSave = withTimeout(15_000L) { entered.await() }
            if (!reopenSameExercise) {
                withContext(Dispatchers.Main) {
                    vm.loadNextExercise()
                    vm.loadNextExercise()
                    assertTrue(vm.uiState.value.isSavingResult)
                }
            }
            if (reopenSameExercise) {
                withContext(Dispatchers.Main) {
                    assertTrue(vm.uiState.value.isSavingResult)
                    vm.selectMode(mode) // deferred while the result is being saved
                    assertTrue(vm.uiState.value.isSolved)
                    vm.showInitializationError("Переход со страницы")
                    vm.selectMode(mode)
                }
                awaitReady()
                withContext(Dispatchers.Main) {
                    val field = vm.javaClass.getDeclaredField("currentExercise").apply { isAccessible = true }
                    assertEquals(exercise.id, (field.get(vm) as Exercise).id)
                    assertFalse(vm.uiState.value.isSolved)
                }
            }
            release.complete(Unit)
            withTimeout(15_000L) { oldSave.join() }
            withContext(Dispatchers.Main) {
                if (reopenSameExercise) {
                    assertNull(vm.uiState.value.saveWarningMessage)
                    assertFalse(vm.uiState.value.isSolved)
                } else {
                    assertNotNull(vm.uiState.value.saveWarningMessage)
                    assertTrue(vm.uiState.value.isSolved)
                    assertFalse(vm.uiState.value.isSavingResult)
                    assertNull(vm.uiState.value.lastRatingDelta)
                    assertEquals(0, vm.uiState.value.sessionStats.netRatingDelta)
                }
            }
            assertEquals(1, writes.get())
            assertEquals(user.rating, container.userRepository.findById(uid)?.rating)
            assertTrue(repo.getAttemptsByUserId(uid).isEmpty())
        } finally {
            release.complete(Unit)
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

    @Test fun failedRevealWriteShowsWarningWithoutSavingFalseSuccess() = runBlocking {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "RevealWriteFail", email = "revealwritefail${System.nanoTime()}@test.local", passwordHash = "test"))
        val uid = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = uid, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gid = requireNotNull(game.id)
        val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
        val repo = container.exerciseRepository
        val vm = TrainingViewModel(container, attemptWriter = { throw IllegalStateException("simulated write failure") })
        try {
            repo.saveExercise(puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gid, sourceMoveNumber = 1))
            withContext(Dispatchers.Main) { vm.init(user, TrainingMode.FromGame(gid, 1)) }
            withTimeout(15_000L) {
                while (!withContext(Dispatchers.Main) { vm.uiState.value.let { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro } }) delay(20)
            }
            withContext(Dispatchers.Main) { vm.onRevealSolution() }
            withTimeout(20_000L) {
                while (!withContext(Dispatchers.Main) { vm.uiState.value.isSolutionRevealed }) delay(20)
            }
            withContext(Dispatchers.Main) {
                assertNotNull(vm.uiState.value.saveWarningMessage)
                assertEquals(1, vm.uiState.value.sessionStats.failed)
                assertFalse(vm.uiState.value.isSolved)
            }
            assertTrue(repo.getAttemptsByUserId(uid).isEmpty())
        } finally {
            vm.viewModelScope.cancel()
            repo.deleteBySourceGameId(gid)
            container.gameRepository.deleteById(gid)
            container.userRepository.deleteById(uid)
        }
    }

}
