package com.example.chessmentor.domain.usecase

import com.example.chessmentor.domain.entity.ExerciseAttempt
import com.example.chessmentor.domain.entity.User
import com.example.chessmentor.domain.repository.ExerciseRepository
import com.example.chessmentor.domain.repository.TransactionRunner
import com.example.chessmentor.domain.repository.UserRepository
import com.example.chessmentor.domain.training.TrainingRatingCalculator

/**
 * Persists one already-decided training attempt, its rating delta and (for a
 * clean solve only) the exercise counter as one database transaction.
 *
 * This does not calculate a verdict or rating delta, provide idempotency,
 * schedule work after process death, or publish UI state. Callers must not
 * perform network requests or wait for UI inside the transaction.
 */
class PersistTrainingAttemptUseCase(
    private val users: UserRepository,
    private val exercises: ExerciseRepository,
    private val transactions: TransactionRunner
) {
    data class Result(val attempt: ExerciseAttempt, val user: User, val appliedRatingDelta: Int)

    suspend fun execute(
        attempt: ExerciseAttempt,
        ratingDelta: Int,
        countCleanSolve: Boolean
    ): Result {
        require(attempt.id == null) { "A new attempt is required" }
        require(attempt.userId > 0 && attempt.exerciseId > 0) { "Persisted user and exercise IDs are required" }
        require(!countCleanSolve || attempt.solved) { "Only a solved attempt can increment the clean-solve counter" }

        return transactions.run {
            val user = checkNotNull(users.findById(attempt.userId)) { "Training user not found" }
            checkNotNull(exercises.findById(attempt.exerciseId)) { "Training exercise not found" }
            val updatedUser = if (ratingDelta == 0) {
                user
            } else {
                val newRating = (user.rating.toLong() + ratingDelta.toLong()).coerceIn(
                    TrainingRatingCalculator.MIN_RATING.toLong(),
                    TrainingRatingCalculator.MAX_RATING.toLong()
                ).toInt()
                users.update(user.withNewRating(newRating))
            }
            val saved = exercises.saveAttempt(attempt)
            if (countCleanSolve) exercises.incrementTimesSolved(attempt.exerciseId)
            Result(saved, updatedUser, updatedUser.rating - user.rating)
        }
    }
}
