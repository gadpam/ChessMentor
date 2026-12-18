package com.example.chessmentor.presentation.viewmodel

import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.chessmentor.data.local.AppDatabase
import com.example.chessmentor.data.local.RoomTransactionRunner
import com.example.chessmentor.data.repository.room.RoomExerciseRepository
import com.example.chessmentor.data.repository.room.RoomGameRepository
import com.example.chessmentor.data.repository.room.RoomUserRepository
import com.example.chessmentor.domain.entity.AnalysisStatus
import com.example.chessmentor.domain.entity.AnalyzedMove
import com.example.chessmentor.domain.entity.ChessColor
import com.example.chessmentor.domain.entity.ExerciseAttempt
import com.example.chessmentor.domain.entity.Game
import com.example.chessmentor.domain.entity.MoveQuality
import com.example.chessmentor.domain.entity.User
import com.example.chessmentor.domain.repository.ExerciseRepository
import com.example.chessmentor.domain.repository.TransactionRunner
import com.example.chessmentor.domain.usecase.PersistRetryPositionUseCase
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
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
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RetryPositionPersistenceTest {
    @Test fun successWaitsForCommitAndRepeatedTapsDoNotDuplicate() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java
        ).build()
        val written = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var vm: BoardViewModel? = null
        try {
            val users = RoomUserRepository(db.userDao())
            val user = users.save(User(nickname = "Retry UI", email = "retry-ui@example.com", passwordHash = "hash"))
            val game = RoomGameRepository(db.gameDao()).save(Game(
                userId = requireNotNull(user.id), pgnData = "1. e4 e5 2. Nf3 Nc6 3. a3 Bc5 *",
                playerColor = ChessColor.WHITE, playedAt = 1L, analysisStatus = AnalysisStatus.COMPLETED
            ))
            val analyzed = AnalyzedMove(
                gameId = requireNotNull(game.id), moveIndex = 4, moveNumber = 3, color = ChessColor.WHITE,
                quality = MoveQuality.MISTAKE, san = "a3", bestMove = "Bb5",
                evalBefore = 30, evalAfter = -20, evalLoss = 50, comment = "Сильнее: 3. Bb5."
            )
            val repo = RoomExerciseRepository(db.exerciseDao())
            val room = RoomTransactionRunner(db)
            val delayed = object : TransactionRunner {
                override suspend fun <T> run(block: suspend () -> T): T = room.run {
                    val result = block()
                    written.complete(Unit)
                    release.await()
                    result
                }
            }
            val model = BoardViewModel(PersistRetryPositionUseCase(repo, delayed))
            vm = model
            withContext(Dispatchers.Main) {
                model.loadGame(game, emptyList(), listOf(analyzed), listOf(20, 20, 25, 25, 30, -20, -20))
                model.goToMove(4)
                model.startRetryCurrentMove()
                model.requestRetryHint()
                model.submitRetryMove(Move(Square.F1, Square.B5))
                assertTrue(model.retryState.value!!.isSolved)
                model.saveSolvedRetryToRepetition(requireNotNull(user.id))
                model.saveSolvedRetryToRepetition(requireNotNull(user.id))
            }
            withTimeout(10_000) { written.await() }
            withContext(Dispatchers.Main) {
                val state = requireNotNull(model.retryState.value)
                assertTrue(state.isSavingRepetition)
                assertNull(state.savedRepetitionMessage)
                assertNull(state.savedExerciseId)
            }
            release.complete(Unit)
            withTimeout(10_000) {
                while (withContext(Dispatchers.Main) { model.retryState.value?.isSavingRepetition != false }) delay(15)
            }
            withContext(Dispatchers.Main) {
                val state = requireNotNull(model.retryState.value)
                assertFalse(state.isSavingRepetition)
                assertNotNull(state.savedExerciseId)
                assertTrue(state.savedRepetitionMessage!!.contains("Сохранено"))
            }
            assertEquals(1, repo.findByUserId(requireNotNull(user.id)).size)
            assertEquals(1, repo.getAttemptsByUserId(requireNotNull(user.id)).size)
        } finally {
            release.complete(Unit)
            vm?.viewModelScope?.cancel()
            db.close()
        }
    }

    @Test fun failedAttemptWriteShowsErrorWithoutSavedIdOrPartialExercise() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java
        ).build()
        var vm: BoardViewModel? = null
        try {
            val user = RoomUserRepository(db.userDao()).save(
                User(nickname = "Retry failed", email = "retry-failed@example.com", passwordHash = "hash")
            )
            val game = RoomGameRepository(db.gameDao()).save(Game(
                userId = requireNotNull(user.id), pgnData = "1. e4 e5 2. Nf3 Nc6 3. a3 Bc5 *",
                playerColor = ChessColor.WHITE, playedAt = 1L, analysisStatus = AnalysisStatus.COMPLETED
            ))
            val analyzed = AnalyzedMove(
                gameId = requireNotNull(game.id), moveIndex = 4, moveNumber = 3, color = ChessColor.WHITE,
                quality = MoveQuality.MISTAKE, san = "a3", bestMove = "Bb5",
                evalBefore = 30, evalAfter = -20, evalLoss = 50, comment = "Сильнее: 3. Bb5."
            )
            val real = RoomExerciseRepository(db.exerciseDao())
            val failing = object : ExerciseRepository by real {
                override suspend fun saveAttempt(attempt: ExerciseAttempt): ExerciseAttempt {
                    real.saveAttempt(attempt)
                    error("after attempt insert")
                }
            }
            val model = BoardViewModel(PersistRetryPositionUseCase(failing, RoomTransactionRunner(db)))
            vm = model
            withContext(Dispatchers.Main) {
                model.loadGame(game, emptyList(), listOf(analyzed), listOf(20, 20, 25, 25, 30, -20, -20))
                model.goToMove(4)
                model.startRetryCurrentMove()
                model.requestRetryHint()
                model.submitRetryMove(Move(Square.F1, Square.B5))
                model.saveSolvedRetryToRepetition(requireNotNull(user.id))
            }
            withTimeout(10_000) {
                while (withContext(Dispatchers.Main) { model.retryState.value?.savedRepetitionMessage == null }) delay(15)
            }
            withContext(Dispatchers.Main) {
                val state = requireNotNull(model.retryState.value)
                assertFalse(state.isSavingRepetition)
                assertNull(state.savedExerciseId)
                assertTrue(state.savedRepetitionMessage!!.contains("Не удалось"))
            }
            assertTrue(real.findByUserId(requireNotNull(user.id)).isEmpty())
            assertTrue(real.getAttemptsByUserId(requireNotNull(user.id)).isEmpty())
        } finally {
            vm?.viewModelScope?.cancel()
            db.close()
        }
    }
}
