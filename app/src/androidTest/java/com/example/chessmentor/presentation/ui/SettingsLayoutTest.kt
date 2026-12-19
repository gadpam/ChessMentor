package com.example.chessmentor.presentation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.chessmentor.domain.session.AppThemeMode
import com.example.chessmentor.presentation.ui.components.screen.ParametersCard
import com.example.chessmentor.presentation.ui.components.screen.EngineSettingsActions
import com.example.chessmentor.presentation.ui.components.screen.PasswordLengthNotice
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SettingsLayoutTest {
    @get:Rule val ui = createComposeRule()

    @Test fun engineSettingsActionsRemainSeparateAtLargeFont() {
        var saved = 0
        var reset = 0
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(280.dp)) {
                    EngineSettingsActions(hasChanges = true, onSave = { saved++ }, onReset = { reset++ })
                }
            }
        }
        ui.onNodeWithText("Сохранить").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        ui.onNodeWithText("По умолчанию").assertIsDisplayed().assertHeightIsAtLeast(48.dp).performClick()
        ui.runOnIdle { assertEquals(1, saved); assertEquals(1, reset) }
    }

    @Test fun passwordLengthNeverClaimsThePasswordIsSecure() {
        ui.setContent { PasswordLengthNotice(12) }
        ui.onNodeWithText("Символов: 12 · длина сама по себе не гарантирует надёжность").assertIsDisplayed()
        ui.onNodeWithText("Надёжный", substring = true).assertDoesNotExist()
    }

    @Test fun boardThemesWrapAtLargeFontAndRemainSelectable() {
        var selected: String? = null
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                    ParametersCard(AppThemeMode.SYSTEM, true, "Классическая", {}, {}, { selected = it })
                }
            }
        }
        for (name in listOf("Классическая", "Синяя", "Зеленая", "Клубная", "Дерево")) {
            ui.onNodeWithText(name).performScrollTo().assertIsDisplayed()
        }
        ui.onNodeWithText("Клубная").performScrollTo().performClick()
        ui.runOnIdle { assertEquals("Клубная", selected) }
        ui.onNodeWithText("Дерево").performScrollTo().performClick()
        ui.runOnIdle { assertEquals("Дерево", selected) }
    }
}
