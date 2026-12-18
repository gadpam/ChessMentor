package com.example.chessmentor.presentation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.chessmentor.presentation.ui.components.screen.ReviewNavigationBar
import com.example.chessmentor.presentation.ui.components.screen.ReviewTopHeaderBar
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ReviewNavigationTest {
    @get:Rule val ui = createComposeRule()

    @Test fun stepAndMomentHaveSeparateActionsAndRareJumpsCloseMenu() {
        val calls = mutableListOf<String>()
        ui.setContent {
            ReviewNavigationBar(7, 32, false, true, true,
                onGoToStart = { calls.add("start") }, onPreviousKeyMoment = { calls.add("previous moment") },
                onGoToPrevious = { calls.add("back") }, onGoToNext = { calls.add("step") },
                onNextKeyMoment = { calls.add("moment") }, onGoToEnd = { calls.add("end") })
        }
        ui.onNodeWithContentDescription("Следующий ход").performClick()
        ui.onNodeWithText("К моменту").performClick()
        for (label in listOf("Предыдущий ключевой момент", "В начало партии", "В конец партии")) {
            ui.onNodeWithContentDescription("Другие переходы").performClick()
            ui.onNodeWithText(label).performClick()
            ui.onNodeWithText(label).assertDoesNotExist()
        }
        ui.runOnIdle { assertEquals(listOf("step", "moment", "previous moment", "start", "end"), calls) }
    }

    @Test fun startPositionWithoutMomentsDoesNotOfferInvalidJumps() {
        ui.setContent { ReviewNavigationBar(-1, 10, false, false, false, {}, {}, {}, {}, {}, {}) }
        ui.onNodeWithContentDescription("Предыдущий ход").assertIsNotEnabled()
        ui.onNodeWithText("К моменту").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Другие переходы").performClick()
        ui.onNodeWithText("В начало партии").assertIsNotEnabled()
        ui.onNodeWithText("Предыдущий ключевой момент").assertIsNotEnabled()
    }
    @Test fun engineToggleExposesStateAndDoesNotChangeOtherActions() {
        var enabled by mutableStateOf(false)
        val calls = mutableListOf<String>()
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(280.dp)) {
                    ReviewTopHeaderBar(isLiveEngineEnabled = enabled, showEngineToggle = true,
                        onNavigateBack = { calls.add("back") }, onFlipBoard = { calls.add("flip") },
                        onToggleEngine = { enabled = !enabled; calls.add("engine") },
                        onOpenSummary = { calls.add("summary") })
                }
            }
        }
        ui.onNodeWithContentDescription("Анализ Stockfish").assertIsOff()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Выключен"))
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        ui.onNodeWithContentDescription("Анализ Stockfish").assertIsOn()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Включён"))
        ui.onNodeWithContentDescription("Перевернуть доску").performClick()
        ui.onNodeWithContentDescription("К сводке анализа").performClick()
        ui.runOnIdle { assertEquals(listOf("engine", "flip", "summary"), calls) }
    }

    @Test fun moveCounterDescribesOriginalGameAndVariationInBothLayouts() {
        var overlay by mutableStateOf(false)
        var scale by mutableStateOf(1f)
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.width(320.dp)) {
                    ReviewNavigationBar(7, 32, overlay, true, true, {}, {}, {}, {}, {}, {})
                }
            }
        }
        fun assertCounter(description: String) {
            ui.onNodeWithText("8/32").assert(
                SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, description))
        }
        assertCounter("Позиция партии, счётчик в полуходах")
        ui.runOnIdle { overlay = true; scale = 2f }
        assertCounter("Позиция партии, открыт вариант; счётчик в полуходах")
    }

}
