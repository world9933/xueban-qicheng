package com.example.studyrpg.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF246BFD), onPrimary = Color.White,
    primaryContainer = Color(0xFFE0EAFF), onPrimaryContainer = Color(0xFF1645A4),
    secondary = Color(0xFF4F8877), secondaryContainer = Color(0xFFDFEDE4),
    onSecondaryContainer = Color(0xFF315D50), tertiary = Color(0xFFB17745),
    background = Color(0xFFF4F7FB), onBackground = Color(0xFF17324D),
    surface = Color(0xFFFCFDFE), onSurface = Color(0xFF17324D),
    surfaceContainer = Color(0xFFEAF0F4), surfaceContainerLow = Color(0xFFF8FBFD),
    surfaceContainerHigh = Color(0xFFE2E9EE), surfaceContainerHighest = Color(0xFFDFE7EC),
    surfaceVariant = Color(0xFFE9EEF4), onSurfaceVariant = Color(0xFF5E7185),
    outline = Color(0xFF92A2B3), outlineVariant = Color(0xFFDCE5ED),
)
private val Dark = darkColorScheme(
    primary = Color(0xFFADC8FF), onPrimary = Color(0xFF153C81),
    primaryContainer = Color(0xFF204D9C), onPrimaryContainer = Color(0xFFDCE7FF),
    secondary = Color(0xFFA4D4BC), secondaryContainer = Color(0xFF294A40),
    onSecondaryContainer = Color(0xFFD6EBDF), tertiary = Color(0xFFFFC18B),
    background = Color(0xFF111D2B), onBackground = Color(0xFFEAF1F7),
    surface = Color(0xFF182839), onSurface = Color(0xFFEAF1F7),
    surfaceContainer = Color(0xFF1B2E40), surfaceContainerLow = Color(0xFF172838),
    surfaceContainerHigh = Color(0xFF263A4E), surfaceContainerHighest = Color(0xFF2E445A),
    surfaceVariant = Color(0xFF22374B), onSurfaceVariant = Color(0xFFB3C3D2),
    outline = Color(0xFF849BAD), outlineVariant = Color(0xFF32485A),
)
@Composable fun StudyPalTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
