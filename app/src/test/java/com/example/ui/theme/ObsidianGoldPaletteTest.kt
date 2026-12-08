package com.example.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsidianGoldPaletteTest {

    @Test
    fun primaryPalette_containsNoBlueDominantColors() {
        val palette = listOf(
            ObsidianVoid,
            DeepNavySurface,
            ElevatedCommandCard,
            HighSurface,
            HolographicCyan,
            CyanDim,
            ElectricAzure,
            AzureGlow,
            SovereignAmber,
            EmeraldNominal,
            CrimsonAlert,
            TextPrimary,
            TextSecondary,
            TextMuted,
            BorderHologram,
            BorderActive
        )

        palette.forEachIndexed { index, color ->
            assertTrue(
                "Palette entry $index must not be blue-dominant (blue <= red)",
                color.blue <= color.red
            )
        }
    }

    @Test
    fun goldAliases_useTheApprovedChampagneAndBronzeValues() {
        assertEquals(0xFFE6C687.toInt(), HolographicCyan.value.toLong().toInt())
        assertEquals(0xFFD8B992.toInt(), CyanDim.value.toLong().toInt())
        assertEquals(0xFFB8965A.toInt(), ElectricAzure.value.toLong().toInt())
        assertEquals(0xFFEDE0CE.toInt(), AzureGlow.value.toLong().toInt())
    }
}
