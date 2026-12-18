package com.example.chessmentor.domain.usecase

import com.example.chessmentor.domain.analysis.GameReviewHelper
import com.example.chessmentor.domain.entity.AnalyzedMove
import com.example.chessmentor.domain.entity.Mistake
import com.example.chessmentor.domain.repository.ExerciseRepository
import com.example.chessmentor.domain.repository.TransactionRunner

/**
 * Atomically finds or creates the retry exercise and, when assisted, records
 * its attempt. The repository and transaction runner must use the same DB.
 * This does not make repeated calls idempotent or survive process death.
 */
class PersistRetryPositionUseCase(
    private val exercises: ExerciseRepository,
    private val transactions: TransactionRunner
) {
    data class Request(
        val userId: Long,
        val gameId: Long?,
        val moveNumber: Int,
        val fenBefore: String,
        val expectedBestRaw: String,
        val hintLevel: Int,
        val answerRevealedBeforeRetry: Boolean,
        val attemptsCount: Int,
        val isPlayerMistake: Boolean,
        val analyzedMove: AnalyzedMove?,
        val mistake: Mistake?,
        val nowMs: Long = System.currentTimeMillis()
    )

    suspend fun execute(request: Request): GameReviewHelper.RetryExerciseSaveResult? =
        transactions.run {
            GameReviewHelper.saveRetryPositionToRepetition(
                userId = request.userId,
                gameId = request.gameId,
                moveNumber = request.moveNumber,
                fenBefore = request.fenBefore,
                expectedBestRaw = request.expectedBestRaw,
                hintLevel = request.hintLevel,
                answerRevealedBeforeRetry = request.answerRevealedBeforeRetry,
                attemptsCount = request.attemptsCount,
                isPlayerMistake = request.isPlayerMistake,
                analyzedMove = request.analyzedMove,
                mistake = request.mistake,
                exerciseRepository = exercises,
                nowMs = request.nowMs
            )
        }
}
