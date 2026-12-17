package com.example.chessmentor.presentation.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.example.chessmentor.data.engine.AnalysisLine
import com.example.chessmentor.domain.analysis.MistakeAnalysis
import com.example.chessmentor.domain.analysis.MistakeCategory
import com.example.chessmentor.domain.analysis.verifiedMateResponse
import com.example.chessmentor.domain.training.SessionSummary
import com.example.chessmentor.domain.training.TrainingMode
import com.example.chessmentor.presentation.ui.components.screen.BottomControlPanel
import com.example.chessmentor.presentation.ui.components.screen.SessionSummaryCard
import com.example.chessmentor.presentation.ui.components.screen.SmartSessionProgressBar
import com.example.chessmentor.presentation.ui.components.screen.SolutionResultInlineCard
import com.example.chessmentor.presentation.ui.components.screen.UnifiedFeedbackPanel
import com.example.chessmentor.presentation.viewmodel.HintLevel
import com.example.chessmentor.presentation.viewmodel.SessionStats
import com.example.chessmentor.presentation.viewmodel.SmartSessionStepStatus
import com.example.chessmentor.presentation.viewmodel.TrainingUiState
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TrainingFeedbackTest {
    @get:Rule val ui = createComposeRule()

    @Test fun retryActionIsVisibleBeforeOpeningExplanation() {
        val reason = "После размена теряется ладья."
        ui.setContent { UnifiedFeedbackPanel(TrainingUiState(feedbackMessage = "Попробуйте ещё раз\n$reason")) }
        ui.onNodeWithText(reason, substring = true).assertDoesNotExist()
        ui.onNodeWithText("Попробуйте ещё раз").assertIsDisplayed().performClick()
        ui.onNodeWithText(reason, substring = true).assertIsDisplayed()
        ui.onNodeWithText("К доске").performClick()
        ui.onNodeWithText("Попробуйте ещё раз").assertIsDisplayed()
    }

    @Test fun explanationClockLeaseEndsOnClosePauseAndRemovalButNotAfterSolve() {
        var state by mutableStateOf(TrainingUiState(hasActiveExercise = true, feedbackMessage = "Пояснение"))
        var visible by mutableStateOf(true)
        var starts = 0
        var ends = 0
        ui.setContent {
            if (visible) UnifiedFeedbackPanel(state, onReviewStart = { ++starts; starts.toLong() }, onReviewEnd = { ends++ })
        }
        ui.onNodeWithText("Пояснение").performClick()
        ui.runOnIdle { assertEquals(1, starts); assertEquals(0, ends) }
        ui.onNodeWithText("К доске").performClick()
        ui.runOnIdle { assertEquals(1, ends) }
        ui.onNodeWithText("Пояснение").performClick()
        ui.runOnIdle { assertEquals(2, starts); state = state.copy(isPaused = true, isInputLocked = true) }
        ui.runOnIdle { assertEquals(2, ends); state = state.copy(isPaused = false, isInputLocked = false) }
        ui.onNodeWithText("Пояснение").performClick()
        ui.runOnIdle { assertEquals(3, starts); visible = false }
        ui.runOnIdle { assertEquals(3, ends); state = state.copy(isSolved = true); visible = true }
        ui.onNodeWithText("Пояснение").performClick()
        ui.runOnIdle { assertEquals(3, starts); assertEquals(3, ends) }
    }

    @Test fun verifiedOpponentMateAppearsOnlyInRequestedDetailsAndClosesOnTaskChange() {
        val line = "1... a6 2. a3 e5 3. g4 Qh4#"
        val evidence = requireNotNull(verifiedMateResponse(
            Board(), Move(Square.F2, Square.F3),
            AnalysisLine("a7a6", 99700, 3, listOf("a7a6", "a2a3", "e7e5", "g2g4", "d8h4"), depth = 12), 12
        ))
        val analysis = MistakeAnalysis(
            category = MistakeCategory.MATE_THREAT,
            tacticalMotif = null,
            materialLoss = null,
            explanation = "В проверенной линии соперник ставит мат.",
            betterMoveInfo = null,
            punishmentLine = emptyList(),
            verifiedMateResponse = evidence
        )
        var state by mutableStateOf(TrainingUiState(
            hasActiveExercise = true,
            feedbackMessage = "Попробуйте ещё раз",
            currentMistakeAnalysis = analysis
        ))
        ui.setContent { UnifiedFeedbackPanel(state) }
        ui.onNodeWithText(line, substring = true).assertDoesNotExist()
        ui.onNodeWithText("Попробуйте ещё раз").performClick()
        ui.onNodeWithText(line, substring = true).assertIsDisplayed()
        ui.onNodeWithText("не доказательство форсированного мата", substring = true).assertIsDisplayed()

        // Loading another exercise must close the open dialog and hide stale evidence.
        ui.runOnIdle { state = state.copy(isLoading = true) }
        ui.onNodeWithText(line, substring = true).assertDoesNotExist()
        ui.onNodeWithText("Попробуйте ещё раз").performClick()
        ui.onNodeWithText(line, substring = true).assertDoesNotExist()
        ui.onNodeWithText("К доске").performClick()

        // Even stale or malformed state must not expose a best-line spoiler.
        ui.runOnIdle { state = state.copy(isLoading = false, currentMistakeAnalysis = analysis.copy(category = MistakeCategory.MISSED_TACTIC)) }
        ui.onNodeWithText("Попробуйте ещё раз").performClick()
        ui.onNodeWithText(line, substring = true).assertDoesNotExist()
        ui.onNodeWithText("К доске").performClick()
        ui.runOnIdle { state = state.copy(currentMistakeAnalysis = analysis, checkUnavailable = true) }
        ui.onNodeWithText("Попробуйте ещё раз").performClick()
        ui.onNodeWithText(line, substring = true).assertDoesNotExist()
    }

    @Test fun mateBoardReviewIsIsolatedAndClosesOnExerciseChange() {
        val trainingBoard = Board()
        val originalFen = trainingBoard.fen
        val evidence = requireNotNull(verifiedMateResponse(
            trainingBoard, Move(Square.F2, Square.F3),
            AnalysisLine("a7a6", 99700, 3, listOf("a7a6", "a2a3", "e7e5", "g2g4", "d8h4"), depth = 12), 12
        ))
        val analysis = MistakeAnalysis(
            category = MistakeCategory.MATE_THREAT, tacticalMotif = null, materialLoss = null,
            explanation = "В проверенной линии соперник ставит мат.", betterMoveInfo = null,
            punishmentLine = emptyList(), verifiedMateResponse = evidence
        )
        var state by mutableStateOf(TrainingUiState(
            board = trainingBoard, hasActiveExercise = true, feedbackMessage = "Попробуйте ещё раз",
            currentMistakeAnalysis = analysis, hintLevel = HintLevel.PIECE_HIGHLIGHT,
            sessionStats = SessionStats(failed = 1), lastRatingDelta = -5
        ))
        var starts = 0
        var ends = 0
        ui.setContent {
            UnifiedFeedbackPanel(state, onReviewStart = { ++starts; starts.toLong() }, onReviewEnd = { ends++ })
        }
        ui.onNodeWithText("Посмотреть вариант на доске").assertDoesNotExist()
        ui.onNodeWithText("Попробуйте ещё раз").performClick()
        ui.onNodeWithText("Посмотреть вариант на доске").performScrollTo().performClick()
        ui.onNodeWithText("Шаг 0 из 5: Старт").performScrollTo().assertIsDisplayed()
        ui.runOnIdle { assertEquals(1, starts); assertEquals(0, ends) }
        ui.onNodeWithContentDescription("f3: белая пешка", substring = true).assertExists()
        ui.onNodeWithContentDescription("Назад по варианту").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Вперёд по варианту").performScrollTo().performClick()
        ui.onNodeWithText("Шаг 1 из 5: 1... a6").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("В конец варианта").performScrollTo().performClick()
        ui.onNodeWithText("Шаг 5 из 5: 3... Qh4#").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("h4: чёрный ферзь", substring = true).assertExists()
        ui.onNodeWithContentDescription("Вперёд по варианту").assertIsNotEnabled()
        ui.onNodeWithContentDescription("В начало варианта").performScrollTo().performClick()
        ui.onNodeWithText("Шаг 0 из 5: Старт").performScrollTo().assertIsDisplayed()
        ui.runOnIdle {
            assertEquals(originalFen, state.board.fen)
            assertEquals(1, state.sessionStats.failed)
            assertEquals(-5, state.lastRatingDelta)
            assertEquals(HintLevel.PIECE_HIGHLIGHT, state.hintLevel)
        }
        // A load/replacement closes the isolated viewer instead of showing the old line.
        ui.runOnIdle { state = state.copy(isLoading = true, currentMistakeAnalysis = null) }
        ui.onNodeWithText("Проверенный вариант").assertDoesNotExist()
        ui.onNodeWithText("Попробуйте ещё раз").assertIsDisplayed()
        ui.runOnIdle { assertEquals(1, starts); assertEquals(1, ends) }
    }

    @Test fun brokenMateEvidenceDoesNotOfferBoardReview() {
        val evidence = requireNotNull(verifiedMateResponse(
            Board(), Move(Square.F2, Square.F3),
            AnalysisLine("a7a6", 99700, 3, listOf("a7a6", "a2a3", "e7e5", "g2g4", "d8h4"), depth = 12), 12
        )).copy(movesUci = listOf("a7a6"))
        val analysis = MistakeAnalysis(
            category = MistakeCategory.MATE_THREAT, tacticalMotif = null, materialLoss = null,
            explanation = "Вариант недоступен", betterMoveInfo = null,
            punishmentLine = emptyList(), verifiedMateResponse = evidence
        )
        ui.setContent { UnifiedFeedbackPanel(TrainingUiState(
            hasActiveExercise = true, feedbackMessage = "Попробуйте ещё раз", currentMistakeAnalysis = analysis
        )) }
        ui.onNodeWithText("Попробуйте ещё раз").performClick()
        ui.onNodeWithText("Посмотреть вариант на доске").assertDoesNotExist()
        ui.onNodeWithText("Qh4#", substring = true).assertDoesNotExist()
    }

    @Test fun revealedSolutionKeepsLineAndScheduleInDetailsOnly() {
        val interval = "Вернёмся к задаче через 10 мин"
        ui.setContent { UnifiedFeedbackPanel(TrainingUiState(isSolutionRevealed = true,
            feedbackMessage = "Решение показано", solutionSanLine = "Nf3", nextReviewNote = interval)) }
        ui.onNodeWithText(interval, substring = true).assertDoesNotExist()
        ui.onNodeWithText("Решение показано").performClick()
        ui.onNodeWithText("Решение показано\n\nNf3\n\n$interval").assertIsDisplayed()
    }

    @Test fun solutionResultInlineCardDisplaysExplanationLineAndScheduleWithoutDialog() {
        ui.setContent {
            SolutionResultInlineCard(
                TrainingUiState(
                    isSolved = true,
                    patternDisplayName = "Вилка",
                    postSolveExplanation = "Конь нападает одновременно на короля и ладью.",
                    solutionSanLine = "1. Nc7+ Kd8 2. Nxa8",
                    nextReviewNote = "Повтор через 1 день"
                )
            )
        }
        ui.onNodeWithText("Мотив: Вилка").assertIsDisplayed()
        ui.onNodeWithText("Повтор через 1 день").assertIsDisplayed()
        ui.onNodeWithText("Конь нападает одновременно на короля и ладью.").assertIsDisplayed()
        ui.onNodeWithText("Решение: 1. Nc7+ Kd8 2. Nxa8").assertIsDisplayed()
    }

    @Test fun solutionResultInlineCardShowsSaveWarningWhenPersistenceFails() {
        val warning = "Не удалось сохранить результат в локальную базу — проверьте свободную память."
        ui.setContent {
            SolutionResultInlineCard(
                TrainingUiState(
                    isSolved = true,
                    saveWarningMessage = warning
                )
            )
        }
        ui.onNodeWithText(warning).assertIsDisplayed()
    }

    @Test fun failedMistakeSaveShowsWarningAndOnlyAllowsAnotherTask() {
        var nextCount = 0
        val warning = "Не удалось подтвердить сохранение попытки и рейтинга."
        val state = TrainingUiState(
            hasActiveExercise = true, isInputLocked = true, attemptSaveFailed = true, saveWarningMessage = warning
        )
        ui.setContent {
            BottomControlPanel(
                uiState = state, bottomInset = 0.dp, startInset = 0.dp, endInset = 0.dp,
                onRetryCheck = {}, onReturnFromCheck = {}, onNextExercise = { nextCount++ },
                onHint = {}, onShowBetterMove = {}, onRevealSolution = {}, onSkip = {},
                onReviewFirst = {}, onReviewPrev = {}, onReviewNext = {}, onReviewLast = {},
                onToggleFreeAnalysis = {}, onUndoAnalysis = {}, onPlayEngineBest = {}
            )
        }
        ui.onNodeWithText(warning).assertIsDisplayed()
        ui.onNodeWithText("Помощь").assertDoesNotExist()
        ui.onNodeWithText("Повторить проверку").assertDoesNotExist()
        ui.onNodeWithText("Покинуть задачу").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, nextCount) }
    }

    @Test fun solvedPanelWaitsForSavingBeforeEnablingNext() {
        var state by mutableStateOf(TrainingUiState(hasActiveExercise = true, isSolved = true, isSavingResult = true))
        var nextCount = 0
        ui.setContent {
            BottomControlPanel(
                uiState = state, bottomInset = 0.dp, startInset = 0.dp, endInset = 0.dp,
                onRetryCheck = {}, onReturnFromCheck = {}, onNextExercise = { nextCount++ },
                onHint = {}, onShowBetterMove = {}, onRevealSolution = {}, onSkip = {},
                onReviewFirst = {}, onReviewPrev = {}, onReviewNext = {}, onReviewLast = {},
                onToggleFreeAnalysis = {}, onUndoAnalysis = {}, onPlayEngineBest = {}
            )
        }
        ui.onNodeWithText("Сохраняем результат…").assertIsDisplayed().assertIsNotEnabled()
        ui.runOnIdle { assertEquals(0, nextCount); state = state.copy(isSavingResult = false) }
        ui.onNodeWithText("Следующая задача").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, nextCount) }
    }

    @Test fun pausedTrainingPanelShowsResumeAndHidesHints() {
        var resumed = false
        var state by mutableStateOf(TrainingUiState(
            hasActiveExercise = true, isInputLocked = true, isPaused = true, checkUnavailable = true
        ))
        ui.setContent {
            BottomControlPanel(
                uiState = state,
                bottomInset = 0.dp,
                startInset = 0.dp,
                endInset = 0.dp,
                onRetryCheck = {},
                onReturnFromCheck = {},
                onNextExercise = {},
                onHint = {},
                onShowBetterMove = {},
                onRevealSolution = {},
                onSkip = {},
                onReviewFirst = {},
                onReviewPrev = {},
                onReviewNext = {},
                onReviewLast = {},
                onToggleFreeAnalysis = {},
                onUndoAnalysis = {},
                onPlayEngineBest = {},
                onResumeTraining = { resumed = true }
            )
        }
        ui.onNodeWithText("Помощь").assertDoesNotExist()
        ui.onNodeWithText("Пропустить").assertDoesNotExist()
        ui.onNodeWithText("Повторить проверку").assertDoesNotExist()
        ui.onNodeWithText("Вернуться к позиции").assertDoesNotExist()
        ui.onNodeWithText("Продолжить задачу").assertIsDisplayed().performClick()
        assertTrue(resumed)
        ui.runOnIdle { state = state.copy(isPaused = false) }
        ui.onNodeWithText("Повторить проверку").assertIsDisplayed()
        ui.onNodeWithText("Вернуться к позиции").assertIsDisplayed()
    }

    @Test fun smartSessionProgressBar_displaysSessionScopedCountsNotGlobalCleanCount() {
        ui.setContent {
            SmartSessionProgressBar(
                TrainingUiState(
                    mode = TrainingMode.SmartSession,
                    sessionStepNumber = 5,
                    sessionTotalSteps = 10,
                    sessionCleanCount = 2,
                    sessionFailedCount = 1,
                    sessionSkippedCount = 1,
                    sessionStepStatuses = listOf(
                        SmartSessionStepStatus.CLEAN,
                        SmartSessionStepStatus.CLEAN,
                        SmartSessionStepStatus.FAILED,
                        SmartSessionStepStatus.SKIPPED,
                        SmartSessionStepStatus.CURRENT,
                        SmartSessionStepStatus.PENDING,
                        SmartSessionStepStatus.PENDING,
                        SmartSessionStepStatus.PENDING,
                        SmartSessionStepStatus.PENDING,
                        SmartSessionStepStatus.PENDING
                    ),
                    sessionStats = SessionStats(cleanFirstTrySolved = 99)
                )
            )
        }
        ui.onNodeWithText("Задача 5 из 10", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Чисто: 2 · Ошибок: 1 · Проп.: 1").assertIsDisplayed()
        ui.onNodeWithText("Чисто: 99", substring = true).assertDoesNotExist()
    }

    @Test fun sessionSummaryCard_reportsCleanFailedAndSkippedDistinctlyWithoutCallingFailuresSolved() {
        ui.setContent {
            SessionSummaryCard(
                summary = SessionSummary(
                    totalExercises = 10,
                    cleanFirstTryCount = 2,
                    solvedTotalCount = 2,
                    failedOrRevealedCount = 5,
                    skippedCount = 3,
                    impulsiveMistakeCount = 1,
                    firstTryAccuracyPercent = 29,
                    averageTimeSeconds = 18,
                    netRatingDelta = -10,
                    missedPatternNames = listOf("Вилка конём"),
                    headline = "Сложная сессия — точки роста найдены",
                    coachTakeaway = "Пропущенные без хода позиции (3) не засчитаны как ошибки и не отмечены слабыми темами."
                ),
                onRestartSession = {},
                onSwitchToFreeTraining = {},
                onPracticeWeakPatterns = {}
            )
        }
        ui.onNodeWithText("решено 7", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Попыток: 7 из 10 · чисто: 2, с ошибками: 5, пропущено: 3").assertIsDisplayed()
        ui.onNodeWithText("Поспешных ходов: 1").assertIsDisplayed()
    }
}
