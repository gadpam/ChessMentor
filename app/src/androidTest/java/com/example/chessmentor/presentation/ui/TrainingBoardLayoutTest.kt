package com.example.chessmentor.presentation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.example.chessmentor.presentation.ui.components.screen.TrainingBoardArea
import com.example.chessmentor.presentation.viewmodel.TrainingUiState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class TrainingBoardLayoutTest {
    @get:Rule val ui = createComposeRule()

    @Test fun portraitBodyWiderThanTallKeepsWholeBoardAndScrollableDetails() {
        var solved by mutableStateOf(false)
        ui.setContent {
            Box(Modifier.width(360.dp).height(260.dp)) {
                TrainingBoardArea(
                    uiState = TrainingUiState(
                        isSolved = solved,
                        sourceLabel = "Тактический практикум",
                        patternDisplayName = "Незащищённая фигура",
                        postSolveExplanation = "Ладья забирает фигуру.",
                        solutionSanLine = "1... Rxc5"
                    ),
                    isLandscape = false,
                    boardSlot = { modifier -> Box(modifier.aspectRatio(1f).testTag("board")) }
                )
            }
        }
        ui.onNodeWithTag("board").assertIsDisplayed().assertWidthIsAtLeast(260.dp).assertHeightIsAtLeast(260.dp)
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
}
