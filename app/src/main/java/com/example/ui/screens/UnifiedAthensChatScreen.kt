package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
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
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignSettings
import com.example.ui.AmmsFeedback
import com.example.ui.AthensViewModel
import com.example.ui.AttachedFileContext
import com.example.ui.ChatStreamUiState
import com.example.ui.components.AthensLiveVoiceOverlay
import com.example.ui.components.AthensMessageItem
import com.example.ui.components.AthensWireframeMonogramCanvas
import com.example.ui.components.BrainDotsThinkingIndicator
import com.example.ui.components.GoldenWaveformBars
import com.example.ui.components.MarkdownText
import com.example.ui.components.ObsidianBlack
import com.example.ui.components.ObsidianDrawerSurface
import com.example.ui.components.ObsidianGoldDeep
import com.example.ui.components.ObsidianGoldLight
import com.example.ui.components.ObsidianGoldPrimary
import com.example.ui.components.ObsidianPopoverSurface
import com.example.ui.components.ObsidianReadyGreen
import com.example.ui.components.ObsidianSurface
import com.example.ui.components.ObsidianSurfaceElevated
import com.example.ui.components.ObsidianTextPrimary
import com.example.ui.components.ObsidianTextSecondary
import com.example.ui.components.ObsidianToastSurface
import com.example.ui.components.TacticalCyan
import com.example.ui.components.UserMessageItem
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun UnifiedAthensChatScreen(
    viewModel: AthensViewModel,
    onStartLiveVoice: () -> Unit,
    onStopLiveVoice: () -> Unit,
    onToggleDictation: () -> Unit,
    onToggleFloatingHud: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val messages by viewModel.chatMessages.collectAsStateWithLifecycle()
    val streamState by viewModel.chatStreamState.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val liveSessionState by viewModel.liveSessionState.collectAsStateWithLifecycle()
    val liveMicAmplitude by viewModel.liveMicAmplitude.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val localEngineState by viewModel.localEngineState.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val sensorySnapshot by viewModel.sensorySnapshot.collectAsStateWithLifecycle()
    val pendingFileAttachment by viewModel.pendingFileAttachment.collectAsStateWithLifecycle()
    val feedback by viewModel.ammsFeedback.collectAsStateWithLifecycle()
    val showTerminalConsole by viewModel.showTerminalConsole.collectAsStateWithLifecycle()
    val omniState by viewModel.omniState.collectAsStateWithLifecycle()
    val isShizukuConnected by viewModel.isShizukuConnected.collectAsStateWithLifecycle()
    val memoryCount by viewModel.memoryCount.collectAsStateWithLifecycle()

    val galleryPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.attachGalleryImage(context, uri)
        }
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.attachDocumentFile(context, uri)
        }
    }

    val readinessLabel = remember(localEngineState.isLoaded, telemetry.isOnline, settings.hasValidGeminiKey) {
        when {
            localEngineState.isLoaded -> "Local Ready"
            telemetry.isOnline && settings.hasValidGeminiKey -> "Cloud Ready"
            else -> "Standby"
        }
    }

    UnifiedAthensChatContent(
        messages = messages,
        streamState = streamState,
        voiceState = voiceState,
        liveSessionState = liveSessionState,
        liveMicAmplitude = liveMicAmplitude,
        settings = settings,
        sensorySnapshot = sensorySnapshot,
        pendingFileAttachment = pendingFileAttachment,
        feedback = feedback,
        omniState = omniState,
        showTerminalConsole = showTerminalConsole,
        isShizukuConnected = isShizukuConnected,
        readinessLabel = readinessLabel,
        memoryCount = memoryCount,
        onSendPrompt = viewModel::sendPrompt,
        onStopGeneration = viewModel::stopGeneration,
        onToggleRoutingMode = viewModel::toggleQuickRoutingMode,
        onToggleDictation = onToggleDictation,
        onStartLiveVoice = onStartLiveVoice,
        onStopLiveVoice = onStopLiveVoice,
        onToggleFloatingHud = onToggleFloatingHud,
        onClearHistory = viewModel::clearChatHistory,
        onDismissError = viewModel::dismissChatError,
        onClearVisualAttachment = viewModel::clearPendingVisualAttachment,
        onClearFileAttachment = viewModel::clearPendingFileAttachment,
        onDismissFeedback = viewModel::clearAmmsFeedback,
        onTriggerCameraCapture = viewModel::triggerCameraCapture,
        onPickGalleryImage = {
            galleryPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        },
        onPickDocumentFile = {
            documentPickerLauncher.launch(arrayOf("*/*"))
        },
        onOpenAgents = viewModel::openAgents,
        onOpenMemoryVault = viewModel::openMemoryVault,
        onOpenModels = {
            viewModel.openAdvancedModels(com.example.ui.ModelsSection.AMMS_MODELS)
        },
        onOpenVoiceSettings = viewModel::openVoiceSettings,
        onOpenSettings = viewModel::openSettings,
        onCloseTerminalConsole = viewModel::closeTerminalConsole,
        onExecuteShell = { command -> viewModel.executeSystemShell(command, "AUTO") },
        onExecuteWithEscalation = { command ->
            viewModel.executeWithEscalation("Shell Console", command, "AUTO")
        },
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
    liveMicAmplitude: Float = 0f,
    settings: SovereignSettings = SovereignSettings(),
    sensorySnapshot: SensoryCortexSnapshot = SensoryCortexSnapshot(),
    pendingFileAttachment: AttachedFileContext? = null,
    feedback: AmmsFeedback? = null,
    omniState: OmniSuiteState = OmniSuiteState(),
    showTerminalConsole: Boolean = false,
    isShizukuConnected: Boolean = false,
    readinessLabel: String = "Local Ready",
    memoryCount: Int = 0,
    onSendPrompt: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onToggleRoutingMode: () -> RoutingPolicy = { RoutingPolicy.AUTO },
    onToggleDictation: () -> Unit = {},
    onStartLiveVoice: () -> Unit = {},
    onStopLiveVoice: () -> Unit = {},
    onToggleFloatingHud: () -> Unit = {},
    onClearHistory: () -> Unit = {},
    onDismissError: () -> Unit = {},
    onClearVisualAttachment: () -> Unit = {},
    onClearFileAttachment: () -> Unit = {},
    onDismissFeedback: () -> Unit = {},
    onTriggerCameraCapture: () -> Unit = {},
    onPickGalleryImage: () -> Unit = {},
    onPickDocumentFile: () -> Unit = {},
    onOpenAgents: () -> Unit = {},
    onOpenMemoryVault: () -> Unit = {},
    onOpenModels: () -> Unit = {},
    onOpenVoiceSettings: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onCloseTerminalConsole: () -> Unit = {},
    onExecuteShell: (String) -> Unit = {},
    onExecuteWithEscalation: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var inputText by rememberSaveable { mutableStateOf("") }
    var showActionPopover by rememberSaveable { mutableStateOf(false) }
    var showLiveVoiceOverlay by rememberSaveable { mutableStateOf(false) }
    var modeToastMessage by remember { mutableStateOf<String?>(null) }
    var modeToastVersion by remember { mutableIntStateOf(0) }

    val listState = rememberLazyListState()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()

    val isThinking = streamState is ChatStreamUiState.Routing ||
        streamState is ChatStreamUiState.ExecutingTool ||
        streamState is ChatStreamUiState.Streaming
    val isDictating = voiceState.phase == VoicePhase.LISTENING
    val isSpeaking = voiceState.phase == VoicePhase.SPEAKING ||
        liveSessionState.status == GeminiLiveConnectionStatus.Speaking
    val isGeminiLiveRunning = liveSessionState.status == GeminiLiveConnectionStatus.Connecting ||
        liveSessionState.status == GeminiLiveConnectionStatus.Idle ||
        liveSessionState.status == GeminiLiveConnectionStatus.Listening ||
        liveSessionState.status == GeminiLiveConnectionStatus.Speaking ||
        liveSessionState.status == GeminiLiveConnectionStatus.Interrupted
    val isHudActive = settings.floatingHudEnabled || voiceState.isHudVisible

    // Keep State 4 synchronized if live audio starts externally (e.g., Floating HUD)
    LaunchedEffect(isGeminiLiveRunning) {
        if (isGeminiLiveRunning) {
            showLiveVoiceOverlay = true
        }
    }

    // Auto-dismiss transient mode switch pill after 2.5 seconds
    LaunchedEffect(modeToastVersion) {
        if (modeToastVersion > 0 && modeToastMessage != null) {
            delay(2_500L)
            modeToastMessage = null
        }
    }

    val streamingText = (streamState as? ChatStreamUiState.Streaming)?.partialText.orEmpty()
    val statusSubtitle = when (streamState) {
        is ChatStreamUiState.Routing -> streamState.message
        is ChatStreamUiState.ExecutingTool -> streamState.friendlyStatus
        is ChatStreamUiState.Streaming -> "กำลังสรุปผล..."
        else -> ""
    }

    LaunchedEffect(messages.size, isThinking, streamingText.length / 48) {
        val totalItems = messages.size +
            (if (streamingText.isNotBlank()) 1 else 0) +
            (if (isThinking) 1 else 0)
        if (totalItems > 0) listState.scrollToItem(totalItems - 1)
    }

    val activeToastText: String? = when {
        isDictating -> "กำลังรับเสียงพิมพ์คำสั่ง..."
        modeToastMessage != null -> modeToastMessage
        else -> null
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = !showTerminalConsole && !showLiveVoiceOverlay,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier
                    .fillMaxWidth(0.82f)
                    .fillMaxHeight()
                    .border(
                        BorderStroke(1.dp, ObsidianGoldPrimary.copy(alpha = 0.25f)),
                        RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp)
                    )
                    .testTag("athens_navigation_drawer"),
                drawerShape = RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp),
                drawerContainerColor = ObsidianDrawerSurface,
                drawerContentColor = ObsidianTextPrimary
            ) {
                ObsidianGoldDrawerContent(
                    recentMessages = messages.filter { it.role == "user" }.takeLast(5).asReversed(),
                    routingPolicy = settings.routingPolicy,
                    memoryCount = memoryCount,
                    readinessLabel = readinessLabel,
                    onCloseDrawer = { drawerScope.launch { drawerState.close() } },
                    onNewChat = {
                        drawerScope.launch { drawerState.close() }
                        onClearHistory()
                    },
                    onSelectRecent = { selected ->
                        drawerScope.launch {
                            drawerState.close()
                            val index = messages.indexOfFirst { it.id == selected.id }
                            if (index >= 0) listState.animateScrollToItem(index)
                        }
                    },
                    onOpenSettings = {
                        drawerScope.launch { drawerState.close() }
                        onOpenSettings()
                    },
                    onOpenModels = {
                        drawerScope.launch { drawerState.close() }
                        onOpenModels()
                    },
                    onOpenMemory = {
                        drawerScope.launch { drawerState.close() }
                        onOpenMemoryVault()
                    },
                    onOpenVoiceAudio = {
                        drawerScope.launch { drawerState.close() }
                        onOpenVoiceSettings()
                    }
                )
            }
        }
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(ObsidianBlack)
                .testTag("unified_chat_screen")
        ) {
            // Main structural column with transparent TopBar, idle hero/chat stream, and Composer Card
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .widthIn(max = 760.dp)
                    .align(Alignment.TopCenter)
            ) {
                // State 1 Transparent Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ObsidianCircleActionButton(
                        icon = Icons.Outlined.Menu,
                        contentDescription = stringResource(R.string.cd_tactical_deck),
                        testTag = "top_menu_button",
                        onClick = {
                            showActionPopover = false
                            drawerScope.launch { drawerState.open() }
                        }
                    )

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (messages.isNotEmpty()) {
                            IconButton(
                                onClick = onClearHistory,
                                modifier = Modifier
                                    .size(40.dp)
                                    .testTag("clear_chat_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteSweep,
                                    contentDescription = stringResource(R.string.cd_clear_chat),
                                    tint = ObsidianTextSecondary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }

                        Box(contentAlignment = Alignment.TopEnd) {
                            ObsidianCircleActionButton(
                                icon = Icons.Outlined.SmartToy,
                                contentDescription = stringResource(R.string.cd_hud_orb),
                                isHighlighted = isHudActive,
                                testTag = "top_sentinel_button",
                                onClick = {
                                    showActionPopover = false
                                    onToggleFloatingHud()
                                }
                            )
                            if (isHudActive) {
                                Box(
                                    modifier = Modifier
                                        .padding(top = 3.dp, end = 3.dp)
                                        .size(7.dp)
                                        .background(ObsidianReadyGreen, CircleShape)
                                )
                            }
                        }
                    }
                }

                // Center viewport: Idle 3D Wireframe "A" OR Live Chat Messages
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    val hasChatContent = messages.isNotEmpty() ||
                        isThinking ||
                        streamState is ChatStreamUiState.Error

                    if (!hasChatContent) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            AthensWireframeMonogramCanvas(
                                isActive = isSpeaking || isDictating,
                                strokeDp = 1.2.dp,
                                showRadialGlow = true,
                                modifier = Modifier
                                    .fillMaxWidth(0.68f)
                                    .widthIn(max = 280.dp)
                                    .aspectRatio(1f)
                                    .testTag("athens_monogram_background")
                            )
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 18.dp,
                                end = 18.dp,
                                top = 12.dp,
                                bottom = 14.dp
                            ),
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
                                        textColor = ObsidianTextPrimary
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
                                        shape = RoundedCornerShape(14.dp),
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
                    }

                    // Dismiss scrim when Action Popover is visible
                    if (showActionPopover) {
                        val scrimInteraction = remember { MutableInteractionSource() }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = scrimInteraction,
                                    indication = null,
                                    onClick = { showActionPopover = false }
                                )
                        )
                    }

                    // State 2: Floating Top Pill Status Toast (Mode switch / Dictation)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = activeToastText != null,
                        enter = fadeIn(tween(180)) + slideInVertically(tween(180)) { -it / 2 },
                        exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 2 },
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 6.dp)
                    ) {
                        activeToastText?.let { toastLabel ->
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = ObsidianToastSurface,
                                border = BorderStroke(1.dp, ObsidianGoldPrimary.copy(alpha = 0.28f)),
                                shadowElevation = 10.dp,
                                modifier = Modifier.testTag("top_pill_toast")
                            ) {
                                Text(
                                    text = toastLabel,
                                    color = ObsidianTextPrimary,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    // State 3: Anchored Action Popover floating above left corner of Composer Card
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showActionPopover,
                        enter = fadeIn(tween(150)) + scaleIn(
                            animationSpec = tween(150),
                            initialScale = 0.92f
                        ),
                        exit = fadeOut(tween(120)) + scaleOut(
                            animationSpec = tween(120),
                            targetScale = 0.94f
                        ),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 16.dp, bottom = 8.dp)
                    ) {
                        ObsidianActionPopoverMenu(
                            onCamera = {
                                showActionPopover = false
                                onTriggerCameraCapture()
                            },
                            onGallery = {
                                showActionPopover = false
                                onPickGalleryImage()
                            },
                            onFiles = {
                                showActionPopover = false
                                onPickDocumentFile()
                            },
                            onAgents = {
                                showActionPopover = false
                                onOpenAgents()
                            },
                            onMemory = {
                                showActionPopover = false
                                onOpenMemoryVault()
                            },
                            onModels = {
                                showActionPopover = false
                                onOpenModels()
                            }
                        )
                    }
                }

                // Compact banners for feedback / visual frame / file context
                AnimatedVisibility(visible = feedback != null) {
                    feedback?.let {
                        val accent = if (it.isError) CrimsonAlert else ObsidianGoldPrimary
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = ObsidianSurface.copy(alpha = 0.96f),
                            border = BorderStroke(0.8.dp, accent.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 3.dp)
                                .testTag("tactical_feedback_banner")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = it.message,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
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
                            color = ObsidianGoldPrimary.copy(alpha = 0.14f),
                            border = BorderStroke(0.8.dp, ObsidianGoldPrimary.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 3.dp)
                                .testTag("chat_visual_attachment_chip")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "แนบภาพ: ${it.label.ifBlank { it.sourceType }}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                    color = ObsidianGoldPrimary,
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
                                        tint = ObsidianGoldPrimary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(visible = pendingFileAttachment != null) {
                    pendingFileAttachment?.let { file ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = ObsidianSurfaceElevated,
                            border = BorderStroke(0.8.dp, ObsidianGoldPrimary.copy(alpha = 0.45f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 3.dp)
                                .testTag("chat_file_attachment_chip")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "ไฟล์แนบ: ${file.fileName}",
                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                    color = ObsidianTextPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = onClearFileAttachment,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .testTag("clear_file_attachment_button")
                                ) {
                                    Icon(
                                        Icons.Outlined.Close,
                                        contentDescription = "Clear file attachment",
                                        tint = ObsidianGoldPrimary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // State 1 Unified Composer Card
                Surface(
                    color = ObsidianSurface,
                    shape = RoundedCornerShape(24.dp),
                    border = BorderStroke(1.dp, ObsidianGoldPrimary.copy(alpha = 0.30f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag("unified_composer_card")
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        TextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            placeholder = {
                                Text(
                                    text = "Ask ATHENS...",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp),
                                    color = ObsidianTextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 15.sp,
                                color = ObsidianTextPrimary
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
                                cursorColor = ObsidianGoldPrimary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp)
                                .testTag("chat_prompt_input")
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // [+] / [x] Popover toggle
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(ObsidianSurfaceElevated)
                                    .border(
                                        1.dp,
                                        ObsidianGoldPrimary.copy(alpha = if (showActionPopover) 0.55f else 0.25f),
                                        CircleShape
                                    )
                                    .clickable { showActionPopover = !showActionPopover }
                                    .testTag("composer_plus_toggle"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (showActionPopover) Icons.Outlined.Close else Icons.Outlined.Add,
                                    contentDescription = if (showActionPopover) "Close quick actions" else "Open quick actions",
                                    tint = ObsidianGoldPrimary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }

                            // Mode Switch Capsule (Local vs Cloud)
                            val isLocalMode = settings.routingPolicy == RoutingPolicy.LOCAL_ONLY
                            Row(
                                modifier = Modifier
                                    .height(38.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(ObsidianSurfaceElevated)
                                    .border(1.dp, ObsidianGoldPrimary.copy(alpha = 0.28f), RoundedCornerShape(50))
                                    .clickable {
                                        showActionPopover = false
                                        val nextPolicy = onToggleRoutingMode()
                                        modeToastMessage = if (nextPolicy == RoutingPolicy.LOCAL_ONLY) {
                                            "สลับเป็น ⚡ Local AI (LiteRT)"
                                        } else {
                                            "สลับเป็น ☁️ Cloud Hybrid"
                                        }
                                        modeToastVersion++
                                    }
                                    .padding(horizontal = 12.dp)
                                    .testTag("mode_switch_chip"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    imageVector = if (isLocalMode) Icons.Outlined.Bolt else Icons.Outlined.Cloud,
                                    contentDescription = null,
                                    tint = if (isLocalMode) Color(0xFFF5C451) else Color(0xFF9EC5FF),
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = if (isLocalMode) "Local" else "Cloud",
                                    color = ObsidianTextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                Icon(
                                    imageVector = Icons.Outlined.KeyboardArrowDown,
                                    contentDescription = "Switch routing mode",
                                    tint = ObsidianTextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }

                            Spacer(modifier = Modifier.weight(1f))

                            // Dictation Mic button
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .then(
                                        if (isDictating) {
                                            Modifier
                                                .background(ObsidianGoldPrimary.copy(alpha = 0.16f))
                                                .border(1.dp, ObsidianGoldPrimary.copy(alpha = 0.65f), CircleShape)
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .clickable {
                                        showActionPopover = false
                                        onToggleDictation()
                                    }
                                    .testTag("dictation_mic_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Mic,
                                    contentDescription = stringResource(R.string.cd_voice_mic),
                                    tint = if (isDictating) ObsidianGoldLight else ObsidianTextSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            // Prominent Metallic Gold Waveform button (opens State 4 Live Voice) or Send button when text is non-blank
                            val goldGradient = remember {
                                Brush.linearGradient(listOf(ObsidianGoldLight, ObsidianGoldDeep))
                            }
                            if (inputText.isBlank()) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(goldGradient)
                                        .clickable {
                                            showActionPopover = false
                                            showLiveVoiceOverlay = true
                                            onStartLiveVoice()
                                        }
                                        .testTag("live_voice_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    GoldenWaveformBars(
                                        amplitude = 0.4f,
                                        barColor = Color(0xFF12100E),
                                        animateIdleWave = false,
                                        barCount = 5,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(goldGradient)
                                        .clickable(enabled = !isThinking) {
                                            if (!isThinking && inputText.isNotBlank()) {
                                                val prompt = inputText.trim()
                                                inputText = ""
                                                onSendPrompt(prompt)
                                            }
                                        }
                                        .testTag("send_prompt_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ArrowUpward,
                                        contentDescription = stringResource(R.string.cd_send_command),
                                        tint = Color(0xFF12100E),
                                        modifier = Modifier.size(21.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // State 4: Fullscreen ATHENS LIVE VOICE Overlay
            AnimatedVisibility(
                visible = showLiveVoiceOverlay,
                enter = fadeIn(tween(200)),
                exit = fadeOut(tween(180))
            ) {
                val combinedAmp = maxOf(
                    liveMicAmplitude,
                    liveSessionState.outputAmplitude,
                    voiceState.rmsNormalized
                )
                AthensLiveVoiceOverlay(
                    liveStatus = liveSessionState.status,
                    amplitude = combinedAmp,
                    statusSubtitle = liveSessionState.errorMessage
                        ?: liveSessionState.activeToolName?.let { "TOOL: $it" }
                        ?: liveSessionState.outputTranscription
                        ?: "",
                    onClose = {
                        showLiveVoiceOverlay = false
                        onStopLiveVoice()
                    }
                )
            }

            // Privileged Terminal Console Overlay (reachable via Settings)
            if (showTerminalConsole) {
                TerminalConsolePanel(
                    isShizukuConnected = isShizukuConnected,
                    omniState = omniState,
                    onClose = onCloseTerminalConsole,
                    onExecuteShell = onExecuteShell,
                    onExecuteWithEscalation = onExecuteWithEscalation,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(ObsidianBlack)
                        .align(Alignment.Center)
                )
            }
        }
    }
}

@Composable
private fun ObsidianCircleActionButton(
    icon: ImageVector,
    contentDescription: String,
    testTag: String,
    isHighlighted: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .size(44.dp)
            .clip(CircleShape)
            .background(ObsidianSurface)
            .border(
                1.dp,
                ObsidianGoldPrimary.copy(alpha = if (isHighlighted) 0.65f else 0.28f),
                CircleShape
            )
            .clickable(onClick = onClick)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (isHighlighted) ObsidianGoldLight else ObsidianGoldPrimary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun ObsidianActionPopoverMenu(
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    onFiles: () -> Unit,
    onAgents: () -> Unit,
    onMemory: () -> Unit,
    onModels: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = ObsidianPopoverSurface,
        border = BorderStroke(1.dp, ObsidianGoldPrimary.copy(alpha = 0.28f)),
        shadowElevation = 14.dp,
        modifier = Modifier
            .width(192.dp)
            .testTag("action_popover_menu")
    ) {
        Column(
            modifier = Modifier
                .padding(vertical = 6.dp)
                .verticalScroll(rememberScrollState())
        ) {
            PopoverMenuItem(
                label = "Camera",
                icon = Icons.Outlined.PhotoCamera,
                testTag = "popover_action_camera",
                onClick = onCamera
            )
            PopoverMenuItem(
                label = "Gallery",
                icon = Icons.Outlined.PhotoLibrary,
                testTag = "popover_action_gallery",
                onClick = onGallery
            )
            PopoverMenuItem(
                label = "Files",
                icon = Icons.Outlined.AttachFile,
                testTag = "popover_action_files",
                onClick = onFiles
            )

            HorizontalDivider(
                color = ObsidianGoldPrimary.copy(alpha = 0.16f),
                thickness = 0.8.dp,
                modifier = Modifier.padding(vertical = 4.dp, horizontal = 14.dp)
            )

            PopoverMenuItem(
                label = "Agents",
                icon = Icons.Outlined.SmartToy,
                testTag = "popover_action_agents",
                onClick = onAgents
            )
            PopoverMenuItem(
                label = "Memory",
                icon = Icons.Outlined.Bookmarks,
                testTag = "popover_action_memory",
                onClick = onMemory
            )
            PopoverMenuItem(
                label = "Models",
                icon = Icons.Outlined.ViewInAr,
                testTag = "popover_action_models",
                onClick = onModels
            )
        }
    }
}

@Composable
private fun PopoverMenuItem(
    label: String,
    icon: ImageVector,
    testTag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 38.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = ObsidianTextPrimary,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            color = ObsidianTextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Normal
        )
    }
}

@Composable
private fun ObsidianGoldDrawerContent(
    recentMessages: List<ChatMessageEntity>,
    routingPolicy: RoutingPolicy,
    memoryCount: Int,
    readinessLabel: String,
    onCloseDrawer: () -> Unit,
    onNewChat: () -> Unit,
    onSelectRecent: (ChatMessageEntity) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenVoiceAudio: () -> Unit
) {
    val routingSubtitle = when (routingPolicy) {
        RoutingPolicy.LOCAL_ONLY -> "Local Only"
        RoutingPolicy.AUTO -> "Hybrid Auto"
        RoutingPolicy.CLOUD_ONLY -> "Cloud Only"
    }

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .background(ObsidianDrawerSurface)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 18.dp, vertical = 14.dp)
    ) {
        // Header: small wireframe A + ATHENS (left), Close X (right)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                AthensWireframeMonogramCanvas(
                    isActive = false,
                    strokeDp = 0.85.dp,
                    showRadialGlow = false,
                    modifier = Modifier.size(26.dp)
                )
                Text(
                    text = "ATHENS",
                    color = ObsidianGoldPrimary,
                    fontSize = 15.sp,
                    letterSpacing = 3.2.sp,
                    fontWeight = FontWeight.Medium
                )
            }
            IconButton(
                onClick = onCloseDrawer,
                modifier = Modifier
                    .size(40.dp)
                    .testTag("drawer_close_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Close drawer",
                    tint = ObsidianTextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // "+ New Chat" card
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = ObsidianSurfaceElevated,
            border = BorderStroke(1.dp, ObsidianGoldPrimary.copy(alpha = 0.24f)),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onNewChat)
                .testTag("drawer_action_new_chat")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = "New Chat",
                    tint = ObsidianGoldPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "New Chat",
                    color = ObsidianTextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // Scrollable RECENT + SETTINGS
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            DrawerSectionHeader("RECENT")
            if (recentMessages.isEmpty()) {
                Text(
                    text = "No recent chats",
                    color = ObsidianTextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
                )
            } else {
                recentMessages.forEach { message ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onSelectRecent(message) }
                            .padding(horizontal = 8.dp, vertical = 11.dp)
                            .testTag("drawer_recent_item_${message.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ChatBubbleOutline,
                            contentDescription = null,
                            tint = ObsidianTextSecondary,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = message.content.replace('\n', ' ').trim().take(36),
                            color = ObsidianTextPrimary,
                            fontSize = 13.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            HorizontalDivider(
                color = ObsidianGoldPrimary.copy(alpha = 0.14f),
                thickness = 0.8.dp,
                modifier = Modifier.padding(vertical = 10.dp)
            )

            DrawerSectionHeader("SETTINGS")
            DrawerSettingRow(
                title = "AI Engine",
                subtitle = "Local · Cloud",
                icon = Icons.Outlined.Settings,
                testTag = "drawer_setting_ai_engine",
                onClick = onOpenSettings
            )
            DrawerSettingRow(
                title = "Local Models",
                subtitle = "LiteRT · Catalog",
                icon = Icons.Outlined.Memory,
                testTag = "drawer_setting_local_models",
                onClick = onOpenModels
            )
            DrawerSettingRow(
                title = "Agent Routing",
                subtitle = routingSubtitle,
                icon = Icons.Outlined.Route,
                testTag = "drawer_setting_agent_routing",
                onClick = onOpenSettings
            )
            DrawerSettingRow(
                title = "Memory Vault",
                subtitle = if (memoryCount > 0) "Context ($memoryCount)" else "Context",
                icon = Icons.Outlined.Bookmarks,
                testTag = "drawer_setting_memory_vault",
                onClick = onOpenMemory
            )
            DrawerSettingRow(
                title = "Voice & Audio",
                subtitle = "Live Talk",
                icon = Icons.Outlined.GraphicEq,
                testTag = "drawer_setting_voice_audio",
                onClick = onOpenVoiceAudio
            )
            DrawerSettingRow(
                title = "Appearance",
                subtitle = "Obsidian Gold",
                icon = Icons.Outlined.Palette,
                testTag = "drawer_setting_appearance",
                onClick = onOpenSettings
            )
            DrawerSettingRow(
                title = "Privacy & Security",
                subtitle = "Local-First",
                icon = Icons.Outlined.Security,
                testTag = "drawer_setting_privacy_security",
                onClick = onOpenSettings
            )
        }

        HorizontalDivider(
            color = ObsidianGoldPrimary.copy(alpha = 0.14f),
            thickness = 0.8.dp,
            modifier = Modifier.padding(bottom = 12.dp)
        )

        // Footer: Founder (left), Green dot + Real readiness status (right)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
                .testTag("drawer_footer_status"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.SmartToy,
                    contentDescription = "Founder",
                    tint = ObsidianGoldPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Founder",
                    color = ObsidianTextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .background(
                            color = if (readinessLabel == "Standby") ObsidianGoldPrimary else ObsidianReadyGreen,
                            shape = CircleShape
                        )
                )
                Text(
                    text = readinessLabel,
                    color = ObsidianTextSecondary,
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun DrawerSectionHeader(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 6.dp),
        color = ObsidianTextSecondary,
        fontSize = 10.sp,
        letterSpacing = 1.8.sp,
        fontFamily = JetBrainsMonoFontFamily,
        fontWeight = FontWeight.Medium
    )
}

@Composable
private fun DrawerSettingRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    testTag: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 11.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = ObsidianGoldPrimary.copy(alpha = 0.82f),
            modifier = Modifier.size(19.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                color = ObsidianTextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                color = ObsidianTextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = "Open $title",
            tint = ObsidianTextSecondary,
            modifier = Modifier.size(17.dp)
        )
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
                    color = ObsidianGoldPrimary,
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
                Icon(Icons.Outlined.Close, contentDescription = "Close terminal", tint = ObsidianTextPrimary)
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
                focusedBorderColor = ObsidianGoldPrimary,
                unfocusedBorderColor = Color(0xFF2B303D),
                focusedTextColor = ObsidianTextPrimary,
                unfocusedTextColor = ObsidianTextPrimary
            )
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = { onExecuteShell(shellCommand) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = ObsidianGoldPrimary,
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
                    containerColor = ObsidianSurfaceElevated,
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
