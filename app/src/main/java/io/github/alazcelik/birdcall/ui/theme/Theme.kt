package io.github.alazcelik.birdcall.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight

// Field-guide palette: forest green, paper, ochre, lake blue.
private val Light = lightColorScheme(
    primary = Color(0xFF2E5E3E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDE8D2),
    onPrimaryContainer = Color(0xFF0B2014),
    secondary = Color(0xFF7A5A1E),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF4E2BC),
    onSecondaryContainer = Color(0xFF2A1C00),
    tertiary = Color(0xFF2F5F78),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCDE6F4),
    onTertiaryContainer = Color(0xFF001E2C),
    background = Color(0xFFF6F3EA),
    onBackground = Color(0xFF1B1D18),
    surface = Color(0xFFF6F3EA),
    onSurface = Color(0xFF1B1D18),
    surfaceVariant = Color(0xFFE2DED1),
    onSurfaceVariant = Color(0xFF4A4F45),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0ECE1),
    surfaceContainer = Color(0xFFEAE6DA),
    surfaceContainerHigh = Color(0xFFE4E0D3),
    surfaceContainerHighest = Color(0xFFDEDACC),
    outline = Color(0xFF7A7F73),
    outlineVariant = Color(0xFFCBC7B9),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9CD3A8),
    onPrimary = Color(0xFF0B3A1C),
    primaryContainer = Color(0xFF1F4A2C),
    onPrimaryContainer = Color(0xFFCDE8D2),
    secondary = Color(0xFFE3C27F),
    onSecondary = Color(0xFF3F2E00),
    secondaryContainer = Color(0xFF5A4310),
    onSecondaryContainer = Color(0xFFF4E2BC),
    tertiary = Color(0xFF9CCBE4),
    onTertiary = Color(0xFF003549),
    tertiaryContainer = Color(0xFF154C63),
    onTertiaryContainer = Color(0xFFCDE6F4),
    background = Color(0xFF111512),
    onBackground = Color(0xFFE3E6DE),
    surface = Color(0xFF111512),
    onSurface = Color(0xFFE3E6DE),
    surfaceVariant = Color(0xFF3F463E),
    onSurfaceVariant = Color(0xFFBFC6BA),
    surfaceContainerLowest = Color(0xFF0C100D),
    surfaceContainerLow = Color(0xFF181D19),
    surfaceContainer = Color(0xFF1C221D),
    surfaceContainerHigh = Color(0xFF232924),
    surfaceContainerHighest = Color(0xFF2D332E),
    outline = Color(0xFF8A9185),
    outlineVariant = Color(0xFF3F463E),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
)

private val base = Typography()
private val AppTypography = Typography(
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
)

/** Monospaced-digit style for live numbers so they don't jump around. */
val TabularNumbers = TextStyle(fontFeatureSettings = "tnum")

/** The spectrogram is always drawn on a dark "night" surface. */
val SpectrogramBackground = Color(0xFF0E1410)

@Composable
fun BirdCallTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = AppTypography, content = content)
}

