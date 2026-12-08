package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.autonomous.subagent.SubAgentRunState
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos

val AthensChampagneGold = Color(0xFFD8B992)
val AthensChampagneBright = Color(0xFFE6C687)
val TacticalCyan = AthensChampagneBright // Alias preserved for backwards-compatibility without any cyan/blue
val UserBubbleGlass = Color(0xFF141210).copy(alpha = 0.94f)
private val ChatWarmText = Color(0xFFEDE0CE)
private val ChatWarmMuted = Color(0xFF9C8F7E)
private val ChatObsidianChip = Color(0xFF0E0D0C)
private val ChatBoldWhite = Color(0xFFF7EFE2)

// Normalized (x, y, phaseOffset) coordinates forming a symmetric two-hemisphere brain silhouette.
private val BrainSilhouetteDots: List<Triple<Float, Float, Float>> = listOf(
    // Left hemisphere outer contour
    Triple(0.39f, 0.16f, 0.00f),
    Triple(0.22f, 0.25f, 0.08f),
    Triple(0.14f, 0.44f, 0.16f),
    Triple(0.17f, 0.66f, 0.24f),
    Triple(0.29f, 0.82f, 0.32f),
    Triple(0.42f, 0.74f, 0.40f),
    // Left hemisphere inner cortical node
    Triple(0.34f, 0.46f, 0.48f),
    // Right hemisphere outer contour (mirror)
    Triple(0.61f, 0.16f, 0.50f),
    Triple(0.78f, 0.25f, 0.58f),
    Triple(0.86f, 0.44f, 0.66f),
    Triple(0.83f, 0.66f, 0.74f),
    Triple(0.71f, 0.82f, 0.82f),
    Triple(0.58f, 0.74f, 0.90f),
    // Right hemisphere inner cortical node
    Triple(0.66f, 0.46f, 0.96f)
)

@Composable
fun UserMessageItem(
    message: String,
    modifier: Modifier = Modifier
) {
    val isLongMessage = message.length > 140
    var isExpanded by rememberSaveable(message) { mutableStateOf(false) }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Surface(
            color = UserBubbleGlass,
            border = BorderStroke(0.8.dp, AthensChampagneGold.copy(alpha = 0.24f)),
            shape = RoundedCornerShape(
                topStart = 20.dp,
                topEnd = 6.dp,
                bottomStart = 20.dp,
                bottomEnd = 20.dp
            ),
            modifier = Modifier
                .widthIn(max = 520.dp)
                .animateContentSize()
                .testTag("user_message_bubble")
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.5.sp,
                        lineHeight = 20.sp
                    ),
                    color = ChatWarmText,
                    maxLines = if (isLongMessage && !isExpanded) 4 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis
                )
                if (isLongMessage) {
                    Text(
                        text = if (isExpanded) "ย่อข้อความ" else "ดูเพิ่มเติม",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        ),
                        color = AthensChampagneBright,
                        modifier = Modifier
                            .align(Alignment.End)
                            .clickable { isExpanded = !isExpanded }
                            .padding(vertical = 2.dp, horizontal = 4.dp)
                            .testTag("user_message_expand_toggle")
                    )
                }
            }
        }
    }
}

@Composable
fun AthensMessageItem(
    content: String,
    engineSource: String,
    latencyMs: Long,
    toolCallsJson: String = "",
    modifier: Modifier = Modifier
) {
    val tierLabel = remember(engineSource) {
        when (engineSource.trim().uppercase(Locale.ROOT)) {
            "CLOUD_GEMINI" -> "GEMINI"
            "LOCAL_LITERT" -> "QWEN LOCAL"
            "DUAL_BRAIN" -> "DUAL-BRAIN"
            "SYSTEM" -> "CORE"
            else -> engineSource.ifBlank { "CORE" }
        }
    }
    val durationLabel = remember(latencyMs) {
        when {
            latencyMs <= 0L -> "LIVE"
            latencyMs < 1000L -> "${latencyMs}ms"
            else -> String.format(Locale.US, "%.1fs", latencyMs / 1000.0)
        }
    }
    val parsedTools = remember(toolCallsJson) { parseCompactToolList(toolCallsJson) }
    var showTools by rememberSaveable(toolCallsJson, content.length) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .padding(vertical = 4.dp)
            .testTag("athens_message_item"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Compact Obsidian Matte + Champagne Gold summary chip shown once processing completes
        Surface(
            shape = RoundedCornerShape(50),
            color = ChatObsidianChip,
            border = BorderStroke(0.75.dp, AthensChampagneGold.copy(alpha = 0.28f)),
            modifier = Modifier
                .then(
                    if (parsedTools.isNotEmpty()) {
                        Modifier.clickable { showTools = !showTools }
                    } else {
                        Modifier
                    }
                )
                .testTag("athens_summary_chip")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .background(AthensChampagneBright, CircleShape)
                )
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = AthensChampagneBright, fontWeight = FontWeight.Bold)) {
                            append("ATHENS")
                        }
                        withStyle(SpanStyle(color = ChatWarmMuted)) {
                            append(" • ")
                        }
                        withStyle(SpanStyle(color = ChatBoldWhite, fontWeight = FontWeight.Bold)) {
                            append(tierLabel)
                        }
                        withStyle(SpanStyle(color = ChatWarmMuted)) {
                            append(" • ")
                        }
                        withStyle(SpanStyle(color = AthensChampagneGold.copy(alpha = 0.9f))) {
                            append(durationLabel)
                        }
                    },
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.5.sp,
                        fontFamily = JetBrainsMonoFontFamily,
                        letterSpacing = 0.5.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (parsedTools.isNotEmpty()) {
                    Text(
                        text = "• ${parsedTools.size}t",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold
                        ),
                        color = AthensChampagneBright.copy(alpha = 0.9f)
                    )
                    Icon(
                        imageVector = if (showTools) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = stringResource(R.string.cd_toggle_tool_details),
                        tint = AthensChampagneGold,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        AnimatedVisibility(visible = showTools && parsedTools.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = ChatObsidianChip,
                border = BorderStroke(0.7.dp, AthensChampagneGold.copy(alpha = 0.24f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("expanded_tools_details")
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    parsedTools.forEach { entry ->
                        Text(
                            text = "> $entry",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                fontFamily = JetBrainsMonoFontFamily
                            ),
                            color = AthensChampagneGold
                        )
                    }
                }
            }
        }

        MarkdownText(
            markdown = content,
            baseStyle = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 13.5.sp,
                lineHeight = 20.5.sp
            ),
            textColor = ChatWarmText
        )
    }
}

