package com.example.chessmentor.presentation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.example.chessmentor.presentation.ui.components.screen.ReviewBoardLayout
import com.example.chessmentor.presentation.ui.components.theme.ChessMentorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ReviewBoardLayoutTest {
    @get:Rule val ui = createComposeRule()

    @Test fun narrowAndShortLayoutsKeepOneStripAndSquareBoardInDarkTheme() {
        var shortLayout by mutableStateOf(false)
        ui.setContent {
            ChessMentorTheme(darkTheme = true) {
                ReviewBoardLayout(0, false,
                    Modifier.width(if (shortLayout) 360.dp else 280.dp)
                        .height(if (shortLayout) 180.dp else 380.dp)) { modifier ->
                    Box(modifier.testTag("review-board"))
                }
            }
        }
        fun checkLayout() {
            val board = ui.onNodeWithTag("review-board").assertIsDisplayed().getUnclippedBoundsInRoot()
            ui.onAllNodesWithContentDescription("Оценка позиции: +0.0").assertCountEquals(1)
            val bar = ui.onNodeWithContentDescription("Оценка позиции: +0.0").getUnclippedBoundsInRoot()
            assertTrue(bar.right <= board.left)
            assertTrue(bar.right - bar.left <= 30.dp)
            assertEquals((board.right - board.left).value, (board.bottom - board.top).value, 0.5f)
        }
        checkLayout()
        ui.runOnIdle { shortLayout = true }
        checkLayout()
    }

    @Test fun singleEvaluationStripStaysBesideSquareBoardWhenPositionChanges() {
        var score by mutableStateOf<Int?>(null)
        var flipped by mutableStateOf(false)
        ui.setContent {
            ChessMentorTheme {
                ReviewBoardLayout(score, flipped, Modifier.size(280.dp)) { modifier ->
                    Box(modifier.testTag("review-board"))
                }
            }
        }
        val board = ui.onNodeWithTag("review-board").assertIsDisplayed().getUnclippedBoundsInRoot()
        val bar = ui.onNodeWithContentDescription("Оценка позиции недоступна")
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(bar.right <= board.left)
        assertTrue(bar.right - bar.left <= 30.dp)
        assertEquals((board.right - board.left).value, (board.bottom - board.top).value, 0.5f)
        ui.runOnIdle { score = 80; flipped = true }
        ui.onNodeWithContentDescription("Оценка позиции: +0.8").assertIsDisplayed()
        assertEquals(board, ui.onNodeWithTag("review-board").getUnclippedBoundsInRoot())
    }
}
