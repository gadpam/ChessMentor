# Вариант 3 (100% офлайн): технический план модернизации ChessMentor

**Статус документа:** детализированный план архитектуры до начала реализации (код ещё не меняется).  
**Область:** «Полная стратегическая академия» на 100% локальном стеке (`Stockfish 19 NNUE` + `chesslib` + `Room` + `Compose`) без внешнего облачного LLM.  
**Связанные документы:**  
- Научная база: [idea-coaching-research.md](idea-coaching-research.md)  
- Педагогика, идеи, модели ошибок и множественных решений: [idea-coaching-pedagogy-and-signals.md](idea-coaching-pedagogy-and-signals.md)  
- Сквозные сценарии и UX-гарантии: [learning-scenario-audit.md](learning-scenario-audit.md)

---

## 1. Архитектурные ограничения и инварианты

Любое изменение по Варианту 3 обязано соблюдать действующие ограничения кодовой базы:
1. **Единый singleton `StockfishEngine` (`AppContainer.kt`)**: все вызовы сериализованы одним Kotlin `Mutex` и нативным `opMutex_`. Поисковые запросы не должны блокировать или перегружать пользовательские действия (особенно `Retry` и интерактивный ход).
2. **Честная семантика «Проверка недоступна»**: сохраняется контракт `VerificationResult.Unavailable` в `TrainingMoveVerifier.kt` и `learning-scenario-audit.md` — при сбое движка прогресс/рейтинг/SM-2 не трогаются.
3. **Лицензионная чистота**: запрещено переносить код из AGPL-проектов (например, `lichess-puzzler/cook.py`). Все детекторы реализуются в чистом Kotlin на базе `chesslib`.
4. **Обратная совместимость Room и бэкапов**: старые партии (без `candidatesJson`/`rootCause`) и старые `.json`-бэкапы должны читаться без ошибок; миграция `v5 → v6` покрывается instrumentation-тестом по `app/schemas/`.
5. **16 KB page size & NDK ABI**: изменения в `app/src/main/cpp` не должны нарушать сборку `arm64-v8a` / `x86_64` и требования CI.

---

## 2. Ключевые апгрейды по итогам научного анализа

К базовой концепции Варианта 3 добавлены 7 инженерных уточнений из исследовательского обзора:
1. **`UCI_ShowWDL` в `StockfishBridge`**: в `app/src/main/cpp/stockfish/src/engine.cpp:121` и `search.cpp:2314` уже есть нативная поддержка `info.wdl`. Включение `UCI_ShowWDL` даёт откалиброванные вероятности `[W, D, L]` за **нулевую цену перебора** — это позволяет отличать «мертвую ничью 0.00» от «острой обоюдоострой позиции 0.00» (*WDL Sharpness*).
2. **Оценка позиционных идей строго на тихом конце (`GoalPosition` Delta)**: `FactVerificationGate` не проверяет «открытую линию / слабого коня / блокер проходной» в `+1` полуход, а доигрывает обе линии (`best` и `played` или план A и план B) через `PuzzleQualityEvaluator.trimPvAtQuiescence` до тихой позиции и применяет **ACT-Eval *counterfactual-compare* guard** ($f(P_{\text{goal}}(M_{\text{best}})) > f(P_0)$ и $> f(P_{\text{goal}}(M_{\text{played}}))$).
3. **Набор высокоточных детерминированных признаков BinProp**: пассивная привязка фигур к проходной, «плохая лёгкая фигура», стеснённость ходов соперника и линейное давление (`pin` / `x-ray` / батарея).
4. **Бюджетный `Null-Move Threat Probe` (`depth = 8`)**: вызывается **точечно** (только при тихих критических ошибках / по кнопке «Угроза и идея», не в цикле каждого хода партии), при отсутствии шаха на доске, с анализом первых 2–4 полуходов линии угрозы (чтобы промежуточные взятия `QxQ-BxQ-PxN` не скрывали истинную цель).
5. **Микро-дерево $k=2$ на 2-м полуходе (урок Cui et al., 2026)**: на шаге разбора после попытки показывается не только главная линия 1-го ответа соперника, но и **второй сильный защитный ресурс**, если его оценка близка к первому.
6. **Двухглубинная диагностика `Shallow-vs-Deep` (`depth 4 vs depth 13`) + `[%clk]`**: позволяет объективно различать `CCT_OVERSIGHT` (*Hope Chess*), `SHALLOW_HORIZON` (ловушка на 3–4-м полуходе), `PREMATURE_ACTION_OR_ORDER`, `PROPHYLAXIS_BLINDNESS`, `TRANSITION_ERROR` и `TIME_SCRAMBLE` / `COGNITIVE_OVERLOAD` (*Time Paradox*).
7. **Бенчмарк детекторов в JVM-тестах (`Precision >= 90%`) + `ExplanationConfidence` (`HIGH / MEDIUM / LOW_OPAQUE`)**: система обязана молчать или выдавать честный отказ `LOW_OPAQUE`, если позиционная дельта не подтверждена фактами.

