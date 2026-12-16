package com.example.ui.theme

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ObsidianGoldPaletteTest {

    @Test
    fun neutralSurfaceAndTextPalette_usesBalancedGrayscaleTones() {
        val neutralPalette = listOf(
            ObsidianVoid,
            DeepNavySurface,
            ElevatedCommandCard,
            HighSurface,
            TextPrimary,
            TextSecondary,
            TextMuted,
            BorderHologram,
            BorderActive
        )

        neutralPalette.forEachIndexed { index, color ->
            assertTrue(
                "Neutral palette entry $index must remain grayscale-balanced",
                abs(color.red - color.green) <= 0.06f &&
                    abs(color.green - color.blue) <= 0.06f &&
                    abs(color.blue - color.red) <= 0.06f
            )
        }
    }

    @Test
    fun brandLegacyAliasesAndSemanticStatuses_matchApprovedTokens() {
        assertEquals(0xFFE6C687.toInt(), BrandAccent.toArgb())
        assertEquals(0xFFD8B992.toInt(), BrandAccentMuted.toArgb())

        assertEquals(0xFFA1A1AA.toInt(), HolographicCyan.toArgb())
        assertEquals(0xFF8E8E98.toInt(), CyanDim.toArgb())
        assertEquals(0xFFB4B4BC.toInt(), ElectricAzure.toArgb())
        assertEquals(0xFFF5F5F7.toInt(), AzureGlow.toArgb())

        assertEquals(0xFF34D399.toInt(), EmeraldNominal.toArgb())
        assertEquals(0xFFFBBF24.toInt(), SovereignAmber.toArgb())
        assertEquals(0xFFFB7185.toInt(), CrimsonAlert.toArgb())
    }
}
