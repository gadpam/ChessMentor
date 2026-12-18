# Вариант 3 (100% офлайн): технический план модернизации ChessMentor

**Статус документа:** целевая архитектура и поэтапный план; реализация ведётся отдельно от спецификации. На текущей ветке Wave 1 имеет проверенный CI фундамент MultiPV + W/D/L и тест-кейсы Stockfish на устройстве. Добавлен первый доменный прототип `DecisionBreadthClassifier` для сравнения только возвращённого движком shortlist; он не подключён к UI, рейтингу или принятию тренировочных альтернатив и не выдаёт `ONLY_MOVE`, `TECHNIQUE_VARIANT` или `MULTI_PLAN`. Пороги cp временные; полный контракт и эталонная разметка ещё не готовы.
**Область:** «Полная стратегическая академия» на 100% локальном стеке (`Stockfish 19 NNUE` + `chesslib` + `Room` + `Compose`) без внешнего облачного LLM.  
**Связанные документы:**  
- Теоретико-методологическая и педагогическая спецификация (научный анализ): [chess-mentor-vision-and-ux.md](chess-mentor-vision-and-ux.md)  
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

## 2. Ключевые апгрейды по итогам научного анализа и аудита Wave 10

К базовой концепции Варианта 3 добавлены **7 инженерных уточнений из научного обзора**, **4 учебно-методических модуля обучения шахматам** и **закрытие 7 подтверждённых дефектов текущей базы (см. [idea-coaching-research.md, раздел 8](idea-coaching-research.md#8-аудит-текущей-кодовой-базы-chessmentor-состояние-после-wave-10-7-конкретных-дефектов-и-точек-роста))**:

1. **`UCI_ShowWDL` в `StockfishBridge`**: в `app/src/main/cpp/stockfish/src/engine.cpp:121` и `search.cpp:2314` есть нативная поддержка `info.wdl`. `W/D/L` — выход оценочной модели Stockfish для анализируемой позиции, а не эмпирически откалиброванная вероятность результата конкретного ученика/партии. Эти данные могут дополнять сравнение позиций с близким cp, но только после проверки их перспективы, полноты и порогов на размеченном наборе; без этого нельзя выдавать их за педагогическую калибровку или доказательство качества обучения.
2. **Оценка позиционных идей строго на тихом конце (`GoalPosition` Delta) + ремонт `PIN`/`SKEWER` и снятие заглушек:** `FactVerificationGate` доигрывает обе линии (`best` и `played`) через `PuzzleQualityEvaluator.trimPvAtQuiescence` до тихой позиции и применяет **ACT-Eval *counterfactual-compare* guard**, одновременно исправляя ложные геометрические срабатывания `detectPinOrSkewer` (`SemanticMistakeAnalyzer.kt:702–750`) и подавление позиционного разбора (`MistakeAnalysis.kt:29–31`, `AnalyzeGameUseCase.kt:853–866`).
3. **Набор высокоточных детерминированных признаков `BinProp` + структуры и эндшпиль:** пассивная привязка фигур к проходной, «плохая лёгкая фигура», стеснённость ходов соперника, линейное давление, а также **`PawnStructureClassifier` (семейства структур по Флоресу Риосу)** и **эндшпильные ориентиры + схемы Шерешевского**.
4. **Бюджетный `Null-Move Threat Probe` (`depth = 8`)**: вызывается **точечно** (только при тихих критических ошибках / по кнопке «Угроза и идея», не в цикле каждого хода партии), при отсутствии шаха на доске, с анализом первых 2–4 полуходов линии угрозы (чтобы промежуточные взятия `QxQ-BxQ-PxN` не скрывали истинную цель).
5. **Микро-дерево $k=2$ на 2-м полуходе (Cui et al., 2026) + устранение 4× вызовов и бага `bestIsWinMate`:** показ второго защитного ресурса в разборе и исправление `TrainingViewModel.kt:1556–1628, 1845–1903`, `TrainingMoveVerifier.kt:23–66`, `GameReviewHelper.kt:56–74`, `BoardViewModel.kt:717–739` (сохранение `oppAfterAttempt` PV при ошибке повтора).
6. **Двухглубинная диагностика `Shallow-vs-Deep` (`depth 4 vs depth 13`) + `[%clk]` + анти-`Satisficing`:** разделение `CCT_OVERSIGHT`, `SHALLOW_HORIZON`, `PREMATURE_ACTION_OR_ORDER`, `PROPHYLAXIS_BLINDNESS`, `TRANSITION_ERROR` и `TIME_SCRAMBLE`/`COGNITIVE_OVERLOAD`; при высоком ветвлении (`Salant & Spenkuch`) — выделение простого практичного выигрыша рядом с острейшей веткой.
7. **Учебный цикл `Stappenmethode + CT-ART + Дворецкий/Ботвинник`:** бесспойлерная `IDEA_HINT` (ремонт `HintLevel` в `TrainingViewModel.kt:155, 2236–2270`), опциональный режим **`Thinking Ahead`** (против атрофии рабочей памяти на экранных задачах), **`CT-ART Focus Sector`** (мягкое затемнение лишних флангов), переход от короткого блока к **немаркированному `Mix`**, экзамен точности **`+1/-5`**, опциональный **Woodpecker-спринт ($\le 2$ ходов)**, **Self-Diagnosis** до спойлера и **Тематический спарринг** критических позиций, при обязательном **JVM-бенчмарке (`Precision >= 90%`)** и `ExplanationConfidence`.

---

## 3. План по 4 волнам реализации

### Волна 1. Многовариантный движок (`MultiPV` + `WDL`) и быстрый, честный `TrainingMoveVerifier`
*Цель: научить движок видеть несколько сильных ходов, их вероятности W/D/L, убрать 4-кратный перебор при ошибке и исправить баг с матовыми оценками.*

- **C++ / JNI слой** (`app/src/main/cpp/stockfish_bridge.h`, `stockfish_bridge.cpp`, `stockfish_jni.cpp`):
  - Снять фильтр `if (info.multiPV != 1) return;` (`stockfish_bridge.cpp:97`), собирать вектор линий `multiLines(fen, depth, multiPvCount)`.
  - Приоритет выбора оценки: учитывать `info.bound` (`search.cpp:2280-2342`) — строки с пустым `bound` приоритетнее `lowerbound`/`upperbound`; сохранять `info.wdl` при включённой опции `UCI_ShowWDL`.
  - Гарантировать **RAII-сброс** `MultiPV = 1` после завершения многовариантного запроса, чтобы не ломать последующий одиночный поиск.
  - Добавить нативные тесты в `app/src/androidTest/java/com/example/chessmentor/data/engine/StockfishSearchTest.kt` (проверка `MultiPV=3`, сортировки, `bound`, `WDL`, отмены `stop()`).
- **Kotlin-мост** (`ChessEngine.kt`, `StockfishEngine.kt`):
  - Метод `analyzeMultiPv(fen: String, depth: Int, multiPv: Int = 3): MultiPvResult?` с корректным откатом и поддержкой старых интерфейсных вызовов.
  - Расширение `AnalysisLine` (или отдельного поля `WdlStats(win, draw, loss)` с безопасным значением по умолчанию `null`).
- **Верификация ходов и исправление Wave 10 дефектов** (`TrainingMoveVerifier.kt`, `TrainingViewModel.kt`, `GameReviewHelper.kt`, `EngineAnalysisProfile.kt`):
  - Возвращать `TrainingMoveEvaluation` (`quality`, `bestMoveLine`, `refutationLine`, `candidates`, `decisionBreadth`) за **2 вызова** вместо прежних 4 (`TrainingViewModel.kt:1556–1628, 1845–1903`): `handleMistakeComprehensive` получает готовые `bestMoveLineObj` и `punishmentLineObj` от `verifyTrainingMove` без повторных запросов к `verificationEngine`.
  - **Фикс `bestIsWinMate` (`TrainingMoveVerifier.kt:63`, `GameReviewHelper.kt:56–74`):** если `bestLine` показывает форсированный мат (особенно в 5+ ходов), а ход игрока набирает решающий перевес (`playerEvalAfterUser >= 700..900 cp` и не выпускает победу), не маркировать его как `MISTAKE`/`NOT_EQUIVALENT`, а классифицировать как `PRACTICAL_GOOD` (`ALT`) с пояснением, что существует форсированный мат.
  - Разделить оценку сложности/ветвления линии (`TreeBranching`) для подсказки *«простой практичный путь vs острейшая линия»* (`Satisficing`-помощь).

### Волна 2. Верификатор идей, структуры/эндшпиль, диагностика ошибок, подсказки без спойлеров и JVM-бенчмарк
*Цель: заменить хрупкие статические фразы и баги `PIN`/`SKEWER` на PV-подтверждённую каузальную модель, добавить структуры миттельшпиля, схемы эндшпиля и бесспойлерный уровень `IDEA_HINT`.*

- **`FactVerificationGate`, ремонт `SemanticMistakeAnalyzer` & `GoalPosition` Delta** (`domain/analysis/`):
  - Исправить `detectPinOrSkewer` (`SemanticMistakeAnalyzer.kt:702–750`): обязательная контрафактическая проверка до/после (`wasPinnedBefore == false`) и проверка, не забирается ли связывающая/сквозная фигура сразу по SEE без компенсации.
  - Реализация вектора $\Phi(P)$ на `chesslib`: материал, атаки/защиты, линейное давление, плохие лёгкие фигуры, пассивные блокаторы проходных, стеснённость ходов, безопасность короля, форпосты, переход в эндшпиль и дельта строго на тихой концовке $P_0 \rightarrow P_{\text{goal}}(M_{\text{best}})$ vs $P_{\text{goal}}(M_{\text{played}})$ (ACT-Eval guard).
  - Интеграция `Null-Move Threat Probe` (`depth = 8`, max 1 запрос на ключевой тихий момент) для доказательства профилактики или скрытой угрозы с фильтрацией промежуточных разменов по префиксу PV.
  - Присвоение уровня уверенности `ExplanationConfidence` (`HIGH / MEDIUM / LOW_OPAQUE`).
  - **Снятие подавления позиционных идей:** пересмотреть `MistakeAnalysis.shouldShowBetterMove()` (`MistakeAnalysis.kt:29–31`) и заглушки в `SemanticMistakeAnalyzer.kt:225–238`, `AnalyzeGameUseCase.kt:853–866` — при `HIGH`/`MEDIUM` показывать реальную позиционную/структурную причину и идею `bestMove`.
- **`PawnStructureClassifier` & Двухконтурный модуль эндшпиля (Флорес Риос + Шерешевский + Силман):**
  - Чистый JVM-классификатор базовых пешечных структур (`IQP`, `Карлсбад`, `Висячие пешки`, `Мароци`, `Ёж`, `Сицилианское e5/d6`, `Французская цепь`, `Славянский треугольник`, `Староиндийский клин`, `Бенони`) с картой подрывов/планов обеих сторон и интеграцией с `OpeningDatabase.kt` (связь 75 дебютов с планами следующей фазы и рейтинговым порогом против зубрёжки длинной теории).
  - Эндшпильный детектор: **Контур А** (*квадрат пешки, ключевые поля, оппозиция, отрезание ладьёй, неверный слон*) + **Контур Б** (*активность короля, две слабости, «не спешить», выгодный/невыгодный размен*).
- **`DecisionBreadth` & `MistakeRootCause` & Контекст:**
  - Классификация `ONLY_MOVE`, `TRANSPOSITION_EQUIVALENT`, `TECHNIQUE_VARIANT`, `MULTI_PLAN`, `WIDE_EQUAL`.
  - Определение 7 корневых причин (включая `Shallow-vs-Deep` для отделения `CCT_OVERSIGHT` от `SHALLOW_HORIZON` и проверку порядка ходов в PV для `PREMATURE_ACTION_OR_ORDER`) + `[%clk]` контекст (`TIME_SCRAMBLE` / `IMPULSIVE_ERROR` / `COGNITIVE_OVERLOAD`).
- **Бесспойлерные подсказки `HintLevel.IDEA_HINT` + `FOCUS_SECTOR` (`CT-ART`) и калибровка ELO / SM-2:**
  - Расширить `HintLevel` (`TrainingViewModel.kt:155, 2236–2270`): `NONE -> IDEA_HINT -> FOCUS_SECTOR (опц.) -> PIECE_HIGHLIGHT -> FULL_SOLUTION`.
  - Синхронный (`< 1 ms`, без Stockfish в `onHintClicked`) генератор `nonSpoilerHintIdea` из `(fenPosition, solutionMoves)` + `SolutionReview.patternCoachingCue` без имён мотивов и без координат `[a-h][1-8]`, с переключением по ICAP (`Guided` подцель новичкам vs `Buggy/Contrastive` вопрос сильным) и с вычислением **активного сектора `4×4 / 5×5`** для `FOCUS_SECTOR`.
  - Ручная разметка 28–46 задач в `CuratedExerciseBank.kt`, где текущее поле `explanation` может спойлерить решение.
  - В `TrainingRatingCalculator.kt` и `SpacedRepetitionScheduler.kt`: вес `IDEA_HINT` (`0.80` ELO), ограничение SM-2 `box <= 2`, `isCleanFirstTry = false`.
- **JVM Precision/Recall Benchmark:**
  - Эталонный набор тестов из 60–100 позиций (тактика CC0 + позиционные/структурные/эндшпильные кейсы): контроль `Precision >= 90%` и `0` ложных `ONLY_MOVE` при равноценных альтернативах.

### Волна 3. Схема Room `v5 → v6`, бэкапы, умное чередование, бюджет анализа и перенос навыка
*Цель: сохранить новые диагностические поля локально, не замедлить разбор партии и построить научно обоснованную систему повторения и переноса.*

- **Миграция Room `v5 → v6`** (`AnalyzedMove.kt`, `Mistake.kt`, `Exercise.kt`, `AppDatabase.kt`, `DatabaseMigrations.kt`):
  - **Жёсткое правило конструкторов:** все новые поля в `@Entity` добавлять **строго в конец конструктора со значениями по умолчанию**, чтобы не сломать существующие builder’ы и unit-тесты.
  - В `AnalyzedMove` / `Mistake`: `candidatesJson: String? = null`, `wdlJson: String? = null`, `decisionBreadth: String? = null`, `rootCause: String? = null`, `ideaSummary: String? = null`, `explanationConfidence: String? = null`, `pawnStructure: String? = null`.
  - В `Exercise`: `nonSpoilerHint: String? = null`, `decisionBreadth: String? = null`, `rootCauseTag: String? = null` (при наличии обучающих треков — жёсткая изоляция от тактических селекторов).
  - Добавить **выделенный instrumentation-тест миграции `5 → 6`** на базе `app/schemas/.../5.json`.
- **Бэкап и восстановление** (`UserProgressBackupCodec.kt`, `ExportUserBackupUseCase.kt`, `ImportUserBackupUseCase.kt`):
  - Сериализовать новые поля опционально (nullable), сохранив полную обратную совместимость при импорте старых снимков `CURRENT_SCHEMA_VERSION = 1`.
- **Контроль скорости в `AnalyzeGameUseCase.kt`:**
  - В пакетном анализе `MultiPV = 3` запускается **только на ошибках и критических точках** (`|moverEval| <= 650`), с глубиной `min(analysisDepth, 13)` и **принудительным закреплением (pinning) `bestMove` основного прогона** в слот 1.
- **Перенос навыка, обновление `InterleavedPatternQueue` и Cepeda-интервалы (`domain/training/`, `domain/usecase/`):**
  - Апгрейд `InterleavedPatternQueue.kt:12–66`: отложенное чередование не только по `TacticalPattern`, но и по **`MistakeRootCause` + категории (`Tactical` / `Structure` / `Endgame`)** и обязательный переход после 3–4 вводных примеров в **немаркированный `Unlabeled Mix`**.
  - **Фикс многоходового повтора в `GameReviewHelper.kt:267–290, 1162`:** сохранять в повторение полную проверенную ветку `solutionMoves` (до 4–6 полуходов / quiescence), а не только 1 ход `listOf(bestUci)`.
  - Расширить `GenerateExercisesFromMistakesUseCase.kt` и `GetTrainingExerciseUseCase.kt`: подбор задачи **«Проверить на другой позиции»** по связке `(patternClusterId + MistakeRootCause + DecisionBreadth)` с **предпочтением другого цвета/фланга** (урок Gobet) и **Teachability Filter** (Schut et al.) + **трек автоматизации Board Vision** (*Stappenmethode Step 1–2*) для базовых ошибок.
  - В `SpacedRepetitionScheduler.kt`: учёт правила Cepeda (обязательная обратная связь при ошибке до увеличения интервала, расширение шагов под долгосрочное удержание 1 → 3 → 7 → 21 дн).

### Волна 4. UI/UX, `Thinking Ahead`, самодиагностика, тематический спарринг и когнитивная аналитика
*Цель: перевести объяснения и лучшие методики тренировки на экран телефона без визуального перегруза.*

- **Разбор партии и исправление ошибки** (`GameViewScreen.kt`, `BoardViewModel.kt`, `CompactMistakeCard.kt`, `SummaryScreen.kt`):
  - **Фикс потери опровержения (`BoardViewModel.kt:717–739`):** сохранять `oppAfterAttempt` PV и семантику при `NOT_EQUIVALENT`, показывая игроку, *почему* его альтернатива опровергается.
  - **Без спама на singleton-движок при скролле:** для старых партий (`candidatesJson == null`) on-demand `MultiPV` / `Null-Move Probe` стартует только после дебаунса `>= 450 ms` или по явному клику.
  - **Цикл Ботвинника — Дворецкого в UI разбора:**
    - опциональный шаг **Self-Diagnosis** на 1–3 критических моментах (*«что было главной проблемой?»* до раскрытия строки Stockfish — эффект тестирования Roediger & Karpicke);
    - кнопка **«Доиграть позицию» (Thematic Sparring)** с критического/эндшпильного или `MULTI_PLAN` момента против адаптивного Stockfish **за свой цвет и за соперника**.
  - В `RetryMistakePanel` (`0.48 * maxHeight`): авто-зачёт `PRACTICAL_GOOD` при исправлении ошибки партии с мягким сравнением планов; чипы переключения `<= 2` стрелок (`ChessBoard.kt`, `ChessBoardArrow.kt`); в раскрытии разбора 4-частная карточка + микро-дерево $k=2$ + **маркер `Простой практичный выигрыш` vs `Острейший путь`** (*Satisficing*, Salant & Spenkuch) и структурный/эндшпильный бейдж.
- **Тренажёр и методики практики** (`TrainingScreen.kt`, `TrainingViewModel.kt`):
  - **Режим `Thinking Ahead` (*Без обновления доски*, *Stappenmethode Step 3–4*):** в многоходовых задачах опция планирования полной серии 2–3 ходов на неподвижной стартовой доске до анимации проверки (отключает «экранную поверхностность»).
  - **Подсказка `CT-ART Focus Sector` (`1.5`) + ICAP-стили (`Guided` vs `Buggy`) + `Unlabeled Mix` без спойлер-бейджа темы.**
  - **Два опциональных специализированных режима:**
    - *Экзамен точности (`+1 / -5` по Step 5)* против слепого перебора;
    - *Woodpecker-спринт* строго на базовых $\le 2$-ходовых мотивах для скорости *Board Vision*.
  - В 1 тап кнопка **«Проверить на другой позиции»** (ближний перенос на чужую доску/цвет).
- **Когнитивная аналитика** (`PlayerAnalyticsCalculator.kt`, `GetUserStatisticsUseCase.kt`):
  - Распределение ошибок по `MistakeRootCause`, по **пешечным структурам** и по **фазам / эндшпильным принципам**, плюс срез **Время $\times$ Острота** (`[%clk]` $\times$ `WDL`).
  - **Честность по старым партиям:** обязательно отображать **охват выборки (`разобрано детально: N из M`)**, лёгкий детерминированный backfill очевидных причин из `themeId + comment + fenBefore` там, где это достоверно, и подсказку о переразборе.

---

## 4. Сводка 7 критических рисков и обязательных митигаций

| # | Выявленный риск | Митигация в плане |
|---|---|---|
| 1 | **`PlanLessons` / не-тактические треки в таблице `exercises` ломают 11 селекторов `GetTrainingExerciseUseCase`, `dueReviewCount` и 1:1 дедупликацию `(gameId, moveNumber)` / `FEN`** | По умолчанию уроки множественных планов и спарринг живут в `GameViewScreen`/`RetryMistakePanel` поверх `analyzed_moves`/`mistakes` (либо при выделенном режиме строго изолируются фильтром `lessonKind = 'TACTICAL'` в `ExerciseDao`) |
| 2 | **Пробел покрытия `IDEA_HINT`: 28+ задач `CuratedExerciseBank` имеют спойлерный `explanation`, а `onHintClicked` работает `< 1 ms` офлайн без движка** | Синхронный генератор `nonSpoilerHintIdea` на `chesslib` без имён мотивов и без координат `[a-h][1-8]` + вычисление сектора `Focus` + ручная разметка банка |
| 3 | **`EngineSettings.deep() = 22`: `MultiPV=3` в пакетном анализе замедлит разбор до 7–9с на ошибку, а мелкий `MultiPV` может разойтись с глубоким `bestMove`** | `MultiPV` только на ошибках (при `|eval| <= 650`), глубина `min(analysisDepth, 13)`, pinning глубокого `bestMove` в слот 1 |
| 4 | **Конкуренция за singleton `StockfishEngine` при скролле старых партий (`candidatesJson == null`) блокирует `submitRetryMove`** | Запретить мгновенный авто-запуск `MultiPV` при скролле; требовать дебаунс `>= 450 ms` или явный клик |
| 5 | **Перегрузка мобильного экрана в `RetryMistakePanel` (`0.48 * maxHeight`), шум `stepIdea` и перегруз новыми учебными переключателями** | Авто-зачёт `PRACTICAL_GOOD` при исправлении ошибки; `stepIdea` только на переломных полуходах; `Thinking Ahead` / `+1,-5` / `Woodpecker` вынесены в чистые переключатели режима без захламления стандартного экрана |
| 6 | **Старые партии в БД не имеют `rootCause`, `pawnStructure` и `candidatesJson`, что искажает новую аналитику** | Явно показывать охват `N из M` в UI, детерминированный минимальный backfill по `themeId + comment + fenBefore`, подсказка про переразбор |
| 7 | **Сложность дебага CI и ломка конструкторов `Exercise` в тестах без локального Android SDK** | Новые поля `Exercise` строго в конце со значениями по умолчанию; отдельный androidTest миграции `v5 → v6`; выкатка C++ `MultiPV` (Волна 1) до Room v6 (Волна 3) |

---

## 5. Открытые решения перед началом кодирования (Decision Gate)

Перед переходом к реализации Волны 1 необходимо зафиксировать 5 продуктово-архитектурных решений:

1. **Где живут «уроки множественного выбора плана» (`MULTI_PLAN`)?**
   - *Вариант А (рекомендуется для чистоты БД):* полностью внутри `GameViewScreen` / `RetryMistakePanel` (и не-рейтингового фильтра по `mistakes`), не затрагивая таблицу `exercises` и 11 селекторов тактического тренажёра.
   - *Вариант Б:* отдельный не-рейтинговый `TrainingMode.PLAN_DECISION` со строгой изоляцией в `ExerciseDao` (`WHERE lessonKind = 'TACTICAL'`).
2. **Политика `PRACTICAL_GOOD` (`ALT`) в рейтинговых тактических задачах:**
   - Оставляем режим *Chess Tempo* (**не штрафуем, просим найти более острую главную линию** `Try Again` с объяснением разницы) vs принимаем `PRACTICAL_GOOD` как выполненное решение с пониженным приростом ELO/SM-2?
3. **Запуск `Null-Move Threat Probe` (`depth = 8`):**
   - Только *on-demand* (при открытии карточки ошибки / клике «В чём была угроза?») или также автоматически при пакетном разборе **только критических тихих зевков** (не более +0.2–0.4с на 1 такую ошибку)?
4. **Порог ELO для переключения ICAP-режима (`Guided` vs `Buggy`):**
   - Автоматическая граница (например, `< 1200` / низкий `mastery` по паттерну) с возможностью переключателя «Подсказки: пошаговые / проблемные» в настройках?
5. **Объём стартовой поставки методик обучения (Волны 1–4 vs поэтапное расширение):**
   - Включить в Волны 1–4 весь комплекс (`Thinking Ahead`, `CT-ART Focus Sector`, `PawnStructureClassifier`, `Схемы Шерешевского`, `Self-Diagnosis`, `Тематический спарринг`, `Unlabeled Mix` + опц. `+1/-5` / `Woodpecker <=2 ходов`), **или** сначала выкатить базовый Вариант 3 (идеи + `MultiPV` + `MistakeRootCause` + `IDEA_HINT` + перенос), а специализированные тренажёрные режимы (`Thinking Ahead`, `Woodpecker`, `Тематический спарринг`, полный атлас из 28 структур) вынести в отдельный финишный подэтап Волны 4b?

