package com.example.chessmentor.presentation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.chessmentor.presentation.ui.components.BrandEmptyState
import com.example.chessmentor.presentation.ui.components.theme.ChessMentorTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class EmptyStateLayoutTest {
    @get:Rule val ui = createComposeRule()

    @Test fun actionRemainsReachableInShortViewportAtLargeType() {
        var clicks = 0
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                ChessMentorTheme(darkTheme = true) {
                    Box(Modifier.width(280.dp).height(220.dp)) {
                        BrandEmptyState(title = "Партий пока нет", subtitle = "Импортируйте партию, чтобы начать разбор.",
                            onAction = { clicks++ }, actionLabel = "Импортировать партии")
                    }
                }
            }
        }
        ui.onNodeWithText("Импортировать партии").performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).performClick()
        ui.runOnIdle { assertEquals(1, clicks) }
    }

    @Test fun emptyStateWorksInLazyListWithoutNestedUnboundedScroll() {
        var clicks = 0
        ui.setContent {
            LazyColumn {
                item { BrandEmptyState(title = "Пусто", onAction = { clicks++ }, actionLabel = "Открыть") }
            }
        }
        ui.onNodeWithText("Открыть").assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, clicks) }
    }
}
