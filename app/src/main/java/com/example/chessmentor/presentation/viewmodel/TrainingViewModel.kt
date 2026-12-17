// presentation/viewmodel/TrainingViewModel.kt
package com.example.chessmentor.presentation.viewmodel

import android.util.Log
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.chessmentor.data.engine.ChessEngine
import com.example.chessmentor.di.AppContainer
import com.example.chessmentor.domain.analysis.MistakeAnalysis
import com.example.chessmentor.domain.engine.EngineAnalysisProfile
import com.example.chessmentor.domain.entity.Exercise
import com.example.chessmentor.domain.entity.ExerciseAttempt
import com.example.chessmentor.domain.entity.TacticalPattern
import com.example.chessmentor.domain.entity.TacticalTheme
import com.example.chessmentor.domain.entity.User
import com.example.chessmentor.domain.training.AttemptMetadata
import com.example.chessmentor.domain.training.CuratedExerciseBank
import com.example.chessmentor.domain.training.ExerciseMetadata
import com.example.chessmentor.domain.training.HintUsage
import com.example.chessmentor.domain.training.InterleavedPatternQueue
import com.example.chessmentor.domain.training.PuzzleQualityEvaluator
import com.example.chessmentor.domain.training.ReviewCardState
import com.example.chessmentor.domain.training.SessionPhase
import com.example.chessmentor.domain.training.SessionSummary
import com.example.chessmentor.domain.training.SolutionReviewHelper
import com.example.chessmentor.domain.training.SolutionReviewStep
import com.example.chessmentor.domain.training.SpacedRepetitionScheduler
import com.example.chessmentor.domain.training.TrainingLabels
import com.example.chessmentor.domain.training.verifyTrainingMove
import com.example.chessmentor.domain.training.TrainingMoveQuality
import com.example.chessmentor.domain.training.TrainingMode
import com.example.chessmentor.domain.training.TrainingRatingCalculator
import com.example.chessmentor.domain.training.TrainingSessionPlanner
import com.example.chessmentor.domain.usecase.GenerateExercisesFromMistakesUseCase
import com.example.chessmentor.domain.usecase.GetTrainingExerciseUseCase
import com.example.chessmentor.domain.usecase.PersistTrainingAttemptUseCase
import com.example.chessmentor.domain.util.ChessMoveUtils
import com.example.chessmentor.presentation.ui.components.BoardArrow
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Звуковые события доски и результата задачи.
 */
enum class TrainingSoundEvent {
    MOVE,
    CAPTURE,
    CHECK,
    SOLVED,
    ERROR
}

/**
 * Единое состояние экрана тренировки.
 */
data class TrainingUiState(
    val board: Board = Board(),
    val mode: TrainingMode = TrainingMode.All,
    val arrows: List<BoardArrow> = emptyList(),
    val highlights: List<String> = emptyList(),
    val lastMove: Pair<Square, Square>? = null,
    val feedbackMessage: String? = null,
    val playerSide: Side = Side.WHITE,
    val isInputLocked: Boolean = false,
    val checkUnavailable: Boolean = false,
    val isSolved: Boolean = false,
    val isSolutionRevealed: Boolean = false,
    val isRevealingSolution: Boolean = false,
    val isLoading: Boolean = false,
    val isSavingResult: Boolean = false,
    val attemptSaveFailed: Boolean = false,
    val isInitializationError: Boolean = false,
    val hasActiveExercise: Boolean = false,
    val hasNoUserMistakes: Boolean = false,
    val hintLevel: HintLevel = HintLevel.NONE,
    val sessionStats: SessionStats = SessionStats(),
    val lastRatingDelta: Int? = null,

    // Метаданные текущей задачи
    val exerciseTitle: String? = null,
    val exerciseSubtitle: String? = null,
    val currentPattern: String? = null,
    val patternDisplayName: String? = null,
    val theme: TacticalTheme? = null,
    val difficultyRating: Int = 50,
    val difficultyLabel: String = "Средняя",
    val exerciseElo: Int = 1600,
    val sourceLabel: String = "",
    val isDailyAlreadySolved: Boolean = false,
    val moveRevealedInExercise: Boolean = false,
    val isReviewOfFailed: Boolean = false,
    val nextReviewNote: String? = null,
    val saveWarningMessage: String? = null,
    val dueReviewCount: Int = 0,
    val currentStepNumber: Int = 1,
    val totalPlayerSteps: Int = 1,
    val isAnimatingIntro: Boolean = false,

    // Структурированная сессия (TrainingMode.SmartSession)
    val sessionStepNumber: Int = 0,
    val sessionTotalSteps: Int = TrainingSessionPlanner.DEFAULT_SESSION_SIZE,
    val sessionPhase: SessionPhase? = null,
    val sessionCleanCount: Int = 0,
    val sessionFailedCount: Int = 0,
    val sessionSkippedCount: Int = 0,
    val sessionStepStatuses: List<SmartSessionStepStatus> = emptyList(),
    val sessionSummary: SessionSummary? = null,

    // Пост-разбор решения и свободный анализ со Stockfish
    val reviewSteps: List<SolutionReviewStep> = emptyList(),
    val reviewStepIndex: Int = 0,
    val solutionSanLine: String? = null,
    val postSolveExplanation: String? = null,
    val isFreeAnalysisMode: Boolean = false,
    val isAnalyzingPosition: Boolean = false,
    val analysisEvalText: String? = null,
    val analysisBestMoveSan: String? = null,
    val analysisBestMoveUci: String? = null,
    val canUndoAnalysisMove: Boolean = false,

    // Ошибки и анимации
    val currentMistakeAnalysis: MistakeAnalysis? = null,
    val showBetterMoveHint: Boolean = false,
    val betterMoveShown: Boolean = false,
    val punishmentAnimationStep: Int = 0,
    val isAnimatingPunishment: Boolean = false,
    val isErrorShake: Boolean = false,
    val isPaused: Boolean = false,

    // Звуковые события (soundEventId монотонно растёт для надёжной обработки в LaunchedEffect)
    val soundEvent: TrainingSoundEvent? = null,
    val soundEventId: Long = 0L
)

internal object TrainingPauseClock {
    fun adjustStartAfterResume(startTimeMs: Long, pauseStartedAtMs: Long?, nowMs: Long): Long {
        val pausedAt = pauseStartedAtMs ?: return startTimeMs
        return startTimeMs + (nowMs - pausedAt).coerceAtLeast(0L)
    }

    fun elapsedSeconds(startTimeMs: Long, pauseStartedAtMs: Long?, nowMs: Long): Int {
        val effectiveNow = pauseStartedAtMs ?: nowMs
        return ((effectiveNow - startTimeMs) / 1000).toInt().coerceAtLeast(0)
    }
}

data class SessionStats(
    val solved: Int = 0,
    val cleanFirstTrySolved: Int = 0,
    val failed: Int = 0,
    val impulsiveMistakes: Int = 0,
    val skipped: Int = 0,
    val currentStreak: Int = 0,
    val bestStreak: Int = 0,
    val netRatingDelta: Int = 0
)

enum class SmartSessionStepStatus {
    PENDING,
    CURRENT,
    CLEAN,
    SOLVED_WITH_ASSIST,
    FAILED,
    SKIPPED
}

enum class HintLevel { NONE, PIECE_HIGHLIGHT, FULL_SOLUTION }
private data class PendingMoveCheck(
    val before: TrainingUiState,
    val move: Move,
    val previousThinkMs: Long?,
    val previousPlyTurnStartedAt: Long,
    val previousPlyThinkMs: Long?
)

private data class AttemptSnapshot(
    val userId: Long,
    val exerciseId: Long,
    val rawUciMoves: List<String>,
    val hintUsage: HintUsage,
    val retryCount: Int,
    val firstMoveThinkMs: Long?,
    val timeSpentSeconds: Int
)

