package com.example.chessmentor.presentation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.chessmentor.domain.entity.ChessColor
import com.example.chessmentor.presentation.ui.components.screen.RetryMistakePanel
import com.example.chessmentor.presentation.viewmodel.RetryMistakeUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Component-level checks; they do not replace a whole-screen or TalkBack review. */
class CoachingCompactAccessibilityTest {
    @get:Rule val ui = createComposeRule()

    @Test fun retrySaveStatesAreReachableInNarrowLargeTypePanel() {
        var state by mutableStateOf(RetryMistakeUiState(
            targetMoveIndex = 4, moveNumber = 3, moverColor = ChessColor.WHITE,
            isPlayerMistake = true, fenBefore = "", playedSan = "a3",
            expectedBestRaw = "Bb5", expectedBestSan = "Bb5", isSolved = true,
            hintLevel = 1, feedback = "Верно!"
        ))
        var saves = 0
        var next = 0
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                Box(Modifier.width(320.dp).height(400.dp).verticalScroll(rememberScrollState())) {
                    RetryMistakePanel(
                        state = state, onHint = {}, onShowLine = null, onPracticeInTrainer = null,
                        onContinueGame = { next++ }, onCancel = {}, onSaveToRepetition = { saves++ }
                    )
                }
            }
        }
        ui.onNodeWithText("без зачёта самостоятельности", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Сохранить к повторению").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        ui.runOnIdle { assertEquals(1, saves); state = state.copy(isSavingRepetition = true) }
        ui.onNodeWithText("Сохраняем позицию...").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        ui.onNodeWithText("Сохранено", substring = true).assertDoesNotExist()
        ui.runOnIdle {
            state = state.copy(isSavingRepetition = false,
                savedRepetitionMessage = "Не удалось подтвердить сохранение позиции")
        }
        ui.onNodeWithText("Не удалось подтвердить сохранение позиции").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Сохранено", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Дальше").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        ui.runOnIdle { assertEquals(1, next) }
    }

    @Test fun retryMenuAndTargetPracticeAreReachableAtDoubleFontScale() {
        var state by mutableStateOf(RetryMistakeUiState(
            targetMoveIndex = 4, moveNumber = 3, moverColor = ChessColor.WHITE,
            isPlayerMistake = true, fenBefore = "", playedSan = "a3",
            expectedBestRaw = "Bb5", expectedBestSan = "Bb5", feedback = "Найдите ход"
        ))
        var cancels = 0
        var practice = 0
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(320.dp).height(400.dp).verticalScroll(rememberScrollState())) {
                    RetryMistakePanel(
                        state = state, onHint = {}, onShowLine = null, onPracticeInTrainer = null,
                        onContinueGame = {}, onCancel = { cancels++ },
                        onVerifyOnAnotherPosition = { practice++ }
                    )
                }
            }
        }
        ui.onNodeWithText("Проверить на другой позиции").assertDoesNotExist()
        ui.onNodeWithContentDescription("Действия разбора").performScrollTo()
            .assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        ui.onNodeWithText("К партии").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, cancels); state = state.copy(isSolved = true, feedback = "Верно!") }
        ui.onNodeWithText("Проверить на другой позиции").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        ui.runOnIdle { assertEquals(1, practice) }
    }
}
