package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val AthensDarkColorScheme = darkColorScheme(
    primary = HolographicCyan,
    onPrimary = ObsidianVoid,
    primaryContainer = ColorTokens.CyanContainer,
    onPrimaryContainer = HolographicCyan,
    secondary = ElectricAzure,
    onSecondary = TextPrimary,
    secondaryContainer = ColorTokens.AzureContainer,
    onSecondaryContainer = AzureGlow,
    tertiary = SovereignAmber,
    onTertiary = ObsidianVoid,
    tertiaryContainer = ColorTokens.AmberContainer,
    onTertiaryContainer = SovereignAmber,
    background = ObsidianVoid,
    onBackground = TextPrimary,
    surface = DeepNavySurface,
    onSurface = TextPrimary,
    surfaceVariant = ElevatedCommandCard,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = ObsidianVoid,
    surfaceContainerLow = DeepNavySurface,
    surfaceContainer = ElevatedCommandCard,
    surfaceContainerHigh = HighSurface,
    outline = BorderHologram,
    outlineVariant = ColorTokens.SubtleDivider,
    error = CrimsonAlert,
    onError = TextPrimary,
    errorContainer = ColorTokens.CrimsonContainer,
    onErrorContainer = CrimsonAlert
)

private object ColorTokens {
    val CyanContainer = androidx.compose.ui.graphics.Color(0xFF073247)
    val AzureContainer = androidx.compose.ui.graphics.Color(0xFF102A56)
    val AmberContainer = androidx.compose.ui.graphics.Color(0xFF3A2A06)
    val CrimsonContainer = androidx.compose.ui.graphics.Color(0xFF3E0F21)
    val SubtleDivider = androidx.compose.ui.graphics.Color(0xFF162744)
}

val AthensShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun AthensTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = AthensDarkColorScheme,
        typography = AthensTypography,
        shapes = AthensShapes,
        content = content
    )
}
