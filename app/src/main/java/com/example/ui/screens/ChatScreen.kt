package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.ScreenshotMonitor
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.ai.ResolvedEngine
import com.example.core.tools.ToolExecutionEvent
import com.example.core.vision.SensoryCortexSnapshot
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import com.example.data.local.ChatMessageEntity
import com.example.data.local.SovereignSettings
import com.example.ui.ChatStreamUiState
import com.example.ui.components.BrainDotsLoader
import com.example.ui.components.CollapsibleToolSummaryPill
import com.example.ui.components.LiveStatusPill
import com.example.ui.components.MarkdownText
import com.example.ui.theme.BorderHologram
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElectricAzure
import com.example.ui.theme.ElevatedCommandCard
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.HighSurface
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary

@Composable
fun ChatScreen(
    messages: List<ChatMessageEntity>,
    streamState: ChatStreamUiState,
    voiceState: VoiceCortexState,
    settings: SovereignSettings,
    onSendPrompt: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onToggleVoiceMic: () -> Unit,
    onStopVoice: () -> Unit,
    onClearHistory: () -> Unit,
    onDismissError: () -> Unit,
    sensorySnapshot: SensoryCortexSnapshot = SensoryCortexSnapshot(),
    onLaunchCameraX: () -> Unit = {},
    onCaptureScreen: () -> Unit = {},
    onClearVisualAttachment: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var inputText by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val isBusy = streamState is ChatStreamUiState.Routing ||
        streamState is ChatStreamUiState.ExecutingTool ||
        streamState is ChatStreamUiState.Streaming

    val bodyTextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 13.sp,
        lineHeight = 20.sp
    )

    LaunchedEffect(messages.size, streamState) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianVoid)
            .imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
        ) {
            // Minimal, clean header bar (ChatGPT / Gemini aesthetic)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(EmeraldNominal, CircleShape)
                    )
                    Text(
                        text = "ATHENS • ${settings.routingPolicy.displayLabel}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        color = TextSecondary
                    )
                }
                IconButton(
                    onClick = onClearHistory,
                    modifier = Modifier
                        .size(40.dp)
                        .testTag("clear_chat_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = stringResource(R.string.cd_clear_chat),
                        tint = TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = BorderHologram.copy(alpha = 0.6f))

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (messages.isEmpty() && streamState is ChatStreamUiState.Idle) {
                    item {
                        EmptyAssistantWelcome(bodyTextStyle = bodyTextStyle)
                    }
                }

                items(messages, key = { it.id }) { msg ->
                    CleanChatMessageRow(message = msg, bodyStyle = bodyTextStyle)
                }

                when (streamState) {
                    is ChatStreamUiState.Routing -> {
                        item {
                            LiveStatusPill(
                                badge = streamState.badge,
                                statusText = streamState.message,
                                accentColor = HolographicCyan,
                                cancelTestTag = "inline_cancel_generation_button",
                                onStopGeneration = onStopGeneration
                            )
                        }
                    }
                    is ChatStreamUiState.ExecutingTool -> {
                        item {
                            LiveStatusPill(
                                badge = streamState.badge,
                                statusText = streamState.friendlyStatus,
                                accentColor = SovereignAmber,
                                cancelTestTag = "inline_cancel_generation_button",
                                onStopGeneration = onStopGeneration
                            )
                        }
                    }
                    is ChatStreamUiState.Streaming -> {
                        item {
                            CleanStreamingAssistantBlock(
                                engine = streamState.engine,
                                partialText = streamState.partialText,
                                toolsUsed = streamState.toolsUsed,
                                bodyStyle = bodyTextStyle,
                                onStopGeneration = onStopGeneration
                            )
                        }
                    }
                    is ChatStreamUiState.Error -> {
                        item {
                            // Bug #3: Auto-dismiss non-fatal error banner after 8 seconds
                            LaunchedEffect(streamState) {
                                kotlinx.coroutines.delay(8000L)
                                onDismissError()
                            }
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = CrimsonAlert.copy(alpha = 0.12f),
                                border = BorderStroke(0.8.dp, CrimsonAlert.copy(alpha = 0.65f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = streamState.message,
                                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = CrimsonAlert,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = onDismissError) {
                                        Text("ปิด", color = CrimsonAlert, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                    ChatStreamUiState.Idle -> Unit
                }
            }

            AnimatedVisibility(visible = voiceState.phase != VoicePhase.IDLE) {
                VoiceCortexBanner(
                    voiceState = voiceState,
                    onStopVoice = onStopVoice
                )
            }

            val pendingVisual = sensorySnapshot.pendingAttachment
            AnimatedVisibility(visible = pendingVisual != null) {
                if (pendingVisual != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = SovereignAmber.copy(alpha = 0.12f),
                        border = BorderStroke(0.75.dp, SovereignAmber.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag("chat_visual_attachment_chip")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "แนบภาพ: ${pendingVisual.label.ifBlank { pendingVisual.sourceType }}",
                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                color = SovereignAmber,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onClearVisualAttachment,
                                modifier = Modifier
                                    .size(28.dp)
                                    .testTag("clear_visual_attachment_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.cd_clear_visual),
                                    tint = SovereignAmber,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Trimmed 3 concise quick prompt pills so chat stays airy and spacious
            AnimatedVisibility(visible = !isBusy && messages.size < 4) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val quickPrompts = listOf(
                        "เช็คสถานะแบตและ RAM",
                        "ตรวจเวลาและบริบทล่าสุด",
                        "เช็ก CI Build ล่าสุด"
                    )
                    quickPrompts.forEachIndexed { idx, promptText ->
                        Surface(
                            onClick = { onSendPrompt(promptText) },
                            shape = RoundedCornerShape(16.dp),
                            color = HighSurface.copy(alpha = 0.65f),
                            border = BorderStroke(0.6.dp, BorderHologram),
                            modifier = Modifier.testTag("quick_prompt_$idx")
                        ) {
                            Text(
                                text = promptText,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = TextSecondary,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }

            // Sleek single-row pill composer (ChatGPT / Gemini ergonomics)
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = DeepNavySurface,
                border = BorderStroke(0.8.dp, BorderHologram),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        placeholder = {
                            Text(
                                text = if (isBusy) "ATHENS กำลังคิด..." else "ถามหรือสั่งงาน ATHENS...",
                                style = bodyTextStyle,
                                color = if (isBusy) SovereignAmber else TextSecondary
                            )
                        },
                        textStyle = bodyTextStyle.copy(color = MaterialTheme.colorScheme.onSurface),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = if (isBusy) ImeAction.None else ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (inputText.isNotBlank() && !isBusy) {
                                    val toSend = inputText
                                    inputText = ""
                                    onSendPrompt(toSend)
                                }
                            }
                        ),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_prompt_input")
                    )

                    val micContainerColor = when (voiceState.phase) {
                        VoicePhase.LISTENING -> EmeraldNominal
                        VoicePhase.SPEAKING -> ElectricAzure
                        VoicePhase.ERROR -> CrimsonAlert
                        else -> Color.Transparent
                    }
                    val micContentColor = when (voiceState.phase) {
                        VoicePhase.LISTENING, VoicePhase.SPEAKING, VoicePhase.ERROR -> ObsidianVoid
                        else -> HolographicCyan
                    }
                    val micIcon = when (voiceState.phase) {
                        VoicePhase.LISTENING -> Icons.Default.GraphicEq
                        VoicePhase.SPEAKING -> Icons.Default.RecordVoiceOver
                        else -> Icons.Default.Mic
                    }

                    IconButton(
                        onClick = onLaunchCameraX,
                        modifier = Modifier
                            .size(48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("chat_camerax_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.PhotoCamera,
                            contentDescription = stringResource(R.string.cd_chat_camerax),
                            tint = SovereignAmber,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    IconButton(
                        onClick = onCaptureScreen,
                        modifier = Modifier
                            .size(48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("chat_screen_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ScreenshotMonitor,
                            contentDescription = stringResource(R.string.cd_chat_screen),
                            tint = if (sensorySnapshot.isScreenProjectionActive) EmeraldNominal else TextSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    FilledIconButton(
                        onClick = onToggleVoiceMic,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = micContainerColor,
                            contentColor = micContentColor
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("voice_mic_button")
                    ) {
                        Icon(
                            imageVector = micIcon,
                            contentDescription = stringResource(R.string.cd_voice_mic),
                            modifier = Modifier.size(19.dp)
                        )
                    }

                    if (isBusy) {
                        FilledIconButton(
                            onClick = onStopGeneration,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = CrimsonAlert,
                                contentColor = MaterialTheme.colorScheme.onError
                            ),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("stop_generation_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.cd_stop_generation),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    } else {
                        FilledIconButton(
                            onClick = {
                                if (inputText.isNotBlank() && !isBusy) {
                                    val toSend = inputText
                                    inputText = ""
                                    onSendPrompt(toSend)
                                }
                            },
                            enabled = inputText.isNotBlank() && !isBusy,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = HolographicCyan,
                                contentColor = ObsidianVoid,
                                disabledContainerColor = HighSurface,
                                disabledContentColor = TextSecondary
                            ),
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("send_prompt_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = stringResource(R.string.cd_send_command),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyAssistantWelcome(bodyTextStyle: androidx.compose.ui.text.TextStyle) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp, horizontal = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BrainDotsLoader(size = 20.dp)
            Text(
                text = "ATHENS พร้อมรับคำสั่งครับนายท่าน",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                color = HolographicCyan
            )
        }
        Text(
            text = "Sovereign Mode เปิดทำงานสมบูรณ์ พร้อมวิเคราะห์ ตรวจแก้โค้ด สั่งงานข้ามแอป และติดตั้ง Plugin อัตโนมัติครับ",
            style = bodyTextStyle,
            color = TextSecondary
        )
    }
}

@Composable
private fun CleanChatMessageRow(
    message: ChatMessageEntity,
    bodyStyle: androidx.compose.ui.text.TextStyle
) {
    val isUser = message.role == "user"
    if (isUser) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Surface(
                shape = RoundedCornerShape(
                    topStart = 18.dp,
                    topEnd = 18.dp,
                    bottomStart = 18.dp,
                    bottomEnd = 4.dp
                ),
                color = ElevatedCommandCard,
                modifier = Modifier.widthIn(max = 520.dp)
            ) {
                Text(
                    text = message.content,
                    style = bodyStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "ATHENS",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp
                    ),
                    color = HolographicCyan
                )
                if (message.engineSource.isNotBlank() || message.toolCallsJson.isNotBlank() || message.latencyMs > 0L) {
                    CollapsibleToolSummaryPill(
                        engineSource = message.engineSource,
                        latencyMs = message.latencyMs,
                        toolCallsJson = message.toolCallsJson
                    )
                }
            }
            MarkdownText(
                markdown = message.content,
                baseStyle = bodyStyle,
                textColor = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun CleanStreamingAssistantBlock(
    engine: ResolvedEngine,
    partialText: String,
    toolsUsed: List<ToolExecutionEvent>,
    bodyStyle: androidx.compose.ui.text.TextStyle,
    onStopGeneration: () -> Unit
) {
    val badge = if (engine == ResolvedEngine.LOCAL_LITERT) "QWEN CODER" else "GEMINI STREAM"
    val statusText = if (toolsUsed.isNotEmpty()) {
        "กำลังสรุปผล (${toolsUsed.size} tools)..."
    } else {
        "กำลังตอบกลับ..."
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(end = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        LiveStatusPill(
            badge = badge,
            statusText = statusText,
            accentColor = if (engine == ResolvedEngine.LOCAL_LITERT) EmeraldNominal else HolographicCyan,
            cancelTestTag = "inline_cancel_streaming_button",
            onStopGeneration = onStopGeneration
        )
        if (partialText.isNotBlank()) {
            MarkdownText(
                markdown = partialText,
                baseStyle = bodyStyle,
                textColor = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun VoiceCortexBanner(
    voiceState: VoiceCortexState,
    onStopVoice: () -> Unit
) {
    val accent = when (voiceState.phase) {
        VoicePhase.LISTENING -> EmeraldNominal
        VoicePhase.THINKING, VoicePhase.RETRYING_CLOUD -> SovereignAmber
        VoicePhase.SPEAKING -> ElectricAzure
        VoicePhase.ERROR -> CrimsonAlert
        VoicePhase.IDLE -> HolographicCyan
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = accent.copy(alpha = 0.10f),
        border = BorderStroke(0.75.dp, accent.copy(alpha = 0.65f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = voiceState.phase.name,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                        color = accent
                    )
                    Text(
                        text = voiceState.errorMessage ?: voiceState.statusDetail,
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                        color = accent
                    )
                }
                TextButton(onClick = onStopVoice) {
                    Text(
                        text = if (voiceState.phase == VoicePhase.SPEAKING) "Mute" else "Stop",
                        color = CrimsonAlert,
                        fontSize = 11.5.sp
                    )
                }
            }
            if (voiceState.phase == VoicePhase.LISTENING) {
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { voiceState.rmsNormalized.coerceIn(0.05f, 1f) },
                    color = EmeraldNominal,
                    modifier = Modifier.fillMaxWidth()
                )
                if (voiceState.partialTranscript.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "“${voiceState.partialTranscript}”",
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
