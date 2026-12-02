package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.omni.OmniSuiteState
import com.example.core.vision.SensoryCortexSnapshot
import com.example.core.voice.GeminiLiveConnectionStatus
import com.example.core.voice.GeminiLiveSessionState
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import com.example.data.local.ChatMessageEntity
import com.example.ui.AmmsFeedback
import com.example.ui.AthensViewModel
import com.example.ui.ChatStreamUiState
import com.example.ui.components.AthensMessageItem
import com.example.ui.components.BrainDotsThinkingIndicator
import com.example.ui.components.AthensChampagneGold
import com.example.ui.components.MarkdownText
import com.example.ui.components.TacticalCyan
import com.example.ui.components.UserMessageItem
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.JetBrainsMonoFontFamily

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnifiedAthensChatScreen(
    viewModel: AthensViewModel,
    onToggleLiveVoice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val messages by viewModel.chatMessages.collectAsStateWithLifecycle()
    val streamState by viewModel.chatStreamState.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val liveSessionState by viewModel.liveSessionState.collectAsStateWithLifecycle()
    val sensorySnapshot by viewModel.sensorySnapshot.collectAsStateWithLifecycle()
    val feedback by viewModel.ammsFeedback.collectAsStateWithLifecycle()
    val showTerminalConsole by viewModel.showTerminalConsole.collectAsStateWithLifecycle()
    val omniState by viewModel.omniState.collectAsStateWithLifecycle()
    val isShizukuConnected by viewModel.isShizukuConnected.collectAsStateWithLifecycle()

    UnifiedAthensChatContent(
        messages = messages,
        streamState = streamState,
        voiceState = voiceState,
        liveSessionState = liveSessionState,
        sensorySnapshot = sensorySnapshot,
        feedback = feedback,
        omniState = omniState,
        showTerminalConsole = showTerminalConsole,
        isShizukuConnected = isShizukuConnected,
        onSendPrompt = viewModel::sendPrompt,
        onStopGeneration = viewModel::stopGeneration,
        onToggleLiveVoice = onToggleLiveVoice,
        onStopVoice = viewModel::stopVoiceActivity,
        onClearHistory = viewModel::clearChatHistory,
        onDismissError = viewModel::dismissChatError,
        onClearVisualAttachment = viewModel::clearPendingVisualAttachment,
        onDismissFeedback = viewModel::clearAmmsFeedback,
        onOpenSettings = viewModel::openSettings,
        onTriggerCameraCapture = viewModel::triggerCameraCapture,
        onTriggerScreenCapture = viewModel::triggerScreenCapture,
        onTriggerLanScan = viewModel::triggerLanScan,
        onOpenTerminalConsole = viewModel::openTerminalConsole,
        onCloseTerminalConsole = viewModel::closeTerminalConsole,
        onExecuteShell = { cmd -> viewModel.executeSystemShell(cmd, "AUTO") },
        onExecuteWithEscalation = { cmd -> viewModel.executeWithEscalation("Shell Console", cmd, "AUTO") },
        onOpenAuditLogs = viewModel::openAuditLogs,
        modifier = modifier
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnifiedAthensChatContent(
    messages: List<ChatMessageEntity>,
    streamState: ChatStreamUiState,
    voiceState: VoiceCortexState,
    liveSessionState: GeminiLiveSessionState,
    sensorySnapshot: SensoryCortexSnapshot,
    feedback: AmmsFeedback?,
    omniState: OmniSuiteState,
    showTerminalConsole: Boolean,
    isShizukuConnected: Boolean,
    onSendPrompt: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onToggleLiveVoice: () -> Unit,
    onStopVoice: () -> Unit,
    onClearHistory: () -> Unit,
    onDismissError: () -> Unit,
    onClearVisualAttachment: () -> Unit,
    onDismissFeedback: () -> Unit,
    onOpenSettings: () -> Unit,
    onTriggerCameraCapture: () -> Unit,
    onTriggerScreenCapture: () -> Unit,
    onTriggerLanScan: () -> Unit,
    onOpenTerminalConsole: () -> Unit,
    onCloseTerminalConsole: () -> Unit,
    onExecuteShell: (String) -> Unit,
    onExecuteWithEscalation: (String) -> Unit,
    onOpenAuditLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    var inputText by rememberSaveable { mutableStateOf("") }
    var showActionSheet by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val isThinking = streamState is ChatStreamUiState.Routing ||
        streamState is ChatStreamUiState.ExecutingTool ||
        streamState is ChatStreamUiState.Streaming
    val isLiveVoiceActive = liveSessionState.status == GeminiLiveConnectionStatus.Listening ||
        liveSessionState.status == GeminiLiveConnectionStatus.Speaking ||
        liveSessionState.status == GeminiLiveConnectionStatus.Connecting ||
        liveSessionState.status == GeminiLiveConnectionStatus.Interrupted ||
        voiceState.phase == VoicePhase.LISTENING ||
        voiceState.phase == VoicePhase.SPEAKING
    val isSpeaking = voiceState.phase == VoicePhase.SPEAKING ||
        liveSessionState.status == GeminiLiveConnectionStatus.Speaking

    val pulseTransition = rememberInfiniteTransition(label = "monogram_pulse_transition")
    val isActiveGlow = isSpeaking || isThinking
    val pulseMin = when {
        isActiveGlow -> 0.80f
        messages.isEmpty() -> 0.88f
        else -> 0.55f
    }
    val pulseMax = when {
        isActiveGlow || messages.isEmpty() -> 1.00f
        else -> 0.70f
    }
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = pulseMin,
        targetValue = pulseMax,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isActiveGlow) 550 else 2400,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "monogram_pulse_alpha"
    )

    val streamingText = (streamState as? ChatStreamUiState.Streaming)?.partialText.orEmpty()
    val statusSubtitle = when (streamState) {
        is ChatStreamUiState.Routing -> streamState.message
        is ChatStreamUiState.ExecutingTool -> streamState.friendlyStatus
        is ChatStreamUiState.Streaming -> "กำลังสรุปผล..."
        else -> ""
    }

    LaunchedEffect(messages.size, isThinking, streamingText.length) {
        val totalItems = messages.size + (if (isThinking) 1 else 0)
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF000000))
            .testTag("unified_chat_screen")
    ) {
        // Layer 1: Pure Black Background + Full-Screen Centered Champagne-Gold Monogram "A"
        Image(
            painter = painterResource(id = R.drawable.bg_athens_monogram),
            contentDescription = stringResource(R.string.cd_core_banner),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = pulseAlpha }
                .testTag("athens_monogram_background")
        )

        // Layer 2: Foreground Chat + Status Strip + Clean Bottom Input Bar
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .widthIn(max = 760.dp)
                .align(Alignment.TopCenter)
        ) {
            // Minimal discreet utility strip (Live Voice indicator + Clear History only when messages exist)
            if (messages.isNotEmpty() || isLiveVoiceActive) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isLiveVoiceActive) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.clickable { onStopVoice() }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(TacticalCyan, CircleShape)
                            )
                            Text(
                                text = "LIVE VOICE • ${liveSessionState.status.name}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontFamily = JetBrainsMonoFontFamily
                                ),
                                color = TacticalCyan
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }

                    if (messages.isNotEmpty()) {
                        IconButton(
                            onClick = onClearHistory,
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("clear_chat_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteSweep,
                                contentDescription = stringResource(R.string.cd_clear_chat),
                                tint = Color(0xFF6B7280),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // Transient Banners (Feedback / Error / Pending Visual Frame)
            AnimatedVisibility(visible = feedback != null) {
                if (feedback != null) {
                    val accent = if (feedback.isError) CrimsonAlert else AthensChampagneGold
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF0F1117).copy(alpha = 0.92f),
                        border = BorderStroke(0.75.dp, accent.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag("tactical_feedback_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = feedback.message,
                                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = accent,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onDismissFeedback,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.cd_stop_generation),
                                    tint = accent,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }

            val pendingVisual = sensorySnapshot.pendingAttachment
            AnimatedVisibility(visible = pendingVisual != null) {
                if (pendingVisual != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = AthensChampagneGold.copy(alpha = 0.14f),
                        border = BorderStroke(0.75.dp, AthensChampagneGold.copy(alpha = 0.6f)),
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
                                color = AthensChampagneGold,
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
                                    tint = AthensChampagneGold,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Chat History Stream (LazyColumn)
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(messages, key = { it.id }) { msg ->
                    if (msg.role == "user") {
                        UserMessageItem(message = msg.content)
                    } else {
                        AthensMessageItem(
                            content = msg.content,
                            engineSource = msg.engineSource,
                            latencyMs = msg.latencyMs,
                            toolCallsJson = msg.toolCallsJson
                        )
                    }
                }

                if (streamState is ChatStreamUiState.Streaming && streamState.partialText.isNotBlank()) {
                    item(key = "streaming_partial") {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            MarkdownText(
                                markdown = streamState.partialText,
                                baseStyle = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 13.5.sp,
                                    lineHeight = 20.5.sp
                                ),
                                textColor = Color(0xFFF3F4F6)
                            )
                        }
                    }
                }

                if (isThinking) {
                    item(key = "thinking_indicator") {
                        BrainDotsThinkingIndicator(
                            isThinking = true,
                            statusSubtitle = statusSubtitle,
                            onStopGeneration = onStopGeneration
                        )
                    }
                }

                if (streamState is ChatStreamUiState.Error) {
                    item(key = "stream_error") {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = CrimsonAlert.copy(alpha = 0.14f),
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
            }

            // Layer 3: Ultra-Clean Bottom Input Bar ([+] + TextField + Mic/Send)
            Surface(
                color = Color(0xFF0D0E11).copy(alpha = 0.90f),
                shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Leftmost: [+] Champagne Gold button in 42.dp dark circle
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF181C24))
                            .minimumInteractiveComponentSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        IconButton(
                            onClick = { showActionSheet = true },
                            modifier = Modifier
                                .size(42.dp)
                                .testTag("tactical_deck_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = stringResource(R.string.cd_tactical_deck),
                                tint = AthensChampagneGold,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }

                    // Center: Borderless transparent TextField
                    TextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        placeholder = {
                            Text(
                                text = "ถามหรือสั่งงาน ATHENS...",
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                                color = Color(0xFF8B909A),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            color = Color.White
                        ),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(
                            imeAction = if (inputText.isNotBlank() && !isThinking) ImeAction.Send else ImeAction.Default
                        ),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (inputText.isNotBlank() && !isThinking) {
                                    val toSend = inputText
                                    inputText = ""
                                    onSendPrompt(toSend)
                                }
                            }
                        ),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            disabledContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                            cursorColor = AthensChampagneGold
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_prompt_input")
                    )

                    // Rightmost: Mic (when empty) or ArrowUpward Send (when text entered)
                    if (inputText.isBlank()) {
                        IconButton(
                            onClick = onToggleLiveVoice,
                            modifier = Modifier
                                .size(42.dp)
                                .minimumInteractiveComponentSize()
                                .testTag("voice_mic_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = stringResource(R.string.cd_voice_mic),
                                tint = if (isLiveVoiceActive) TacticalCyan else AthensChampagneGold,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(AthensChampagneGold)
                                .minimumInteractiveComponentSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            IconButton(
                                onClick = {
                                    if (inputText.isNotBlank() && !isThinking) {
                                        val toSend = inputText
                                        inputText = ""
                                        onSendPrompt(toSend)
                                    }
                                },
                                enabled = !isThinking,
                                modifier = Modifier
                                    .size(42.dp)
                                    .testTag("send_prompt_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ArrowUpward,
                                    contentDescription = stringResource(R.string.cd_send_command),
                                    tint = Color.Black,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Layer 4: Tactical Bottom Sheet [+]
    if (showActionSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showActionSheet = false },
            sheetState = sheetState,
            containerColor = Color(0xFF0F1117),
            contentColor = Color.White,
            modifier = Modifier.testTag("tactical_bottom_sheet")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "ATHENS TACTICAL DECK",
                    style = MaterialTheme.typography.labelLarge.copy(
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = JetBrainsMonoFontFamily,
                        letterSpacing = 1.2.sp
                    ),
                    color = AthensChampagneGold
                )

                // 2 Columns x 3 Rows Grid
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TacticalActionButton(
                        label = "การตั้งค่าระบบ",
                        icon = Icons.Default.Settings,
                        accent = AthensChampagneGold,
                        testTag = "tactical_action_settings",
                        onClick = {
                            showActionSheet = false
                            onOpenSettings()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    TacticalActionButton(
                        label = "กล้องสแกนสด",
                        icon = Icons.Default.PhotoCamera,
                        accent = TacticalCyan,
                        testTag = "tactical_action_camera",
                        onClick = {
                            showActionSheet = false
                            onTriggerCameraCapture()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TacticalActionButton(
                        label = "อ่านหน้าจอสด",
                        icon = Icons.Default.Screenshot,
                        accent = EmeraldNominal,
                        testTag = "tactical_action_screen",
                        onClick = {
                            showActionSheet = false
                            onTriggerScreenCapture()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    TacticalActionButton(
                        label = "สแกนเน็ตเวิร์ก",
                        icon = Icons.Default.Sensors,
                        accent = TacticalCyan,
                        testTag = "tactical_action_lan",
                        onClick = {
                            showActionSheet = false
                            onTriggerLanScan()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TacticalActionButton(
                        label = "เชลล์สิทธิ์สูง",
                        icon = Icons.Default.Terminal,
                        accent = AthensChampagneGold,
                        testTag = "tactical_action_terminal",
                        onClick = {
                            showActionSheet = false
                            onOpenTerminalConsole()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    TacticalActionButton(
                        label = "บันทึกวินิจฉัย",
                        icon = Icons.Default.History,
                        accent = Color(0xFFA5B4FC),
                        testTag = "tactical_action_audit",
                        onClick = {
                            showActionSheet = false
                            onOpenAuditLogs()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    // Interactive UID 2000 / Shell Terminal Sheet triggered by "เชลล์สิทธิ์สูง"
    if (showTerminalConsole) {
        val termSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var shellCmd by rememberSaveable { mutableStateOf("id && uname -a") }
        ModalBottomSheet(
            onDismissRequest = onCloseTerminalConsole,
            sheetState = termSheetState,
            containerColor = Color(0xFF0F1117),
            contentColor = Color.White,
            modifier = Modifier.testTag("terminal_console_sheet")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PRIVILEGED SHELL CONSOLE",
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        ),
                        color = AthensChampagneGold
                    )
                    Text(
                        text = if (isShizukuConnected) "UID 2000 READY" else "AUTO ESCALATION",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = JetBrainsMonoFontFamily
                        ),
                        color = if (isShizukuConnected) EmeraldNominal else TacticalCyan
                    )
                }

                OutlinedTextField(
                    value = shellCmd,
                    onValueChange = { shellCmd = it },
                    label = { Text("Shell Command (Shizuku / SSH / sh)") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AthensChampagneGold,
                        unfocusedBorderColor = Color(0xFF2B303D),
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("terminal_command_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onExecuteShell(shellCmd) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AthensChampagneGold,
                            contentColor = Color.Black
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("terminal_run_shell_button")
                    ) {
                        Text("รันคำสั่ง (AUTO)", fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = { onExecuteWithEscalation(shellCmd) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF1A2232),
                            contentColor = TacticalCyan
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("terminal_escalate_button")
                    ) {
                        Text("Escalate Tier", fontWeight = FontWeight.SemiBold)
                    }
                }

                val shellResult = omniState.lastShellResult
                val escReport = omniState.lastEscalationReport
                val outputText = remember(shellResult, escReport) {
                    when {
                        shellResult != null -> "[${shellResult.modeUsed.displayLabel}] exit=${shellResult.exitCode}\n${shellResult.stdout.ifBlank { shellResult.stderr.ifBlank { shellResult.errorMessage } }}"
                        escReport != null -> escReport.finalOutput.ifBlank { escReport.summary }
                        else -> "พร้อมรับคำสั่งเชลล์สิทธิ์สูงครับนายท่าน"
                    }
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF07090C),
                    border = BorderStroke(0.75.dp, Color(0xFF232834)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 80.dp, max = 200.dp)
                ) {
                    Text(
                        text = outputText,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = JetBrainsMonoFontFamily,
                            fontSize = 11.sp,
                            lineHeight = 16.sp
                        ),
                        color = TacticalCyan,
                        modifier = Modifier
                            .padding(10.dp)
                            .verticalScroll(rememberScrollState())
                    )
                }
            }
        }
    }
}

@Composable
private fun TacticalActionButton(
    label: String,
    icon: ImageVector,
    accent: Color,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF171A23),
        border = BorderStroke(0.8.dp, Color(0xFF262B38)),
        modifier = modifier
            .height(74.dp)
            .minimumInteractiveComponentSize()
            .testTag(testTag)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = accent,
                modifier = Modifier.size(21.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = Color(0xFFF3F4F6),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