class TrainingViewModel(
    private val container: AppContainer,
    private val verificationEngine: ChessEngine = container.chessEngine,
    private val attemptWriter: suspend (ExerciseAttempt) -> Unit = { container.exerciseRepository.saveAttempt(it) },
    private val completedAttemptWriter: suspend (ExerciseAttempt, Int, Boolean) -> PersistTrainingAttemptUseCase.Result =
        { attempt, delta, clean -> container.persistTrainingAttemptUseCase.execute(attempt, delta, clean) },
    private val clock: () -> Long = System::currentTimeMillis
) : ViewModel() {

    companion object {
        private const val TAG = "TrainingVM"
        private const val INTRO_PRE_MOVE_DELAY_MS = 450L
        private const val HUMAN_REACTION_DELAY_MS = 650L
        private const val ANIMATION_DELAY_MS = 600L
        private const val PUNISHMENT_DISPLAY_MS = 2200L
        internal const val MAX_WRONG_ATTEMPTS_PER_PUZZLE = 3
        private const val MAX_SOLUTION_PLIES = PuzzleQualityEvaluator.MAX_QUIESCENCE_PLIES
        private const val FREE_ANALYSIS_DEPTH = EngineAnalysisProfile.INTERACTIVE_ANALYSIS_DEPTH
        private const val VERIFICATION_DEPTH = EngineAnalysisProfile.MOVE_VERIFICATION_DEPTH
        private const val PUZZLE_GEN_DEPTH = EngineAnalysisProfile.PUZZLE_GENERATION_DEPTH
    }

    private val semanticAnalyzer = container.semanticMistakeAnalyzer

    private val _uiState = mutableStateOf(TrainingUiState(isLoading = true))
    val uiState: State<TrainingUiState> = _uiState

    private var currentUser: User? = null
    private var onUserUpdatedCallback: ((User) -> Unit)? = null
    private var currentExercise: Exercise? = null
    private var targetSequence = mutableListOf<String>()
    private var pendingCheck: PendingMoveCheck? = null
    private val recordedMoves = mutableListOf<String>()
    private var currentMoveIndex = 0
    private var startTime: Long = 0
    private var plyTurnStartedAt: Long = 0
    private var pauseStartedAt: Long? = null
    private var moveCheckClockHeld = false
    private var explanationReviewToken: Long? = null
    private var nextExplanationReviewToken = 0L
    private var firstMoveThinkTimeMs: Long? = null
    private var currentPlyThinkTimeMs: Long? = null
    // Distinguishes reopening the same exercise from the original UI session.
    private var exerciseSessionEpoch = 0L
    private var afterSaveNavigation: (() -> Unit)? = null
    private var attemptMistakeCount: Int = 0
    private var attemptFailed = false
    private var failedAttemptSaved = false
    private var maxHintUsed: HintUsage = HintUsage.NONE
    private var isCurrentDailyAlreadySolved = false
    private var soundCounter = 0L
    private var currentJob: Job? = null
    private var generationJob: Job? = null
    private var analysisJob: Job? = null
    private var positionBeforePlayerMove: String = ""
    private var lastMoveBeforePlayerMove: Pair<Square, Square>? = null
    private var initialTriggerMoveUci: String? = null
    private var currentCuratedExplanation: String? = null
    private var lastMistakeCoachingNote: String? = null
    private var completedRatedSittings: Int = 0
    private val analysisHistory = mutableListOf<Pair<String, Pair<Square, Square>?>>()

    /** Очередь отложенного чередования мотивов (interleaved practice вместо предсказуемых блоков подряд). */
    private val interleavedQueue = InterleavedPatternQueue()

    // Состояние активной структурированной сессии (10 задач)
    private var smartSessionStep: Int = 0
    private var smartSessionCleanCount: Int = 0
    private var smartSessionSolvedCount: Int = 0
    private var smartSessionFailedCount: Int = 0
    private var smartSessionSkippedCount: Int = 0
    private var smartSessionImpulsiveCount: Int = 0
    private var smartSessionNetElo: Int = 0
    private var smartSessionTotalSeconds: Int = 0
    private var smartSessionOutcomeRecorded: Boolean = false
    private val smartSessionSeenIds = mutableSetOf<Long>()
    private val smartSessionMissedPatterns = mutableListOf<String>()
    private val smartSessionStepStatuses = mutableListOf<SmartSessionStepStatus>()

    private fun resetSmartSessionTrackers() {
        smartSessionStep = 0
        smartSessionCleanCount = 0
        smartSessionSolvedCount = 0
        smartSessionFailedCount = 0
        smartSessionSkippedCount = 0
        smartSessionImpulsiveCount = 0
        smartSessionNetElo = 0
        smartSessionTotalSeconds = 0
        smartSessionOutcomeRecorded = false
        smartSessionSeenIds.clear()
        smartSessionMissedPatterns.clear()
        smartSessionStepStatuses.clear()
    }

    private fun initializeSmartSessionTrackers() {
        resetSmartSessionTrackers()
        smartSessionStep = 1
        val total = TrainingSessionPlanner.DEFAULT_SESSION_SIZE
        repeat(total) { idx ->
            smartSessionStepStatuses.add(
                if (idx == 0) SmartSessionStepStatus.CURRENT else SmartSessionStepStatus.PENDING
            )
        }
    }

    private fun setCurrentSmartSessionStepStatus(status: SmartSessionStepStatus) {
        if (_uiState.value.mode !is TrainingMode.SmartSession) return
        val idx = smartSessionStep - 1
        if (idx in smartSessionStepStatuses.indices) {
            smartSessionStepStatuses[idx] = status
        }
    }

    private fun resetTransientUiState(state: TrainingUiState): TrainingUiState = state.copy(
        isSavingResult = false,
        attemptSaveFailed = false,
        isSolved = false,
        isSolutionRevealed = false,
        isRevealingSolution = false,
        moveRevealedInExercise = false,
        isAnimatingPunishment = false,
        punishmentAnimationStep = 0,
        isAnimatingIntro = false,
        isErrorShake = false,
        checkUnavailable = false,
        isFreeAnalysisMode = false,
        isAnalyzingPosition = false,
        analysisEvalText = null,
        analysisBestMoveSan = null,
        analysisBestMoveUci = null,
        canUndoAnalysisMove = false,
        currentMistakeAnalysis = null,
        showBetterMoveHint = false,
        betterMoveShown = false,
        isReviewOfFailed = false,
        reviewSteps = emptyList(),
        reviewStepIndex = 0,
        solutionSanLine = null,
        postSolveExplanation = null,
        nextReviewNote = null,
        saveWarningMessage = null,
        isDailyAlreadySolved = false,
        hintLevel = HintLevel.NONE,
        hasActiveExercise = false,
        isPaused = false,
        arrows = emptyList(),
        highlights = emptyList(),
        lastRatingDelta = null
    )

    // ================================================================
    // ИНИЦИАЛИЗАЦИЯ И ПЕРЕКЛЮЧЕНИЕ РЕЖИМОВ
    // ================================================================

    fun showInitializationError(message: String) {
        currentJob?.cancel()
        currentExercise = null
        resetStateForNewExercise()
        _uiState.value = resetTransientUiState(_uiState.value).copy(
            isLoading = false,
            isInitializationError = true,
            isInputLocked = true,
            sessionSummary = null,
            feedbackMessage = message
        )
    }

    fun init(
        user: User,
        initialMode: TrainingMode? = null,
        onUserUpdated: ((User) -> Unit)? = null
    ) {
        onUserUpdatedCallback = onUserUpdated
        val isNewUser = currentUser?.id != user.id
        currentUser = user

        val modeChangedByNavigation = initialMode != null &&
            (initialMode != _uiState.value.mode ||
                initialMode is TrainingMode.FromGame ||
                initialMode is TrainingMode.SkillTransfer ||
                _uiState.value.sessionSummary != null)

        if (isNewUser) {
            interleavedQueue.clear()
            resetSmartSessionTrackers()
            completedRatedSittings = 0
            val targetMode = initialMode ?: TrainingMode.All
            _uiState.value = TrainingUiState(mode = targetMode, isLoading = true)
            initializeExercisesAndLoad(targetMode)
        } else if (modeChangedByNavigation && initialMode != null) {
            selectMode(initialMode)
        } else if (currentExercise == null && !_uiState.value.isLoading && _uiState.value.sessionSummary == null) {
            initializeExercisesAndLoad(_uiState.value.mode)
        }
    }

    /**
     * Запускает новую структурированную сессию из 10 задач с первой разминочной позиции.
     */
    fun restartSmartSession() {
        if (_uiState.value.isSavingResult) {
            afterSaveNavigation = { restartSmartSession() }
            return
        }
        val userId = currentUser?.id ?: return
        currentJob?.cancel()
        currentExercise = null
        resetStateForNewExercise()
        interleavedQueue.clear()
        initializeSmartSessionTrackers()
        val firstPhase = TrainingSessionPlanner.phaseForStep(1)

        _uiState.value = resetTransientUiState(_uiState.value).copy(
            mode = TrainingMode.SmartSession,
            isLoading = true,
            isInitializationError = false,
            isInputLocked = true,
            hasNoUserMistakes = false,
            sessionSummary = null,
            sessionStepNumber = 1,
            sessionTotalSteps = TrainingSessionPlanner.DEFAULT_SESSION_SIZE,
            sessionPhase = firstPhase,
            sessionCleanCount = 0,
            sessionFailedCount = 0,
            sessionSkippedCount = 0,
            sessionStepStatuses = smartSessionStepStatuses.toList(),
            feedbackMessage = "Подбираем задачу…"
        )

        currentJob = viewModelScope.launch {
            runCatching { CuratedExerciseBank.ensureSeeded(container.exerciseRepository) }
            loadNextExerciseInternal(userId, excludeId = -1L, mode = TrainingMode.SmartSession)
        }
    }

    /**
     * Переключение режима тренировки пользователем.
     */
    fun selectMode(mode: TrainingMode) {
        if (_uiState.value.isSavingResult) {
            afterSaveNavigation = { selectMode(mode) }
            return
        }
        val userId = currentUser?.id ?: return
        if (mode is TrainingMode.SmartSession && _uiState.value.sessionSummary != null) {
            restartSmartSession()
            return
        }
        if (_uiState.value.mode == mode &&
            mode !is TrainingMode.FromGame &&
            mode !is TrainingMode.SkillTransfer &&
            currentExercise != null &&
            !_uiState.value.isLoading
        ) {
            return
        }

        currentJob?.cancel()
        currentExercise = null
        resetStateForNewExercise()
        if (mode !is TrainingMode.All && mode !is TrainingMode.SmartSession) {
            interleavedQueue.clear()
        }
        val initialPhase = if (mode is TrainingMode.SmartSession) {
            initializeSmartSessionTrackers()
            TrainingSessionPlanner.phaseForStep(1)
        } else {
            resetSmartSessionTrackers()
            null
        }

        _uiState.value = resetTransientUiState(_uiState.value).copy(
            mode = mode,
            isLoading = true,
            isInitializationError = false,
            isInputLocked = true,
            hasNoUserMistakes = false,
            sessionSummary = null,
            sessionStepNumber = smartSessionStep,
            sessionTotalSteps = TrainingSessionPlanner.DEFAULT_SESSION_SIZE,
            sessionPhase = initialPhase,
            sessionCleanCount = 0,
            sessionFailedCount = 0,
            sessionSkippedCount = 0,
            sessionStepStatuses = smartSessionStepStatuses.toList(),
            feedbackMessage = "Подбираем задачу…"
        )

        currentJob = viewModelScope.launch {
            if (mode is TrainingMode.FromGame) {
                runCatching {
                    container.generateExercisesFromMistakesUseCase.executeForGame(
                        userId = userId,
                        gameId = mode.gameId,
                        focusMoveNumber = mode.focusMoveNumber
                    )
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    Log.e(TAG, "Failed generating exercises for game ${mode.gameId}", e)
                }
            } else if (mode is TrainingMode.MyMistakes) {
                // Если пользователь открыл «Мои ошибки», дожидаемся первичной генерации при пустом списке
                val existing = runCatching { container.exerciseRepository.findByUserId(userId) }
                    .getOrDefault(emptyList())
                if (existing.isEmpty()) {
                    runCatching {
                        container.generateExercisesFromMistakesUseCase.execute(
                            GenerateExercisesFromMistakesUseCase.Input(userId, maxExercises = 15)
                        )
                    }.onFailure { e ->
                        if (e is CancellationException) throw e
                        Log.e(TAG, "Failed generating mistake exercises", e)
                    }
                }
            }
            loadNextExerciseInternal(userId, excludeId = -1L, mode = mode)
        }
    }

    private fun initializeExercisesAndLoad(mode: TrainingMode) {
        val userId = currentUser?.id ?: return
        currentJob?.cancel()
        currentExercise = null
        resetStateForNewExercise()

        val initialPhase = if (mode is TrainingMode.SmartSession) {
            initializeSmartSessionTrackers()
            TrainingSessionPlanner.phaseForStep(1)
        } else {
            resetSmartSessionTrackers()
            null
        }

        _uiState.value = resetTransientUiState(_uiState.value).copy(
            mode = mode,
            isLoading = true,
            isInitializationError = false,
            isInputLocked = true,
            hasNoUserMistakes = false,
            sessionSummary = null,
            sessionStepNumber = smartSessionStep,
            sessionTotalSteps = TrainingSessionPlanner.DEFAULT_SESSION_SIZE,
            sessionPhase = initialPhase,
            sessionCleanCount = 0,
            sessionFailedCount = 0,
            sessionSkippedCount = 0,
            sessionStepStatuses = smartSessionStepStatuses.toList(),
            feedbackMessage = "Подбираем задачу…"
        )

        currentJob = viewModelScope.launch {
            try {
                // Идемпотентно наполняем встроенный тактический банк
                CuratedExerciseBank.ensureSeeded(container.exerciseRepository)

                // Подтягиваем историческую серию решённых задач пользователя
                val historicalStreak = loadCurrentStreak(userId)
                if (historicalStreak > 0) {
                    val stats = _uiState.value.sessionStats
                    _uiState.value = _uiState.value.copy(
                        sessionStats = stats.copy(
                            currentStreak = historicalStreak,
                            bestStreak = maxOf(stats.bestStreak, historicalStreak)
                        )
                    )
                }

                if (mode is TrainingMode.FromGame) {
                    runCatching {
                        container.generateExercisesFromMistakesUseCase.executeForGame(
                            userId = userId,
                            gameId = mode.gameId,
                            focusMoveNumber = mode.focusMoveNumber
                        )
                    }.onFailure { e ->
                        if (e is CancellationException) throw e
                        Log.e(TAG, "Error generating exercises for game ${mode.gameId}", e)
                    }
                    scheduleBackgroundGeneration(userId)
                } else {
                    val existingUserExercises = container.exerciseRepository.findByUserId(userId)
                    if (existingUserExercises.isEmpty()) {
                        if (mode is TrainingMode.MyMistakes || mode is TrainingMode.All) {
                            runCatching {
                                container.generateExercisesFromMistakesUseCase.execute(
                                    GenerateExercisesFromMistakesUseCase.Input(userId, maxExercises = 12)
                                )
                            }.onFailure { e ->
                                if (e is CancellationException) throw e
                                Log.e(TAG, "Error generating initial exercises", e)
                            }
                        }
                        scheduleBackgroundGeneration(userId)
                    } else {
                        scheduleBackgroundGeneration(userId)
                    }
                }

                loadNextExerciseInternal(userId, excludeId = -1L, mode = mode)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error initializing training", e)
                currentExercise = null
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    isInitializationError = true,
                    isInputLocked = true,
                    hasActiveExercise = false,
                    feedbackMessage = "Сбой: ${e.message}"
                )
            }
        }
    }

    private suspend fun loadCurrentStreak(userId: Long): Int {
        return runCatching {
            val attempts = container.exerciseRepository.getAttemptsByUserId(userId)
            val sittings = attempts.groupBy { it.exerciseId }
                .flatMap { (_, list) -> SpacedRepetitionScheduler.groupIntoSittings(list) }
                .sortedBy { it.finishedAt }
            var streak = 0
            for (sitting in sittings.asReversed()) {
                if (sitting.quality == com.example.chessmentor.domain.training.AttemptQuality.FAILED ||
                    sitting.quality == com.example.chessmentor.domain.training.AttemptQuality.RETRY_SOLVE
                ) {
                    break
                }
                streak++
            }
            streak
        }.getOrDefault(0)
    }

    private fun scheduleBackgroundGeneration(userId: Long) {
        if (generationJob?.isActive == true) return
        generationJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                container.generateExercisesFromMistakesUseCase.execute(
                    GenerateExercisesFromMistakesUseCase.Input(userId, maxExercises = 50)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error generating background exercises", e)
            }
        }
    }

    // ================================================================
    // ЗАГРУЗКА СЛЕДУЮЩЕЙ ЗАДАЧИ И ПРОПУСК
    // ================================================================

    fun loadNextExercise() {
        if (_uiState.value.isSavingResult) {
            afterSaveNavigation = { loadNextExercise() }
            return
        }
        val userId = currentUser?.id ?: return
        val state = _uiState.value
        val currentMode = state.mode
        val excludeId = currentExercise?.id ?: -1L

        // Структурированная сессия из 10 задач: после 10-й позиции открываем тренерский отчёт
        if (currentMode is TrainingMode.SmartSession) {
            finalizeCurrentSessionExerciseIfNeeded()
            val total = TrainingSessionPlanner.DEFAULT_SESSION_SIZE
            if (smartSessionStep >= total) {
                currentJob?.cancel()
                analysisJob?.cancel()
                currentExercise = null
                explanationReviewToken = null
                moveCheckClockHeld = false
                pauseStartedAt = null
                val summary = TrainingSessionPlanner.buildSessionSummary(
                    totalExercises = total,
                    cleanFirstTryCount = smartSessionCleanCount,
                    solvedTotalCount = smartSessionSolvedCount,
                    failedOrRevealedCount = smartSessionFailedCount,
                    impulsiveMistakeCount = smartSessionImpulsiveCount,
                    netRatingDelta = smartSessionNetElo,
                    totalTimeSeconds = smartSessionTotalSeconds,
                    missedPatternNames = smartSessionMissedPatterns,
                    skippedCount = smartSessionSkippedCount
                )
                _uiState.value = resetTransientUiState(state).copy(
                    isLoading = false,
                    isInputLocked = true,
                    sessionSummary = summary,
                    feedbackMessage = null
                )
                return
            }
            smartSessionStep = (smartSessionStep + 1).coerceIn(1, total)
        }

        // После завершения «Задачи дня» кнопка «Следующая» плавно переводит в общий поток задач
        val effectiveMode = if (currentMode is TrainingMode.Daily &&
            (state.isSolved || state.isSolutionRevealed || state.attemptSaveFailed)
        ) {
            TrainingMode.All
        } else {
            currentMode
        }

        val nextPhase = if (effectiveMode is TrainingMode.SmartSession) {
            setCurrentSmartSessionStepStatus(SmartSessionStepStatus.CURRENT)
            TrainingSessionPlanner.phaseForStep(smartSessionStep)
        } else {
            null
        }

        currentJob?.cancel()

        _uiState.value = resetTransientUiState(_uiState.value).copy(
            mode = effectiveMode,
            isLoading = true,
            isInputLocked = true,
            sessionSummary = null,
            sessionStepNumber = if (effectiveMode is TrainingMode.SmartSession) smartSessionStep else 0,
            sessionPhase = nextPhase,
            sessionCleanCount = if (effectiveMode is TrainingMode.SmartSession) smartSessionCleanCount else 0,
            sessionFailedCount = if (effectiveMode is TrainingMode.SmartSession) smartSessionFailedCount else 0,
            sessionSkippedCount = if (effectiveMode is TrainingMode.SmartSession) smartSessionSkippedCount else 0,
            sessionStepStatuses = if (effectiveMode is TrainingMode.SmartSession) smartSessionStepStatuses.toList() else emptyList(),
            feedbackMessage = null
        )

        resetStateForNewExercise()

        currentJob = viewModelScope.launch {
            loadNextExerciseInternal(userId, excludeId, effectiveMode, allowRepeatExcluded = !state.attemptSaveFailed)
        }
    }

    private fun resumeClockAdjustment(nowMs: Long = clock()) {
        if (explanationReviewToken != null || moveCheckClockHeld) return
        val pausedAt = pauseStartedAt ?: return
        pauseStartedAt = null
        val pausedDelta = (nowMs - pausedAt).coerceAtLeast(0L)
        startTime = TrainingPauseClock.adjustStartAfterResume(startTime, pausedAt, nowMs)
        plyTurnStartedAt += pausedDelta
    }

    /** Suspend calculation only while an active, playable exercise's explanation is open.
     * Tokens make a delayed Compose disposal harmless after an exercise change.
     */
    internal fun beginExplanationReview(expectedState: TrainingUiState, nowMs: Long = clock()): Long? {
        val state = _uiState.value
        if (state !== expectedState || explanationReviewToken != null || moveCheckClockHeld || state.isLoading ||
            !state.hasActiveExercise || state.isSolved || state.isSolutionRevealed || state.isPaused ||
            state.isInputLocked || state.isAnimatingIntro || state.isAnimatingPunishment || state.checkUnavailable
        ) return null
        val token = ++nextExplanationReviewToken
        explanationReviewToken = token
        if (pauseStartedAt == null) pauseStartedAt = nowMs
        return token
    }

    internal fun endExplanationReview(token: Long, nowMs: Long = clock()) {
        if (explanationReviewToken != token) return
        explanationReviewToken = null
        if (!_uiState.value.isPaused) resumeClockAdjustment(nowMs)
    }

    private fun finishMoveCheckClock(nowMs: Long = clock()) {
        if (!moveCheckClockHeld) return
        moveCheckClockHeld = false
        if (!_uiState.value.isPaused) resumeClockAdjustment(nowMs)
    }

    private fun effectiveElapsedSeconds(nowMs: Long = clock()): Int {
        return TrainingPauseClock.elapsedSeconds(startTime, pauseStartedAt, nowMs)
    }

    /**
     * Ставит активную задачу на паузу без сброса позиции, серии или уже использованных подсказок,
     * останавливая счётчик времени расчёта.
     */
    fun onPauseTraining(nowMs: Long = clock()) {
        val state = _uiState.value
        if (state.isLoading || !state.hasActiveExercise || state.isSolved || state.isSolutionRevealed ||
            state.checkUnavailable || state.attemptSaveFailed || state.isPaused
        ) {
            return
        }
        if (pauseStartedAt == null) {
            pauseStartedAt = nowMs
        }
        _uiState.value = state.copy(
            isPaused = true,
            isInputLocked = true,
            feedbackMessage = "Пауза — позиция и подсказки сохранены"
        )
    }

    /**
     * Снимает паузу и исключает время простоя из расчётного таймера задачи.
     */
    fun onResumeTraining(nowMs: Long = clock()) {
        val state = _uiState.value
        if (!state.isPaused) return
        resumeClockAdjustment(nowMs)
        val keepLocked = state.isLoading || state.isSolved || state.isSolutionRevealed ||
            state.isAnimatingIntro || state.isAnimatingPunishment || state.isRevealingSolution ||
            state.checkUnavailable || state.attemptSaveFailed || moveCheckClockHeld
        _uiState.value = state.copy(
            isPaused = false,
            isInputLocked = keepLocked,
            feedbackMessage = when {
                state.checkUnavailable -> "Не удалось оценить ход. Ошибка не засчитана."
                state.attemptSaveFailed -> "Ход признан ошибочным, но сохранение результата не подтверждено."
                state.isRevealingSolution -> "Показываем решение"
                moveCheckClockHeld -> "Проверяем вариант..."
                else -> "Продолжайте — ваш ход"
            }
        )
    }

    private fun finalizeCurrentSessionExerciseIfNeeded() {
        if (_uiState.value.mode !is TrainingMode.SmartSession || smartSessionOutcomeRecorded) return
        val ex = currentExercise ?: return
        smartSessionOutcomeRecorded = true
        val elapsed = effectiveElapsedSeconds().coerceIn(1, 600)
        smartSessionTotalSeconds += elapsed
        if (attemptFailed || _uiState.value.isSolutionRevealed) {
            smartSessionFailedCount++
            smartSessionMissedPatterns.add(ex.tacticalPattern.displayName)
            setCurrentSmartSessionStepStatus(SmartSessionStepStatus.FAILED)
        } else if (!_uiState.value.isSolved) {
            smartSessionSkippedCount++
            setCurrentSmartSessionStepStatus(SmartSessionStepStatus.SKIPPED)
        }
    }

    /**
     * Пропустить текущую задачу без списания рейтинга (но со сбросом серии, если уже была подсказка).
     */
    fun onSkipExercise() {
        val state = _uiState.value
        if (state.isLoading || state.isAnimatingPunishment || state.isRevealingSolution) return
        if (state.attemptSaveFailed) {
            loadNextExercise()
            return
        }
        if (state.isPaused) {
            resumeClockAdjustment()
        }
        if (state.isSolved || state.isSolutionRevealed) {
            loadNextExercise()
            return
        }

        val stats = state.sessionStats
        val updatedStreak = if (maxHintUsed == HintUsage.FULL_SOLUTION) 0 else stats.currentStreak
        if (state.mode is TrainingMode.SmartSession && !smartSessionOutcomeRecorded) {
            smartSessionOutcomeRecorded = true
            if (!attemptFailed) {
                smartSessionSkippedCount++
                setCurrentSmartSessionStepStatus(SmartSessionStepStatus.SKIPPED)
            } else {
                smartSessionTotalSeconds += effectiveElapsedSeconds().coerceIn(1, 600)
                smartSessionFailedCount++
                currentExercise?.tacticalPattern?.displayName?.let { smartSessionMissedPatterns.add(it) }
                setCurrentSmartSessionStepStatus(SmartSessionStepStatus.FAILED)
            }
        }
        _uiState.value = state.copy(
            sessionStats = stats.copy(
                skipped = stats.skipped + 1,
                currentStreak = updatedStreak
            ),
            sessionFailedCount = if (state.mode is TrainingMode.SmartSession) smartSessionFailedCount else state.sessionFailedCount,
            sessionSkippedCount = if (state.mode is TrainingMode.SmartSession) smartSessionSkippedCount else state.sessionSkippedCount,
            sessionStepStatuses = if (state.mode is TrainingMode.SmartSession) smartSessionStepStatuses.toList() else state.sessionStepStatuses
        )

        // Если пропускается задача дня — переходим в общую тренировку
        if (state.mode is TrainingMode.Daily) {
            selectMode(TrainingMode.All)
        } else {
            loadNextExercise()
        }
    }

    /**
     * Показать полное решение текущей задачи с пошаговой демонстрацией на доске.
     * Не начисляет рейтинг и фиксирует нерешённую попытку (для последующего повторения).
     */
    fun onRevealSolution() {
        val state = _uiState.value
        if (state.isLoading || state.isSolved || state.isSolutionRevealed || state.isRevealingSolution ||
            state.isAnimatingPunishment || state.attemptSaveFailed || !state.hasActiveExercise || targetSequence.drop(currentMoveIndex).isEmpty()
        ) return

        currentJob?.cancel()
        pendingCheck = null
        finishMoveCheckClock()
        if (state.isPaused) resumeClockAdjustment()
        maxHintUsed = HintUsage.FULL_SOLUTION
        val shouldRecordFail = !failedAttemptSaved && !isCurrentDailyAlreadySolved
        if (shouldRecordFail) {
            failedAttemptSaved = true
            attemptFailed = true
        }
        // Freeze the smart-session outcome at the user's decision, before any
        // animation or delayed persistence can affect its recorded duration.
        finalizeCurrentSessionExerciseIfNeeded()
        val attemptSnapshot = if (shouldRecordFail) captureAttemptSnapshot() else null
        if (shouldRecordFail) scheduleInterleavedReinforcement(null)
        _uiState.value = state.copy(
            isPaused = false,
            isRevealingSolution = true,
            isInputLocked = true,
            checkUnavailable = false,
            lastRatingDelta = if (shouldRecordFail) 0 else state.lastRatingDelta,
            sessionStats = state.sessionStats.copy(
                failed = if (shouldRecordFail) state.sessionStats.failed + 1 else state.sessionStats.failed,
                currentStreak = 0
            ),
            sessionFailedCount = if (state.mode is TrainingMode.SmartSession) smartSessionFailedCount else state.sessionFailedCount,
            sessionStepStatuses = if (state.mode is TrainingMode.SmartSession) smartSessionStepStatuses.toList() else state.sessionStepStatuses,
            feedbackMessage = "Показываем решение"
        )

        // This write owns a frozen snapshot and is not a child of the animation:
        // changing tasks or disposing the ViewModel must not cancel it.
        val saveJob: Deferred<Boolean>? = if (attemptSnapshot != null) container.appScope.async {
            try {
                saveAttempt(solved = false, solutionRevealed = true, snapshot = attemptSnapshot)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to save revealed attempt", e)
                false
            }
        } else null

        currentJob = viewModelScope.launch {
            revealRemainingSolutionSuspend(
                headerMessage = "Показываем решение",
                finalMessage = "Решение показано",
                saveFailRecord = false,
                existingSaveJob = saveJob
            )
        }
    }

    private suspend fun revealRemainingSolutionSuspend(
        headerMessage: String,
        finalMessage: String,
        saveFailRecord: Boolean,
        existingSaveJob: Deferred<Boolean>? = null
    ) {
        val state = _uiState.value
        val remainingMoves = targetSequence.drop(currentMoveIndex)
        val startFen = positionBeforePlayerMove.ifBlank { state.board.fen }
        val simBoard = Board().apply { loadFromFen(startFen) }
        val sanNotation = buildSanLine(startFen, remainingMoves)
        val stats = state.sessionStats
        // The automatic limit path reaches this method directly.
        finalizeCurrentSessionExerciseIfNeeded()

        _uiState.value = state.copy(
            board = Board().apply { loadFromFen(startFen) },
            lastMove = lastMoveBeforePlayerMove,
            isInputLocked = true,
            isPaused = state.isPaused,
            isRevealingSolution = true,
            isAnimatingPunishment = false,
            punishmentAnimationStep = 0,
            checkUnavailable = false,
            isErrorShake = false,
            hintLevel = HintLevel.FULL_SOLUTION,
            highlights = emptyList(),
            arrows = emptyList(),
            currentMistakeAnalysis = null,
            showBetterMoveHint = false,
            lastRatingDelta = if (saveFailRecord) 0 else state.lastRatingDelta,
            sessionFailedCount = if (state.mode is TrainingMode.SmartSession) smartSessionFailedCount else state.sessionFailedCount,
            sessionStepStatuses = if (state.mode is TrainingMode.SmartSession) smartSessionStepStatuses.toList() else state.sessionStepStatuses,
            sessionStats = stats.copy(
                failed = if (saveFailRecord) stats.failed + 1 else stats.failed,
                currentStreak = 0
            ),
            feedbackMessage = headerMessage
        )

        if (existingSaveJob != null) {
            if (existingSaveJob.await()) {
                completedRatedSittings++
            } else {
                _uiState.value = _uiState.value.copy(
                    saveWarningMessage = "Не удалось сохранить результат в локальную базу — проверьте свободную память."
                )
            }
        }
        if (saveFailRecord) {
            runCatching {
                saveAttempt(solved = false, solutionRevealed = true)
                completedRatedSittings++
            }.onFailure { e ->
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to save revealed attempt", e)
                _uiState.value = _uiState.value.copy(
                    saveWarningMessage = "Не удалось сохранить результат в локальную базу — проверьте свободную память."
                )
            }
            scheduleInterleavedReinforcement(null)
        }

        // Пошагово разыгрываем оставшуюся линию решения
        var lastPlayedMove = _uiState.value.lastMove
        for ((idx, uci) in remainingMoves.withIndex()) {
            val isPlayerPly = idx % 2 == 0
            val arrowColor = if (isPlayerPly) Color(0xCC4CAF50) else Color(0xAA2196F3)
            createArrowFromUci(uci, arrowColor)?.let { arrow ->
                _uiState.value = _uiState.value.copy(arrows = listOf(arrow))
            }
            delay(ANIMATION_DELAY_MS)

            val parsed = ChessMoveUtils.parseUciMove(simBoard, uci) ?: break
            val wasCapture = isCaptureMove(simBoard, parsed)
            if (!simBoard.doMove(parsed)) break
            lastPlayedMove = parsed.from to parsed.to

            emitBoardWithSound(
                newBoard = Board().apply { loadFromFen(simBoard.fen) },
                movePair = lastPlayedMove,
                wasCapture = wasCapture
            )
            delay(ANIMATION_DELAY_MS / 2)
        }

        val card = refreshCardAndDueCount()

        val postReview = buildPostSolveReviewState()
        val fullSan = postReview.second.ifBlank { sanNotation }
        if (state.mode is TrainingMode.SmartSession) {
            setCurrentSmartSessionStepStatus(SmartSessionStepStatus.FAILED)
        }

        _uiState.value = _uiState.value.copy(
            isSolutionRevealed = true,
            isRevealingSolution = false,
            isInputLocked = true,
            isAnimatingPunishment = false,
            isFreeAnalysisMode = false,
            arrows = emptyList(),
            reviewSteps = postReview.first,
            reviewStepIndex = (postReview.first.size - 1).coerceAtLeast(0),
            solutionSanLine = fullSan,
            postSolveExplanation = postReview.third,
            sessionStepStatuses = if (state.mode is TrainingMode.SmartSession) smartSessionStepStatuses.toList() else _uiState.value.sessionStepStatuses,
            feedbackMessage = finalMessage,
            nextReviewNote = card?.takeUnless { isCurrentDailyAlreadySolved }?.let(SpacedRepetitionScheduler::formatNextIntervalNote)
        )
    }

    private fun buildSanLine(startFen: String, uciMoves: List<String>): String {
        val sim = Board().apply { loadFromFen(startFen) }
        val parts = mutableListOf<String>()
        for (uci in uciMoves) {
            val san = ChessMoveUtils.uciToSan(uci, sim.fen)
            parts.add(san)
            if (!ChessMoveUtils.applyUciMove(sim, uci)) break
        }
        return parts.joinToString(" → ")
    }

    private suspend fun loadNextExerciseInternal(
        userId: Long,
        excludeId: Long,
        mode: TrainingMode,
        allowRepeatExcluded: Boolean = true
    ) {
        resetStateForNewExercise()
        try {
            // Отложенное закрепление (interleaved practice): если подошёл срок мотива после 2+ других задач —
            // незаметно подмешиваем его без предварительной подсказки.
            val isSmart = mode is TrainingMode.SmartSession
            val activePhase = if (isSmart) {
                if (smartSessionStep <= 0) smartSessionStep = 1
                TrainingSessionPlanner.phaseForStep(smartSessionStep)
            } else {
                null
            }
            val dueInterleavedPattern = if (mode is TrainingMode.All || activePhase == SessionPhase.CORE_INTERLEAVED) {
                interleavedQueue.pollDuePattern()
            } else {
                null
            }
            val avoidRepeatedPattern = if (mode is TrainingMode.SkillTransfer) {
                null
            } else {
                interleavedQueue.lastServedPattern
            }
            val sessionExclusions = if (isSmart) smartSessionSeenIds.toSet() else emptySet()

            val result = container.getTrainingExerciseUseCase.execute(
                GetTrainingExerciseUseCase.Input(
                    userId = userId,
                    excludeExerciseId = excludeId,
                    excludeExerciseIds = sessionExclusions,
                    preferredPattern = dueInterleavedPattern,
                    avoidPattern = avoidRepeatedPattern,
                    sessionPhase = activePhase,
                    mode = mode
                )
            )

            // Если кроме только что решённых задач других в этом режиме нет — мягкий откат
            // (для SkillTransfer откат запрещён: повторно показывать пройденные/отфильтрованные позиции нельзя)
            val selectedResult = if (allowRepeatExcluded && mode !is TrainingMode.SkillTransfer &&
                result is GetTrainingExerciseUseCase.Result.NoSuitableExercises &&
                (excludeId != -1L || sessionExclusions.isNotEmpty())
            ) {
                container.getTrainingExerciseUseCase.execute(
                    GetTrainingExerciseUseCase.Input(
                        userId = userId,
                        excludeExerciseId = excludeId,
                        excludeExerciseIds = emptySet(),
                        preferredPattern = null,
                        avoidPattern = null,
                        sessionPhase = activePhase,
                        mode = mode
                    )
                ).let { second ->
                    if (second is GetTrainingExerciseUseCase.Result.NoSuitableExercises && excludeId != -1L) {
                        container.getTrainingExerciseUseCase.execute(
                            GetTrainingExerciseUseCase.Input(
                                userId = userId,
                                excludeExerciseId = -1L,
                                mode = mode
                            )
                        )
                    } else {
                        second
                    }
                }
            } else {
                result
            }
            // A failed write can have an unknown outcome; never auto-reopen that
            // same exercise as the fallback when the player leaves it.
            val finalResult = if (!allowRepeatExcluded && excludeId > 0L &&
                selectedResult is GetTrainingExerciseUseCase.Result.Success && selectedResult.exercise.id == excludeId) {
                GetTrainingExerciseUseCase.Result.NoSuitableExercises
            } else {
                selectedResult
            }

            when (finalResult) {
                is GetTrainingExerciseUseCase.Result.Success -> {
                    completedRatedSittings = finalResult.completedRatedSittings
                    interleavedQueue.onExerciseServed(finalResult.exercise.tacticalPattern.name)
                    if (isSmart) {
                        finalResult.exercise.id?.let { smartSessionSeenIds.add(it) }
                        _uiState.value = _uiState.value.copy(
                            sessionStepNumber = smartSessionStep,
                            sessionTotalSteps = TrainingSessionPlanner.DEFAULT_SESSION_SIZE,
                            sessionPhase = activePhase,
                            sessionSummary = null
                        )
                    }
                    setupExercise(
                        exercise = finalResult.exercise,
                        mode = mode,
                        isAlreadySolvedDaily = finalResult.isAlreadySolvedDaily,
                        isReviewOfFailed = finalResult.isReviewOfFailed,
                        dueReviewCount = finalResult.dueReviewCount
                    )
                }
                is GetTrainingExerciseUseCase.Result.NoSuitableExercises -> {
                    currentExercise = null
                    val isMistakesMode = mode is TrainingMode.MyMistakes
                    val hasAnalyzedGames = if (isMistakesMode) {
                        runCatching {
                            container.gameRepository.findByUserId(userId).any { it.isAnalyzed() }
                        }.getOrDefault(false)
                    } else {
                        false
                    }
                    val missingPersonalSources = isMistakesMode && !hasAnalyzedGames
                    val emptyMessage = when {
                        !allowRepeatExcluded ->
                            "Других подходящих задач в этом режиме нет. Сохранение предыдущего результата не подтверждено; выберите другой режим."
                        mode is TrainingMode.SkillTransfer && excludeId > 0L ->
                            "Отлично! Вы проверили навык «${mode.displayName}» на всех доступных незнакомых позициях. Можно вернуться к разбору партии или открыть общий тактический банк."
                        mode is TrainingMode.SkillTransfer ->
                            "Для навыка «${mode.displayName}» пока нет новых незнакомых позиций. Вернитесь к разбору партии или откройте общий тактический банк."
                        mode is TrainingMode.FromGame && excludeId > 0L ->
                            "Отлично! Все ключевые ошибки этой партии отработаны. Можно вернуться к разбору партии или продолжить тренировку в общем режиме."
                        mode is TrainingMode.FromGame ->
                            "В этой партии не найдено подходящих тактических ошибок для тренажёра. Вернитесь к разбору партии или выберите общий режим!"
                        missingPersonalSources ->
                            "У вас пока нет разобранных партий. Загрузите PGN и запустите анализ — или выберите общий режим!"
                        isMistakesMode ->
                            "В ваших разобранных партиях пока не нашлось тактических ошибок для тренажёра. Попробуйте общий тактический банк!"
                        else ->
                            "В выбранном режиме сейчас нет новых задач. Переключите режим сверху или откройте общий банк."
                    }
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        isInputLocked = true,
                        hasActiveExercise = false,
                        hasNoUserMistakes = missingPersonalSources,
                        feedbackMessage = emptyMessage
                    )
                }
                is GetTrainingExerciseUseCase.Result.Error -> {
                    currentExercise = null
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        isInitializationError = true,
                        isInputLocked = true,
                        hasActiveExercise = false,
                        feedbackMessage = finalResult.message
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error loading exercise", e)
            currentExercise = null
            _uiState.value = _uiState.value.copy(
                isLoading = false,
                isInitializationError = true,
                isInputLocked = true,
                hasActiveExercise = false,
                feedbackMessage = "Сбой: ${e.message}"
            )
        }
    }

    private fun resetStateForNewExercise() {
        exerciseSessionEpoch++
        afterSaveNavigation = null
        analysisJob?.cancel()
        analysisHistory.clear()
        targetSequence.clear()
        pendingCheck = null
        recordedMoves.clear()
        currentMoveIndex = 0
        attemptMistakeCount = 0
        attemptFailed = false
        failedAttemptSaved = false
        maxHintUsed = HintUsage.NONE
        isCurrentDailyAlreadySolved = false
        val now = clock()
        startTime = now
        plyTurnStartedAt = now
        pauseStartedAt = null
        explanationReviewToken = null
        moveCheckClockHeld = false
        firstMoveThinkTimeMs = null
        currentPlyThinkTimeMs = null
        positionBeforePlayerMove = ""
        lastMoveBeforePlayerMove = null
        initialTriggerMoveUci = null
        currentCuratedExplanation = null
        lastMistakeCoachingNote = null
        smartSessionOutcomeRecorded = false
    }

    private suspend fun setupExercise(
        exercise: Exercise,
        mode: TrainingMode,
        isAlreadySolvedDaily: Boolean,
        isReviewOfFailed: Boolean,
        dueReviewCount: Int = 0
    ) {
        currentExercise = exercise
        isCurrentDailyAlreadySolved = isAlreadySolvedDaily

        val newBoard = Board()
        newBoard.loadFromFen(exercise.fenPosition)
        positionBeforePlayerMove = exercise.fenPosition

        val curatedId = ExerciseMetadata.extractCuratedId(exercise)
        val curatedTemplate = curatedId?.let { CuratedExerciseBank.findTemplateById(it) }
            ?: CuratedExerciseBank.findTemplateByFen(exercise.fenPosition)

        val normalizedStored = normalizeSequenceToUci(exercise.fenPosition, exercise.solutionMoves)
        val oddStored = TrainingRatingCalculator.trimPvToPlayerLastMove(normalizedStored, MAX_SOLUTION_PLIES)

        if (curatedTemplate != null && oddStored.isNotEmpty()) {
            // Для верифицированных задач используем их точную проверенную линию
            targetSequence.addAll(oddStored)
        } else if (oddStored.size < 3) {
            extendSolutionWithEngine(oddStored, newBoard)
        } else {
            targetSequence.addAll(oddStored)
        }

        val prevMoveUci = ExerciseMetadata.extractPrevMove(exercise)
            ?: curatedTemplate?.prevMoveUci
        val preFen = ExerciseMetadata.extractPreFen(exercise)
            ?: curatedTemplate?.preFen
        val canAnimateIntro = SolutionReviewHelper.validateTriggerTransition(
            preFen = preFen,
            prevMoveUci = prevMoveUci,
            targetFen = exercise.fenPosition
        )

        initialTriggerMoveUci = prevMoveUci
        currentCuratedExplanation = curatedTemplate?.explanation
        val initialPrevMove = prevMoveUci?.let { parseSquaresFromUci(it) }
        lastMoveBeforePlayerMove = initialPrevMove

        val effectiveDiff = exercise.getEffectiveDifficulty()
        val totalPlayerSteps = ((targetSequence.size + 1) / 2).coerceAtLeast(1)
        val isDefensive = ExerciseMetadata.isDefensiveGoal(exercise)

        val title = curatedTemplate?.title
            ?: ExerciseMetadata.extractTitle(exercise)
            ?: exercise.tacticalPattern.displayName
        // Без микро-спойлеров мотива и глубины расчёта ДО решения (как в живой партии)
        val neutralPrompt = SolutionReviewHelper.buildNeutralPrompt(
            playerSide = newBoard.sideToMove,
            hasOpponentTriggerMove = initialPrevMove != null,
            isDefensiveGoal = isDefensive
        )

        val initialBanner = when {
            isAlreadySolvedDaily -> "Повтор без изменения рейтинга"
            mode is TrainingMode.DeepCalculation -> "Досчитайте весь форсированный вариант до первого хода"
            mode is TrainingMode.SkillTransfer -> "Незнакомая позиция — проверьте навык без подсказки хода"
            else -> null
        }

        val baseReadyState = _uiState.value.copy(
            mode = mode,
            playerSide = newBoard.sideToMove,
            arrows = emptyList(),
            highlights = emptyList(),
            hintLevel = HintLevel.NONE,
            isSolved = false,
            isSolutionRevealed = false,
            isRevealingSolution = false,
            isAnimatingPunishment = false,
            isLoading = false,
            isSavingResult = false,
            attemptSaveFailed = false,
            hasActiveExercise = true,
            checkUnavailable = false,
            hasNoUserMistakes = false,
            lastRatingDelta = null,
            exerciseTitle = title,
            exerciseSubtitle = neutralPrompt,
            currentPattern = exercise.tacticalPattern.name,
            patternDisplayName = exercise.tacticalPattern.displayName,
            theme = exercise.theme,
            difficultyRating = effectiveDiff,
            difficultyLabel = TrainingLabels.difficultyLabel(effectiveDiff),
            exerciseElo = TrainingRatingCalculator.effectiveExerciseElo(exercise),
            sourceLabel = TrainingLabels.sourceLabel(exercise, isDailyMode = mode is TrainingMode.Daily),
            isDailyAlreadySolved = isAlreadySolvedDaily,
            moveRevealedInExercise = false,
            isReviewOfFailed = isReviewOfFailed,
            nextReviewNote = null,
            saveWarningMessage = null,
            dueReviewCount = dueReviewCount,
            currentStepNumber = 1,
            totalPlayerSteps = totalPlayerSteps,
            currentMistakeAnalysis = null,
            showBetterMoveHint = false,
            betterMoveShown = false,
            reviewSteps = emptyList(),
            reviewStepIndex = 0,
            solutionSanLine = null,
            postSolveExplanation = null,
            isFreeAnalysisMode = false,
            isAnalyzingPosition = false,
            analysisEvalText = null,
            analysisBestMoveSan = null,
            analysisBestMoveUci = null,
            canUndoAnalysisMove = false
        )

        // Входная анимация последнего хода соперника: тренирует живое включение тактического зрения
        if (canAnimateIntro && preFen != null && prevMoveUci != null) {
            val preBoard = runCatching { Board().apply { loadFromFen(preFen) } }.getOrNull()
            val triggerMove = preBoard?.let { ChessMoveUtils.parseUciMove(it, prevMoveUci) }
            if (preBoard != null && triggerMove != null) {
                val wasCapture = isCaptureMove(preBoard, triggerMove)
                _uiState.value = baseReadyState.copy(
                    board = preBoard,
                    lastMove = null,
                    isInputLocked = true,
                    isAnimatingIntro = true,
                    feedbackMessage = initialBanner ?: neutralPrompt
                )
                delay(INTRO_PRE_MOVE_DELAY_MS)

                val latest = _uiState.value
                val pausedNow = latest.isPaused || pauseStartedAt != null
                val introSound = when {
                    newBoard.isKingAttacked -> TrainingSoundEvent.CHECK
                    wasCapture -> TrainingSoundEvent.CAPTURE
                    else -> TrainingSoundEvent.MOVE
                }
                startTime = pauseStartedAt ?: clock()
                plyTurnStartedAt = startTime
                firstMoveThinkTimeMs = null
                currentPlyThinkTimeMs = null
                if (!pausedNow) {
                    soundCounter++
                }
                _uiState.value = latest.copy(
                    board = newBoard,
                    lastMove = initialPrevMove,
                    isPaused = pausedNow,
                    isInputLocked = pausedNow,
                    isAnimatingIntro = false,
                    feedbackMessage = if (pausedNow) "Пауза — позиция и подсказки сохранены" else initialBanner,
                    soundEvent = if (pausedNow) latest.soundEvent else introSound,
                    soundEventId = soundCounter
                )
            } else {
                val pausedNow = _uiState.value.isPaused || pauseStartedAt != null
                startTime = pauseStartedAt ?: clock()
                plyTurnStartedAt = startTime
                firstMoveThinkTimeMs = null
                currentPlyThinkTimeMs = null
                _uiState.value = baseReadyState.copy(
                    board = newBoard,
                    lastMove = initialPrevMove,
                    isPaused = pausedNow,
                    isInputLocked = pausedNow,
                    isAnimatingIntro = false,
                    feedbackMessage = if (pausedNow) "Пауза — позиция и подсказки сохранены" else initialBanner
                )
            }
        } else {
            val pausedNow = _uiState.value.isPaused || pauseStartedAt != null
            startTime = pauseStartedAt ?: clock()
            plyTurnStartedAt = startTime
            firstMoveThinkTimeMs = null
            currentPlyThinkTimeMs = null
            _uiState.value = baseReadyState.copy(
                board = newBoard,
                lastMove = initialPrevMove,
                isPaused = pausedNow,
                isInputLocked = pausedNow,
                isAnimatingIntro = false,
                feedbackMessage = if (pausedNow) "Пауза — позиция и подсказки сохранены" else initialBanner
            )
        }

        exercise.id?.let { id ->
            runCatching { container.exerciseRepository.incrementTimesShown(id) }
        }
    }

    private fun pluralizeMoves(n: Int): String = when {
        n % 10 == 1 && n % 100 != 11 -> "ход"
        n % 10 in 2..4 && n % 100 !in 12..14 -> "хода"
        else -> "ходов"
    }

    private fun normalizeSequenceToUci(startFen: String, rawMoves: List<String>): List<String> {
        if (rawMoves.isEmpty()) return emptyList()
        val sim = Board().apply { loadFromFen(startFen) }
        val result = mutableListOf<String>()
        for (raw in rawMoves) {
            val uci = ChessMoveUtils.sanOrUciToUci(raw, sim.fen) ?: break
            if (!ChessMoveUtils.applyUciMove(sim, uci)) break
            result.add(uci)
        }
        return result
    }

    /**
     * Дополняет короткое (1-ходовое) решение через движок, проверяя легальность каждого полухода
     * и обрезая линию до нечётной длины, чтобы последний ход всегда делал игрок.
     */
    private suspend fun extendSolutionWithEngine(fallbackUci: List<String>, board: Board) {
        withContext(Dispatchers.IO) {
            try {
                val engine = verificationEngine
                if (engine.init()) {
                    val line = engine.getBestMoveWithLine(board.fen, PUZZLE_GEN_DEPTH)
                        ?.takeIf { it.isUnboundedAtDepth(PUZZLE_GEN_DEPTH) }
                    val validatedPv = normalizeSequenceToUci(
                        board.fen,
                        line?.principalVariation?.take(MAX_SOLUTION_PLIES).orEmpty()
                    )
                    // Обрезаем линию строго в точке успокоения позиции (после разменов/шахов),
                    // не навязывая игроку угадывание лишних «тихих» ходов
                    val oddPv = PuzzleQualityEvaluator.trimPvAtQuiescence(
                        startFen = board.fen,
                        rawUciMoves = validatedPv,
                        maxPlies = MAX_SOLUTION_PLIES
                    )

                    when {
                        oddPv.isNotEmpty() -> targetSequence.addAll(oddPv)
                        !line?.bestMove.isNullOrBlank() -> {
                            val single = ChessMoveUtils.sanOrUciToUci(line!!.bestMove, board.fen)
                            if (single != null) targetSequence.add(single) else targetSequence.addAll(fallbackUci)
                        }
                        fallbackUci.isNotEmpty() -> targetSequence.addAll(fallbackUci)
                    }
                } else {
                    targetSequence.addAll(fallbackUci)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error extending solution", e)
                targetSequence.addAll(fallbackUci)
            }
        }
    }

    // ================================================================
    // ОБРАБОТКА ХОДА ИГРОКА
    // ================================================================

    fun onMoveMade(move: Move) {
        val state = _uiState.value
        if (state.isLoading || state.isAnimatingIntro || state.isAnimatingPunishment ||
            state.isRevealingSolution || !state.hasActiveExercise
        ) {
            return
        }

        // В режиме пост-разбора со Stockfish игрок может свободно двигать фигуры за обе стороны
        if (state.isFreeAnalysisMode && (state.isSolved || state.isSolutionRevealed)) {
            handleFreeAnalysisMove(move)
            return
        }

        if (moveCheckClockHeld || explanationReviewToken != null || state.isInputLocked || state.isSolved || state.isSolutionRevealed) {
            return
        }
        if (state.board.sideToMove != state.playerSide) return

        if (!ChessMoveUtils.isStrictlyLegal(state.board, move)) {
            triggerShakeEffect()
            emitSound(TrainingSoundEvent.ERROR)
            _uiState.value = _uiState.value.copy(feedbackMessage = "Невозможный ход")
            viewModelScope.launch {
                delay(1000)
                if (_uiState.value.feedbackMessage == "Невозможный ход") {
                    _uiState.value = _uiState.value.copy(feedbackMessage = null)
                }
            }
            return
        }

        val now = clock()
        val previousThinkMs = firstMoveThinkTimeMs
        val previousPlyTurnStartedAt = plyTurnStartedAt
        val previousPlyThinkMs = currentPlyThinkTimeMs
        if (firstMoveThinkTimeMs == null && currentMoveIndex == 0 && attemptMistakeCount == 0) {
            firstMoveThinkTimeMs = (now - startTime).coerceAtLeast(0L)
        }
        currentPlyThinkTimeMs = (now - plyTurnStartedAt).coerceAtLeast(0L)
        moveCheckClockHeld = true
        if (pauseStartedAt == null) pauseStartedAt = now

        positionBeforePlayerMove = state.board.fen
        lastMoveBeforePlayerMove = state.lastMove

        val newBoard = Board()
        newBoard.loadFromFen(positionBeforePlayerMove)
        val wasCapture = isCaptureMove(newBoard, move)
        newBoard.doMove(move)
        val movePair = move.from to move.to

        soundCounter++
        val moveSound = when {
            newBoard.isKingAttacked -> TrainingSoundEvent.CHECK
            wasCapture -> TrainingSoundEvent.CAPTURE
            else -> TrainingSoundEvent.MOVE
        }

        _uiState.value = state.copy(
            board = newBoard,
            lastMove = movePair,
            isInputLocked = true,
            arrows = emptyList(),
            highlights = emptyList(),
            hintLevel = HintLevel.NONE,
            lastRatingDelta = null,
            feedbackMessage = null,
            currentMistakeAnalysis = null,
            showBetterMoveHint = false,
            betterMoveShown = false,
            soundEvent = moveSound,
            soundEventId = soundCounter
        )

        currentJob?.cancel()
        currentJob = viewModelScope.launch {
            processUserMove(
                PendingMoveCheck(
                    before = state,
                    move = move,
                    previousThinkMs = previousThinkMs,
                    previousPlyTurnStartedAt = previousPlyTurnStartedAt,
                    previousPlyThinkMs = previousPlyThinkMs
                )
            )
        }
    }

    private fun isCaptureMove(board: Board, move: Move): Boolean {
        if (board.getPiece(move.to) != Piece.NONE) return true
        val moving = board.getPiece(move.from)
        return moving.pieceType == com.github.bhlangonijr.chesslib.PieceType.PAWN &&
            move.from.file != move.to.file
    }

    private fun emitSound(event: TrainingSoundEvent) {
        soundCounter++
        _uiState.value = _uiState.value.copy(
            soundEvent = event,
            soundEventId = soundCounter
        )
    }

    private fun emitBoardWithSound(
        newBoard: Board,
        movePair: Pair<Square, Square>?,
        wasCapture: Boolean,
        unlockInput: Boolean = false
    ) {
        val latest = _uiState.value
        val stillPaused = latest.isPaused
        val sound = when {
            newBoard.isKingAttacked -> TrainingSoundEvent.CHECK
            wasCapture -> TrainingSoundEvent.CAPTURE
            else -> TrainingSoundEvent.MOVE
        }
        if (!stillPaused) {
            soundCounter++
        }
        _uiState.value = latest.copy(
            board = newBoard,
            lastMove = movePair,
            arrows = emptyList(),
            isInputLocked = !unlockInput || stillPaused,
            soundEvent = if (stillPaused) latest.soundEvent else sound,
            soundEventId = soundCounter
        )
    }

    private fun triggerShakeEffect() {
        _uiState.value = _uiState.value.copy(isErrorShake = true)
        viewModelScope.launch {
            delay(300)
            _uiState.value = _uiState.value.copy(isErrorShake = false)
        }
    }

    fun retryMoveCheck() {
        val check = pendingCheck ?: return
        if (!_uiState.value.checkUnavailable || _uiState.value.isLoading || _uiState.value.isPaused) return
        _uiState.value = _uiState.value.copy(checkUnavailable = false)
        currentJob?.cancel()
        currentJob = viewModelScope.launch { processUserMove(check) }
    }

    fun returnFromMoveCheck() {
        val check = pendingCheck ?: return
        if (!_uiState.value.checkUnavailable || _uiState.value.isLoading || _uiState.value.isPaused) return
        pendingCheck = null
        plyTurnStartedAt = check.previousPlyTurnStartedAt
        finishMoveCheckClock()
        firstMoveThinkTimeMs = check.previousThinkMs
        currentPlyThinkTimeMs = check.previousPlyThinkMs
        // Restore the pre-move board and its hint without replaying an old sound.
        _uiState.value = check.before.copy(soundEvent = null, soundEventId = soundCounter)
    }

    private suspend fun processUserMove(check: PendingMoveCheck) {
        val fenBefore = check.before.board.fen
        val move = check.move
        val userUci = ChessMoveUtils.moveToUci(move)
        val moveIndexBeforeCheck = currentMoveIndex

        val expected = targetSequence.getOrNull(currentMoveIndex)?.lowercase()
        val isExactExpected = expected != null && userUci == expected

        if (!isExactExpected) {
            _uiState.value = _uiState.value.copy(
                isInputLocked = true,
                feedbackMessage = if (_uiState.value.isPaused) "Пауза — позиция и подсказки сохранены"
                    else "Проверяем вариант..."
            )

            val defensive = currentExercise?.let { ExerciseMetadata.isDefensiveGoal(it) } == true
            val quality = try {
                withContext(Dispatchers.IO) { verifyTrainingMove(verificationEngine, fenBefore, move, defensive) }
            } catch (e: CancellationException) {
                // Leaving the exercise cancels this job. Cancelling only the engine's
                // initialization, however, must not leave the current board locked.
                currentCoroutineContext().ensureActive()
                TrainingMoveQuality.UNAVAILABLE
            }
            // Do not apply a late verdict after the user left or reloaded this exercise.
            currentCoroutineContext().ensureActive()
            if (quality == TrainingMoveQuality.UNAVAILABLE) {
                pendingCheck = check
                _uiState.value = _uiState.value.copy(
                    checkUnavailable = true,
                    feedbackMessage = if (_uiState.value.isPaused) "Пауза — позиция и подсказки сохранены"
                        else "Не удалось оценить ход. Ошибка не засчитана."
                )
                return
            }
            pendingCheck = null
            recordedMoves.add(userUci)
            if (quality == TrainingMoveQuality.BEST || quality == TrainingMoveQuality.EXCELLENT) {
                val remainingPlies = (targetSequence.size - currentMoveIndex - 1).coerceAtLeast(0)
                // Если в задаче предполагалось продолжение и мата ещё нет — пробуем продолжить комбинацию с движком
                if (remainingPlies >= 2 && !_uiState.value.board.isMated) {
                    val continuation = fetchEvenContinuationForOpponent(
                        fenAfterUserMove = _uiState.value.board.fen,
                        maxPlies = remainingPlies.coerceAtMost(4)
                    )
                    if (continuation.size >= 2) {
                        val previousSequence = targetSequence.toList()
                        // Перестраиваем остаток последовательности под сильный альтернативный ход игрока
                        val prefix = targetSequence.take(currentMoveIndex) + userUci
                        targetSequence.clear()
                        targetSequence.addAll(prefix + continuation)
                        currentMoveIndex = prefix.size
                        val totalSteps = ((targetSequence.size + 1) / 2).coerceAtLeast(1)

                        delay(HUMAN_REACTION_DELAY_MS)
                        val oppUci = targetSequence.getOrNull(currentMoveIndex)
                        val applied = oppUci != null && makeOpponentMove(oppUci)
                        if (!applied) {
                            if (_uiState.value.board.isMated) {
                                finishMoveCheckClock()
                                handleSuccess("Мат! Задача решена!")
                            } else {
                                rollbackCorruptedOpponentStep(check, moveIndexBeforeCheck, previousSequence)
                            }
                            return
                        }
                        currentMoveIndex++
                        finishMoveCheckClock()

                        if (currentMoveIndex >= targetSequence.size || _uiState.value.board.isMated) {
                            handleSuccess("Отличный альтернативный ход!")
                        } else {
                            val nextStep = (currentMoveIndex / 2) + 1
                            val latest = _uiState.value
                            _uiState.value = latest.copy(
                                currentStepNumber = nextStep,
                                totalPlayerSteps = totalSteps,
                                feedbackMessage = if (latest.isPaused) latest.feedbackMessage else "Сильный ход! Найдите продолжение."
                            )
                        }
                        return
                    }
                }

                finishMoveCheckClock()
                handleSuccess("Отличный альтернативный ход!")
                return
            } else {
                // Keep the same clock hold through the automatic explanation and
                // animation: the player cannot make a retry during either step.
                handleMistakeComprehensive(fenBefore, move)
                currentCoroutineContext().ensureActive()
                finishMoveCheckClock()
                return
            }
        }

        recordedMoves.add(userUci)
        currentMoveIndex++

        if (targetSequence.isNotEmpty() && currentMoveIndex < targetSequence.size && !_uiState.value.board.isMated) {
            delay(HUMAN_REACTION_DELAY_MS)

            val opponentMoveUci = targetSequence.getOrNull(currentMoveIndex)
            val applied = opponentMoveUci != null && makeOpponentMove(opponentMoveUci)
            if (!applied) {
                if (_uiState.value.board.isMated) {
                    finishMoveCheckClock()
                    handleSuccess("Мат! Задача решена!")
                } else {
                    rollbackCorruptedOpponentStep(check, moveIndexBeforeCheck, previousSequence = null)
                }
                return
            }
            currentMoveIndex++
            finishMoveCheckClock()

            if (currentMoveIndex >= targetSequence.size || _uiState.value.board.isMated) {
                handleSuccess("Комбинация завершена!")
            } else {
                val nextStep = (currentMoveIndex / 2) + 1
                val latest = _uiState.value
                _uiState.value = latest.copy(
                    currentStepNumber = nextStep,
                    feedbackMessage = if (latest.isPaused) latest.feedbackMessage else "Верно. Найдите продолжение."
                )
            }
        } else {
            finishMoveCheckClock()
            val message = if (_uiState.value.board.isMated) {
                "Мат! Задача решена!"
            } else {
                "Задача решена!"
            }
            handleSuccess(message)
        }
    }

    private fun rollbackCorruptedOpponentStep(
        check: PendingMoveCheck,
        previousMoveIndex: Int,
        previousSequence: List<String>?
    ) {
        if (previousSequence != null) {
            targetSequence.clear()
            targetSequence.addAll(previousSequence)
        }
        if (recordedMoves.isNotEmpty()) {
            recordedMoves.removeAt(recordedMoves.lastIndex)
        }
        currentMoveIndex = previousMoveIndex
        pendingCheck = null
        plyTurnStartedAt = check.previousPlyTurnStartedAt
        finishMoveCheckClock()
        firstMoveThinkTimeMs = check.previousThinkMs
        currentPlyThinkTimeMs = check.previousPlyThinkMs
        positionBeforePlayerMove = check.before.board.fen
        lastMoveBeforePlayerMove = check.before.lastMove
        val latest = _uiState.value
        val pausedNow = latest.isPaused
        _uiState.value = check.before.copy(
            isPaused = pausedNow,
            isInputLocked = pausedNow,
            soundEvent = null,
            soundEventId = soundCounter,
            feedbackMessage = if (pausedNow) {
                "Пауза — позиция и подсказки сохранены"
            } else {
                "Не удалось применить ответ соперника — пропустите или перезапустите задачу."
            }
        )
    }

    internal fun overrideTargetSequenceForTest(moves: List<String>) {
        targetSequence.clear()
        targetSequence.addAll(moves)
    }

    /**
     * Запрашивает у движка чётное число полуходов после альтернативного хода игрока:
     * `[ответ_соперника, добивающий_ход_игрока, ...]`, чтобы финал остался за игроком.
     */
    private suspend fun fetchEvenContinuationForOpponent(
        fenAfterUserMove: String,
        maxPlies: Int
    ): List<String> = withContext(Dispatchers.IO) {
        if (maxPlies < 2) return@withContext emptyList()
        try {
            val engine = verificationEngine
            if (!engine.init()) return@withContext emptyList()
            val line = engine.getBestMoveWithLine(fenAfterUserMove, VERIFICATION_DEPTH)
                ?.takeIf { it.isUnboundedAtDepth(VERIFICATION_DEPTH) }
                ?: return@withContext emptyList()
            val validated = normalizeSequenceToUci(fenAfterUserMove, line.principalVariation.take(maxPlies))
            if (validated.size < 2) return@withContext emptyList()
            if (validated.size % 2 == 0) validated else validated.dropLast(1)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun makeOpponentMove(uci: String): Boolean {
        val board = Board()
        board.loadFromFen(_uiState.value.board.fen)
        val parsed = ChessMoveUtils.parseUciMove(board, uci) ?: return false
        val wasCapture = isCaptureMove(board, parsed)
        val ok = board.doMove(parsed)
        if (!ok) return false

        recordedMoves.add(ChessMoveUtils.moveToUci(parsed))
        positionBeforePlayerMove = board.fen
        val pair = parsed.from to parsed.to
        lastMoveBeforePlayerMove = pair

        emitBoardWithSound(
            newBoard = board,
            movePair = pair,
            wasCapture = wasCapture,
            unlockInput = true
        )
        plyTurnStartedAt = pauseStartedAt ?: clock()
        currentPlyThinkTimeMs = null
        return true
    }

    // ================================================================
    // АНАЛИЗ ОШИБКИ
    // ================================================================

    private suspend fun handleMistakeComprehensive(fenBefore: String, userMove: Move) {
        val isFirstMistakeOnExercise = !attemptFailed
        val exercise = currentExercise
        val user = currentUser

        // Детектор импульсивного хода («игры руками» без расчёта ответа соперника на любом ходу)
        val isFirstMoveOfPuzzle = currentMoveIndex == 0
        val plyThinkMs = currentPlyThinkTimeMs ?: if (isFirstMoveOfPuzzle) firstMoveThinkTimeMs else null
        val activeMode = _uiState.value.mode
        val wasImpulsiveMistake = isFirstMistakeOnExercise &&
            TrainingRatingCalculator.isImpulsiveMistake(
                firstMoveThinkMs = firstMoveThinkTimeMs,
                exercise = exercise,
                isFirstMoveOfPuzzle = isFirstMoveOfPuzzle,
                mode = activeMode,
                currentPlyThinkMs = plyThinkMs
            )

        attemptMistakeCount++
        attemptFailed = true

        // Тренерская диагностика дисциплины расчёта
        lastMistakeCoachingNote = when {
            wasImpulsiveMistake && plyThinkMs != null -> {
                val secs = String.format(java.util.Locale.US, "%.1f", plyThinkMs / 1000.0)
                "Поспешный ход ($secs с)! Сначала проверьте шахи, взятия и лучший ответ соперника."
            }
            attemptMistakeCount >= 2 -> {
                "Не перебирайте ходы наугад — посчитайте ответ соперника или возьмите подсказку фигуры."
            }
            else -> null
        }

        val stats = _uiState.value.sessionStats
        var shouldSaveFirstFailedAttempt = false
        var appliedDelta: Int? = null

        if (!isCurrentDailyAlreadySolved && exercise != null && user != null) {
            if (isFirstMistakeOnExercise && !failedAttemptSaved) {
                shouldSaveFirstFailedAttempt = true
                appliedDelta = TrainingRatingCalculator.calculateFailureDelta(
                    playerElo = user.rating,
                    exercise = exercise,
                    completedRatedSittings = completedRatedSittings
                )
            } else {
                // Мягкий дисциплинирующий штраф за повторный слепой перебор ходов в той же задаче
                val guessPenalty = TrainingRatingCalculator.calculateRepeatedGuessPenalty(attemptMistakeCount)
                if (guessPenalty != 0) {
                    appliedDelta = guessPenalty
                }
            }
        }

        if (activeMode is TrainingMode.SmartSession) {
            if (!shouldSaveFirstFailedAttempt) smartSessionNetElo += (appliedDelta ?: 0)
            if (wasImpulsiveMistake) {
                smartSessionImpulsiveCount++
            }
            setCurrentSmartSessionStepStatus(SmartSessionStepStatus.FAILED)
        }

        val updatedNet = stats.netRatingDelta + if (shouldSaveFirstFailedAttempt) 0 else (appliedDelta ?: 0)
        val updatedImpulsive = if (wasImpulsiveMistake) stats.impulsiveMistakes + 1 else stats.impulsiveMistakes
        soundCounter++
        _uiState.value = _uiState.value.copy(
            isInputLocked = true,
            isAnimatingPunishment = true,
            isSavingResult = shouldSaveFirstFailedAttempt,
            lastRatingDelta = if (shouldSaveFirstFailedAttempt) null else appliedDelta,
            sessionStepStatuses = if (activeMode is TrainingMode.SmartSession) smartSessionStepStatuses.toList() else _uiState.value.sessionStepStatuses,
            sessionStats = stats.copy(
                failed = stats.failed + 1,
                impulsiveMistakes = updatedImpulsive,
                currentStreak = 0,
                netRatingDelta = updatedNet
            ),
            feedbackMessage = if (shouldSaveFirstFailedAttempt) "Сохраняем результат…" else "Проверяем ответ соперника…",
            soundEvent = TrainingSoundEvent.ERROR,
            soundEventId = soundCounter
        )

        if (shouldSaveFirstFailedAttempt) {
            val targetEpoch = exerciseSessionEpoch
            val targetExerciseId = exercise?.id
            val snapshot = captureAttemptSnapshot()
            val result = try {
                val frozen = checkNotNull(snapshot) { "Missing failed-attempt snapshot" }
                val attempt = buildAttempt(frozen, solved = false, wasImpulsive = wasImpulsiveMistake)
                completedAttemptWriter(attempt, checkNotNull(appliedDelta), false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error saving first failed attempt", e)
                if (exerciseSessionEpoch == targetEpoch && currentExercise?.id == targetExerciseId) {
                    afterSaveNavigation = null
                    _uiState.value = _uiState.value.copy(
                        isSavingResult = false,
                        attemptSaveFailed = true,
                        isPaused = false,
                        isAnimatingPunishment = false,
                        isInputLocked = true,
                        lastRatingDelta = null,
                        currentMistakeAnalysis = null,
                        showBetterMoveHint = false,
                        arrows = emptyList(),
                        feedbackMessage = "Ход признан ошибочным, но сохранение результата не подтверждено.",
                        saveWarningMessage = "Не удалось подтвердить сохранение попытки и рейтинга. Перейдите к другой задаче."
                    )
                }
                return
            }
            currentCoroutineContext().ensureActive()
            if (exerciseSessionEpoch != targetEpoch || currentExercise?.id != targetExerciseId) return
            failedAttemptSaved = true
            completedRatedSittings++
            if (activeMode is TrainingMode.SmartSession) smartSessionNetElo += result.appliedRatingDelta
            if (currentUser?.id == snapshot?.userId) {
                currentUser = result.user
                if (appliedDelta != 0) {
                    try {
                        onUserUpdatedCallback?.invoke(result.user)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Training profile callback failed after commit", e)
                    }
                }
            }
            if (exerciseSessionEpoch != targetEpoch || currentExercise?.id != targetExerciseId) return
            val current = _uiState.value
            _uiState.value = current.copy(
                isSavingResult = false,
                lastRatingDelta = result.appliedRatingDelta,
                sessionStats = current.sessionStats.copy(
                    netRatingDelta = current.sessionStats.netRatingDelta + result.appliedRatingDelta
                ),
                feedbackMessage = if (current.isPaused) current.feedbackMessage else "Проверяем ответ соперника…"
            )
            val navigation = afterSaveNavigation
            afterSaveNavigation = null
            if (navigation != null) {
                navigation()
                currentCoroutineContext().ensureActive()
                if (exerciseSessionEpoch != targetEpoch) return
            }
        } else if (appliedDelta != null) {
            try {
                updateRating(appliedDelta)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error saving repeated-guess rating", e)
                _uiState.value = _uiState.value.copy(
                    saveWarningMessage = "Не удалось сохранить результат в локальную базу — проверьте свободную память."
                )
            }
        }

        // Отложенное чередование мотива (даже если движок недоступен — по мотиву самой задачи)
        if (isFirstMistakeOnExercise) {
            scheduleInterleavedReinforcement(null)
        }

        try {
            val engine = verificationEngine
            if (!engine.init()) {
                fallbackMistakeHandling(fenBefore)
                return
            }

            val boardAfterPlayer = Board()
            boardAfterPlayer.loadFromFen(fenBefore)
            if (!boardAfterPlayer.doMove(userMove)) {
                fallbackMistakeHandling(fenBefore)
                return
            }

            val punishmentLineObj = withContext(Dispatchers.IO) {
                engine.getBestMoveWithLine(boardAfterPlayer.fen, VERIFICATION_DEPTH)
            }

            val bestMoveLineObj = withContext(Dispatchers.IO) {
                engine.getBestMoveWithLine(fenBefore, VERIFICATION_DEPTH)
            }

            if (
                punishmentLineObj?.isUnboundedAtDepth(VERIFICATION_DEPTH) != true ||
                bestMoveLineObj?.isUnboundedAtDepth(VERIFICATION_DEPTH) != true
            ) {
                fallbackMistakeHandling(fenBefore)
                return
            }

            val boardBefore = Board()
            boardBefore.loadFromFen(fenBefore)

            val analysis = try {
                semanticAnalyzer.analyzeComprehensive(
                    boardBefore = boardBefore,
                    playerMove = userMove,
                    bestMoveLine = bestMoveLineObj,
                    punishmentLine = punishmentLineObj,
                    requiredDepth = VERIFICATION_DEPTH
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Semantic analysis error", e)
                null
            }
            if (analysis == null) {
                fallbackMistakeHandling(fenBefore)
                return
            }

            if (isFirstMistakeOnExercise) {
                scheduleInterleavedReinforcement(analysis)
            }
            displayMistakeAnalysis(boardAfterPlayer, analysis, punishmentLineObj.principalVariation)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error in handleMistakeComprehensive", e)
            fallbackMistakeHandling(fenBefore)
        }
    }

    private suspend fun displayMistakeAnalysis(
        boardAfterPlayer: Board,
        analysis: MistakeAnalysis,
        punishmentMoves: List<String>
    ) {
        val cleanExplanation = cleanEvaluationText(analysis.explanation)
        val coachingSuffix = lastMistakeCoachingNote?.let { "\n$it" } ?: ""

        _uiState.value = _uiState.value.copy(
            feedbackMessage = (if (punishmentMoves.isEmpty()) "Не лучший ход" else "Ответ соперника") + "\n" + cleanExplanation + coachingSuffix,
            currentMistakeAnalysis = analysis,
            showBetterMoveHint = analysis.shouldShowBetterMove()
        )

        if (punishmentMoves.isNotEmpty()) {
            animatePunishmentLine(boardAfterPlayer, punishmentMoves)
        }

        delay(PUNISHMENT_DISPLAY_MS)
        if (attemptMistakeCount >= MAX_WRONG_ATTEMPTS_PER_PUZZLE) {
            val shouldSaveFail = !failedAttemptSaved && !isCurrentDailyAlreadySolved
            if (shouldSaveFail) {
                failedAttemptSaved = true
            }
            revealRemainingSolutionSuspend(
                headerMessage = "Попытки исчерпаны ($MAX_WRONG_ATTEMPTS_PER_PUZZLE) — показываем решение",
                finalMessage = "Превышен лимит попыток ($MAX_WRONG_ATTEMPTS_PER_PUZZLE) — разберите решение и закрепите задачу позже",
                saveFailRecord = shouldSaveFail
            )
        } else {
            resetToPosition(positionBeforePlayerMove, keepAnalysis = true)
        }
    }

    private suspend fun animatePunishmentLine(startBoard: Board, moves: List<String>) {
        val currentBoard = Board().apply { loadFromFen(startBoard.fen) }

        for ((index, moveUci) in moves.withIndex()) {
            if (index >= 4) break

            val arrow = createArrowFromUci(moveUci, Color(0xAAF44336)) ?: break

            _uiState.value = _uiState.value.copy(
                punishmentAnimationStep = index + 1,
                arrows = listOf(arrow)
            )

            delay(ANIMATION_DELAY_MS)

            val parsed = ChessMoveUtils.parseUciMove(currentBoard, moveUci) ?: break
            if (!currentBoard.doMove(parsed)) break

            _uiState.value = _uiState.value.copy(
                board = Board().apply { loadFromFen(currentBoard.fen) },
                lastMove = parsed.from to parsed.to,
                arrows = emptyList()
            )

            delay(ANIMATION_DELAY_MS / 2)
        }
    }

    private suspend fun fallbackMistakeHandling(fenBefore: String) {
        // The move verdict was established separately; do not present a new,
        // unvalidated engine move as an explanation when the line is unavailable.
        _uiState.value = _uiState.value.copy(
            arrows = emptyList(),
            currentMistakeAnalysis = null,
            showBetterMoveHint = false,
            feedbackMessage = "Ход не принят. Объяснение сейчас недоступно."
        )

        delay(PUNISHMENT_DISPLAY_MS)
        if (attemptMistakeCount >= MAX_WRONG_ATTEMPTS_PER_PUZZLE) {
            val shouldSaveFail = !failedAttemptSaved && !isCurrentDailyAlreadySolved
            if (shouldSaveFail) {
                failedAttemptSaved = true
            }
            revealRemainingSolutionSuspend(
                headerMessage = "Попытки исчерпаны ($MAX_WRONG_ATTEMPTS_PER_PUZZLE) — показываем решение",
                finalMessage = "Превышен лимит попыток ($MAX_WRONG_ATTEMPTS_PER_PUZZLE) — разберите решение и закрепите задачу позже",
                saveFailRecord = shouldSaveFail
            )
        } else {
            resetToPosition(fenBefore, keepAnalysis = false, explanationUnavailable = true)
        }
    }

    private fun resetToPosition(fen: String, keepAnalysis: Boolean, explanationUnavailable: Boolean = false) {
        if (fen.isBlank()) return
        val board = Board()
        board.loadFromFen(fen)

        val prev = _uiState.value
        val stillPaused = prev.isPaused
        val keptExplanation = if (keepAnalysis) {
            prev.currentMistakeAnalysis?.explanation
                ?.let { cleanEvaluationText(it) }
                ?.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val coaching = lastMistakeCoachingNote
        val prompt = buildString {
            append("Попробуйте ещё раз")
            if (keptExplanation != null) {
                append('\n')
                append(keptExplanation)
            } else if (explanationUnavailable) {
                append("\nОбъяснение сейчас недоступно.")
            }
            if (coaching != null) {
                append('\n')
                append(coaching)
            }
        }

        _uiState.value = prev.copy(
            board = board,
            lastMove = lastMoveBeforePlayerMove,
            isInputLocked = stillPaused,
            isAnimatingPunishment = false,
            arrows = emptyList(),
            punishmentAnimationStep = 0,
            currentMistakeAnalysis = if (keepAnalysis) prev.currentMistakeAnalysis else null,
            showBetterMoveHint = if (keepAnalysis) prev.showBetterMoveHint else false,
            feedbackMessage = if (stillPaused) "Пауза — позиция и подсказки сохранены" else prompt
        )
        plyTurnStartedAt = pauseStartedAt ?: clock()
        currentPlyThinkTimeMs = null
    }

    // ================================================================
    // ВСПОМОГАТЕЛЬНЫЕ МЕТОДЫ
    // ================================================================

    /**
     * Планирует отложенный (interleaved) возврат к ошибочному тактическому мотиву
     * через 2 и 5 задач на другие темы — без механических «блоков подряд» и без спойлера.
     */
    private fun scheduleInterleavedReinforcement(analysis: MistakeAnalysis?) {
        val mode = _uiState.value.mode
        if (mode !is TrainingMode.All && mode !is TrainingMode.SmartSession) return
        val pattern = analysis?.tacticalMotif?.let { TacticalPattern.fromMotif(it) }
            ?: currentExercise?.tacticalPattern
            ?: return
        interleavedQueue.scheduleAfterMistake(pattern.name)
    }

    private fun cleanEvaluationText(text: String): String {
        val textWithoutBrackets = text.replace(Regex("\\s*\\([+-]?\\d+\\.?\\d*\\)"), "")
        return textWithoutBrackets.replace(Regex("[+-]?\\d+\\.\\d+"), "").trim()
    }

    private fun parseSquaresFromUci(uci: String): Pair<Square, Square>? {
        val normalized = uci.trim()
        if (normalized.length < 4) return null
        return try {
            val from = Square.fromValue(normalized.substring(0, 2).uppercase())
            val to = Square.fromValue(normalized.substring(2, 4).uppercase())
            if (from == Square.NONE || to == Square.NONE) null else from to to
        } catch (e: Exception) {
            null
        }
    }

    private fun createArrowFromUci(uci: String, color: Color): BoardArrow? {
        val (from, to) = parseSquaresFromUci(uci) ?: return null
        return BoardArrow(from, to, color)
    }

    private suspend fun updateRating(change: Int) {
        if (change == 0) return
        val user = currentUser ?: return
        if (user.id == null) return
        val newRating = (user.rating + change).coerceIn(
            TrainingRatingCalculator.MIN_RATING,
            TrainingRatingCalculator.MAX_RATING
        )
        val updated = user.withNewRating(newRating)
        currentUser = updated
        container.userRepository.update(updated)
        onUserUpdatedCallback?.invoke(updated)
    }

    private fun captureAttemptSnapshot(timeSpentSeconds: Int? = null): AttemptSnapshot? {
        val userId = currentUser?.id ?: return null
        val exerciseId = currentExercise?.id ?: return null
        val elapsed = timeSpentSeconds ?: effectiveElapsedSeconds()
        return AttemptSnapshot(
            userId = userId,
            exerciseId = exerciseId,
            rawUciMoves = recordedMoves.toList(),
            hintUsage = maxHintUsed,
            retryCount = attemptMistakeCount.coerceAtLeast(0),
            firstMoveThinkMs = firstMoveThinkTimeMs,
            timeSpentSeconds = elapsed
        )
    }

    private suspend fun saveAttempt(
        solved: Boolean,
        solutionRevealed: Boolean = false,
        wasImpulsive: Boolean = false,
        snapshot: AttemptSnapshot? = captureAttemptSnapshot()
    ) {
        val data = snapshot ?: return
        attemptWriter(buildAttempt(data, solved, solutionRevealed, wasImpulsive))
    }

    private fun buildAttempt(
        data: AttemptSnapshot,
        solved: Boolean,
        solutionRevealed: Boolean = false,
        wasImpulsive: Boolean = false
    ): ExerciseAttempt {
        val taggedMoves = AttemptMetadata.buildTaggedMoves(
            rawUciMoves = data.rawUciMoves,
            hintUsage = data.hintUsage,
            retryCount = data.retryCount,
            firstMoveThinkMs = data.firstMoveThinkMs,
            solutionRevealed = solutionRevealed,
            wasImpulsive = wasImpulsive
        )

        return ExerciseAttempt(
            id = null,
            userId = data.userId,
            exerciseId = data.exerciseId,
            solved = solved,
            timeSpentSeconds = data.timeSpentSeconds,
            movesMade = taggedMoves,
            attemptedAt = System.currentTimeMillis()
        )
    }

    /**
     * Пересчитывает состояние SM-2/Лейтнера для текущей задачи и счётчик подошедших повторов.
     */
    private suspend fun refreshCardAndDueCount(targetExercise: Exercise? = currentExercise): ReviewCardState? {
        val userId = currentUser?.id ?: return null
        val exerciseId = targetExercise?.id
        val sessionEpoch = exerciseSessionEpoch
        return try {
            val now = System.currentTimeMillis()
            val accessible = container.exerciseRepository.findAccessibleByUserId(userId)
            val byId = accessible.mapNotNull { ex -> ex.id?.let { it to ex } }.toMap()
            val attempts = container.exerciseRepository.getAttemptsByUserId(userId)
            val schedule = SpacedRepetitionScheduler.buildSchedule(attempts, byId)
            val dueCount = accessible.count { ex ->
                val id = ex.id ?: return@count false
                schedule[id]?.isDue(now) == true
            }
            val currentCard = exerciseId?.let { id ->
                schedule[id] ?: SpacedRepetitionScheduler.computeCardState(
                    id,
                    attempts.filter { it.exerciseId == id },
                    targetExercise
                )
            }
            if (exerciseSessionEpoch == sessionEpoch && currentUser?.id == userId) {
                _uiState.value = _uiState.value.copy(dueReviewCount = dueCount)
            }
            currentCard
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to refresh spaced-repetition state", e)
            null
        }
    }

    // ================================================================
    // ПОДСКАЗКИ И ЗАВЕРШЕНИЕ ЗАДАЧИ
    // ================================================================

    fun onShowBetterMoveClicked() {
        val state = _uiState.value
        if (state.isPaused) return
        val analysis = state.currentMistakeAnalysis ?: return
        val betterMove = analysis.betterMoveInfo ?: return
        if (state.betterMoveShown) return

        val arrow = createArrowFromUci(betterMove.moveUci, Color(0xAA4CAF50)) ?: return
        maxHintUsed = HintUsage.FULL_SOLUTION

        _uiState.value = state.copy(
            arrows = listOf(arrow),
            betterMoveShown = true,
            moveRevealedInExercise = true,
            feedbackMessage = "Лучше было: ${betterMove.explanation}"
        )
    }

    fun onHintClicked() {
        val state = _uiState.value
        if (state.isSolved || state.isSolutionRevealed || state.isRevealingSolution || state.isInputLocked ||
            state.isAnimatingPunishment || state.isLoading || !state.hasActiveExercise
        ) {
            return
        }

        val correctMoveUci = targetSequence.getOrNull(currentMoveIndex)
        if (correctMoveUci == null || correctMoveUci.length < 4) {
            _uiState.value = state.copy(feedbackMessage = "Подсказка недоступна")
            return
        }

        val fromSq = correctMoveUci.substring(0, 2)
        val nextLevel = when (state.hintLevel) {
            HintLevel.NONE -> HintLevel.PIECE_HIGHLIGHT
            HintLevel.PIECE_HIGHLIGHT, HintLevel.FULL_SOLUTION -> HintLevel.FULL_SOLUTION
        }

        when (nextLevel) {
            HintLevel.PIECE_HIGHLIGHT -> {
                if (maxHintUsed == HintUsage.NONE) {
                    maxHintUsed = HintUsage.PIECE_HIGHLIGHT
                }
                _uiState.value = state.copy(
                    hintLevel = nextLevel,
                    highlights = listOf(fromSq),
                    arrows = emptyList(),
                    feedbackMessage = "Найдите ход фигурой с $fromSq"
                )
            }
            HintLevel.FULL_SOLUTION -> {
                maxHintUsed = HintUsage.FULL_SOLUTION
                val arrow = createArrowFromUci(correctMoveUci, Color(0xAA4CAF50)) ?: return
                val san = ChessMoveUtils.uciToSan(correctMoveUci, state.board.fen)
                _uiState.value = state.copy(
                    hintLevel = nextLevel,
                    highlights = emptyList(),
                    arrows = listOf(arrow),
                    moveRevealedInExercise = true,
                    feedbackMessage = "Лучший ход: $san (без начисления рейтинга)"
                )
            }
            HintLevel.NONE -> {}
        }
    }

    private fun handleSuccess(msg: String) {
        val exercise = currentExercise
        val user = currentUser
        val usedFullHint = maxHintUsed == HintUsage.FULL_SOLUTION

        val ratingDelta = if (exercise != null && user != null && !isCurrentDailyAlreadySolved) {
            TrainingRatingCalculator.calculateSolveDelta(
                playerElo = user.rating,
                exercise = exercise,
                hadMistake = attemptFailed,
                maxHintUsed = maxHintUsed,
                solutionRevealed = false,
                completedRatedSittings = completedRatedSittings,
                mistakeCount = attemptMistakeCount
            )
        } else {
            0
        }

        val solveSeconds = effectiveElapsedSeconds().coerceIn(1, 600)
        val activeMode = _uiState.value.mode
        val isCleanFirstTry = !attemptFailed && maxHintUsed == HintUsage.NONE && !isCurrentDailyAlreadySolved
        val markAsSolvedInDb = !usedFullHint && !isCurrentDailyAlreadySolved
        val markFullHintForReview = usedFullHint && !isCurrentDailyAlreadySolved && !failedAttemptSaved
        val needsAttemptWrite = markAsSolvedInDb || markFullHintForReview

        // Фиксируем результат шага структурированной сессии (10 задач)
        if (activeMode is TrainingMode.SmartSession && !smartSessionOutcomeRecorded) {
            smartSessionOutcomeRecorded = true
            smartSessionTotalSeconds += solveSeconds
            if (!usedFullHint) {
                smartSessionSolvedCount++
            }
            if (isCleanFirstTry) {
                smartSessionCleanCount++
                setCurrentSmartSessionStepStatus(SmartSessionStepStatus.CLEAN)
            } else if (usedFullHint) {
                smartSessionFailedCount++
                exercise?.tacticalPattern?.displayName?.let { smartSessionMissedPatterns.add(it) }
                setCurrentSmartSessionStepStatus(SmartSessionStepStatus.FAILED)
            } else if (attemptFailed) {
                smartSessionFailedCount++
                exercise?.tacticalPattern?.displayName?.let { smartSessionMissedPatterns.add(it) }
                setCurrentSmartSessionStepStatus(SmartSessionStepStatus.SOLVED_WITH_ASSIST)
            } else {
                setCurrentSmartSessionStepStatus(SmartSessionStepStatus.SOLVED_WITH_ASSIST)
            }
        }

        // Чистое решение (без раскрытия полного ответа и без ошибок) увеличивает серию
        val stats = _uiState.value.sessionStats
        val countsForStreak = !attemptFailed && !usedFullHint && !isCurrentDailyAlreadySolved
        val newStreak = if (countsForStreak) stats.currentStreak + 1 else stats.currentStreak
        val newBestStreak = maxOf(stats.bestStreak, newStreak)
        val countFullHintAsFailInStats = usedFullHint && !failedAttemptSaved && !isCurrentDailyAlreadySolved

        val cognitiveNote = if (exercise != null) {
            TrainingSessionPlanner.formatCognitiveModeFeedback(
                mode = activeMode,
                exercise = exercise,
                solveTimeSeconds = solveSeconds,
                isCleanFirstTry = isCleanFirstTry
            )?.let { "\n$it" } ?: ""
        } else {
            ""
        }

        val postReview = buildPostSolveReviewState()
        val outcome = when {
            usedFullHint -> "Завершено с показом хода"
            maxHintUsed == HintUsage.PIECE_HIGHLIGHT -> "Решено с подсказкой фигуры"
            else -> msg
        }
        val combinedMessage = outcome + cognitiveNote

        soundCounter++
        _uiState.value = _uiState.value.copy(
            isSolved = true,
            isInputLocked = true,
            isSavingResult = needsAttemptWrite,
            isFreeAnalysisMode = false,
            // Rating is shown only after the transaction commits.
            lastRatingDelta = null,
            feedbackMessage = combinedMessage,
            reviewSteps = postReview.first,
            reviewStepIndex = (postReview.first.size - 1).coerceAtLeast(0),
            solutionSanLine = postReview.second.ifBlank { null },
            postSolveExplanation = postReview.third,
            sessionCleanCount = if (activeMode is TrainingMode.SmartSession) smartSessionCleanCount else _uiState.value.sessionCleanCount,
            sessionFailedCount = if (activeMode is TrainingMode.SmartSession) smartSessionFailedCount else _uiState.value.sessionFailedCount,
            sessionSkippedCount = if (activeMode is TrainingMode.SmartSession) smartSessionSkippedCount else _uiState.value.sessionSkippedCount,
            sessionStepStatuses = if (activeMode is TrainingMode.SmartSession) smartSessionStepStatuses.toList() else _uiState.value.sessionStepStatuses,
            sessionStats = stats.copy(
                solved = if (usedFullHint) stats.solved else stats.solved + 1,
                failed = if (countFullHintAsFailInStats) stats.failed + 1 else stats.failed,
                cleanFirstTrySolved = if (isCleanFirstTry) stats.cleanFirstTrySolved + 1 else stats.cleanFirstTrySolved,
                currentStreak = newStreak,
                bestStreak = newBestStreak,
                netRatingDelta = stats.netRatingDelta
            ),
            currentMistakeAnalysis = null,
            showBetterMoveHint = false,
            soundEvent = if (usedFullHint) TrainingSoundEvent.MOVE else TrainingSoundEvent.SOLVED,
            soundEventId = soundCounter
        )

        // Самостоятельное решение (без готовой стрелки) сохраняется как solved = true,
        // а подсказка готовым ходом — как нерешённая попытка (коробка 0, повтор через 10 мин).
        // Снимок попытки фиксируется синхронно до запуска корутины, чтобы быстрый переход
        // к следующей задаче (`loadNextExercise`) не очистил ходы и `currentExercise`.
        if (markFullHintForReview) {
            failedAttemptSaved = true
        }
        val attemptSnapshot = captureAttemptSnapshot(timeSpentSeconds = solveSeconds)
        val hadAttemptMistake = attemptFailed
        val wasCleanSolve = !hadAttemptMistake && maxHintUsed == HintUsage.NONE
        val wasDailyReplay = isCurrentDailyAlreadySolved
        val targetExerciseId = exercise?.id
        val targetSessionEpoch = exerciseSessionEpoch

        viewModelScope.launch {
            var committed = !needsAttemptWrite
            try {
                if (needsAttemptWrite) {
                    val snapshot = checkNotNull(attemptSnapshot) { "Missing completed-attempt snapshot" }
                    val attempt = buildAttempt(snapshot, solved = markAsSolvedInDb)
                    val result = completedAttemptWriter(attempt, ratingDelta, markAsSolvedInDb && wasCleanSolve)
                    committed = true
                    // Publish only a committed profile, and never replace a different signed-in user.
                    if (currentUser?.id == snapshot.userId) {
                        currentUser = result.user
                        if (ratingDelta != 0) {
                            try {
                                onUserUpdatedCallback?.invoke(result.user)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w(TAG, "Training profile callback failed after commit", e)
                            }
                        }
                    }
                    if (exerciseSessionEpoch == targetSessionEpoch && currentExercise?.id == targetExerciseId) {
                        if (!hadAttemptMistake || markFullHintForReview) completedRatedSittings++
                        if (activeMode is TrainingMode.SmartSession) smartSessionNetElo += result.appliedRatingDelta
                        val current = _uiState.value
                        _uiState.value = current.copy(
                            lastRatingDelta = result.appliedRatingDelta,
                            sessionStats = current.sessionStats.copy(
                                netRatingDelta = current.sessionStats.netRatingDelta + result.appliedRatingDelta
                            )
                        )
                    }
                }

                if (!wasDailyReplay && exerciseSessionEpoch == targetSessionEpoch) {
                    val updatedCard = refreshCardAndDueCount(targetExercise = exercise)
                    if (updatedCard != null && exerciseSessionEpoch == targetSessionEpoch &&
                        _uiState.value.isSolved && currentExercise?.id == targetExerciseId) {
                        _uiState.value = _uiState.value.copy(
                            nextReviewNote = SpacedRepetitionScheduler.formatNextIntervalNote(updatedCard)
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Error saving training success", e)
                if (exerciseSessionEpoch == targetSessionEpoch && currentExercise?.id == targetExerciseId) {
                    _uiState.value = _uiState.value.copy(
                        saveWarningMessage = if (committed) {
                            "Результат сохранён, но не удалось обновить сведения о повторении."
                        } else {
                            "Не удалось сохранить результат. Рейтинг за это завершение не изменён."
                        }
                    )
                }
            } finally {
                if (exerciseSessionEpoch == targetSessionEpoch && currentExercise?.id == targetExerciseId) {
                    _uiState.value = _uiState.value.copy(isSavingResult = false)
                    val navigation = afterSaveNavigation
                    afterSaveNavigation = null
                    if (committed && currentCoroutineContext().isActive) navigation?.invoke()
                }
            }
        }
    }

    // ================================================================
    // ПОСТ-РАЗБОР РЕШЕНИЯ И СВОБОДНЫЙ АНАЛИЗ СО STOCKFISH
    // ================================================================

    private fun buildPostSolveReviewState(): Triple<List<SolutionReviewStep>, String, String?> {
        val exercise = currentExercise ?: return Triple(emptyList(), "", null)
        val solution = targetSequence.toList().ifEmpty { exercise.solutionMoves }
        val steps = SolutionReviewHelper.buildReviewSteps(
            startFen = exercise.fenPosition,
            solutionUci = solution,
            initialPrevMoveUci = initialTriggerMoveUci
        )
        val sanLine = SolutionReviewHelper.formatNumberedSanLine(exercise.fenPosition, solution)
        val explanation = SolutionReviewHelper.buildPostSolveExplanation(
            startFen = exercise.fenPosition,
            solutionUci = solution,
            pattern = exercise.tacticalPattern,
            curatedExplanation = currentCuratedExplanation
        )
        return Triple(steps, sanLine, explanation)
    }

    fun onReviewFirst() = applyReviewStep(0)

    fun onReviewPrev() {
        val state = _uiState.value
        applyReviewStep((state.reviewStepIndex - 1).coerceAtLeast(0))
    }

    fun onReviewNext() {
        val state = _uiState.value
        val maxIdx = (state.reviewSteps.size - 1).coerceAtLeast(0)
        applyReviewStep((state.reviewStepIndex + 1).coerceAtMost(maxIdx))
    }

    fun onReviewLast() {
        val state = _uiState.value
        applyReviewStep((state.reviewSteps.size - 1).coerceAtLeast(0))
    }

    private fun applyReviewStep(targetIndex: Int) {
        val state = _uiState.value
        if ((!state.isSolved && !state.isSolutionRevealed) || state.reviewSteps.isEmpty()) return
        val clamped = targetIndex.coerceIn(0, state.reviewSteps.lastIndex)
        val step = state.reviewSteps[clamped]

        analysisJob?.cancel()
        analysisHistory.clear()

        val board = runCatching { Board().apply { loadFromFen(step.fen) } }.getOrNull() ?: return
        val lastPair = step.lastMoveUci?.let { parseSquaresFromUci(it) }
        val stepArrow = if (clamped > 0 && step.lastMoveUci != null) {
            val color = if (step.isPlayerMove) Color(0x994CAF50) else Color(0x882196F3)
            listOfNotNull(createArrowFromUci(step.lastMoveUci, color))
        } else {
            emptyList()
        }

        soundCounter++
        val sound = if (board.isKingAttacked) TrainingSoundEvent.CHECK else TrainingSoundEvent.MOVE
        _uiState.value = state.copy(
            board = board,
            lastMove = lastPair,
            arrows = stepArrow,
            highlights = emptyList(),
            reviewStepIndex = clamped,
            isFreeAnalysisMode = false,
            isInputLocked = true,
            isAnalyzingPosition = false,
            analysisEvalText = null,
            analysisBestMoveSan = null,
            analysisBestMoveUci = null,
            canUndoAnalysisMove = false,
            soundEvent = sound,
            soundEventId = soundCounter
        )
    }

    /**
     * Включает/выключает режим свободного анализа со Stockfish после завершения задачи,
     * чтобы игрок мог проверить любой побочный вариант («а что если соперник побил ладьёй?»).
     */
    fun onToggleFreeAnalysis() {
        val state = _uiState.value
        if (!state.isSolved && !state.isSolutionRevealed) return

        if (state.isFreeAnalysisMode) {
            // Возвращаемся к текущему шагу основного решения
            if (state.reviewSteps.isNotEmpty()) {
                applyReviewStep(state.reviewStepIndex)
            } else {
                analysisJob?.cancel()
                analysisHistory.clear()
                _uiState.value = state.copy(
                    isFreeAnalysisMode = false,
                    isInputLocked = true,
                    isAnalyzingPosition = false,
                    arrows = emptyList(),
                    analysisEvalText = null,
                    analysisBestMoveSan = null,
                    analysisBestMoveUci = null,
                    canUndoAnalysisMove = false
                )
            }
            return
        }

        analysisHistory.clear()
        val currentFen = state.board.fen
        analysisHistory.add(currentFen to state.lastMove)

        _uiState.value = state.copy(
            isFreeAnalysisMode = true,
            isInputLocked = false,
            arrows = emptyList(),
            highlights = emptyList(),
            canUndoAnalysisMove = false
        )
        requestFreeAnalysisEvaluation(currentFen)
    }

    private fun handleFreeAnalysisMove(move: Move) {
        val state = _uiState.value
        val board = Board().apply { loadFromFen(state.board.fen) }
        if (!ChessMoveUtils.isStrictlyLegal(board, move)) return

        val wasCapture = isCaptureMove(board, move)
        if (!board.doMove(move)) return
        val pair = move.from to move.to
        val newFen = board.fen
        analysisHistory.add(newFen to pair)

        soundCounter++
        val sound = when {
            board.isKingAttacked -> TrainingSoundEvent.CHECK
            wasCapture -> TrainingSoundEvent.CAPTURE
            else -> TrainingSoundEvent.MOVE
        }

        _uiState.value = state.copy(
            board = board,
            lastMove = pair,
            arrows = emptyList(),
            canUndoAnalysisMove = analysisHistory.size > 1,
            soundEvent = sound,
            soundEventId = soundCounter
        )
        requestFreeAnalysisEvaluation(newFen)
    }

    fun onUndoAnalysisMove() {
        val state = _uiState.value
        if (!state.isFreeAnalysisMode || analysisHistory.size <= 1) return

        analysisHistory.removeAt(analysisHistory.lastIndex)
        val (prevFen, prevLastMove) = analysisHistory.last()
        val restored = runCatching { Board().apply { loadFromFen(prevFen) } }.getOrNull() ?: return

        soundCounter++
        _uiState.value = state.copy(
            board = restored,
            lastMove = prevLastMove,
            arrows = emptyList(),
            canUndoAnalysisMove = analysisHistory.size > 1,
            soundEvent = TrainingSoundEvent.MOVE,
            soundEventId = soundCounter
        )
        requestFreeAnalysisEvaluation(prevFen)
    }

    fun onPlayEngineBestInAnalysis() {
        val state = _uiState.value
        if (!state.isFreeAnalysisMode || state.isAnalyzingPosition) return
        val bestUci = state.analysisBestMoveUci ?: return
        val parsed = ChessMoveUtils.parseUciMove(state.board, bestUci) ?: return
        handleFreeAnalysisMove(parsed)
    }

    private fun requestFreeAnalysisEvaluation(fen: String) {
        analysisJob?.cancel()
        val boardCheck = runCatching { Board().apply { loadFromFen(fen) } }.getOrNull() ?: return

        if (boardCheck.isMated) {
            val winnerLabel = if (boardCheck.sideToMove == Side.WHITE) "0–1 (мат)" else "1–0 (мат)"
            _uiState.value = _uiState.value.copy(
                isAnalyzingPosition = false,
                analysisEvalText = winnerLabel,
                analysisBestMoveSan = null,
                analysisBestMoveUci = null,
                arrows = emptyList()
            )
            return
        }
        if (boardCheck.isStaleMate || boardCheck.isDraw) {
            _uiState.value = _uiState.value.copy(
                isAnalyzingPosition = false,
                analysisEvalText = "½–½ (ничья)",
                analysisBestMoveSan = null,
                analysisBestMoveUci = null,
                arrows = emptyList()
            )
            return
        }

        _uiState.value = _uiState.value.copy(
            isAnalyzingPosition = true,
            analysisEvalText = "Анализ...",
            analysisBestMoveSan = null,
            analysisBestMoveUci = null
        )

        analysisJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val engine = verificationEngine
                    if (!engine.init()) return@withContext null
                    val depth = runCatching {
                        EngineAnalysisProfile.interactiveDepth(container.engineSettingsRepository.getSettings())
                    }.getOrDefault(FREE_ANALYSIS_DEPTH)
                    engine.getBestMoveWithLine(fen, depth)
                        ?.takeIf { it.isUnboundedAtDepth(depth) }
                }

                val latest = _uiState.value
                if (!latest.isFreeAnalysisMode || latest.board.fen != fen) return@launch

                if (result == null) {
                    _uiState.value = latest.copy(
                        isAnalyzingPosition = false,
                        analysisEvalText = "Полная оценка недоступна",
                        analysisBestMoveSan = null,
                        analysisBestMoveUci = null
                    )
                    return@launch
                }

                // Переводим оценку в стандартную шкалу со стороны белых (+ в пользу белых, − в пользу чёрных)
                val whiteSign = if (boardCheck.sideToMove == Side.WHITE) 1 else -1
                val evalLabel = formatEngineEvalLabel(
                    sideToMoveScore = result.score,
                    mateIn = result.mateIn,
                    whiteSign = whiteSign
                )
                val bestUci = result.bestMove.takeIf { ChessMoveUtils.isUciMove(it) }
                val bestSan = bestUci?.let { ChessMoveUtils.uciToSan(it, fen) }
                val bestArrow = bestUci?.let { listOfNotNull(createArrowFromUci(it, Color(0xAA4CAF50))) }
                    ?: emptyList()

                _uiState.value = latest.copy(
                    isAnalyzingPosition = false,
                    analysisEvalText = evalLabel,
                    analysisBestMoveSan = bestSan,
                    analysisBestMoveUci = bestUci,
                    arrows = bestArrow
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Free analysis failed", e)
                if (_uiState.value.isFreeAnalysisMode) {
                    _uiState.value = _uiState.value.copy(
                        isAnalyzingPosition = false,
                        analysisEvalText = "Ошибка анализа"
                    )
                }
            }
        }
    }

    private fun formatEngineEvalLabel(sideToMoveScore: Int, mateIn: Int?, whiteSign: Int): String {
        if (mateIn != null && mateIn != 0) {
            val whiteMate = mateIn * whiteSign
            val sign = if (whiteMate > 0) "+" else "-"
            return "${sign}М${kotlin.math.abs(whiteMate)}"
        }
        if (ChessEngine.isMateScore(sideToMoveScore)) {
            val whiteScore = sideToMoveScore * whiteSign
            return if (whiteScore > 0) "+Мат" else "-Мат"
        }
        val pawns = (sideToMoveScore * whiteSign) / 100.0
        val sign = if (pawns > 0.04) "+" else ""
        return String.format(java.util.Locale.US, "%s%.1f", sign, pawns)
    }

    fun clearSessionQueue() {
        interleavedQueue.clear()
    }

    override fun onCleared() {
        super.onCleared()
        explanationReviewToken = null
        moveCheckClockHeld = false
        pauseStartedAt = null
        currentJob?.cancel()
        generationJob?.cancel()
        analysisJob?.cancel()
        interleavedQueue.clear()
        resetSmartSessionTrackers()
        onUserUpdatedCallback = null
    }
}