---

## 3. План по 4 волнам реализации

### Волна 1. Многовариантный движок (`MultiPV` + `WDL`) и быстрый `TrainingMoveVerifier`
*Цель: научить движок видеть несколько сильных ходов, их вероятности W/D/L и сократить время проверки хода в тренажёре.*

- **C++ / JNI слой** (`app/src/main/cpp/stockfish_bridge.h`, `stockfish_bridge.cpp`, `stockfish_jni.cpp`):
  - Снять фильтр `if (info.multiPV != 1) return;` (`stockfish_bridge.cpp:97`), собирать вектор линий `multiLines(fen, depth, multiPvCount)`.
  - Приоритет выбора оценки: учитывать `info.bound` (`search.cpp:2280-2342`) — строки с пустым `bound` приоритетнее `lowerbound`/`upperbound`; сохранять `info.wdl` при включённой опции `UCI_ShowWDL`.
  - Гарантировать **RAII-сброс** `MultiPV = 1` после завершения многовариантного запроса, чтобы не ломать последующий одиночный поиск.
  - Добавить нативные тесты в `app/src/androidTest/java/com/example/chessmentor/data/engine/StockfishSearchTest.kt` (проверка `MultiPV=3`, сортировки, `bound`, `WDL`, отмены `stop()`).
- **Kotlin-мост** (`ChessEngine.kt`, `StockfishEngine.kt`):
  - Метод `analyzeMultiPv(fen: String, depth: Int, multiPv: Int = 3): MultiPvResult?` с корректным откатом и поддержкой старых интерфейсных вызовов.
  - Расширение `AnalysisLine` (или отдельного поля `WdlStats(win, draw, loss)` с безопасным значением по умолчанию `null`).
- **Верификация ходов в тренажёре** (`TrainingMoveVerifier.kt`, `EngineAnalysisProfile.kt`):
  - Возвращать `TrainingMoveEvaluation` (`quality`, `candidates`, `refutationLine`, `decisionBreadth`) за **2 вызова** вместо прежних 4 (`analyzeMultiPv` корня + 1 ответная проверка при отсутствии хода в топ-3) с достройкой концовки через `trimPvAtQuiescence`.
  - Ввести градацию `PRACTICAL_GOOD` (ход сильный и не проигрывает/держит перевес, но заметно слабее тактического удара `bestMove` — подробности политики разведены в Разделе 5).

### Волна 2. Верификатор идей, диагностика ошибок, подсказки без спойлеров и JVM-бенчмарк
*Цель: заменить хрупкие статические фразы на PV-подтверждённую каузальную модель и закрыть покрытие подсказок.*

- **`FactVerificationGate` & `GoalPosition` Delta** (новый модуль в `domain/analysis/` поверх `SemanticMistakeAnalyzer.kt` и `PuzzleQualityEvaluator.kt`):
  - Реализация вектора $\Phi(P)$ на `chesslib`: материал, атаки/защиты, линейное давление, плохие лёгкие фигуры, пассивные блокаторы проходных, стеснённость ходов, безопасность короля, форпосты, пешечная структура, переход в эндшпиль.
  - Проверка строго по дельте $P_0 \rightarrow P_{\text{goal}}(M_{\text{best}})$ vs $P_{\text{goal}}(M_{\text{played}})$ (ACT-Eval guard).
  - Интеграция `Null-Move Threat Probe` (`depth = 8`, max 1 запрос на ключевой тихий момент) для доказательства профилактики или скрытой угрозы с фильтрацией промежуточных разменов по префиксу PV.
  - Присвоение уровня уверенности `ExplanationConfidence` (`HIGH / MEDIUM / LOW_OPAQUE`).
  - **Снятие подавления позиционных идей:** пересмотреть `MistakeAnalysis.shouldShowBetterMove()` (`MistakeAnalysis.kt`) и статическую перезапись в `AnalyzeGameUseCase.kt:811-824` — если есть подтверждённое объяснение `HIGH`/`MEDIUM`, показывать и идею, и контраст с `bestMove`.
