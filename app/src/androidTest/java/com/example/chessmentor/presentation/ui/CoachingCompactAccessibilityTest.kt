package com.example.chessmentor.presentation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.chessmentor.domain.entity.ChessColor
import com.example.chessmentor.presentation.ui.components.screen.RetryMistakePanel
import com.example.chessmentor.presentation.viewmodel.RetryMistakeUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        assertTextLayoutFits("Сохранить к повторению")
        ui.onNodeWithText("Сохранить к повторению").performClick()
        ui.runOnIdle { assertEquals(1, saves); state = state.copy(isSavingRepetition = true) }
        ui.onNodeWithText("Сохраняем позицию...").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        assertTextLayoutFits("Сохраняем позицию...")
        ui.onNodeWithText("Сохранено", substring = true).assertDoesNotExist()
        ui.runOnIdle {
            state = state.copy(isSavingRepetition = false,
                savedRepetitionMessage = "Не удалось подтвердить сохранение позиции")
        }
        ui.onNodeWithText("Не удалось подтвердить сохранение позиции").performScrollTo().assertIsDisplayed()
        assertTextLayoutFits("Не удалось подтвердить сохранение позиции")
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
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        assertTextLayoutFits("Проверить на другой позиции")
        ui.onNodeWithText("Проверить на другой позиции").performClick()
        ui.runOnIdle { assertEquals(1, practice) }
    }

    @Test fun layoutCheckRejectsEllipsizedText() {
        val text = "Длинная подпись для проверки обрезания"
        ui.setContent {
            Text(text, modifier = Modifier.width(40.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val failure = assertThrows(AssertionError::class.java) { assertTextLayoutFits(text) }
        assertTrue("Expected overflow or ellipsis, got: ${failure.message}",
            failure.message?.contains("Text exceeds") == true || failure.message?.contains("Text is ellipsized") == true)
    }

    @Test fun layoutCheckRejectsClippedSingleLineText() {
        val text = "Длинная подпись без переноса"
        ui.setContent {
            Text(text, modifier = Modifier.width(40.dp), maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
        }
        val failure = assertThrows(AssertionError::class.java) { assertTextLayoutFits(text) }
        assertTrue("Expected overflow, got: ${failure.message}", failure.message?.contains("Text exceeds") == true)
    }

    private fun assertTextLayoutFits(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
                assertTrue("Text layout action failed for: $text", action(layouts))
            }
        assertEquals("Expected a measured text layout for: $text", 1, layouts.size)
        val layout = layouts.single()
        val dimensions = "size=${layout.size}, constraints=${layout.layoutInput.constraints}, " +
            "lineWidths=${(0 until layout.lineCount).map { layout.getLineRight(it) - layout.getLineLeft(it) }}"
        // didOverflowWidth compares the paragraph's constraint width, which can
        // exceed the measured text size even when the actual lines fit. Check
        // line bounds instead; allow one pixel for glyph/layout rounding.
        assertFalse("Text exceeds its layout width: $text ($dimensions)",
            (0 until layout.lineCount).any { layout.getLineLeft(it) < -1f || layout.getLineRight(it) > layout.size.width + 1f })
        assertFalse("Text exceeds its layout height: $text ($dimensions)", layout.didOverflowHeight)
        assertFalse("Text is ellipsized: $text ($dimensions)", (0 until layout.lineCount).any(layout::isLineEllipsized))
    }
}
