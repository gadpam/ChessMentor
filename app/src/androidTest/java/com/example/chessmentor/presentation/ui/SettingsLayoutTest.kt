package com.example.chessmentor.presentation.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.chessmentor.domain.session.AppThemeMode
import com.example.chessmentor.domain.entity.EngineSettings
import com.example.chessmentor.presentation.ui.components.screen.ParametersCard
import com.example.chessmentor.presentation.ui.components.screen.DataBackupCard
import com.example.chessmentor.presentation.ui.components.screen.ProfilesSection
import com.example.chessmentor.presentation.ui.components.screen.SettingsInfo
import com.example.chessmentor.presentation.ui.components.theme.ChessMentorTheme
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

    @Test fun enginePresetSelectionAndEstimateAgreeAfterManualChanges() {
        var settings by mutableStateOf(EngineSettings.default())
        ui.setContent {
            ChessMentorTheme(darkTheme = true) {
                Box(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                    Column {
                        ProfilesSection(settings, availableCores = 2) { settings = it }
                        SettingsInfo(settings, availableCores = 2)
                    }
                }
            }
        }
        ui.onNodeWithText("Стандарт").performScrollTo().assertIsSelected()
        ui.runOnIdle { settings = settings.copy(hashSizeMb = 64) }
        ui.onNodeWithText("Стандарт").performScrollTo().assertIsNotSelected()
        ui.onNodeWithText("• Ручная настройка", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Глубокий").performScrollTo().performClick()
        ui.onNodeWithText("Глубокий").assertIsSelected()
        ui.onNodeWithText("• Глубокий", substring = true).performScrollTo().assertIsDisplayed()
        ui.runOnIdle { assertEquals(2, settings.threads) }
    }

    @Test fun backupActionsStayDistinctAndDisableDuringExportInDarkTheme() {
        var exporting by mutableStateOf(false)
        val actions = mutableListOf<String>()
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                ChessMentorTheme(darkTheme = true) {
                    Box(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                        DataBackupCard("Шахматист", 5, 2, 7, exporting, false,
                            { actions.add("json") }, { actions.add("restore") }, { actions.add("pgn") })
                    }
                }
            }
        }
        ui.onNodeWithText("Сохранить прогресс (.json)").performScrollTo().assertIsEnabled()
            .assertHeightIsAtLeast(48.dp).performClick()
        ui.onNodeWithText("Восстановить в этот профиль (.json)").performScrollTo().assertIsEnabled()
            .assertHeightIsAtLeast(48.dp).performClick()
        ui.onNodeWithText("Только партии (.pgn)").performScrollTo().assertIsEnabled()
            .assertHeightIsAtLeast(48.dp).performClick()
        ui.runOnIdle { assertEquals(listOf("json", "restore", "pgn"), actions); exporting = true }
        ui.onNodeWithText("Восстановить в этот профиль (.json)").performScrollTo().assertIsNotEnabled()
        ui.onNodeWithText("Только партии (.pgn)").performScrollTo().assertIsNotEnabled()
    }

    @Test fun passwordLengthNeverClaimsThePasswordIsSecure() {
        ui.setContent { PasswordLengthNotice(12) }
        ui.onNodeWithText("Символов: 12 · длина сама по себе не гарантирует надёжность").assertIsDisplayed()
        ui.onNodeWithText("Надёжный", substring = true).assertDoesNotExist()
    }

    @Test fun appAndBoardThemesRemainIndependentAtLargeFont() {
        var appTheme by mutableStateOf(AppThemeMode.LIGHT)
        var boardTheme by mutableStateOf("Классическая")
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                ChessMentorTheme(darkTheme = appTheme == AppThemeMode.DARK) {
                    Box(Modifier.width(280.dp).verticalScroll(rememberScrollState())) {
                        ParametersCard(appTheme, true, boardTheme,
                            { appTheme = it }, {}, { boardTheme = it })
                    }
                }
            }
        }
        ui.onNodeWithText("Тёмная").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        ui.onNodeWithText("Тёмная").assertIsSelected()
        ui.onNodeWithText("Классическая").performScrollTo().assertIsSelected()
        ui.onNodeWithText("Клубная").performScrollTo().performClick()
        ui.onNodeWithText("Клубная").assertIsSelected()
        ui.runOnIdle { assertEquals(AppThemeMode.DARK, appTheme); assertEquals("Клубная", boardTheme) }
        ui.onNodeWithText("Светлая").performScrollTo().performClick()
        ui.onNodeWithText("Клубная").performScrollTo().assertIsSelected()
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
