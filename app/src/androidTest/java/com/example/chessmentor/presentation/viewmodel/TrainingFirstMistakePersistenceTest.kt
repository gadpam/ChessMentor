package com.example.chessmentor.presentation.viewmodel

import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import com.example.chessmentor.data.engine.AnalysisLine
import com.example.chessmentor.data.engine.ChessEngine
import com.example.chessmentor.di.AppContainer
import com.example.chessmentor.domain.entity.ChessColor
import com.example.chessmentor.domain.entity.Exercise
import com.example.chessmentor.domain.entity.ExerciseAttempt
import com.example.chessmentor.domain.entity.ExerciseSource
import com.example.chessmentor.domain.entity.Game
import com.example.chessmentor.domain.entity.User
import com.example.chessmentor.domain.repository.ExerciseRepository
import com.example.chessmentor.domain.training.AttemptMetadata
import com.example.chessmentor.domain.training.CuratedExerciseBank
import com.example.chessmentor.domain.training.TrainingMode
import com.example.chessmentor.domain.usecase.PersistTrainingAttemptUseCase
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrainingFirstMistakePersistenceTest {
    private data class Fixture(val container: AppContainer, val user: User, val gameId: Long, val exercise: Exercise)

    private suspend fun withFixture(block: suspend (Fixture) -> Unit) {
        val container = AppContainer.getInstance(InstrumentationRegistry.getInstrumentation().targetContext)
        val user = container.userRepository.save(User(nickname = "FirstMistake", email = "firstmistake${System.nanoTime()}@test.local", passwordHash = "test"))
        val userId = requireNotNull(user.id)
        val game = container.gameRepository.save(Game(userId = userId, playerColor = ChessColor.WHITE, playedAt = 1L, pgnData = "1. e4 *"))
        val gameId = requireNotNull(game.id)
        try {
            val puzzle = CuratedExerciseBank.puzzles.single { it.id == "back_rank_mate_1" }
            val exercise = container.exerciseRepository.saveExercise(
                puzzle.toExercise().copy(createdFrom = ExerciseSource.MISTAKE, sourceGameId = gameId, sourceMoveNumber = 1)
            )
            block(Fixture(container, user, gameId, exercise))
        } finally {
            container.exerciseRepository.deleteBySourceGameId(gameId)
            container.gameRepository.deleteById(gameId)
            container.userRepository.deleteById(userId)
        }
    }

    private fun engine(fixture: Fixture, unavailableExplanation: Boolean = false): ChessEngine {
        val afterCalls = AtomicInteger()
        return object : ChessEngine by fixture.container.chessEngine {
            override suspend fun init() = true
            override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? =
                if (fen == fixture.exercise.fenPosition) {
                    AnalysisLine("d1d8", ChessEngine.MATE_VALUE - 100, 1, listOf("d1d8"), depth = depthLimit)
                } else if (unavailableExplanation && afterCalls.incrementAndGet() > 1) {
                    null
                } else {
                    AnalysisLine("a7d7", 50, null, listOf("a7d7"), depth = depthLimit)
                }
        }
    }

    private suspend fun awaitState(vm: TrainingViewModel, predicate: (TrainingUiState) -> Boolean) = withTimeout(20_000L) {
        while (!withContext(Dispatchers.Main) { predicate(vm.uiState.value) }) delay(20)
    }

    private suspend fun start(vm: TrainingViewModel, fixture: Fixture, callback: (User) -> Unit = {}) {
        withContext(Dispatchers.Main) { vm.init(fixture.user, TrainingMode.FromGame(fixture.gameId, 1), callback) }
        awaitState(vm) { it.hasActiveExercise && !it.isInputLocked && !it.isAnimatingIntro }
    }

    @Test fun confirmedMistakeCommitsOnceEvenWhenExplanationIsUnavailable() = runBlocking {
        withFixture { fixture ->
            val repo = fixture.container.exerciseRepository
            val callbacks = AtomicReference<User>()
            val vm = TrainingViewModel(fixture.container, engine(fixture, unavailableExplanation = true))
            try {
                start(vm, fixture) { callbacks.set(it) }
                withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A3)) }
                awaitState(vm) { it.feedbackMessage == "Ход не принят. Объяснение сейчас недоступно." }
                val persistedUser = requireNotNull(fixture.container.userRepository.findById(requireNotNull(fixture.user.id)))
                val delta = persistedUser.rating - fixture.user.rating
                assertTrue(delta < 0)
                assertEquals(persistedUser, callbacks.get())
                val attempts = repo.getAttemptsByUserId(requireNotNull(fixture.user.id))
                assertEquals(1, attempts.size)
                assertFalse(attempts.single().solved)
                assertEquals(listOf("a2a3"), AttemptMetadata.extractActualMoves(attempts.single()))
                withContext(Dispatchers.Main) {
                    val state = vm.uiState.value
                    assertEquals(1, state.sessionStats.failed)
                    assertEquals(delta, state.lastRatingDelta)
                    assertEquals(delta, state.sessionStats.netRatingDelta)
                    assertFalse(state.checkUnavailable)
                    assertFalse(state.attemptSaveFailed)
                    assertNull(state.currentMistakeAnalysis)
                    assertTrue(state.arrows.isEmpty())
                    assertTrue(vm.javaClass.getDeclaredField("failedAttemptSaved").apply { isAccessible = true }.getBoolean(vm))
                }
            } finally { vm.viewModelScope.cancel() }
        }
    }

    @Test fun failedTransactionRollsBackAndBlocksTheCurrentRatedExercise() = runBlocking {
        withFixture { fixture ->
            val container = fixture.container
            val repo = container.exerciseRepository
            val failingRepo = object : ExerciseRepository by repo {
                override suspend fun saveAttempt(attempt: ExerciseAttempt): ExerciseAttempt {
                    repo.saveAttempt(attempt)
                    throw IllegalStateException("failure after attempt insert")
                }
            }
            val writer = PersistTrainingAttemptUseCase(container.userRepository, failingRepo, container.transactionRunner)
            val callbacks = AtomicInteger()
            val vm = TrainingViewModel(container, engine(fixture), completedAttemptWriter = { attempt, delta, clean ->
                writer.execute(attempt, delta, clean)
            })
            try {
                start(vm, fixture) { callbacks.incrementAndGet() }
                withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A3)) }
                awaitState(vm) { it.attemptSaveFailed }
                withContext(Dispatchers.Main) {
                    val state = vm.uiState.value
                    assertTrue(state.isInputLocked)
                    assertFalse(state.isSavingResult)
                    assertFalse(state.isAnimatingPunishment)
                    assertEquals(1, state.sessionStats.failed)
                    assertEquals(0, state.sessionStats.netRatingDelta)
                    assertNull(state.lastRatingDelta)
                    assertNotNull(state.saveWarningMessage)
                    assertFalse(vm.javaClass.getDeclaredField("failedAttemptSaved").apply { isAccessible = true }.getBoolean(vm))
                    val board = state.board.fen
                    vm.onPauseTraining()
                    vm.onResumeTraining()
                    vm.onRevealSolution()
                    vm.onMoveMade(Move(Square.D1, Square.D8))
                    assertEquals(board, vm.uiState.value.board.fen)
                    assertFalse(vm.uiState.value.isSolutionRevealed)
                    assertFalse(vm.uiState.value.isSolved)
                    assertTrue(vm.uiState.value.attemptSaveFailed)
                }
                assertEquals(0, callbacks.get())
                assertEquals(fixture.user.rating, container.userRepository.findById(requireNotNull(fixture.user.id))?.rating)
                assertTrue(repo.getAttemptsByUserId(requireNotNull(fixture.user.id)).isEmpty())
                assertEquals(fixture.exercise.timesSolved, requireNotNull(repo.findById(requireNotNull(fixture.exercise.id))).timesSolved)
                withContext(Dispatchers.Main) { vm.loadNextExercise() }
                awaitState(vm) { !it.isLoading && !it.hasActiveExercise && !it.attemptSaveFailed }
                withContext(Dispatchers.Main) {
                    assertTrue(vm.uiState.value.feedbackMessage?.contains("не подтверждено") == true)
                }
                assertTrue(repo.getAttemptsByUserId(requireNotNull(fixture.user.id)).isEmpty())
            } finally { vm.viewModelScope.cancel() }
        }
    }

    @Test fun failedSaveCancelsQueuedNavigationAndKeepsWarningVisible() = runBlocking {
        withFixture { fixture ->
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val vm = TrainingViewModel(fixture.container, engine(fixture), completedAttemptWriter = { _, _, _ ->
                entered.complete(Unit)
                release.await()
                throw IllegalStateException("simulated failure")
            })
            try {
                start(vm, fixture)
                withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A3)) }
                withTimeout(15_000L) { entered.await() }
                withContext(Dispatchers.Main) {
                    vm.loadNextExercise()
                    vm.loadNextExercise()
                    assertTrue(vm.uiState.value.isSavingResult)
                }
                release.complete(Unit)
                awaitState(vm) { it.attemptSaveFailed }
                withContext(Dispatchers.Main) {
                    assertTrue(vm.uiState.value.hasActiveExercise)
                    assertFalse(vm.uiState.value.isLoading)
                    assertNotNull(vm.uiState.value.saveWarningMessage)
                    assertTrue(vm.uiState.value.isInputLocked)
                }
                assertEquals(fixture.user.rating, fixture.container.userRepository.findById(requireNotNull(fixture.user.id))?.rating)
                assertTrue(fixture.container.exerciseRepository.getAttemptsByUserId(requireNotNull(fixture.user.id)).isEmpty())
            } finally { release.complete(Unit); vm.viewModelScope.cancel() }
        }
    }

    @Test fun queuedNavigationWaitsForFirstMistakeTransactionAndDoesNotDuplicate() = runBlocking {
        withFixture { fixture ->
            val container = fixture.container
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val calls = AtomicInteger()
            val vm = TrainingViewModel(container, engine(fixture), completedAttemptWriter = { attempt, delta, clean ->
                calls.incrementAndGet()
                entered.complete(Unit)
                release.await() // delay before the transaction, never hold Room locks on UI
                container.persistTrainingAttemptUseCase.execute(attempt, delta, clean)
            })
            try {
                start(vm, fixture)
                withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A3)) }
                withTimeout(15_000L) { entered.await() }
                withContext(Dispatchers.Main) {
                    assertTrue(vm.uiState.value.isSavingResult)
                    assertNull(vm.uiState.value.lastRatingDelta)
                    assertEquals(0, vm.uiState.value.sessionStats.netRatingDelta)
                    vm.loadNextExercise()
                    vm.loadNextExercise()
                    vm.onMoveMade(Move(Square.D1, Square.D8))
                    assertTrue(vm.uiState.value.isSavingResult)
                }
                assertEquals(fixture.user.rating, container.userRepository.findById(requireNotNull(fixture.user.id))?.rating)
                assertTrue(container.exerciseRepository.getAttemptsByUserId(requireNotNull(fixture.user.id)).isEmpty())
                release.complete(Unit)
                awaitState(vm) { !it.isSavingResult && !it.isLoading && it.hasActiveExercise && !it.isInputLocked }
                val attempts = container.exerciseRepository.getAttemptsByUserId(requireNotNull(fixture.user.id))
                assertEquals(1, calls.get())
                assertEquals(1, attempts.size)
                assertFalse(attempts.single().solved)
                assertEquals(listOf("a2a3"), AttemptMetadata.extractActualMoves(attempts.single()))
                assertTrue(requireNotNull(container.userRepository.findById(requireNotNull(fixture.user.id))).rating < fixture.user.rating)
            } finally { release.complete(Unit); vm.viewModelScope.cancel() }
        }
    }

    @Test fun cancellingDuringFirstMistakeTransactionRollsBack() = runBlocking {
        withFixture { fixture ->
            val container = fixture.container
            val repo = container.exerciseRepository
            val inserted = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            val blockingRepo = object : ExerciseRepository by repo {
                override suspend fun saveAttempt(attempt: ExerciseAttempt): ExerciseAttempt {
                    val saved = repo.saveAttempt(attempt)
                    inserted.complete(Unit)
                    release.await()
                    return saved
                }
            }
            val writer = PersistTrainingAttemptUseCase(container.userRepository, blockingRepo, container.transactionRunner)
            val vm = TrainingViewModel(container, engine(fixture), completedAttemptWriter = { attempt, delta, clean ->
                try { writer.execute(attempt, delta, clean) } finally { finished.complete(Unit) }
            })
            try {
                start(vm, fixture)
                withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A3)) }
                withTimeout(15_000L) { inserted.await() }
                withContext(Dispatchers.Main) { vm.viewModelScope.cancel() }
                withTimeout(15_000L) { finished.await() }
                assertEquals(fixture.user.rating, container.userRepository.findById(requireNotNull(fixture.user.id))?.rating)
                assertTrue(repo.getAttemptsByUserId(requireNotNull(fixture.user.id)).isEmpty())
            } finally { release.complete(Unit); vm.viewModelScope.cancel() }
        }
    }

    @Test fun unavailableVerificationNeverStartsFirstMistakeWrite() = runBlocking {
        withFixture { fixture ->
            val calls = AtomicInteger()
            val unavailable = object : ChessEngine by fixture.container.chessEngine {
                override suspend fun init() = true
                override suspend fun getBestMoveWithLine(fen: String, depthLimit: Int): AnalysisLine? = null
            }
            val vm = TrainingViewModel(fixture.container, unavailable, completedAttemptWriter = { _, _, _ ->
                calls.incrementAndGet()
                error("unavailable must not write")
            })
            try {
                start(vm, fixture)
                withContext(Dispatchers.Main) { vm.onMoveMade(Move(Square.A2, Square.A3)) }
                awaitState(vm) { it.checkUnavailable }
                assertEquals(0, calls.get())
                assertEquals(fixture.user.rating, fixture.container.userRepository.findById(requireNotNull(fixture.user.id))?.rating)
                assertTrue(fixture.container.exerciseRepository.getAttemptsByUserId(requireNotNull(fixture.user.id)).isEmpty())
                withContext(Dispatchers.Main) {
                    assertEquals(0, vm.uiState.value.sessionStats.failed)
                    assertFalse(vm.uiState.value.attemptSaveFailed)
                }
            } finally { vm.viewModelScope.cancel() }
        }
    }
}
