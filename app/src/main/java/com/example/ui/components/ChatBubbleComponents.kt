package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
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
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale

val AthensChampagneGold = Color(0xFFD8B992)
val TacticalCyan = Color(0xFF00E5FF)
val UserBubbleGlass = Color(0xFF171411).copy(alpha = 0.92f)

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
            border = BorderStroke(0.8.dp, AthensChampagneGold.copy(alpha = 0.22f)),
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
                    color = Color(0xFFEDE0CE),
                    maxLines = if (isLongMessage && !isExpanded) 4 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis
                )
                if (isLongMessage) {
                    Text(
                        text = if (isExpanded) "ย่อข้อความ" else "ดูเพิ่มเติม",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = AthensChampagneGold,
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
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (parsedTools.isNotEmpty()) {
                        Modifier.clickable { showTools = !showTools }
                    } else {
                        Modifier
                    }
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = AthensChampagneGold, fontWeight = FontWeight.Bold)) {
                        append("ATHENS")
                    }
                    withStyle(SpanStyle(color = Color(0xFF6B7280))) {
                        append(" • ")
                    }
                    withStyle(SpanStyle(color = TacticalCyan, fontWeight = FontWeight.SemiBold)) {
                        append(tierLabel)
                    }
                    withStyle(SpanStyle(color = Color(0xFF6B7280))) {
                        append(" • ")
                    }
                    withStyle(SpanStyle(color = AthensChampagneGold.copy(alpha = 0.85f))) {
                        append(durationLabel)
                    }
                },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontFamily = JetBrainsMonoFontFamily,
                    letterSpacing = 0.6.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (parsedTools.isNotEmpty()) {
                Text(
                    text = "• ${parsedTools.size}t",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontFamily = JetBrainsMonoFontFamily
                    ),
                    color = TacticalCyan.copy(alpha = 0.8f)
                )
                Icon(
                    imageVector = if (showTools) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = stringResource(R.string.cd_toggle_tool_details),
                    tint = AthensChampagneGold.copy(alpha = 0.8f),
                    modifier = Modifier.size(14.dp)
                )
            }
        }

        AnimatedVisibility(visible = showTools && parsedTools.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF0F1117),
                border = BorderStroke(0.6.dp, Color(0xFF262B36)),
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
            textColor = Color(0xFFEDE0CE)
        )
    }
}

@Composable
fun BrainDotsThinkingIndicator(
    isThinking: Boolean,
    statusSubtitle: String = "",
    onStopGeneration: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (!isThinking) return

    val infiniteTransition = rememberInfiniteTransition(label = "athens_brain_dots")
    val staggerDelays = remember { listOf(0, 150, 300) }
    val dotOffsets = staggerDelays.map { delayMs ->
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = -6f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(delayMs)
            ),
            label = "dot_offset_$delayMs"
        )
    }
    val dotAlphas = staggerDelays.map { delayMs ->
        infiniteTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(delayMs)
            ),
            label = "dot_alpha_$delayMs"
        )
    }
    val cd = stringResource(R.string.cd_brain_thinking)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .semantics { contentDescription = cd }
            .testTag("brain_dots_thinking_indicator"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "ATHENS กำลังประมวลผล",
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium
            ),
            color = AthensChampagneGold
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.testTag("brain_dots_loader")
        ) {
            dotOffsets.forEachIndexed { idx, offsetState ->
                val alphaState = dotAlphas[idx]
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .graphicsLayer {
                            translationY = offsetState.value
                            alpha = alphaState.value
                        }
                        .background(TacticalCyan, CircleShape)
                )
            }
        }
        if (statusSubtitle.isNotBlank()) {
            Spacer(modifier = Modifier.width(2.dp))
            Text(
                text = statusSubtitle,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = Color(0xFF9CA3AF),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }
        if (onStopGeneration != null) {
            IconButton(
                onClick = onStopGeneration,
                modifier = Modifier
                    .size(28.dp)
                    .testTag("stop_generation_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.cd_stop_generation),
                    tint = Color(0xFFFF5A79),
                    modifier = Modifier.size(15.dp)
                )
            }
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
