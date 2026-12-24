package com.tribackup.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** How an app's backup is doing: safe, has a newer version than its backup, or has none. */
class StatusColors(val safe: Color, val updated: Color, val none: Color)

private val DarkStatus = StatusColors(Color(0xFF7FD6C2), Color(0xFFFFBE7A), Color(0xFF6B7885))
private val LightStatus = StatusColors(Color(0xFF0B6B5B), Color(0xFF8A4B00), Color(0xFF8C99A5))

val LocalStatusColors = staticCompositionLocalOf { DarkStatus }

// The same blue on every phone, not the wallpaper's colors.
private val Dark = darkColorScheme(
    primary = Color(0xFF9FC8FF),
    onPrimary = Color(0xFF06305C),
    primaryContainer = Color(0xFF2B4560),
    onPrimaryContainer = Color(0xFFE6EBF0),
    secondary = Color(0xFFB4CAE2),
    onSecondary = Color(0xFF1C3247),
    secondaryContainer = Color(0xFF2B4560),
    onSecondaryContainer = Color(0xFFE6EBF0),
    background = Color(0xFF0F1418),
    onBackground = Color(0xFFE6EBF0),
    surface = Color(0xFF0F1418),
    onSurface = Color(0xFFE6EBF0),
    surfaceVariant = Color(0xFF26313B),
    onSurfaceVariant = Color(0xFFA9B5C0),
    surfaceContainerLowest = Color(0xFF0B0F12),
    surfaceContainerLow = Color(0xFF1A2128),
    surfaceContainer = Color(0xFF1A2128),
    surfaceContainerHigh = Color(0xFF1F272F),
    surfaceContainerHighest = Color(0xFF26313B),
    outline = Color(0xFF84919D),
    outlineVariant = Color(0xFF2C3843),
)

private val Light = lightColorScheme(
    primary = Color(0xFF1E5A9C),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCFE2F8),
    onPrimaryContainer = Color(0xFF0B2E52),
    secondary = Color(0xFF4A6278),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFE2F8),
    onSecondaryContainer = Color(0xFF0B2E52),
    background = Color(0xFFF1F5F9),
    onBackground = Color(0xFF151C22),
    surface = Color(0xFFF1F5F9),
    onSurface = Color(0xFF151C22),
    surfaceVariant = Color(0xFFDFE7EE),
    onSurfaceVariant = Color(0xFF4C5965),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFDFE7EE),
    outline = Color(0xFF6C7984),
    outlineVariant = Color(0xFFDFE7EE),
)

@Composable
fun TriBackupTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalStatusColors provides if (dark) DarkStatus else LightStatus) {
        MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
    }
}
