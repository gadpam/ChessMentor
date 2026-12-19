package com.example.chessmentor.presentation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.example.chessmentor.presentation.ui.components.screen.TrainingBoardArea
import com.example.chessmentor.presentation.viewmodel.TrainingUiState
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class TrainingBoardLayoutTest {
    @get:Rule val ui = createComposeRule()

    @Test fun portraitBodyWiderThanTallKeepsWholeBoardAndScrollableDetails() {
        var solved by mutableStateOf(false)
        ui.setContent {
            Box(Modifier.width(360.dp).height(260.dp).testTag("viewport")) {
                TrainingBoardArea(
                    uiState = TrainingUiState(
                        isSolved = solved,
                        sourceLabel = "Тактический практикум",
                        patternDisplayName = "Незащищённая фигура",
                        postSolveExplanation = "Ладья забирает фигуру.",
                        solutionSanLine = "1... Rxc5"
                    ),
                    isLandscape = false,
                    boardSlot = { modifier -> Box(modifier.aspectRatio(1f).testTag("board")) },
                    controlsSlot = { Text("Действие") }
                )
            }
        }
        val viewport = ui.onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        val board = ui.onNodeWithTag("board").assertIsDisplayed().getUnclippedBoundsInRoot()
        val viewportWidth = viewport.right - viewport.left
        val viewportHeight = viewport.bottom - viewport.top
        val boardWidth = board.right - board.left
        val boardHeight = board.bottom - board.top
        assertEquals(viewportWidth.value, boardWidth.value, 0.5f)
        assertEquals(boardWidth.value, boardHeight.value, 0.5f)
        assertTrue(boardHeight > viewportHeight)
        ui.onNodeWithText("Действие").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Решение: 1... Rxc5").assertDoesNotExist()
        ui.runOnIdle { solved = true }
        ui.onNodeWithText("Мотив: Незащищённая фигура").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Решение: 1... Rxc5").performScrollTo().assertIsDisplayed()
    }

    @Test fun actualLandscapePlacesDetailsBesideBoard() {
        ui.setContent {
            Box(Modifier.width(600.dp).height(240.dp)) {
                TrainingBoardArea(
                    uiState = TrainingUiState(sourceLabel = "Тактический практикум"),
                    isLandscape = true,
                    boardSlot = { modifier -> Box(modifier.aspectRatio(1f).testTag("board")) }
                )
            }
        }
        val board = ui.onNodeWithTag("board").assertIsDisplayed().getUnclippedBoundsInRoot()
        val details = ui.onNodeWithText("Тактический практикум").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(details.left >= board.right)
    }
    @Test fun landscapeBoardStaysFixedAndActionsRemainReachableAcrossFeedback() {
        var state by mutableStateOf(TrainingUiState(sourceLabel = "Тактический практикум"))
        ui.setContent {
            Box(Modifier.width(600.dp).height(240.dp)) {
                TrainingBoardArea(
                    uiState = state, isLandscape = true,
                    boardSlot = { modifier -> Box(modifier.aspectRatio(1f).testTag("board")) },
                    controlsSlot = { Text("Действие тренировки") }
                )
            }
        }
        val initial = ui.onNodeWithTag("board").getUnclippedBoundsInRoot()
        assertEquals((initial.right - initial.left).value, (initial.bottom - initial.top).value, 0.5f)
        ui.runOnIdle { state = state.copy(feedbackMessage = "Длинное объяснение. ".repeat(20)) }
        assertEquals(initial, ui.onNodeWithTag("board").getUnclippedBoundsInRoot())
        ui.runOnIdle { state = state.copy(isSolved = true, feedbackMessage = "Решено", solutionSanLine = "1. Nc7+") }
        assertEquals(initial, ui.onNodeWithTag("board").getUnclippedBoundsInRoot())
        ui.onNodeWithText("Действие тренировки").performScrollTo().assertIsDisplayed()
    }

    @Test fun boardGeometryDoesNotChangeWithFeedbackOrControlHeight() {
        var state by mutableStateOf(TrainingUiState())
        ui.setContent {
            Box(Modifier.width(360.dp).height(620.dp)) {
                TrainingBoardArea(
                    uiState = state, isLandscape = false,
                    boardSlot = { modifier -> Box(modifier.aspectRatio(1f).testTag("board")) },
                    controlsSlot = {
                        if (state.isSolved) {
                            Text("Следующая задача", Modifier.height(160.dp))
                        } else {
                            Text("Помощь", Modifier.height(48.dp))
                        }
                    }
                )
            }
        }
        val initial = ui.onNodeWithTag("board").getUnclippedBoundsInRoot()
        ui.runOnIdle { state = state.copy(feedbackMessage = "Неверный ход") }
        assertEquals(initial, ui.onNodeWithTag("board").getUnclippedBoundsInRoot())
        ui.runOnIdle { state = state.copy(feedbackMessage = "Объяснение ошибки. ".repeat(20)) }
        assertEquals(initial, ui.onNodeWithTag("board").getUnclippedBoundsInRoot())
        ui.runOnIdle { state = state.copy(isSolved = true, feedbackMessage = "Решено",
            solutionSanLine = "1... Rxc5", postSolveExplanation = "Разбор решения") }
        assertEquals(initial, ui.onNodeWithTag("board").getUnclippedBoundsInRoot())
        ui.runOnIdle { state = state.copy(isFreeAnalysisMode = true, feedbackMessage = "Анализ") }
        assertEquals(initial, ui.onNodeWithTag("board").getUnclippedBoundsInRoot())
    }

}
