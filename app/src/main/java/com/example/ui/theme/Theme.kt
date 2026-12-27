package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val VaultDarkColorScheme = darkColorScheme(
    primary = Emerald400,
    onPrimary = Obsidian950,
    primaryContainer = Emerald900,
    onPrimaryContainer = Emerald300,
    secondary = Cyan400,
    onSecondary = Obsidian950,
    secondaryContainer = Cyan900,
    onSecondaryContainer = Cyan300,
    tertiary = Amber400,
    onTertiary = Obsidian950,
    tertiaryContainer = Amber950,
    onTertiaryContainer = Amber400,
    background = Obsidian950,
    onBackground = Slate50,
    surface = Obsidian900,
    onSurface = Slate50,
    surfaceVariant = Obsidian850,
    onSurfaceVariant = Slate400,
    surfaceContainerLowest = Obsidian950,
    surfaceContainerLow = Obsidian900,
    surfaceContainer = Obsidian850,
    surfaceContainerHigh = Obsidian800,
    surfaceContainerHighest = Obsidian750,
    outline = Obsidian600,
    outlineVariant = Obsidian750,
    error = Rose400,
    onError = Obsidian950,
    errorContainer = Rose950,
    onErrorContainer = Rose400
)

private val VaultLightColorScheme = lightColorScheme(
    primary = Emerald600,
    onPrimary = PureWhite,
    primaryContainer = Emerald300.copy(alpha = 0.35f),
    onPrimaryContainer = Emerald950,
    secondary = Cyan900,
    onSecondary = PureWhite,
    secondaryContainer = Cyan300.copy(alpha = 0.3f),
    onSecondaryContainer = Cyan900,
    tertiary = Amber500,
    onTertiary = PureWhite,
    tertiaryContainer = Amber400.copy(alpha = 0.25f),
    onTertiaryContainer = Slate900,
    background = Platinum50,
    onBackground = Slate900,
    surface = PureWhite,
    onSurface = Slate900,
    surfaceVariant = Platinum100,
    onSurfaceVariant = Slate500,
    surfaceContainerLowest = PureWhite,
    surfaceContainerLow = Platinum50,
    surfaceContainer = Platinum100,
    surfaceContainerHigh = Platinum200,
    surfaceContainerHighest = Platinum200,
    outline = Slate300,
    outlineVariant = Platinum200,
    error = Rose500,
    onError = PureWhite,
    errorContainer = Rose400.copy(alpha = 0.18f),
    onErrorContainer = Rose950
)

val VaultShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun VaultPassTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) VaultDarkColorScheme else VaultLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = VaultTypography,
        shapes = VaultShapes,
        content = content
    )
}