- **`DecisionBreadth` & Кластеризация планов**:
  - Классификация: `ONLY_MOVE`, `TRANSPOSITION_EQUIVALENT`, `TECHNIQUE_VARIANT`, `MULTI_PLAN`, `WIDE_EQUAL`.
  - Сравнение траекторий и $\Delta\Phi$ для объединения ходов с одним замыслом и явного разделения разных стратегических планов (размен ферзей vs атака, фланги `a-c` vs `f-h`, жертва vs укрепление).
- **`MistakeRootCause` & Контекст**:
  - Определение 7 корневых причин (включая `Shallow-vs-Deep` для отделения `CCT_OVERSIGHT` от `SHALLOW_HORIZON` и проверку порядка ходов в PV для `PREMATURE_ACTION_OR_ORDER`).
  - Контекстные флаги `TIME_SCRAMBLE` / `IMPULSIVE_ERROR` / `COGNITIVE_OVERLOAD` при наличии `[%clk]` в PGN или таймера попытки.
  - Связка с `OpeningDatabase.kt`: добавление `OpeningPosition.keyIdeas` на ранних ходах при выходе из теории.
- **Бесспойлерные подсказки `IDEA_HINT` и калибровка ELO / SM-2**:
  - Синхронный (`< 1 ms`, без Stockfish в `onHintClicked`) генератор `nonSpoilerHintIdea` из `(fenPosition, solutionMoves)` + **обязательный пропуск имён мотивов и координат `[a-h][1-8]`**, с переключением стиля по ICAP (`Guided` подцель для новичков vs `Buggy/Contrastive` вопрос для более сильных).
  - Ручная разметка 28–46 задач в `CuratedExerciseBank.kt`, где текущее поле `explanation` может спойлерить решение.
  - В `TrainingRatingCalculator.kt` и `SpacedRepetitionScheduler.kt`: вес `IDEA_HINT` (`0.80` ELO), ограничение SM-2 `box <= 2`, `isCleanFirstTry = false`.
- **JVM Precision/Recall Benchmark**:
  - Эталонный набор тестов из 60–100 позиций (комбинация тактических CC0-кейсов и позиционных примеров с ручной верификацией): контроль `Precision >= 90%` на утверждениях идей и `0` ложных `ONLY_MOVE` на позициях с двумя равноценными ходами.

### Волна 3. Схема Room `v5 → v6`, бэкапы, бюджет пакетного анализа и перенос навыка
*Цель: сохранить новые диагностические поля локально, не замедлить пакетный разбор партии и реализовать перенос навыка.*

- **Миграция Room `v5 → v6`** (`AnalyzedMove.kt`, `Mistake.kt`, `Exercise.kt`, `AppDatabase.kt`, `DatabaseMigrations.kt`):
  - **Жёсткое правило конструкторов:** все новые поля в `@Entity` добавлять **строго в конец конструктора со значениями по умолчанию**, чтобы не сломать существующие builder’ы и unit-тесты.
  - В `AnalyzedMove` / `Mistake`: `candidatesJson: String? = null`, `wdlJson: String? = null`, `decisionBreadth: String? = null`, `rootCause: String? = null`, `ideaSummary: String? = null`, `explanationConfidence: String? = null`.
  - В `Exercise`: `nonSpoilerHint: String? = null`, `decisionBreadth: String? = null`, `rootCauseTag: String? = null` (не смешивать с рейтингами тактических очередей при наличии необязательных уроков).
  - Добавить **выделенный instrumentation-тест миграции `5 → 6`** на базе экспортированной схемы `app/schemas/com.example.chessmentor.data.local.AppDatabase/5.json`.
