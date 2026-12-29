package com.example.bleheartratebridge.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = HeartRed,
    onPrimary = Color.White,
    primaryContainer = HeartRedContainer,
    onPrimaryContainer = HeartRedOnContainer,
    secondary = HealthTeal,
    onSecondary = Color.White,
    secondaryContainer = HealthTealContainer,
    onSecondaryContainer = Color(0xFF00201C),
    background = LightBackground,
    surface = LightSurface
)

private val DarkColors = darkColorScheme(
    primary = HeartRedDark,
    onPrimary = Color(0xFF410002),
    primaryContainer = Color(0xFF7A1C1B),
    onPrimaryContainer = HeartRedContainer,
    secondary = Color(0xFF4DB6AC),
    onSecondary = Color(0xFF003731),
    background = DarkBackground,
    surface = DarkSurface
)

@Composable
fun BleHeartRateBridgeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        content = content
    )
}
