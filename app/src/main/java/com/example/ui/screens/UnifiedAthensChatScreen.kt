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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Screenshot
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import com.example.data.local.MemoryEntryEntity
import com.example.ui.AmmsFeedback
import com.example.ui.AthensViewModel
import com.example.ui.ChatStreamUiState
import com.example.ui.components.AthensChampagneGold
import com.example.ui.components.AthensMessageItem
import com.example.ui.components.BrainDotsThinkingIndicator
import com.example.ui.components.MarkdownText
import com.example.ui.components.TacticalCyan
import com.example.ui.components.UserMessageItem
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.launch

private val DrawerBlack = Color(0xFF090B0E)
private val CanvasBlack = Color(0xFF000000)
private val DrawerMuted = Color(0xFF747D89)
private val DrawerDivider = Color(0xFF1A1D24)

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
    val memorySearchResults by viewModel.memorySearchResults.collectAsStateWithLifecycle()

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
        memorySearchResults = memorySearchResults,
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
        onExecuteShell = { command -> viewModel.executeSystemShell(command, "AUTO") },
        onExecuteWithEscalation = { command ->
            viewModel.executeWithEscalation("Shell Console", command, "AUTO")
        },
        onOpenAuditLogs = viewModel::openAuditLogs,
        onOpenModels = viewModel::openAdvancedModels,
        onRunProtocol = viewModel::runProtocol,
        onSearchMemory = viewModel::searchMemories,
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
    memorySearchResults: List<MemoryEntryEntity> = emptyList(),
    onSearchMemory: (String) -> Unit = {},
    onOpenModels: () -> Unit = {},
    onRunProtocol: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var inputText by rememberSaveable { mutableStateOf("") }
    var drawerSearch by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()

    val isThinking = streamState is ChatStreamUiState.Routing ||
        streamState is ChatStreamUiState.ExecutingTool ||
        streamState is ChatStreamUiState.Streaming
    val isLiveVoiceActive =
        liveSessionState.status == GeminiLiveConnectionStatus.Listening ||
            liveSessionState.status == GeminiLiveConnectionStatus.Speaking ||
            liveSessionState.status == GeminiLiveConnectionStatus.Connecting ||
            liveSessionState.status == GeminiLiveConnectionStatus.Interrupted ||
            voiceState.phase == VoicePhase.LISTENING ||
            voiceState.phase == VoicePhase.SPEAKING
    val isSpeaking = voiceState.phase == VoicePhase.SPEAKING ||
        liveSessionState.status == GeminiLiveConnectionStatus.Speaking
    val isActiveGlow = isSpeaking || isThinking

    val pulseTransition = rememberInfiniteTransition(label = "athens_monogram_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = if (isActiveGlow) 0.85f else 0.35f,
        targetValue = if (isActiveGlow) 0.65f else 0.42f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isActiveGlow) 850 else 2_600,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "athens_monogram_alpha"
    )

    val streamingText = (streamState as? ChatStreamUiState.Streaming)?.partialText.orEmpty()
    val statusSubtitle = when (streamState) {
        is ChatStreamUiState.Routing -> streamState.message
        is ChatStreamUiState.ExecutingTool -> streamState.friendlyStatus
        is ChatStreamUiState.Streaming -> "กำลังสรุปผล..."
        else -> ""
    }

    // Batch stream auto-scroll updates to avoid launching a scroll animation for every token.
    LaunchedEffect(messages.size, isThinking, streamingText.length / 48) {
        val totalItems = messages.size +
            (if (streamingText.isNotBlank()) 1 else 0) +
            (if (isThinking) 1 else 0)
        if (totalItems > 0) listState.scrollToItem(totalItems - 1)
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !showTerminalConsole,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier
                    .fillMaxWidth(0.82f)
                    .fillMaxHeight()
                    .border(
                        BorderStroke(0.8.dp, Color(0xFF272D36)),
                        RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)
                    )
                    .testTag("athens_navigation_drawer"),
                drawerContainerColor = DrawerBlack,
                drawerContentColor = Color.White
            ) {
                AthensNavigationDrawerContent(
                    searchQuery = drawerSearch,
                    onSearchQueryChange = { query ->
                        drawerSearch = query
                        onSearchMemory(query)
                    },
                    recentMessages = messages.filter { it.role == "user" }.takeLast(6).asReversed(),
                    memoryResults = memorySearchResults,
                    onNewChat = {
                        drawerScope.launch { drawerState.close() }
                        onClearHistory()
                    },
                    onRunProtocol = { name ->
                        drawerScope.launch { drawerState.close() }
                        onRunProtocol(name)
                    },
                    onOpenModels = {
                        drawerScope.launch { drawerState.close() }
                        onOpenModels()
                    },
                    onOpenAudit = {
                        drawerScope.launch { drawerState.close() }
                        onOpenAuditLogs()
                    },
                    onSelectRecent = { selected ->
                        drawerScope.launch {
                            drawerState.close()
                            val index = messages.indexOfFirst { it.id == selected.id }
                            if (index >= 0) listState.animateScrollToItem(index)
                        }
                    },
                    onOpenCamera = {
                        drawerScope.launch { drawerState.close() }
                        onTriggerCameraCapture()
                    },
                    onOpenScreenCapture = {
                        drawerScope.launch { drawerState.close() }
                        onTriggerScreenCapture()
                    },
                    onOpenLanScan = {
                        drawerScope.launch { drawerState.close() }
                        onTriggerLanScan()
                    },
                    onOpenTerminal = {
                        drawerScope.launch { drawerState.close() }
                        onOpenTerminalConsole()
                    },
                    onOpenSettings = {
                        drawerScope.launch { drawerState.close() }
                        onOpenSettings()
                    }
                )
            }
        }
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(CanvasBlack)
                .testTag("unified_chat_screen")
        ) {
            Image(
                painter = painterResource(id = R.drawable.bg_athens_monogram),
                contentDescription = stringResource(R.string.cd_core_banner),
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = pulseAlpha }
                    .testTag("athens_monogram_background")
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .widthIn(max = 760.dp)
                    .align(Alignment.TopCenter)
            ) {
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
                                modifier = Modifier.clickable(onClick = onStopVoice),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    Modifier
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
                            Spacer(Modifier.width(1.dp))
                        }

                        if (messages.isNotEmpty()) {
                            IconButton(
                                onClick = onClearHistory,
                                modifier = Modifier
                                    .size(36.dp)
                                    .testTag("clear_chat_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteSweep,
                                    contentDescription = stringResource(R.string.cd_clear_chat),
                                    tint = Color(0xFF6B7280),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = feedback != null) {
                    feedback?.let {
                        val accent = if (it.isError) CrimsonAlert else AthensChampagneGold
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
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = it.message,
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
                                        Icons.Outlined.Close,
                                        contentDescription = "Dismiss feedback",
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
                    pendingVisual?.let {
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
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "แนบภาพ: ${it.label.ifBlank { it.sourceType }}",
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
                                        Icons.Outlined.Close,
                                        contentDescription = stringResource(R.string.cd_clear_visual),
                                        tint = AthensChampagneGold,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(messages, key = { it.id }) { message ->
                        if (message.role == "user") {
                            UserMessageItem(message = message.content)
                        } else {
                            AthensMessageItem(
                                content = message.content,
                                engineSource = message.engineSource,
                                latencyMs = message.latencyMs,
                                toolCallsJson = message.toolCallsJson
                            )
                        }
                    }

                    if (streamState is ChatStreamUiState.Streaming &&
                        streamState.partialText.isNotBlank()
                    ) {
                        item(key = "streaming_partial") {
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

                Surface(
                    color = Color(0xFF11151B).copy(alpha = 0.90f),
                    shape = RoundedCornerShape(27.dp),
                    border = BorderStroke(0.7.dp, Color(0xFF303741)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        IconButton(
                            onClick = { drawerScope.launch { drawerState.open() } },
                            modifier = Modifier
                                .size(42.dp)
                                .testTag("tactical_deck_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Menu,
                                contentDescription = "Open navigation drawer",
                                tint = AthensChampagneGold,
                                modifier = Modifier.size(23.dp)
                            )
                        }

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
                                imeAction = if (inputText.isNotBlank() && !isThinking) {
                                    ImeAction.Send
                                } else ImeAction.Default
                            ),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (inputText.isNotBlank() && !isThinking) {
                                        val prompt = inputText.trim()
                                        inputText = ""
                                        onSendPrompt(prompt)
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

                        if (inputText.isBlank()) {
                            IconButton(
                                onClick = onToggleLiveVoice,
                                modifier = Modifier
                                    .size(42.dp)
                                    .testTag("voice_mic_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Mic,
                                    contentDescription = stringResource(R.string.cd_voice_mic),
                                    tint = if (isLiveVoiceActive) TacticalCyan else AthensChampagneGold,
                                    modifier = Modifier.size(23.dp)
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(AthensChampagneGold),
                                contentAlignment = Alignment.Center
                            ) {
                                IconButton(
                                    onClick = {
                                        if (!isThinking && inputText.isNotBlank()) {
                                            val prompt = inputText.trim()
                                            inputText = ""
                                            onSendPrompt(prompt)
                                        }
                                    },
                                    enabled = !isThinking,
                                    modifier = Modifier
                                        .size(42.dp)
                                        .testTag("send_prompt_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ArrowUpward,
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

            if (showTerminalConsole) {
                TerminalConsolePanel(
                    isShizukuConnected = isShizukuConnected,
                    omniState = omniState,
                    onClose = onCloseTerminalConsole,
                    onExecuteShell = onExecuteShell,
                    onExecuteWithEscalation = onExecuteWithEscalation,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(CanvasBlack)
                        .align(Alignment.Center)
                )
            }
        }
    }
}

@Composable
private fun AthensNavigationDrawerContent(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    recentMessages: List<ChatMessageEntity>,
    memoryResults: List<MemoryEntryEntity>,
    onNewChat: () -> Unit,
    onRunProtocol: (String) -> Unit,
    onOpenModels: () -> Unit,
    onOpenAudit: () -> Unit,
    onSelectRecent: (ChatMessageEntity) -> Unit,
    onOpenCamera: () -> Unit,
    onOpenScreenCapture: () -> Unit,
    onOpenLanScan: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .background(DrawerBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 14.dp)
    ) {
        Text(
            text = "A.T.H.E.N.S.",
            color = AthensChampagneGold,
            fontSize = 17.sp,
            letterSpacing = 3.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = "SOVEREIGN INTERFACE",
            color = DrawerMuted,
            fontSize = 9.sp,
            letterSpacing = 1.7.sp,
            fontFamily = JetBrainsMonoFontFamily,
            modifier = Modifier.padding(top = 4.dp, bottom = 18.dp)
        )

        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("drawer_search_input"),
            singleLine = true,
            placeholder = {
                Text(
                    "Search chats & memory...",
                    fontSize = 12.sp,
                    color = DrawerMuted
                )
            },
            leadingIcon = {
                Icon(
                    Icons.Outlined.Search,
                    contentDescription = null,
                    tint = DrawerMuted,
                    modifier = Modifier.size(18.dp)
                )
            },
            shape = CircleShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = AthensChampagneGold.copy(alpha = 0.75f),
                unfocusedBorderColor = DrawerDivider,
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                cursorColor = AthensChampagneGold
            )
        )

        Spacer(Modifier.height(12.dp))

        DrawerActionRow(
            title = "New Chat",
            icon = Icons.Outlined.Add,
            tint = AthensChampagneGold,
            testTag = "drawer_action_new_chat",
            onClick = onNewChat
        )

        HorizontalDivider(color = DrawerDivider, thickness = 0.8.dp)

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            DrawerSectionHeader("QUICK PROTOCOLS")
            DrawerActionRow("Morning Briefing", Icons.Outlined.WbSunny) {
                onRunProtocol("Morning Briefing")
            }
            DrawerActionRow("Focus Vibes", Icons.Outlined.GraphicEq) {
                onRunProtocol("Focus Vibes")
            }
            DrawerActionRow("System Sweep", Icons.Outlined.Radar) {
                onRunProtocol("System Sweep")
            }

            DrawerSectionHeader("SYSTEM")
            DrawerActionRow(
                title = "Local Models • AMMS",
                icon = Icons.Outlined.Memory,
                testTag = "drawer_action_models",
                onClick = onOpenModels
            )
            DrawerActionRow(
                title = "Diagnostics & Audit",
                icon = Icons.AutoMirrored.Outlined.FactCheck,
                testTag = "drawer_action_audit",
                onClick = onOpenAudit
            )

            DrawerSectionHeader("RECENT")
            val filteredRecent = recentMessages.filter {
                searchQuery.isBlank() || it.content.contains(searchQuery, ignoreCase = true)
            }
            if (filteredRecent.isEmpty()) {
                Text(
                    text = if (searchQuery.isBlank()) "No recent interactions" else "No matching chats",
                    color = DrawerMuted,
                    fontSize = 11.sp,
                    modifier = Modifier.padding(start = 10.dp, top = 8.dp, bottom = 10.dp)
                )
            } else {
                filteredRecent.forEach { message ->
                    DrawerActionRow(
                        title = message.content.replace('\n', ' ').take(38),
                        icon = Icons.Outlined.ChatBubbleOutline,
                        trailingIcon = Icons.Outlined.History,
                        onClick = { onSelectRecent(message) }
                    )
                }
            }

            if (searchQuery.isNotBlank()) {
                DrawerSectionHeader("MEMORY MATCHES")
                if (memoryResults.isEmpty()) {
                    Text(
                        text = "No matching memories",
                        color = DrawerMuted,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(start = 10.dp, top = 8.dp, bottom = 10.dp)
                    )
                } else {
                    memoryResults.forEach { memory ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = memory.title,
                                color = Color(0xFFE6E9EF),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = memory.content,
                                color = DrawerMuted,
                                fontSize = 10.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            DrawerSectionHeader("TOOLS")
            DrawerActionRow("Live Camera Capture", Icons.Outlined.PhotoCamera, onClick = onOpenCamera)
            DrawerActionRow("Screen Readout", Icons.Outlined.Screenshot, onClick = onOpenScreenCapture)
            DrawerActionRow("Network Sweep", Icons.Outlined.Sensors, onClick = onOpenLanScan)
            DrawerActionRow(
                title = "UID 2000 Terminal",
                icon = Icons.Outlined.Terminal,
                testTag = "drawer_action_terminal",
                onClick = onOpenTerminal
            )
        }

        HorizontalDivider(color = DrawerDivider, thickness = 0.8.dp)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xFF14251E))
                    .border(0.7.dp, Color(0xFF285B42), CircleShape)
                    .padding(horizontal = 11.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Box(
                    Modifier
                        .size(6.dp)
                        .background(Color(0xFF36D98B), CircleShape)
                )
                Text(
                    "Sovereign Mode",
                    color = Color(0xFF57D99B),
                    fontSize = 10.sp,
                    fontFamily = JetBrainsMonoFontFamily
                )
            }

            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("drawer_action_settings")
            ) {
                Icon(
                    Icons.Outlined.Settings,
                    contentDescription = "Settings",
                    tint = AthensChampagneGold
                )
            }
        }
    }
}

@Composable
private fun DrawerSectionHeader(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(start = 9.dp, top = 21.dp, bottom = 7.dp),
        color = Color(0xFF68717D),
        fontSize = 10.sp,
        letterSpacing = 1.8.sp,
        fontFamily = JetBrainsMonoFontFamily,
        fontWeight = FontWeight.Medium
    )
}

@Composable
private fun DrawerActionRow(
    title: String,
    icon: ImageVector,
    tint: Color = Color(0xFFB7BEC8),
    trailingIcon: ImageVector? = null,
    testTag: String? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
            .padding(horizontal = 9.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(19.dp))
        Text(
            text = title,
            color = Color(0xFFE3E6EC),
            fontSize = 12.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (trailingIcon != null) {
            Icon(
                trailingIcon,
                contentDescription = null,
                tint = DrawerMuted,
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun TerminalConsolePanel(
    isShizukuConnected: Boolean,
    omniState: OmniSuiteState,
    onClose: () -> Unit,
    onExecuteShell: (String) -> Unit,
    onExecuteWithEscalation: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var shellCommand by rememberSaveable { mutableStateOf("id && uname -a") }

    Column(
        modifier = modifier
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(13.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    "PRIVILEGED SHELL CONSOLE",
                    color = AthensChampagneGold,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    letterSpacing = 1.sp
                )
                Text(
                    if (isShizukuConnected) "UID 2000 READY" else "AUTO ESCALATION",
                    color = if (isShizukuConnected) EmeraldNominal else TacticalCyan,
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 10.sp
                )
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Outlined.Close, contentDescription = "Close terminal", tint = Color.White)
            }
        }

        OutlinedTextField(
            value = shellCommand,
            onValueChange = { shellCommand = it },
            label = { Text("Shell command") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("terminal_command_input"),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = AthensChampagneGold,
                unfocusedBorderColor = Color(0xFF2B303D),
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White
            )
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = { onExecuteShell(shellCommand) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = AthensChampagneGold,
                    contentColor = Color.Black
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("terminal_run_shell_button")
            ) {
                Text("Run • AUTO")
            }
            Button(
                onClick = { onExecuteWithEscalation(shellCommand) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF1A2232),
                    contentColor = TacticalCyan
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("terminal_escalate_button")
            ) {
                Text("Escalate")
            }
        }

        val shellResult = omniState.lastShellResult
        val escalation = omniState.lastEscalationReport
        val output = remember(shellResult, escalation) {
            when {
                shellResult != null ->
                    "[${shellResult.modeUsed.displayLabel}] exit=${shellResult.exitCode}\n" +
                        shellResult.stdout.ifBlank {
                            shellResult.stderr.ifBlank { shellResult.errorMessage }
                        }
                escalation != null ->
                    escalation.finalOutput.ifBlank { escalation.summary }
                else -> "Ready. Shell execution is isolated from the UI thread."
            }
        }

        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xFF07090C),
            border = BorderStroke(0.75.dp, Color(0xFF232834)),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(min = 110.dp, max = 320.dp)
        ) {
            Text(
                text = output,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                ),
                color = TacticalCyan,
                modifier = Modifier
                    .padding(12.dp)
                    .verticalScroll(rememberScrollState())
            )
        }
    }
}