- **Бэкап и восстановление** (`UserProgressBackupCodec.kt`, `ExportUserBackupUseCase.kt`, `ImportUserBackupUseCase.kt`):
  - Сериализовать новые поля опционально (nullable), сохранив полную обратную совместимость при импорте старых снимков `CURRENT_SCHEMA_VERSION = 1` (или инкременте с поддержкой чтения `v1`).
- **Контроль скорости в `AnalyzeGameUseCase.kt`**:
  - В пакетном анализе `MultiPV = 3` запускается **только на ошибках и критических точках** (пропускается при явном перевесе/проигрыше `|moverEval| > 650`), с ограничением глубины `min(analysisDepth, 13)` и **принудительным закреплением (pinning) `bestMove` из основного прогона** в слот 1 (остальные кандидаты фильтруются по порогу `<= 25–30cp`).
  - Не запускать `MultiPV` на глубоком профиле `depth = 22` для каждого хода, чтобы не превращать разбор 40-ходовой партии в минуты ожидания.
- **Перенос навыка («Проверить на другой позиции»)**:
  - Расширить `GenerateExercisesFromMistakesUseCase.kt` и `GetTrainingExerciseUseCase.kt` подбором похожей **чужой/банковой** задачи по связке `(patternClusterId + MistakeRootCause + DecisionBreadth)` с **предпочтением другого цвета или фланга** (урок Gobet) и с отсевом чрезмерно глубоких позиций (**Teachability Filter** по Schut et al.).

### Волна 4. UI/UX, микро-дерево $k=2$, стрелки и когнитивная аналитика
*Цель: перевести объяснения на экран телефона без визуального перегруза и с честным охватом выборки.*

- **Разбор партии и исправление ошибки** (`GameViewScreen.kt`, `BoardViewModel.kt`, `CompactMistakeCard.kt`, `SummaryScreen.kt`):
  - **Без спама на singleton-движок при скролле:** для старых партий (`candidatesJson == null`) on-demand `MultiPV` или `Null-Move Probe` стартует только после дебаунса `>= 450 ms` при активном режиме или по явному нажатию кнопки разбора/идеи.
  - В `RetryMistakePanel` (`0.48 * maxHeight`): никаких громоздких двойных вилок — при `PRACTICAL_GOOD` (в контексте исправления своей ошибки) принимаем ход с пояснением дельты и тонкой ссылкой на самый точный путь; при `MULTI_PLAN` показываем выбранный план и чипы переключения `<= 2` стрелок на доске (`ChessBoard.kt`, `ChessBoardArrow.kt` — с визуальным разведением перекрывающихся стрелок на одной вертикали/клетке).
  - Карточка идеи 4-частная + в раскрытии разбора микро-дерево $k=2$ (`SolutionReview.kt`), где `stepIdea` (`String?`) генерируется **только на тактических и переломных полуходах**, без шума на рутинных шагах.
- **Тренажёр** (`TrainingScreen.kt`, `TrainingViewModel.kt`):
  - Многоуровневая помощь с ICAP-адаптацией (`IDEA_HINT` без спойлеров; `Guided` подцели новичкам vs `Buggy/Contrastive` опровержение продвинутым).
  - В `TrainingScreen` сохраняется неблокирующая петля «попробуй снова» при `PRACTICAL_GOOD` / `ALT` (или немедленное принятие при `TRANSPOSITION_EQUIVALENT`), а после решения можно в один тап перейти к кнопке **«Проверить на другой позиции»** (перенос навыка).
- **Когнитивная аналитика** (`PlayerAnalyticsCalculator.kt`, `GetUserStatisticsUseCase.kt`):
  - Распределение ошибок по `MistakeRootCause` (*CCT-зевки*, *проблема глубины счёта*, *порядок ходов*, *профилактика*, *переходы в эндшпиль*) и срез **Время $\times$ Острота** (при наличии `[%clk]` и `WDL`).
  - **Честность по старым партиям:** обязательно отображать **охват выборки (`разобрано детально: N из M`)**, делать лёгкий детерминированный backfill очевидных причин из `themeId + comment + fenBefore` там, где это достоверно, и прямо указывать, что полный профиль открывается после переразбора партий.

---

## 4. Сводка 7 критических рисков и обязательных митигаций

