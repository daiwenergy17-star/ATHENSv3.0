package com.example.core.hud

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.cloud.FailoverState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class HudSubAgentRole(val displayName: String, val accentHex: Long) {
    RESEARCHER("Researcher", 0xFF00F0FF),
    BUILDER("Builder", 0xFFA855F7),
    SYSTEM_OPS("System Ops", 0xFF10B981),
    VERIFIER("Verifier", 0xFFF59E0B)
}

data class HolographicCard(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val subtitle: String,
    val role: HudSubAgentRole = HudSubAgentRole.SYSTEM_OPS,
    val isCritical: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis()
)

class HolographicCardManager(
    private val maxCards: Int = 6
) {
    private val _cards = MutableStateFlow<List<HolographicCard>>(emptyList())
    val cards: StateFlow<List<HolographicCard>> = _cards.asStateFlow()

    fun pushCard(card: HolographicCard) {
        val updated = (listOf(card) + _cards.value.filterNot { it.id == card.id }).take(maxCards)
        _cards.value = updated
    }

    fun dismissCard(cardId: String) {
        _cards.value = _cards.value.filterNot { it.id == cardId }
    }

    fun clearAll() {
        _cards.value = emptyList()
    }
}

@Composable
fun HolographicHudOverlayCards(
    failoverState: FailoverState,
    cards: List<HolographicCard>,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        CloudStatusHeaderBadge(failoverState = failoverState)

        AnimatedVisibility(
            visible = failoverState.isAlerting && failoverState.lastAlertMessage.isNotBlank(),
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            EmergencyShutdownBanner(message = failoverState.lastAlertMessage)
        }

        cards.forEach { card ->
            HolographicCardItem(card = card)
        }
    }
}

@Composable
private fun CloudStatusHeaderBadge(failoverState: FailoverState) {
    val dotColor = when {
        failoverState.isAlerting -> Color(0xFFEF4444)
        failoverState.isCloudHealthy -> Color(0xFF4ADE80)
        failoverState.isFallbackLocalMode -> Color(0xFFF59E0B)
        else -> Color(0xFFD8B992)
    }
    val statusText = when {
        failoverState.isAlerting -> "PRE-SHUTDOWN ALERT"
        failoverState.isCloudHealthy -> "CLOUD ENGINE ACTIVE"
        failoverState.isFallbackLocalMode -> "LOCAL FALLBACK MODE"
        else -> "ATHENS HUD STANDBY"
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(Color(0xB80F0E0D))
            .border(1.dp, Color(0x73D8B992), RoundedCornerShape(999.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Spacer(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = statusText,
            color = Color(0xFFF5F0E6),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.sp
        )
    }
}

@Composable
private fun EmergencyShutdownBanner(message: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.horizontalGradient(
                    colors = listOf(Color(0x66EF4444), Color(0x55F97316))
                )
            )
            .border(1.dp, Color(0xFFEF4444), RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(
            text = "SYSTEM WATCHDOG ALERT",
            color = Color(0xFFFCA5A5),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = message,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
private fun HolographicCardItem(card: HolographicCard) {
    val accent = if (card.isCritical) Color(0xFFEF4444) else Color(card.role.accentHex)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xB80F0E0D))
            .border(1.dp, accent.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text(
            text = card.role.displayName.uppercase(),
            color = accent,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = card.title,
            color = Color(0xFFF5F0E6),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (card.subtitle.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = card.subtitle,
                color = Color(0xFFA69C8E),
                fontSize = 12.sp
            )
        }
    }
}
