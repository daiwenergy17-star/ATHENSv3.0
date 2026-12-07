package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val AthensDarkColorScheme = darkColorScheme(
    primary = SovereignAmber,
    onPrimary = ObsidianVoid,
    primaryContainer = ColorTokens.AmberContainer,
    onPrimaryContainer = SovereignAmber,
    secondary = HolographicCyan,
    onSecondary = ObsidianVoid,
    secondaryContainer = ColorTokens.CyanContainer,
    onSecondaryContainer = HolographicCyan,
    tertiary = EmeraldNominal,
    onTertiary = ObsidianVoid,
    tertiaryContainer = ColorTokens.EmeraldContainer,
    onTertiaryContainer = EmeraldNominal,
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
    val CyanContainer = androidx.compose.ui.graphics.Color(0xFF18343A)
    val AzureContainer = androidx.compose.ui.graphics.Color(0xFF22252B)
    val AmberContainer = androidx.compose.ui.graphics.Color(0xFF2B2217)
    val EmeraldContainer = androidx.compose.ui.graphics.Color(0xFF142E22)
    val CrimsonContainer = androidx.compose.ui.graphics.Color(0xFF3A2028)
    val SubtleDivider = androidx.compose.ui.graphics.Color(0xFF26211B)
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