| # | Выявленный риск | Митигация в плане |
|---|---|---|
| 1 | **`PlanLessons` / `DECISION_LESSON` в таблице `exercises` ломают 11 селекторов `GetTrainingExerciseUseCase`, `dueReviewCount` и 1:1 дедупликацию `(gameId, moveNumber)` / `FEN`** | По умолчанию уроки множественных планов живут в `GameViewScreen`/`RetryMistakePanel` поверх `analyzed_moves`/`mistakes` (или строго изолированы `lessonKind != TACTICAL` от рейтинговых очередей и счётчика `dueReviewCount`) |
| 2 | **Пробел покрытия `IDEA_HINT`: 28+ задач `CuratedExerciseBank` имеют спойлерный `explanation`, а `onHintClicked` работает `< 1 ms` офлайн без движка** | Синхронный генератор `nonSpoilerHintIdea` на `chesslib` без имён мотивов и без координат `[a-h][1-8]` + ручная разметка банка |
| 3 | **`EngineSettings.deep() = 22`: `MultiPV=3` в пакетном анализе замедлит разбор до 7–9с на ошибку, а мелкий `MultiPV` может разойтись с глубоким `bestMove`** | `MultiPV` только на ошибках (при `|eval| <= 650`), глубина `min(analysisDepth, 13)`, pinning глубокого `bestMove` в слот 1 |
| 4 | **Конкуренция за singleton `StockfishEngine` при скролле старых партий (`candidatesJson == null`) блокирует `submitRetryMove`** | Запретить мгновенный авто-запуск `MultiPV` при скролле; требовать дебаунс `>= 450 ms` или явный клик |
| 5 | **Перегрузка мобильного экрана в `RetryMistakePanel` (`0.48 * maxHeight`) и шум от `stepIdea` на каждом полуходе** | Авто-зачёт `PRACTICAL_GOOD` при исправлении своей ошибки с компактной ссылкой; `stepIdea` nullable и только на переломных полуходах |
| 6 | **Старые партии в БД не имеют `rootCause` и `candidatesJson`, что искажает новую аналитику** | Явно показывать охват `N из M` в UI, детерминированный минимальный backfill по `themeId + comment + fenBefore`, подсказка про переразбор |
| 7 | **Сложность дебага CI и ломка конструкторов `Exercise` в тестах без локального Android SDK** | Новые поля `Exercise` строго в конце со значениями по умолчанию; отдельный androidTest миграции `v5 → v6`; выкатка C++ `MultiPV` (Волна 1) до Room v6 (Волна 3) |

---

## 5. Открытые решения перед началом кодирования (Decision Gate)

Перед переходом к реализации Волны 1 необходимо зафиксировать 4 продуктово-архитектурных решения:

1. **Где живут «уроки множественного выбора плана» (`MULTI_PLAN`)?**
   - *Вариант А (рекомендуется для чистоты БД):* полностью внутри `GameViewScreen` / `RetryMistakePanel` (и при желании отдельного не-рейтингового фильтра по `mistakes`), не затрагивая таблицу `exercises` и 11 селекторов тактического тренажёра.
   - *Вариант Б:* отдельный не-рейтинговый `TrainingMode.PLAN_DECISION` со строгой изоляцией в `ExerciseDao` (`WHERE lessonKind = 'TACTICAL'`).
2. **Политика `PRACTICAL_GOOD` (`ALT`) в рейтинговых тактических задачах:**
   - Оставляем режим *Chess Tempo* (**не штрафуем, просим найти более острую главную линию** `Try Again` с объяснением разницы) vs принимаем `PRACTICAL_GOOD` как выполненное решение с пониженным приростом ELO/SM-2?
3. **Запуск `Null-Move Threat Probe` (`depth = 8`):**
   - Только *on-demand* (при открытии карточки ошибки / клике «В чём была угроза?») или также автоматически при пакетном разборе **только критических тихих зевков** (не более +0.2–0.4с на 1 такую ошибку)?
4. **Порог ELO для переключения ICAP-режима (`Guided` vs `Buggy`):**
   - Автоматическая граница (например, `< 1200` / низкий `mastery` по паттерну) с возможностью переключателя «Подсказки: пошаговые / проблемные» в настройках?
