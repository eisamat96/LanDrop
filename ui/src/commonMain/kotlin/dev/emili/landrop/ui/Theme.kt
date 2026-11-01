package dev.emili.landrop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(primary = Color(0xFF2F5BD3), secondary = Color(0xFF00897B))
private val Dark = darkColorScheme(primary = Color(0xFFB3C5FF), secondary = Color(0xFF80CBC4))

@Composable
fun LanDropTheme(
    dark: Boolean = isSystemInDarkTheme(),
    /** Platform-provided scheme (Material You on Android 12+); falls back to the LanDrop colors. */
    dynamic: ((dark: Boolean) -> ColorScheme)? = null,
    content: @Composable () -> Unit,
) {
    MaterialTheme(colorScheme = dynamic?.invoke(dark) ?: if (dark) Dark else Light, content = content)
}
