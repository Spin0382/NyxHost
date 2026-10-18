package com.serverbox.ui.theme

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

/**
 * AnvilMC-style dark scheme: pure black canvas, near-black cards and a bright
 * mint accent. No dynamic color machinery, no custom typography tables.
 */
private val ServerBoxColors = darkColorScheme(
    primary = Color(0xFF63E27B),
    onPrimary = Color(0xFF04140A),
    primaryContainer = Color(0xFF123B1D),
    onPrimaryContainer = Color(0xFF9CF2AC),
    secondary = Color(0xFF25302A),
    onSecondary = Color(0xFFCDE8D2),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF4F6F3),
    surface = Color(0xFF131513),
    onSurface = Color(0xFFF4F6F3),
    surfaceVariant = Color(0xFF1D201D),
    onSurfaceVariant = Color(0xFF9EA69E),
    outline = Color(0xFF2E332E),
    error = Color(0xFFE5544B),
    onError = Color(0xFF1A0505),
)

@Composable
fun ServerBoxTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = ServerBoxColors) {
        // Material3 does not provide a default content color, so plain Text outside a
        // Surface would inherit Compose's black default and vanish on our black canvas.
        CompositionLocalProvider(
            LocalContentColor provides ServerBoxColors.onBackground,
            content = content,
        )
    }
}
