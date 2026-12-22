package com.example.core.hud

import com.example.core.cloud.CloudSyncService
import com.example.core.cloud.FailoverState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HolographicCardManagerTest {

    @Test
    fun pushCardUpsertsByIdAndRespectsMaxCards() {
        val manager = HolographicCardManager(maxCards = 3)

        manager.pushCard(
            HolographicCard(
                id = "card-1",
                title = "Initial Researcher Task",
                subtitle = "Scanning sources",
                role = HudSubAgentRole.RESEARCHER
            )
        )
        manager.pushCard(
            HolographicCard(
                id = "card-2",
                title = "Builder Pipeline",
                subtitle = "Compiling module",
                role = HudSubAgentRole.BUILDER
            )
        )
        manager.pushCard(
            HolographicCard(
                id = "card-1",
                title = "Updated Researcher Task",
                subtitle = "Completed synthesis",
                role = HudSubAgentRole.RESEARCHER
            )
        )

        assertEquals(2, manager.cards.value.size)
        assertEquals("card-1", manager.cards.value.first().id)
        assertEquals("Updated Researcher Task", manager.cards.value.first().title)

        manager.pushCard(HolographicCard(id = "card-3", title = "Ops Check", subtitle = "Nominal", role = HudSubAgentRole.SYSTEM_OPS))
        manager.pushCard(HolographicCard(id = "card-4", title = "Verifier Gate", subtitle = "Passed", role = HudSubAgentRole.VERIFIER))

        assertEquals(3, manager.cards.value.size)
        assertEquals(listOf("card-4", "card-3", "card-1"), manager.cards.value.map { it.id })
    }

    @Test
    fun dismissCardAndClearAllUpdateStateFlow() {
        val manager = HolographicCardManager()
        manager.pushCard(HolographicCard(id = "c1", title = "Card 1", subtitle = "Sub 1"))
        manager.pushCard(HolographicCard(id = "c2", title = "Card 2", subtitle = "Sub 2"))

        manager.dismissCard("c1")
        assertEquals(1, manager.cards.value.size)
        assertEquals("c2", manager.cards.value.first().id)

        manager.clearAll()
        assertTrue(manager.cards.value.isEmpty())
    }

    @Test
    fun fourSubAgentRolesExposeExpectedDisplayNamesAndColors() {
        val roles = HudSubAgentRole.values()
        assertEquals(4, roles.size)

        assertEquals("Researcher", HudSubAgentRole.RESEARCHER.displayName)
        assertEquals(0xFF00F0FF, HudSubAgentRole.RESEARCHER.accentHex)

        assertEquals("Builder", HudSubAgentRole.BUILDER.displayName)
        assertEquals(0xFFA855F7, HudSubAgentRole.BUILDER.accentHex)

        assertEquals("System Ops", HudSubAgentRole.SYSTEM_OPS.displayName)
        assertEquals(0xFF10B981, HudSubAgentRole.SYSTEM_OPS.accentHex)

        assertEquals("Verifier", HudSubAgentRole.VERIFIER.displayName)
        assertEquals(0xFFF59E0B, HudSubAgentRole.VERIFIER.accentHex)
    }

    @Test
    fun preShutdownAlertCardAndFailoverStateReflectCriticalMode() {
        val manager = HolographicCardManager()
        val failoverState = FailoverState(
            isMonitoring = true,
            isCloudHealthy = false,
            isFallbackLocalMode = true,
            isAlerting = true,
            lastAlertType = CloudSyncService.TYPE_PRE_SHUTDOWN_ALERT,
            lastAlertMessage = "Cloud Engine กำลังจะปิดตัวหรือสเกลลง"
        )

        manager.pushCard(
            HolographicCard(
                id = "cloud-alert-${CloudSyncService.TYPE_PRE_SHUTDOWN_ALERT}",
                title = "Cloud Engine Watchdog Alert",
                subtitle = failoverState.lastAlertMessage,
                role = HudSubAgentRole.SYSTEM_OPS,
                isCritical = true
            )
        )

        val alertCard = manager.cards.value.single()
        assertTrue(alertCard.isCritical)
        assertEquals("Cloud Engine Watchdog Alert", alertCard.title)
        assertEquals("Cloud Engine กำลังจะปิดตัวหรือสเกลลง", alertCard.subtitle)
        assertTrue(failoverState.isAlerting)
        assertTrue(failoverState.isFallbackLocalMode)
        assertFalse(failoverState.isCloudHealthy)
    }
}
