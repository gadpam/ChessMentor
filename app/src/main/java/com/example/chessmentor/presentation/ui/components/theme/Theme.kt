package com.example.chessmentor.presentation.ui.components.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.example.chessmentor.domain.session.AppThemeMode

/** Сдержанные формы для общих компонентов приложения. */
internal val MentorShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp)
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFA7CE91),
    onPrimary = Color(0xFF142811),
    primaryContainer = Color(0xFF355239),
    onPrimaryContainer = Color(0xFFE3F5D3),

    secondary = Color(0xFF4F6347),
    onSecondary = Color(0xFFE9E6E1),
    secondaryContainer = Color(0xFF3A3830),
    onSecondaryContainer = Color(0xFFE9E6E1),

    tertiary = Color(0xFF2196F3),
    onTertiary = Color(0xFF15371D),
    tertiaryContainer = Color(0xFF27442D),
    onTertiaryContainer = Color(0xFFD9F5DD),

    background = BackgroundDark,
    onBackground = TextPrimaryDark,

    surface = SurfaceDark,
    surfaceContainerLowest = SurfaceDark,
    surfaceContainerLow = SurfaceDarkElevated,
    surfaceContainer = Color(0xFF302F29),
    surfaceContainerHigh = SurfaceDarkContainer,
    surfaceContainerHighest = Color(0xFF403F36),
    outlineVariant = Color(0xFF565349),
    onSurface = TextPrimaryDark,
    surfaceVariant = Color(0xFF34332C),
    onSurfaceVariant = TextSecondaryDark,
    outline = Color(0xFF817D6D),

    error = Color(0xFFFFB4AB),
    onError = Color(0xFF561D17),
    errorContainer = Color(0xFF561D17),
    onErrorContainer = Color(0xFFFFDAD5)
)

private val LightColorScheme = lightColorScheme(
    primary = PrimaryGreenDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE9D6),
    onPrimaryContainer = Color(0xFF1D380E),

    secondary = Color(0xFF4F6347),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE9E8D8),
    onSecondaryContainer = Color(0xFF1B2B17),

    tertiary = Color(0xFF2196F3),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD6F3DC),
    onTertiaryContainer = Color(0xFF0E2B17),

    background = BackgroundLight,
    onBackground = TextPrimaryLight,

    surface = SurfaceLight,
    surfaceContainerLowest = Color(0xFFFFFAED),
    surfaceContainerLow = Color(0xFFF2EBD9),
    surfaceContainer = Color(0xFFEDE6D2),
    surfaceContainerHigh = Color(0xFFE7DECA),
    surfaceContainerHighest = Color(0xFFE0D7C2),
    outlineVariant = Color(0xFFC4BAA3),
    onSurface = TextPrimaryLight,
    surfaceVariant = Color(0xFFECE4D0),
    onSurfaceVariant = Color(0xFF575345),
    outline = Color(0xFF8B826F),

    error = Color(0xFFD32F2F),
    onError = Color.White,
    errorContainer = Color(0xFFFFE2DE),
    onErrorContainer = Color(0xFF410002)
)

@Composable
fun ChessMentorTheme(
    themeMode: AppThemeMode = AppThemeMode.DARK,
    darkTheme: Boolean = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    },
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val view = LocalView.current

    if (!view.isInEditMode) {
        DisposableEffect(view) {
            val activity = view.context.findActivity()
            if (activity != null) {
                val window = activity.window
                WindowCompat.setDecorFitsSystemWindows(window, false)
                @Suppress("DEPRECATION")
                window.statusBarColor = Color.Transparent.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = Color.Transparent.toArgb()
            }
            onDispose { }
        }
        DisposableEffect(view, darkTheme) {
            val activity = view.context.findActivity()
            if (activity != null) {
                val insetsController = WindowCompat.getInsetsController(activity.window, view)
                insetsController.isAppearanceLightStatusBars = !darkTheme
                insetsController.isAppearanceLightNavigationBars = !darkTheme
            }
            onDispose { }
        }
    }

    CompositionLocalProvider(LocalChessPalette provides if (darkTheme) DarkChessPalette else LightChessPalette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MentorTypography,
            shapes = MentorShapes,
            content = content
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
