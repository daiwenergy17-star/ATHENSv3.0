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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.ScreenshotMonitor
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.tools.ToolExecutionEvent
import com.example.core.vision.SensoryCortexSnapshot
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import com.example.data.local.ChatMessageEntity
import com.example.data.local.SovereignSettings
import com.example.ui.ChatStreamUiState
import com.example.ui.components.HolographicCard
import com.example.ui.components.MarkdownText
import com.example.ui.components.StatusPill
import com.example.ui.theme.BorderHologram
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElectricAzure
import com.example.ui.theme.ElevatedCommandCard
import com.example.ui.theme.EmeraldNominal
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

    LaunchedEffect(messages.size, streamState) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DeepNavySurface)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StatusPill(
                        label = settings.routingPolicy.displayLabel,
                        color = HolographicCyan
                    )
                    StatusPill(
                        label = "TOOLS: AUTO",
                        color = EmeraldNominal
                    )
                }
                IconButton(
                    onClick = onClearHistory,
                    modifier = Modifier.testTag("clear_chat_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = stringResource(R.string.cd_clear_chat),
                        tint = TextSecondary
                    )
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (messages.isEmpty() && streamState is ChatStreamUiState.Idle) {
                    item {
                        HolographicCard(
                            modifier = Modifier.fillMaxWidth(),
                            isHighlighted = true
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Psychology,
                                    contentDescription = null,
                                    tint = HolographicCyan,
                                    modifier = Modifier.size(28.dp)
                                )
                                Column {
                                    Text(
                                        text = "ATHENS พร้อมรับคำสั่งครับนายท่าน",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = HolographicCyan
                                    )
                                    Text(
                                        text = "Sovereign Mode เปิดทำงานเต็มรูปแบบแล้ว ผมสามารถวิเคราะห์ข้อมูล ตรวจสอบ Telemetry เครื่อง และรัน Tools อัตโนมัติได้ทันทีครับ",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }

                items(messages, key = { it.id }) { msg ->
                    ChatBubble(message = msg)
                }

                when (streamState) {
                    is ChatStreamUiState.Routing -> {
                        item {
                            LivePipelineIndicator(
                                label = streamState.message,
                                tools = emptyList(),
                                onStopGeneration = onStopGeneration
                            )
                        }
                    }
                    is ChatStreamUiState.ExecutingTool -> {
                        item {
                            LivePipelineIndicator(
                                label = "Executing Sovereign Tool: ${streamState.toolName}...",
                                tools = streamState.toolsSoFar,
                                onStopGeneration = onStopGeneration
                            )
                        }
                    }
                    is ChatStreamUiState.Streaming -> {
                        item {
                            StreamingAssistantBubble(
                                engineName = streamState.engine.name,
                                partialText = streamState.partialText,
                                toolsUsed = streamState.toolsUsed,
                                onStopGeneration = onStopGeneration
                            )
                        }
                    }
                    is ChatStreamUiState.Error -> {
                        item {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = CrimsonAlert.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, CrimsonAlert),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = streamState.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = CrimsonAlert,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = onDismissError) {
                                        Text("Dismiss", color = CrimsonAlert)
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
                        shape = RoundedCornerShape(10.dp),
                        color = SovereignAmber.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, SovereignAmber.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag("chat_visual_attachment_chip")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Sensory Attached: ${pendingVisual.label.ifBlank { pendingVisual.sourceType }}",
                                style = MaterialTheme.typography.labelMedium,
                                color = SovereignAmber,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onClearVisualAttachment,
                                modifier = Modifier
                                    .size(32.dp)
                                    .testTag("clear_visual_attachment_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.cd_clear_visual),
                                    tint = SovereignAmber,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = !isBusy) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val quickPrompts = listOf(
                        "เช็คสถานะแบตเตอรี่และ RAM ตอนนี้",
                        "ตอนนี้เวลาและวันที่เท่าไหร่",
                        "แปลงอุณหภูมิ 39.5 C to F",
                        "ตรวจสอบ Audit Log ล่าสุด",
                        "สรุปบริบทล่าสุดและแจ้งเตือนสำคัญให้หน่อย"
                    )
                    quickPrompts.forEachIndexed { idx, promptText ->
                        AssistChip(
                            onClick = { onSendPrompt(promptText) },
                            label = { Text(promptText, style = MaterialTheme.typography.bodySmall) },
                            modifier = Modifier.testTag("quick_prompt_$idx")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DeepNavySurface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = {
                        Text(
                            text = if (isBusy) "กำลังประมวลผล... กด Cancel เพื่อยกเลิก" else "สั่งงาน ATHENS ได้เลยครับนายท่าน...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isBusy) SovereignAmber else TextSecondary
                        )
                    },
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
                        focusedBorderColor = HolographicCyan,
                        unfocusedBorderColor = BorderHologram,
                        focusedContainerColor = ObsidianVoid,
                        unfocusedContainerColor = ObsidianVoid
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_prompt_input")
                )

                val micContainerColor = when (voiceState.phase) {
                    VoicePhase.LISTENING -> EmeraldNominal
                    VoicePhase.SPEAKING -> ElectricAzure
                    VoicePhase.ERROR -> CrimsonAlert
                    else -> ElevatedCommandCard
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
                FilledIconButton(
                    onClick = onLaunchCameraX,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = ElevatedCommandCard,
                        contentColor = SovereignAmber
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("chat_camerax_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.PhotoCamera,
                        contentDescription = stringResource(R.string.cd_chat_camerax)
                    )
                }

                FilledIconButton(
                    onClick = onCaptureScreen,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = ElevatedCommandCard,
                        contentColor = if (sensorySnapshot.isScreenProjectionActive) EmeraldNominal else HolographicCyan
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .minimumInteractiveComponentSize()
                        .testTag("chat_screen_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.ScreenshotMonitor,
                        contentDescription = stringResource(R.string.cd_chat_screen)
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
                        contentDescription = stringResource(R.string.cd_voice_mic)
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
                            contentDescription = stringResource(R.string.cd_stop_generation)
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
                            contentColor = ObsidianVoid
                        ),
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("send_prompt_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = stringResource(R.string.cd_send_command)
                        )
                    }
                }
            }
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
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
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
                    StatusPill(label = voiceState.phase.name, color = accent)
                    Text(
                        text = voiceState.errorMessage ?: voiceState.statusDetail,
                        style = MaterialTheme.typography.labelMedium,
                        color = accent
                    )
                }
                TextButton(onClick = onStopVoice) {
                    Text(
                        text = if (voiceState.phase == VoicePhase.SPEAKING) "Mute" else "Stop",
                        color = CrimsonAlert
                    )
                }
            }
            if (voiceState.phase == VoicePhase.LISTENING) {
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { voiceState.rmsNormalized.coerceIn(0.05f, 1f) },
                    color = EmeraldNominal,
                    modifier = Modifier.fillMaxWidth()
                )
                if (voiceState.partialTranscript.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "“${voiceState.partialTranscript}”",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            } else if (voiceState.phase == VoicePhase.SPEAKING) {
                Text(
                    text = "แตะปุ่ม Mic เพื่อพูดแทรก (Barge-in) ได้ทันทีครับนายท่าน",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
            }
        }
    }
}

@Composable
private fun ChatBubble(message: ChatMessageEntity) {
    val isUser = message.role == "user"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp
            ),
            color = if (isUser) ElectricAzure.copy(alpha = 0.24f) else ElevatedCommandCard,
            border = BorderStroke(
                width = 1.dp,
                color = if (isUser) ElectricAzure.copy(alpha = 0.6f) else BorderHologram
            ),
            modifier = Modifier.widthIn(max = 540.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isUser) "นายท่าน" else "ATHENS",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isUser) ElectricAzure else HolographicCyan
                    )
                    if (!isUser && message.engineSource.isNotBlank()) {
                        StatusPill(
                            label = if (message.engineSource == "LOCAL_LITERT") "LOCAL" else "CLOUD",
                            color = if (message.engineSource == "LOCAL_LITERT") EmeraldNominal else HolographicCyan
                        )
                    }
                    if (!isUser && message.latencyMs > 0L) {
                        Text(
                            text = "${message.latencyMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }

                if (!isUser && message.toolCallsJson.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        color = SovereignAmber.copy(alpha = 0.1f),
                        border = BorderStroke(1.dp, SovereignAmber.copy(alpha = 0.4f)),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Build,
                                contentDescription = null,
                                tint = SovereignAmber,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Auto Tools: ${message.toolCallsJson}",
                                style = MaterialTheme.typography.labelSmall,
                                color = SovereignAmber
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                if (isUser) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                } else {
                    MarkdownText(
                        markdown = message.content,
                        baseStyle = MaterialTheme.typography.bodyLarge,
                        textColor = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun LivePipelineIndicator(
    label: String,
    tools: List<ToolExecutionEvent>,
    onStopGeneration: () -> Unit
) {
    HolographicCard(
        modifier = Modifier.fillMaxWidth(),
        isHighlighted = true,
        accentColor = SovereignAmber
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = HolographicCyan
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = HolographicCyan
                )
            }
            TextButton(
                onClick = onStopGeneration,
                modifier = Modifier.testTag("inline_cancel_generation_button")
            ) {
                Text("Cancel", color = CrimsonAlert)
            }
        }
        if (tools.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            tools.forEach { t ->
                Text(
                    text = "• ${t.toolName} (${t.durationMs}ms) -> ${if (t.success) "OK" else "ERR"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = SovereignAmber
                )
            }
        }
    }
}

@Composable
private fun StreamingAssistantBubble(
    engineName: String,
    partialText: String,
    toolsUsed: List<ToolExecutionEvent>,
    onStopGeneration: () -> Unit
) {
    HolographicCard(
        modifier = Modifier.fillMaxWidth(),
        isHighlighted = true
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "ATHENS • STREAMING",
                    style = MaterialTheme.typography.labelMedium,
                    color = HolographicCyan
                )
                StatusPill(
                    label = if (engineName == "LOCAL_LITERT") "LOCAL" else "CLOUD",
                    color = HolographicCyan
                )
            }
            TextButton(
                onClick = onStopGeneration,
                modifier = Modifier.testTag("inline_cancel_streaming_button")
            ) {
                Text("Cancel", color = CrimsonAlert)
            }
        }
        if (toolsUsed.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Executed: ${toolsUsed.joinToString { "${it.toolName} (${it.durationMs}ms)" }}",
                style = MaterialTheme.typography.labelSmall,
                color = SovereignAmber
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        MarkdownText(
            markdown = partialText,
            baseStyle = MaterialTheme.typography.bodyLarge,
            textColor = MaterialTheme.colorScheme.onSurface
        )
    }
}
