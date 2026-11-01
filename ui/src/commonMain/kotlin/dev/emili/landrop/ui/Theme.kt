package dev.emili.landrop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Desktop (and Android < 12) palette: indigo primary, teal tertiary for links / received
private val Light = lightColorScheme(
    primary = Color(0xFF3F51C6), onPrimary = Color.White, primaryContainer = Color(0xFFDEE0FF), onPrimaryContainer = Color(0xFF0F1A6E),
    secondary = Color(0xFF5B5D72), secondaryContainer = Color(0xFFE0E0F9), onSecondaryContainer = Color(0xFF181A2C),
    tertiary = Color(0xFF00696B), tertiaryContainer = Color(0xFF9CF1F2), onTertiaryContainer = Color(0xFF002020),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainer = Color(0xFFF0EFF7), surfaceContainerHigh = Color(0xFFEAE9F2),
)
private val Dark = darkColorScheme(
    primary = Color(0xFFBAC3FF), onPrimary = Color(0xFF15237E), primaryContainer = Color(0xFF2E3BA6), onPrimaryContainer = Color(0xFFDEE0FF),
    secondary = Color(0xFFC4C4DD), secondaryContainer = Color(0xFF434659), onSecondaryContainer = Color(0xFFE0E0F9),
    tertiary = Color(0xFF80D4D6), tertiaryContainer = Color(0xFF004F51), onTertiaryContainer = Color(0xFF9CF1F2),
    surfaceContainerLowest = Color(0xFF0E0E13), surfaceContainer = Color(0xFF1E1F25), surfaceContainerHigh = Color(0xFF292A2F),
)

@Composable
fun LanDropTheme(
    dark: Boolean = isSystemInDarkTheme(),
    /** Platform-provided scheme (Material You on Android 12+); falls back to the LanDrop colors. */
    dynamic: ((dark: Boolean) -> ColorScheme)? = null,
    content: @Composable () -> Unit,
) {
    MaterialExpressiveTheme(
        colorScheme = dynamic?.invoke(dark) ?: if (dark) Dark else Light,
        motionScheme = MotionScheme.expressive(),
        content = content,
    )
}