private val VerboseEnginePrefixRegex = Regex(
    "(?i)\\b(?:GEMINI\\s+ANALYST|QWEN\\s+CODER|DUAL[-\\s]?BRAIN|ATHENS\\s+THINKING)\\b"
)
private val MultiWhitespaceRegex = Regex("\\s{2,}")

fun formatConciseThinkingStatus(raw: String, fallback: String = "กำลังคิด..."): String {
    val cleaned = raw
        .replace(VerboseEnginePrefixRegex, "")
        .replace("ATHENS กำลังประมวลผล", "")
        .replace("กำลังส่งงานให้", "")
        .replace(MultiWhitespaceRegex, " ")
        .trim()
        .trimStart('•', '-', ':', '—')
        .trim()
    return cleaned.ifBlank { fallback }
}

@Composable
fun BrainDotsThinkingIndicator(
    isThinking: Boolean,
    statusSubtitle: String = "",
    @Suppress("UNUSED_PARAMETER")
    onStopGeneration: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (!isThinking) return

    val infiniteTransition = rememberInfiniteTransition(label = "athens_brain_dots")
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "brain_wave_phase"
    )
    val cd = stringResource(R.string.cd_brain_thinking)
    val stepLabel = remember(statusSubtitle) {
        formatConciseThinkingStatus(statusSubtitle, fallback = "กำลังคิด...")
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .padding(vertical = 4.dp)
            .semantics { contentDescription = cd }
            .testTag("brain_dots_thinking_indicator"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Tiny Champagne Gold (#E6C687) dots tracing a 18.dp two-hemisphere brain silhouette
        Canvas(
            modifier = Modifier
                .size(18.dp)
                .testTag("brain_dots_loader")
        ) {
            val w = size.width
            val h = size.height
            val baseRadius = (size.minDimension * 0.056f).coerceAtLeast(1.0f)
            val pulseSpan = size.minDimension * 0.036f

            for ((nx, ny, offset) in BrainSilhouetteDots) {
                val delta = (wavePhase - offset + 1f) % 1f
                val intensity = ((cos(delta * 2.0 * PI) + 1.0) * 0.5).toFloat()
                val alpha = 0.25f + 0.75f * intensity
                val radius = baseRadius + pulseSpan * intensity
                drawCircle(
                    color = AthensChampagneBright.copy(alpha = alpha),
                    radius = radius,
                    center = Offset(w * nx, h * ny)
                )
            }
        }

        Text(
            text = stepLabel,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = AthensChampagneBright,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("brain_thinking_status_text")
        )
    }
}

@Composable
fun SubAgentStatusStrip(
    runState: SubAgentRunState,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!runState.isRunning) return

    val infiniteTransition = rememberInfiniteTransition(label = "athens_sub_agent_dots")
    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sub_agent_wave_phase"
    )
    val label = runState.statusLine.ifBlank {
        val progress = if (runState.totalCount > 0) "${runState.completedCount}/${runState.totalCount}" else "..."
        val agents = runState.activeAgentNames.distinct().take(2).joinToString(" & ")
        if (agents.isNotBlank()) "Sub-Agents $progress • $agents" else "Sub-Agents $progress"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Transparent)
            .padding(horizontal = 20.dp, vertical = 2.dp)
            .testTag("sub_agent_status_strip"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Canvas(
            modifier = Modifier
                .size(16.dp)
                .testTag("sub_agent_brain_dots")
        ) {
            val w = size.width
            val h = size.height
            val baseRadius = (size.minDimension * 0.056f).coerceAtLeast(1.0f)
            val pulseSpan = size.minDimension * 0.036f

            for ((nx, ny, offset) in BrainSilhouetteDots) {
                val delta = (wavePhase - offset + 1f) % 1f
                val intensity = ((cos(delta * 2.0 * PI) + 1.0) * 0.5).toFloat()
                val alpha = 0.25f + 0.75f * intensity
                val radius = baseRadius + pulseSpan * intensity
                drawCircle(
                    color = AthensChampagneBright.copy(alpha = alpha),
                    radius = radius,
                    center = Offset(w * nx, h * ny)
                )
            }
        }

        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            ),
            color = ObsidianTextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .testTag("sub_agent_status_text")
        )

        IconButton(
            onClick = onCancel,
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .size(32.dp)
                .testTag("sub_agent_cancel_button")
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = stringResource(R.string.cd_cancel_sub_agents),
                tint = ObsidianGoldPrimary,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

private fun parseCompactToolList(raw: String): List<String> {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return emptyList()
    return runCatching {
        Json.parseToJsonElement(trimmed).jsonArray.mapNotNull { it.jsonPrimitive.content }
    }.getOrElse {
        listOf(trimmed)
    }
}
