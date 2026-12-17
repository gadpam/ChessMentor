package com.example.chessmentor.data.local

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.chessmentor.data.repository.room.RoomExerciseRepository
import com.example.chessmentor.data.repository.room.RoomUserRepository
import com.example.chessmentor.domain.entity.Exercise
import com.example.chessmentor.domain.entity.ExerciseAttempt
import com.example.chessmentor.domain.entity.User
import com.example.chessmentor.domain.repository.ExerciseRepository
import com.example.chessmentor.domain.repository.UserRepository
import com.example.chessmentor.domain.training.CuratedExerciseBank
import com.example.chessmentor.domain.usecase.PersistTrainingAttemptUseCase
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrainingAttemptTransactionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val filename = "training-transaction-${UUID.randomUUID()}.db"

    private suspend fun <T> withDatabase(block: suspend (AppDatabase) -> T): T {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, filename).build()
        return try { block(db) } finally { db.close() }
    }

    @After fun deleteDatabase() { context.deleteDatabase(filename) }

    private data class Snapshot(val user: User, val exercise: Exercise, val attempts: List<ExerciseAttempt>)

    private suspend fun seed(): Snapshot = withDatabase { db ->
        val users = RoomUserRepository(db.userDao())
        val exercises = RoomExerciseRepository(db.exerciseDao())
        val user = users.save(User(nickname = "Trainee", email = "trainee@example.com", passwordHash = "hash"))
        val exercise = exercises.saveExercise(CuratedExerciseBank.puzzles.first().toExercise())
        Snapshot(user, exercise, emptyList())
    }

    private suspend fun read(userId: Long, exerciseId: Long): Snapshot = withDatabase { db ->
        val users = RoomUserRepository(db.userDao())
        val exercises = RoomExerciseRepository(db.exerciseDao())
        Snapshot(requireNotNull(users.findById(userId)), requireNotNull(exercises.findById(exerciseId)), exercises.getAttemptsByUserId(userId))
    }

    private fun attempt(snapshot: Snapshot) = ExerciseAttempt(
        userId = requireNotNull(snapshot.user.id), exerciseId = requireNotNull(snapshot.exercise.id),
        solved = true, timeSpentSeconds = 12, movesMade = listOf("e2e4"), attemptedAt = 1234
    )

    @Test fun commitPersistsAttemptRatingAndCounterAcrossReopen() = runBlocking {
        val before = seed()
        val original = attempt(before)
        val result = withDatabase { db ->
            PersistTrainingAttemptUseCase(RoomUserRepository(db.userDao()), RoomExerciseRepository(db.exerciseDao()), RoomTransactionRunner(db))
                .execute(original, ratingDelta = 24, countCleanSolve = true)
        }
        assertNotNull(result.attempt.id)
        val after = read(original.userId, original.exerciseId)
        assertEquals(before.user.rating + 24, after.user.rating)
        assertEquals(24, result.appliedRatingDelta)
        assertEquals(before.exercise.timesSolved + 1, after.exercise.timesSolved)
        assertEquals(result.attempt, after.attempts.single())
        assertEquals(after.user, result.user)
    }

    @Test fun failuresAndCancellationRollBackAllWritesAcrossReopen() = runBlocking {
        val before = seed()
        val original = attempt(before)
        for (failurePoint in listOf("user", "attempt", "counter", "cancel")) {
            withDatabase { db ->
                val realUsers = RoomUserRepository(db.userDao())
                val realExercises = RoomExerciseRepository(db.exerciseDao())
                val users = object : UserRepository by realUsers {
                    override suspend fun update(user: User): User {
                        val updated = realUsers.update(user)
                        if (failurePoint == "user") error("after user update")
                        return updated
                    }
                }
                val exercises = object : ExerciseRepository by realExercises {
                    override suspend fun saveAttempt(attempt: ExerciseAttempt): ExerciseAttempt {
                        val saved = realExercises.saveAttempt(attempt)
                        if (failurePoint == "attempt") error("after attempt insert")
                        if (failurePoint == "cancel") throw CancellationException("cancel after insert")
                        return saved
                    }
                    override suspend fun incrementTimesSolved(exerciseId: Long) {
                        realExercises.incrementTimesSolved(exerciseId)
                        if (failurePoint == "counter") error("after counter update")
                    }
                }
                try {
                    PersistTrainingAttemptUseCase(users, exercises, RoomTransactionRunner(db))
                        .execute(original, ratingDelta = 24, countCleanSolve = true)
                    fail("Expected $failurePoint to fail")
                } catch (e: CancellationException) {
                    assertEquals("cancel", failurePoint)
                } catch (e: IllegalStateException) {
                    assertTrue("Unexpected error for $failurePoint: $e", failurePoint != "cancel")
                }
            }
            assertEquals("Partial write after $failurePoint", before, read(original.userId, original.exerciseId))
        }
    }

    @Test fun concurrentFixedDeltasDoNotOverwriteEachOther() = runBlocking {
        val before = seed()
        val original = attempt(before)
        withDatabase { db ->
            val useCase = PersistTrainingAttemptUseCase(
                RoomUserRepository(db.userDao()), RoomExerciseRepository(db.exerciseDao()), RoomTransactionRunner(db)
            )
            coroutineScope {
                listOf(10, 20).map { delta ->
                    async { useCase.execute(original, delta, countCleanSolve = true) }
                }.awaitAll()
            }
        }
        val after = read(original.userId, original.exerciseId)
        assertEquals(before.user.rating + 30, after.user.rating)
        assertEquals(before.exercise.timesSolved + 2, after.exercise.timesSolved)
        assertEquals(2, after.attempts.size)
        assertTrue(after.attempts.map { it.id }.distinct().size == 2)
    }

    @Test fun assistedFailureIsRecordedWithoutIncrementingSolveCounterOrChangingZeroDeltaRating() = runBlocking {
        val before = seed()
        val failed = attempt(before).copy(solved = false)
        withDatabase { db ->
            PersistTrainingAttemptUseCase(RoomUserRepository(db.userDao()), RoomExerciseRepository(db.exerciseDao()), RoomTransactionRunner(db))
                .execute(failed, ratingDelta = 0, countCleanSolve = false)
        }
        val after = read(failed.userId, failed.exerciseId)
        assertEquals(before.user, after.user)
        assertEquals(before.exercise, after.exercise)
        assertEquals(false, after.attempts.single().solved)
    }

    @Test fun missingUserOrExerciseCannotLeavePartialProgress() = runBlocking {
        val before = seed()
        val original = attempt(before)
        withDatabase { db ->
            val useCase = PersistTrainingAttemptUseCase(
                RoomUserRepository(db.userDao()), RoomExerciseRepository(db.exerciseDao()), RoomTransactionRunner(db)
            )
            for (invalid in listOf(original.copy(userId = original.userId + 100_000), original.copy(exerciseId = original.exerciseId + 100_000))) {
                try {
                    useCase.execute(invalid, 24, countCleanSolve = true)
                    fail("Expected missing row to fail")
                } catch (_: IllegalStateException) {
                    // Recheck all original rows below using a new connection.
                }
            }
        }
        assertEquals(before, read(original.userId, original.exerciseId))
    }
}
