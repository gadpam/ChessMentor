# Этап 10: карта проверок и их границы

Сопоставление по исходным тестам и CI, а не отчёт об успешном запуске Android-приложения. Поимённые отметки чтения — в `coverage.tsv`; часть восстановлена из истории беседы. Примеры ниже не исчерпывают тестовый набор и не являются измерением покрытия строк.

| Сценарий | Примеры тестов и уровень | Что остаётся неизвестным |
|---|---|---|
| Профиль, пароль, сессия | JVM: `PasswordHasherTest`, `SessionAuthAndBackupTest`; Android: `TesterProfilesTest` | Фактическое поведение на конкретном устройстве и в релизной сборке не установлено локальным чтением тестов. |
| Резервная копия и данные | JVM: `UserProgressBackupTest`, `SimpleJsonTest`; Android: `BackupRestorePersistenceTest` проверяет повторное открытие Room, откат, повреждённые входные данные | Это отдельные сценарии и данные; надёжность любого провайдера файлов и внезапного прерывания процесса ими не доказана. |
| Импорт PGN, Chess.com, библиотека | JVM: `PgnParserAndUploadTest`, `PgnArchiveExporterTest`; Android: `PgnPreviewTest`, `ChessComImportTest`, `LibrarySearchTest` | Для сетевых данных Chess.com используется подставной источник; живая сеть, все ограничения внешнего API и физическое устройство не проверены. |
| Stockfish, анализ, ошибки | JVM: `GameMoveClassifierTest`, `EngineFailureMidGameTest`, `AnalysisProgressBusyStateTest`; Android: `StockfishSearchTest` | JVM-сценарии со стаба́ми не доказывают нативный поиск. Android-тесты предусмотрены для настоящего процесса, но здесь не запускались; поведение на всех ABI и телефонах неизвестно. |
| Сводка и доска | `BoardViewModelRetryTest`, `GraphMovePickerTest`, `ReviewNavigationTest`, `NestedBackHandlerTest`, `ChessBoardAccessibilityTest` | Проверяются отдельные переходы и семантика; это не проверка TalkBack на телефоне и не подтверждение причины проблемы компоновки доски. |
| Генерация и тренировка | `TrainingUseCasesTest`, `TrainingMoveVerifierTest`, `CuratedExerciseBankTest`, `TrainingRetryTest`, `SpacedRepetitionSchedulerTest` | Есть проверка легальности и структуры решений банка, но не доказана единственность решения всех задач; работа после каждого возможного сбоя хранения не установлена. |
| Статистика | `PlayerAnalyticsCalculatorTest`, `StatisticsPeriodTest`, `LibrarySearchTest` | Примеры расчёта и UI-периодов проверяются отдельно; найденное при чтении расхождение порога тренда требует отдельной проверки на устройстве. |
| Доступность и адаптивность | `PaletteContrastTest`, `ResponsiveLayoutAndTargetTest`, `PawnPromotionDialogTest`, `ProfileHeaderTest` | Тестируются выбранные цвета, размеры, элементы и масштабы шрифта, не все экраны, устройства и сочетания настроек. |

## CI и результаты текущего исследования

- `android-ci.yml`: JVM, Room schema, lint и компиляция Android-тестов; сборка debug/release и проверка ELF; smoke-подпись временным ключом. Device job предусмотрен для PR, ручного запуска и релизного workflow; обычный push сам по себе не гарантирует эмуляторный прогон.
- `android-release.yml`: проверка версии, вызов CI и подготовка подписанного черновика релиза. Чтение workflow не подтверждает, что какой-либо конкретный запуск успешно завершился; фактические Checks для исследуемого SHA не проверялись.
- Локально 18 декабря 2026: 6 Python-тестов CI и `ci_preflight.py` завершились успешно. Это статические проверки конфигурации и логики скриптов, а не тесты Android.
- Android/JVM-тесты, эмулятор и приложение в исследовании не запускались: `java`, `adb`, `sdkmanager` не были найдены в PATH, переменные Android SDK не были заданы. Это не доказывает недоступность всех возможных установок вне PATH.
- Тесты на физическом телефоне, TalkBack и живое соединение Chess.com в исследовании не выполнялись.
