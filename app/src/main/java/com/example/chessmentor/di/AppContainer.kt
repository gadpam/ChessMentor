// di/AppContainer.kt
package com.example.chessmentor.di

import android.content.Context
import com.example.chessmentor.data.engine.ChessEngine
import com.example.chessmentor.data.engine.StockfishEngine
import com.example.chessmentor.data.local.AppDatabase
import com.example.chessmentor.data.local.DatabaseMaintenance
import com.example.chessmentor.data.local.RoomTransactionRunner
import com.example.chessmentor.data.repository.SharedPrefsEngineSettingsRepository
import com.example.chessmentor.data.repository.SharedPrefsSessionRepository
import com.example.chessmentor.data.repository.room.RoomAnalyzedMoveRepository
import com.example.chessmentor.data.repository.room.RoomExerciseRepository
import com.example.chessmentor.data.repository.room.RoomGameRepository
import com.example.chessmentor.data.repository.room.RoomMistakeRepository
import com.example.chessmentor.data.repository.room.RoomUserRepository
import com.example.chessmentor.domain.analysis.SemanticMistakeAnalyzer
import com.example.chessmentor.domain.repository.AnalyzedMoveRepository
import com.example.chessmentor.domain.repository.EngineSettingsRepository
import com.example.chessmentor.domain.repository.ExerciseRepository
import com.example.chessmentor.domain.repository.GameRepository
import com.example.chessmentor.domain.repository.MistakeRepository
import com.example.chessmentor.domain.repository.SessionRepository
import com.example.chessmentor.domain.repository.TransactionRunner
import com.example.chessmentor.domain.repository.UserRepository
import com.example.chessmentor.domain.usecase.AnalyzeGameUseCase
import com.example.chessmentor.domain.usecase.ChangePasswordUseCase
import com.example.chessmentor.domain.usecase.ExportUserBackupUseCase
import com.example.chessmentor.domain.usecase.GenerateExercisesFromMistakesUseCase
import com.example.chessmentor.domain.usecase.GetTrainingExerciseUseCase
import com.example.chessmentor.domain.usecase.GetUserStatisticsUseCase
import com.example.chessmentor.domain.usecase.ImportUserBackupUseCase
import com.example.chessmentor.domain.usecase.PersistTrainingAttemptUseCase
import com.example.chessmentor.domain.usecase.PersistRetryPositionUseCase
import com.example.chessmentor.domain.usecase.LoginUserUseCase
import com.example.chessmentor.domain.usecase.RegisterUserUseCase
import com.example.chessmentor.domain.usecase.UploadGameUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AppContainer private constructor(private val context: Context) {

    /**
     * Scope живёт столько же, сколько процесс приложения.
     *
     * Нужен для работ, которые не должны прерываться вместе с Activity или ViewModel:
     * загрузка NNUE (~100 МБ), сохранение результата при выходе из экрана.
     */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        @Volatile
        private var INSTANCE: AppContainer? = null

        fun getInstance(context: Context): AppContainer {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: AppContainer(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    internal val chessComArchive by lazy {
        val http = com.example.chessmentor.data.chesscom.ChessComHttp(context.cacheDir)
        com.example.chessmentor.data.chesscom.ChessComArchive(http::get)
    }

    // База данных
    private val database: AppDatabase by lazy {
        AppDatabase.getInstance(context)
    }

    /** Атомарная граница БД для восстановления копии: одна транзакция на все записи. */
    internal val transactionRunner: TransactionRunner by lazy { RoomTransactionRunner(database) }

    // Пользовательская сессия и общие настройки приложения
    val sessionRepository: SessionRepository by lazy {
        SharedPrefsSessionRepository(context)
    }

    // Настройки движка
    val engineSettingsRepository: EngineSettingsRepository by lazy {
        SharedPrefsEngineSettingsRepository(context)
    }

    // Движок — локальный Stockfish с реактивным статусом загрузки NNUE
    val chessEngine: ChessEngine by lazy {
        StockfishEngine(
            context = context,
            engineSettingsRepository = engineSettingsRepository
        )
    }

    internal val testerProfiles by lazy { com.example.chessmentor.data.local.TesterProfiles(database) }

    // DAO
    private val userDao by lazy { database.userDao() }
    private val gameDao by lazy { database.gameDao() }
    private val mistakeDao by lazy { database.mistakeDao() }
    private val exerciseDao by lazy { database.exerciseDao() }
    private val analyzedMoveDao by lazy { database.analyzedMoveDao() }

    // Фоновое обслуживание и самовосстановление согласованности БД
    val databaseMaintenance: DatabaseMaintenance by lazy {
        DatabaseMaintenance(
            gameDao = gameDao,
            exerciseDao = exerciseDao
        )
    }

    // Семантический анализатор ошибок
    val semanticMistakeAnalyzer by lazy {
        SemanticMistakeAnalyzer(chessEngine)
    }

    // Репозитории
    val userRepository: UserRepository by lazy {
        RoomUserRepository(userDao)
    }

    val gameRepository: GameRepository by lazy {
        RoomGameRepository(gameDao)
    }

    val mistakeRepository: MistakeRepository by lazy {
        RoomMistakeRepository(mistakeDao)
    }

    val exerciseRepository: ExerciseRepository by lazy {
        RoomExerciseRepository(exerciseDao)
    }

    val analyzedMoveRepository: AnalyzedMoveRepository by lazy {
        RoomAnalyzedMoveRepository(analyzedMoveDao)
    }

    // Use Cases
    val registerUserUseCase by lazy {
        RegisterUserUseCase(userRepository)
    }

    val loginUserUseCase by lazy {
        LoginUserUseCase(userRepository)
    }

    val changePasswordUseCase by lazy {
        ChangePasswordUseCase(userRepository)
    }

    val uploadGameUseCase by lazy {
        UploadGameUseCase(
            gameRepository = gameRepository,
            userRepository = userRepository
        )
    }

    val analyzeGameUseCase by lazy {
        AnalyzeGameUseCase(
            gameRepository = gameRepository,
            mistakeRepository = mistakeRepository,
            analyzedMoveRepository = analyzedMoveRepository,
            userRepository = userRepository,
            chessEngine = chessEngine,
            engineSettingsRepository = engineSettingsRepository,
            transactionRunner = transactionRunner
        )
    }

    val persistTrainingAttemptUseCase by lazy {
        PersistTrainingAttemptUseCase(userRepository, exerciseRepository, transactionRunner)
    }

    val persistRetryPositionUseCase by lazy {
        PersistRetryPositionUseCase(exerciseRepository, transactionRunner)
    }

    val getTrainingExerciseUseCase by lazy {
        GetTrainingExerciseUseCase(
            userRepository = userRepository,
            mistakeRepository = mistakeRepository,
            exerciseRepository = exerciseRepository
        )
    }

    val generateExercisesFromMistakesUseCase by lazy {
        GenerateExercisesFromMistakesUseCase(
            mistakeRepository = mistakeRepository,
            analyzedMoveRepository = analyzedMoveRepository,
            exerciseRepository = exerciseRepository,
            gameRepository = gameRepository,
            chessEngine = chessEngine
        )
    }

    val getUserStatisticsUseCase by lazy {
        GetUserStatisticsUseCase(
            userRepository = userRepository,
            gameRepository = gameRepository,
            mistakeRepository = mistakeRepository,
            exerciseRepository = exerciseRepository,
            analyzedMoveRepository = analyzedMoveRepository
        )
    }

    val exportUserBackupUseCase by lazy {
        ExportUserBackupUseCase(
            userRepository = userRepository,
            gameRepository = gameRepository,
            mistakeRepository = mistakeRepository,
            analyzedMoveRepository = analyzedMoveRepository,
            exerciseRepository = exerciseRepository,
            sessionRepository = sessionRepository,
            engineSettingsRepository = engineSettingsRepository
        )
    }

    val importUserBackupUseCase by lazy {
        ImportUserBackupUseCase(
            userRepository = userRepository,
            gameRepository = gameRepository,
            mistakeRepository = mistakeRepository,
            analyzedMoveRepository = analyzedMoveRepository,
            exerciseRepository = exerciseRepository,
            sessionRepository = sessionRepository,
            engineSettingsRepository = engineSettingsRepository,
            transactionRunner = transactionRunner
        )
    }

    /** Live library snapshot, including cancellation cleanup by a previous analysis owner. */
    internal fun observeUserGames(userId: Long) = gameDao.observeByUserId(userId)
}
