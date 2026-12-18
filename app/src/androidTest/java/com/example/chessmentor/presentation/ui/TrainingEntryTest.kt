package com.example.chessmentor.presentation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.chessmentor.domain.training.TrainingMode
import com.example.chessmentor.presentation.ui.components.screen.DailyPuzzleWidget
import com.example.chessmentor.presentation.ui.components.screen.ModePicker
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TrainingEntryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun previewAndButtonOpenUnsolvedDailyNotSession() = checkDailyEntries(isSolved = false)

    @Test fun previewAndButtonReplaySolvedDailyNotSession() = checkDailyEntries(isSolved = true)

    private fun checkDailyEntries(isSolved: Boolean) {
        val opened = mutableListOf<TrainingMode>()
        compose.setContent {
            DailyPuzzleWidget(isSolved = isSolved, onClick = { opened.add(TrainingMode.Daily) },
                onStartSmartSession = { opened.add(TrainingMode.SmartSession) })
        }
        compose.onNodeWithContentDescription("Позиция задачи дня.", substring = true)
            .assertHasClickAction().performTouchInput { click(center) }
        compose.onNodeWithText(if (isSolved) "Повторить задачу" else "Решить задачу дня").performClick()
        compose.onNodeWithText("Начать тренировку").performClick()
        compose.runOnIdle { assertEquals(listOf(TrainingMode.Daily, TrainingMode.Daily, TrainingMode.SmartSession), opened) }
    }

    @Test fun largeTypeKeepsDailyAndSessionAsSeparateActions() {
        val opened = mutableListOf<TrainingMode>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                    DailyPuzzleWidget(
                        onClick = { opened.add(TrainingMode.Daily) },
                        onStartSmartSession = { opened.add(TrainingMode.SmartSession) }
                    )
                }
            }
        }
        compose.onNodeWithText("Решить задачу дня").performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText("Начать тренировку").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(TrainingMode.Daily, TrainingMode.SmartSession), opened) }
    }

    @Test fun topicSelectionChangesModeAndClosesMenu() {
        val expected = TrainingMode.ByTheme(TrainingMode.selectableThemes.first())
        compose.setContent {
            var mode by remember { mutableStateOf<TrainingMode>(TrainingMode.All) }
            ModePicker(mode, dueReviewCount = 0, enabled = true, onSelectMode = { mode = it })
        }
        compose.onNodeWithContentDescription("Сменить режим").performClick()
        compose.onNodeWithContentDescription("По тактической теме — открыть список тем").assertIsDisplayed()
        compose.onNodeWithText("По тактической теме").performScrollTo().performClick()
        compose.onNodeWithText(expected.displayName).performClick()
        compose.onNodeWithText(expected.displayName).assertIsDisplayed()
        compose.onNodeWithText("Назад к режимам").assertDoesNotExist()
    }
}
