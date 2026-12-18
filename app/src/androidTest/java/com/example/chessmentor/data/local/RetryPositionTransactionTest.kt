package com.example.chessmentor.data.local

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.chessmentor.data.repository.room.RoomExerciseRepository
import com.example.chessmentor.data.repository.room.RoomGameRepository
import com.example.chessmentor.data.repository.room.RoomUserRepository
import com.example.chessmentor.domain.entity.ChessColor
import com.example.chessmentor.domain.entity.Exercise
import com.example.chessmentor.domain.entity.ExerciseAttempt
import com.example.chessmentor.domain.entity.Game
import com.example.chessmentor.domain.entity.User
import com.example.chessmentor.domain.repository.ExerciseRepository
import com.example.chessmentor.domain.usecase.PersistRetryPositionUseCase
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RetryPositionTransactionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val filename = "retry-transaction-${UUID.randomUUID()}.db"
    private val fen = "rnbqkbnr/pppp1ppp/8/4p3/4P3/8/PPPP1PPP/RNBQKBNR w KQkq - 0 2"

    private suspend fun <T> withDatabase(block: suspend (AppDatabase) -> T): T {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename).build()
        return try { block(db) } finally { db.close() }
    }

    @After fun deleteDatabase() { context.deleteDatabase(filename) }

    private data class Seed(val user: User, val game: Game)
    private data class Snapshot(val user: User, val exercises: List<Exercise>, val attempts: List<ExerciseAttempt>)

    private suspend fun seed(): Seed = withDatabase { db ->
        val user = RoomUserRepository(db.userDao()).save(
            User(nickname = "Retry", email = "retry@example.com", passwordHash = "hash")
        )
        val game = RoomGameRepository(db.gameDao()).save(
            Game(userId = requireNotNull(user.id), pgnData = "1. e4 e5 *", playerColor = ChessColor.WHITE, playedAt = 1L)
        )
        Seed(user, game)
    }

    private suspend fun read(userId: Long): Snapshot = withDatabase { db ->
        val exercises = RoomExerciseRepository(db.exerciseDao())
        Snapshot(
            requireNotNull(RoomUserRepository(db.userDao()).findById(userId)),
            exercises.findByUserId(userId),
            exercises.getAttemptsByUserId(userId)
        )
    }

    private fun request(seed: Seed) = PersistRetryPositionUseCase.Request(
        userId = requireNotNull(seed.user.id), gameId = requireNotNull(seed.game.id),
        moveNumber = 2, fenBefore = fen, expectedBestRaw = "Nf3",
        hintLevel = 2, answerRevealedBeforeRetry = true, attemptsCount = 2,
        isPlayerMistake = true, analyzedMove = null, mistake = null, nowMs = 1234L
    )

    @Test fun assistedSaveCommitsExerciseAndAttemptAcrossReopen() = runBlocking {
        val seed = seed()
        val request = request(seed)
        val result = withDatabase { db ->
            PersistRetryPositionUseCase(RoomExerciseRepository(db.exerciseDao()), RoomTransactionRunner(db)).execute(request)
        }
        assertNotNull(result)
        assertTrue(result!!.createdNew)
        assertTrue(result.recordedAssistedAttempt)
        val after = read(request.userId)
        assertEquals(seed.user, after.user)
        assertEquals(result.exercise, after.exercises.single())
        assertEquals(result.exercise.id, after.attempts.single().exerciseId)
        assertFalse(after.attempts.single().solved)
        assertTrue(after.attempts.single().movesMade.any { it.contains("REVEALED") })
    }

    @Test fun failuresAndCancellationRollbackBothRowsAcrossReopen() = runBlocking {
        val seed = seed()
        val request = request(seed)
        val before = read(request.userId)
        for (point in listOf("exercise", "attempt", "cancel")) {
            withDatabase { db ->
                val real = RoomExerciseRepository(db.exerciseDao())
                val failing = object : ExerciseRepository by real {
                    override suspend fun saveExercise(exercise: Exercise): Exercise {
                        val saved = real.saveExercise(exercise)
                        if (point == "exercise") error("after exercise insert")
                        return saved
                    }
                    override suspend fun saveAttempt(attempt: ExerciseAttempt): ExerciseAttempt {
                        val saved = real.saveAttempt(attempt)
                        if (point == "attempt") error("after attempt insert")
                        if (point == "cancel") throw CancellationException("cancel after attempt insert")
                        return saved
                    }
                }
                try {
                    PersistRetryPositionUseCase(failing, RoomTransactionRunner(db)).execute(request)
                    fail("Expected $point to fail")
                } catch (cancelled: CancellationException) {
                    assertEquals("cancel", point)
                } catch (failure: IllegalStateException) {
                    assertTrue("Unexpected failure: $failure", point != "cancel")
                }
            }
            assertEquals("Partial result after $point", before, read(request.userId))
        }
    }

    @Test fun cancellingSuspendedTransactionRollsBackAcrossReopen() = runBlocking {
        val seed = seed()
        val request = request(seed)
        val before = read(request.userId)
        withDatabase { db ->
            val inserted = CompletableDeferred<Unit>()
            val real = RoomExerciseRepository(db.exerciseDao())
            val blocked = object : ExerciseRepository by real {
                override suspend fun saveAttempt(attempt: ExerciseAttempt): ExerciseAttempt {
                    real.saveAttempt(attempt)
                    inserted.complete(Unit)
                    awaitCancellation()
                }
            }
            val job = launch {
                PersistRetryPositionUseCase(blocked, RoomTransactionRunner(db)).execute(request)
            }
            try {
                withTimeout(10_000) { inserted.await() }
            } finally {
                job.cancelAndJoin()
            }
        }
        assertEquals(before, read(request.userId))
    }

    @Test fun existingExerciseIsPreservedWhenAssistedAttemptFails() = runBlocking {
        val seed = seed()
        val assisted = request(seed)
        val clean = assisted.copy(hintLevel = 0, answerRevealedBeforeRetry = false, attemptsCount = 1)
        withDatabase { db ->
            val useCase = PersistRetryPositionUseCase(RoomExerciseRepository(db.exerciseDao()), RoomTransactionRunner(db))
            val result = requireNotNull(useCase.execute(clean))
            assertTrue(result.createdNew)
            assertFalse(result.recordedAssistedAttempt)
        }
        val before = read(assisted.userId)
        withDatabase { db ->
            val real = RoomExerciseRepository(db.exerciseDao())
            val failing = object : ExerciseRepository by real {
                override suspend fun saveAttempt(attempt: ExerciseAttempt): ExerciseAttempt {
                    real.saveAttempt(attempt)
                    error("after attempt insert")
                }
            }
            try {
                PersistRetryPositionUseCase(failing, RoomTransactionRunner(db)).execute(assisted)
                fail("Expected attempt write failure")
            } catch (_: IllegalStateException) { }
        }
        assertEquals(before, read(assisted.userId))
        withDatabase { db ->
            val result = requireNotNull(PersistRetryPositionUseCase(
                RoomExerciseRepository(db.exerciseDao()), RoomTransactionRunner(db)
            ).execute(assisted))
            assertFalse(result.createdNew)
            assertTrue(result.recordedAssistedAttempt)
        }
        val after = read(assisted.userId)
        assertEquals(before.exercises, after.exercises)
        assertEquals(1, after.attempts.size)
        assertEquals(before.user, after.user)
    }

    @Test fun concurrentCallsReuseExerciseButAreNotIdempotent() = runBlocking {
        val seed = seed()
        val request = request(seed)
        withDatabase { db ->
            val useCase = PersistRetryPositionUseCase(RoomExerciseRepository(db.exerciseDao()), RoomTransactionRunner(db))
            val results = coroutineScope { List(2) { async { requireNotNull(useCase.execute(request)) } }.awaitAll() }
            assertEquals(1, results.map { it.exercise.id }.distinct().size)
            assertEquals(1, results.count { it.createdNew })
        }
        val after = read(request.userId)
        assertEquals(1, after.exercises.size)
        assertEquals(2, after.attempts.size)
        assertEquals(1, after.attempts.map { it.exerciseId }.distinct().size)
    }

    @Test fun invalidMoveDoesNotPersistAnything() = runBlocking {
        val seed = seed()
        val request = request(seed)
        val before = read(request.userId)
        withDatabase { db ->
            val useCase = PersistRetryPositionUseCase(RoomExerciseRepository(db.exerciseDao()), RoomTransactionRunner(db))
            assertNull(useCase.execute(request.copy(expectedBestRaw = "not-a-move")))
        }
        assertEquals(before, read(request.userId))
    }
}
