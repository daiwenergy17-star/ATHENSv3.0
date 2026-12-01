package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.BorderHologram
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.HighSurface
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.PI
import kotlin.math.sin

private data class BrainDotCoord(
    val nx: Float, // normalized 0..1
    val ny: Float, // normalized 0..1
    val phaseOffset: Float
)

// Bilateral cerebral hemisphere dot coordinates forming a subtle looping neural brain silhouette.
private val BRAIN_DOT_NODES = listOf(
    // Left hemisphere outer & inner nodes
    BrainDotCoord(0.32f, 0.22f, 0.0f),
    BrainDotCoord(0.18f, 0.34f, 0.45f),
    BrainDotCoord(0.14f, 0.52f, 0.90f),
    BrainDotCoord(0.20f, 0.70f, 1.35f),
    BrainDotCoord(0.35f, 0.80f, 1.80f),
    BrainDotCoord(0.38f, 0.44f, 0.65f),
    BrainDotCoord(0.36f, 0.61f, 1.15f),
    // Right hemisphere outer & inner nodes
    BrainDotCoord(0.68f, 0.22f, 2.25f),
    BrainDotCoord(0.82f, 0.34f, 2.70f),
    BrainDotCoord(0.86f, 0.52f, 3.15f),
    BrainDotCoord(0.80f, 0.70f, 3.60f),
    BrainDotCoord(0.65f, 0.80f, 4.05f),
    BrainDotCoord(0.62f, 0.44f, 2.95f),
    BrainDotCoord(0.64f, 0.61f, 3.45f)
)

@Composable
fun BrainDotsLoader(
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    primaryColor: Color = HolographicCyan,
    secondaryColor: Color = SovereignAmber
) {
    val transition = rememberInfiniteTransition(label = "brain_dots_transition")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "brain_dots_phase"
    )
    val cd = stringResource(R.string.cd_brain_thinking)

    Canvas(
        modifier = modifier
            .size(size)
            .semantics { contentDescription = cd }
            .testTag("brain_dots_loader")
    ) {
        val w = this.size.width
        val h = this.size.height
        val baseRadius = (minOf(w, h) * 0.068f).coerceAtLeast(1.1f)

        // Subtle corpus callosum synapse bridge between left and right lobes
        drawLine(
            color = primaryColor.copy(alpha = 0.25f),
            start = Offset(w * 0.38f, h * 0.50f),
            end = Offset(w * 0.62f, h * 0.50f),
            strokeWidth = baseRadius * 0.7f
        )

        BRAIN_DOT_NODES.forEach { node ->
            val wave = ((sin((phase - node.phaseOffset).toDouble()) + 1.0) * 0.5).toFloat()
            val dotRadius = baseRadius * (0.72f + wave * 0.62f)
            val color = lerp(primaryColor, secondaryColor, wave)
            val alpha = 0.38f + wave * 0.62f
            drawCircle(
                color = color.copy(alpha = alpha),
                radius = dotRadius,
                center = Offset(node.nx * w, node.ny * h)
            )
        }
    }
}

@Composable
fun LiveStatusPill(
    badge: String,
    statusText: String,
    accentColor: Color = HolographicCyan,
    cancelTestTag: String = "inline_cancel_generation_button",
    onStopGeneration: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = DeepNavySurface.copy(alpha = 0.92f),
        border = BorderStroke(0.75.dp, accentColor.copy(alpha = 0.42f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("live_status_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            BrainDotsLoader(
                size = 20.dp,
                primaryColor = accentColor,
                secondaryColor = SovereignAmber
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = accentColor.copy(alpha = 0.14f)
            ) {
                Text(
                    text = badge,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp
                    ),
                    color = accentColor,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (onStopGeneration != null) {
                IconButton(
                    onClick = onStopGeneration,
                    modifier = Modifier
                        .size(28.dp)
                        .testTag(cancelTestTag)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.cd_stop_generation),
                        tint = CrimsonAlert,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun CollapsibleToolSummaryPill(
    engineSource: String,
    latencyMs: Long,
    toolCallsJson: String,
    modifier: Modifier = Modifier
) {
    val parsedTools = remember(toolCallsJson) { parseToolSummaryList(toolCallsJson) }
    val hasDetails = parsedTools.isNotEmpty() || toolCallsJson.isNotBlank()
    var expanded by rememberSaveable(engineSource, latencyMs, toolCallsJson) { mutableStateOf(false) }

    val engineLabel = when (engineSource.uppercase()) {
        "LOCAL_LITERT" -> "LOCAL QWEN"
        "CLOUD_GEMINI" -> "GEMINI CLOUD"
        else -> engineSource.ifBlank { "ATHENS" }
    }
    val accent = if (engineSource.equals("LOCAL_LITERT", ignoreCase = true)) EmeraldNominal else HolographicCyan
    val latencyLabel = formatLatencyCompact(latencyMs)
    val summaryLabel = buildString {
        append(engineLabel)
        if (latencyLabel.isNotBlank()) {
            append(" • ")
            append(latencyLabel)
        }
        if (parsedTools.isNotEmpty()) {
            append(" • ")
            append("${parsedTools.size} ")
            append(if (parsedTools.size == 1) "tool" else "tools")
        }
    }

    Column(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = HighSurface.copy(alpha = 0.55f),
            border = BorderStroke(0.6.dp, BorderHologram.copy(alpha = 0.7f)),
            modifier = Modifier
                .then(
                    if (hasDetails) {
                        Modifier.clickable { expanded = !expanded }
                    } else {
                        Modifier
                    }
                )
                .testTag("collapsed_tools_pill")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (parsedTools.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Default.Build,
                        contentDescription = null,
                        tint = SovereignAmber,
                        modifier = Modifier.size(11.dp)
                    )
                }
                Text(
                    text = summaryLabel,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontFamily = JetBrainsMonoFontFamily
                    ),
                    color = accent.copy(alpha = 0.9f)
                )
                if (hasDetails) {
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = stringResource(R.string.cd_toggle_tool_details),
                        tint = TextSecondary,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }

        AnimatedVisibility(visible = expanded && hasDetails) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = DeepNavySurface,
                border = BorderStroke(0.6.dp, BorderHologram),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .testTag("expanded_tools_details")
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    if (parsedTools.isNotEmpty()) {
                        parsedTools.forEach { item ->
                            Text(
                                text = "• $item",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.5.sp,
                                    fontFamily = JetBrainsMonoFontFamily
                                ),
                                color = SovereignAmber
                            )
                        }
                    } else {
                        Text(
                            text = toolCallsJson,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.5.sp,
                                fontFamily = JetBrainsMonoFontFamily
                            ),
                            color = TextSecondary
                        )
                    }
                }
            }
        }
    }
}

private fun parseToolSummaryList(raw: String): List<String> {
    val trimmed = raw.trim()
    if (trimmed.isBlank()) return emptyList()
    return runCatching {
        Json.parseToJsonElement(trimmed).jsonArray.mapNotNull { el ->
            el.jsonPrimitive.content
        }
    }.getOrElse {
        listOf(trimmed)
    }
}

private fun formatLatencyCompact(latencyMs: Long): String {
    if (latencyMs <= 0L) return ""
    return if (latencyMs < 1000L) {
        "${latencyMs}ms"
    } else {
        val secs = latencyMs / 1000.0
        String.format(java.util.Locale.US, "%.1fs", secs)
    }
}
