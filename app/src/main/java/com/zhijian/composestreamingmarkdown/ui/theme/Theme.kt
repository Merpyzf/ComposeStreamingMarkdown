package com.zhijian.composestreamingmarkdown.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = DarkText,
    onPrimary = Black,
    primaryContainer = DarkSurface,
    onPrimaryContainer = DarkText,
    secondary = DarkMutedText,
    onSecondary = Black,
    background = Black,
    onBackground = DarkText,
    surface = RaisedBlack,
    onSurface = DarkText,
    surfaceVariant = DarkSurface,
    onSurfaceVariant = DarkMutedText,
    surfaceContainer = RaisedBlack,
    surfaceContainerLow = Black,
    surfaceContainerHigh = DarkSurface,
    surfaceContainerHighest = DarkSurface,
    outline = DarkHairline,
    outlineVariant = DarkHairline,
    error = Color(0xFFFFB4AB),
)

private val LightColorScheme = lightColorScheme(
    primary = Ink,
    onPrimary = White,
    primaryContainer = SoftGray,
    onPrimaryContainer = Ink,
    secondary = MutedInk,
    onSecondary = White,
    background = White,
    onBackground = Ink,
    surface = White,
    onSurface = Ink,
    surfaceVariant = SoftWhite,
    onSurfaceVariant = MutedInk,
    surfaceContainer = White,
    surfaceContainerLow = White,
    surfaceContainerHigh = SoftWhite,
    surfaceContainerHighest = SoftGray,
    outline = Hairline,
    outlineVariant = Hairline,
    error = Color(0xFF9B3E35),
)

private val SampleShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(2.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(4.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(4.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
)

@Composable
fun ComposeStreamingMarkdownTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        typography = Typography,
        shapes = SampleShapes,
        content = content,
    )
}
