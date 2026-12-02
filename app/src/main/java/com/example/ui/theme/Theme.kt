package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private val HamrohDarkColorScheme = darkColorScheme(
    primary = CyanPulse,
    onPrimary = Color(0xFF00242D),
    primaryContainer = CyanContainerDark,
    onPrimaryContainer = OnCyanContainerDark,
    secondary = TelegramSky,
    onSecondary = Color(0xFF001E2E),
    secondaryContainer = TelegramSkyContainerDark,
    onSecondaryContainer = OnTelegramSkyContainerDark,
    tertiary = AmberConfirm,
    onTertiary = Color(0xFF2E1800),
    tertiaryContainer = AmberContainerDark,
    onTertiaryContainer = OnAmberContainerDark,
    background = MidnightDeep,
    onBackground = Color(0xFFEBF2FF),
    surface = MidnightSurface,
    onSurface = Color(0xFFEBF2FF),
    surfaceVariant = MidnightSurfaceHigh,
    onSurfaceVariant = Color(0xFFA7B6D4),
    surfaceContainerLowest = MidnightDeep,
    surfaceContainerLow = MidnightSurface,
    surfaceContainer = MidnightSurfaceHigh,
    surfaceContainerHigh = MidnightSurfaceHighest,
    outline = MidnightOutline,
    outlineVariant = Color(0xFF202C49),
    error = ErrorCoral,
    onError = Color(0xFF3E0509),
    errorContainer = ErrorContainerDark,
    onErrorContainer = Color(0xFFFFDAD6)
)

private val HamrohLightColorScheme = lightColorScheme(
    primary = CyanDeep,
    onPrimary = Color.White,
    primaryContainer = CyanContainerLight,
    onPrimaryContainer = OnCyanContainerLight,
    secondary = TelegramSky,
    onSecondary = Color.White,
    secondaryContainer = TelegramSkyContainerLight,
    onSecondaryContainer = OnTelegramSkyContainerLight,
    tertiary = AmberConfirm,
    onTertiary = Color.White,
    tertiaryContainer = AmberContainerLight,
    onTertiaryContainer = OnAmberContainerLight,
    background = DaylightBackground,
    onBackground = Color(0xFF0F172A),
    surface = DaylightSurface,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = DaylightSurfaceHigh,
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = DaylightBackground,
    surfaceContainerLow = DaylightSurface,
    surfaceContainer = DaylightSurfaceHigh,
    outline = DaylightOutline,
    outlineVariant = Color(0xFFE2E8F0)
)

val HamrohShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun HamrohTheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> HamrohDarkColorScheme
        else -> HamrohLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = HamrohTypography,
        shapes = HamrohShapes,
        content = content
    )
}
