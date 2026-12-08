package com.example.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.ScreenshotMonitor
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.studio.StudioWebGenerator
import com.example.core.voice.VoicePhase
import com.example.ui.AthensViewModel
import com.example.ui.StudioUiState
import com.example.ui.components.AthensWireframeMonogramCanvas
import com.example.ui.components.BrainDotsThinkingIndicator
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class StudioViewMode {
    PREVIEW,
    CODE
}

private val StudioPureBlack = Color(0xFF000000)
private val StudioSurface = Color(0xFF0E0D0C)
private val StudioComposerBg = Color(0xFF0D0C0B)
private val StudioPopoverBg = Color(0xFF11100F)
private val StudioButtonSurface = Color(0xFF141210)
private val StudioChampagne = Color(0xFFD8B992)
private val StudioChampagneBright = Color(0xFFE6C687)
private val StudioMetallicStart = Color(0xFFF2DCB8)
private val StudioMetallicEnd = Color(0xFFC59B68)
private val StudioWarmText = Color(0xFFEDE0CE)
private val StudioMutedText = Color(0xFF9C8F7E)
private val StudioErrorTint = Color(0xFFE07A7A)

@Composable
fun AthensStudioScreen(
    viewModel: AthensViewModel,
    onToggleDictation: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val coroutineScope = rememberCoroutineScope()
    val studioState by viewModel.studioState.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()

    var promptText by remember { mutableStateOf("") }
    var galleryAutoGenerate by remember { mutableStateOf(true) }

    val isDictating = voiceState.phase == VoicePhase.LISTENING

    LaunchedEffect(voiceState.partialTranscript, voiceState.lastTranscript, voiceState.phase) {
        val transcript = voiceState.partialTranscript.ifBlank { voiceState.lastTranscript }.trim()
        if (voiceState.phase == VoicePhase.LISTENING && transcript.isNotBlank()) {
            promptText = transcript
        }
    }

    LaunchedEffect(studioState.feedbackMessage) {
        if (!studioState.feedbackMessage.isNullOrBlank()) {
            delay(4000L)
            viewModel.dismissStudioFeedback()
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.importStudioGalleryImage(
                context = context,
                uri = uri,
                autoGenerate = galleryAutoGenerate
            )
        }
    }

    fun launchGalleryPicker(autoGenerate: Boolean) {
        galleryAutoGenerate = autoGenerate
        photoPickerLauncher.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    }

    fun shareGeneratedHtml() {
        if (studioState.htmlCode.isBlank()) {
            viewModel.showStudioFeedback("ยังไม่มีไฟล์ index.html ให้แชร์ครับนายท่าน", isError = true)
            return
        }
        val projectId = studioState.projectId
        coroutineScope.launch(Dispatchers.IO) {
            val file = viewModel.studioProjectFile()
            if (file == null || !file.exists()) {
                viewModel.showStudioFeedback("ยังไม่มีไฟล์ index.html ให้แชร์ครับนายท่าน", isError = true)
                return@launch
            }
            val chooserIntent = runCatching {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/html"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "ATHENS Studio • $projectId.html")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                Intent.createChooser(sendIntent, "แชร์ไฟล์ HTML จาก ATHENS Studio").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            withContext(Dispatchers.Main) {
                chooserIntent.onSuccess { chooser ->
                    runCatching { context.startActivity(chooser) }.onFailure { err ->
                        viewModel.showStudioFeedback(
                            "แชร์ไฟล์ไม่สำเร็จ: ${err.localizedMessage ?: "เกิดข้อผิดพลาด"}",
                            isError = true
                        )
                    }
                }.onFailure { err ->
                    viewModel.showStudioFeedback(
                        "แชร์ไฟล์ไม่สำเร็จ: ${err.localizedMessage ?: "เกิดข้อผิดพลาด"}",
                        isError = true
                    )
                }
            }
        }
    }

    AthensStudioContent(
        state = studioState,
        promptText = promptText,
        isDictating = isDictating,
        onPromptChange = { promptText = it },
        onSubmitPrompt = {
            val payload = promptText.trim()
            if (payload.isNotBlank() || studioState.pendingVisualAttachment != null) {
                promptText = ""
                viewModel.submitStudioPrompt(payload)
            }
        },
        onBack = onBack,
        onScanCamera = viewModel::triggerStudioCameraCapture,
        onScanScreen = viewModel::triggerStudioScreenCapture,
        onPickFromGalleryEmpty = { launchGalleryPicker(autoGenerate = true) },
        onAttachFromGallery = { launchGalleryPicker(autoGenerate = false) },
        onClearAttachment = viewModel::clearStudioAttachment,
        onUndo = viewModel::undoStudioVersion,
        onShareHtml = ::shareGeneratedHtml,
        onRunOnTermux = viewModel::syncStudioToTermux,
        onCopyAllCode = {
            if (studioState.htmlCode.isNotBlank()) {
                clipboardManager.setText(AnnotatedString(studioState.htmlCode))
                viewModel.showStudioFeedback("คัดลอกโค้ด HTML ทั้งหมดแล้วครับนายท่าน", isError = false)
            }
        },
        onToggleDictation = onToggleDictation,
        onDismissFeedback = viewModel::dismissStudioFeedback
    )
}

@Composable
fun AthensStudioContent(
    state: StudioUiState,
    promptText: String,
    isDictating: Boolean = false,
    onPromptChange: (String) -> Unit,
    onSubmitPrompt: () -> Unit,
    onBack: () -> Unit,
    onScanCamera: () -> Unit,
    onScanScreen: () -> Unit,
    onPickFromGalleryEmpty: () -> Unit,
    onAttachFromGallery: () -> Unit,
    onClearAttachment: () -> Unit = {},
    onUndo: () -> Unit,
    onShareHtml: () -> Unit,
    onRunOnTermux: () -> Unit,
    onCopyAllCode: () -> Unit,
    onToggleDictation: () -> Unit = {},
    onDismissFeedback: () -> Unit = {},
    initialViewMode: StudioViewMode = StudioViewMode.PREVIEW
) {
    var viewMode by remember(initialViewMode) { mutableStateOf(initialViewMode) }
    var exportMenuExpanded by remember { mutableStateOf(false) }
    var attachMenuExpanded by remember { mutableStateOf(false) }
    val activeWebViewRef = remember { arrayOfNulls<WebView>(1) }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    fun handleNavigateBack() {
        activeWebViewRef[0]?.let { webView ->
            runCatching {
                webView.stopLoading()
                webView.onPause()
            }
        }
        exportMenuExpanded = false
        attachMenuExpanded = false
        onBack()
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    BackHandler(enabled = true) {
        handleNavigateBack()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StudioPureBlack)
            .testTag("athens_studio_screen")
    ) {
        // ==================== TOP BAR ====================
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .zIndex(3f)
                .background(StudioPureBlack)
                .statusBarsPadding()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(
                onClick = ::handleNavigateBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("studio_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.cd_navigate_back),
                    tint = StudioChampagne
                )
            }

            // Center capsule toggle [ Preview | Code ]
            StudioModeToggleCapsule(
                selectedMode = viewMode,
                onSelectMode = { targetMode ->
                    if (targetMode != StudioViewMode.PREVIEW) {
                        activeWebViewRef[0]?.let { webView ->
                            runCatching {
                                webView.stopLoading()
                                webView.onPause()
                            }
                        }
                    }
                    viewMode = targetMode
                }
            )

            // Right action cluster: Undo + Export/Share menu
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                IconButton(
                    onClick = onUndo,
                    enabled = state.canUndo,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("studio_undo_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Undo,
                        contentDescription = stringResource(R.string.cd_studio_undo),
                        tint = if (state.canUndo) StudioChampagne else StudioMutedText.copy(alpha = 0.35f)
                    )
                }

                Box {
                    IconButton(
                        onClick = { exportMenuExpanded = true },
                        enabled = state.htmlCode.isNotBlank() && !state.isGenerating,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("studio_export_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.IosShare,
                            contentDescription = stringResource(R.string.cd_studio_export),
                            tint = if (state.htmlCode.isNotBlank() && !state.isGenerating) {
                                StudioChampagne
                            } else {
                                StudioMutedText.copy(alpha = 0.35f)
                            }
                        )
                    }

                    DropdownMenu(
                        expanded = exportMenuExpanded,
                        onDismissRequest = { exportMenuExpanded = false },
                        containerColor = StudioPopoverBg,
                        border = BorderStroke(0.9.dp, StudioChampagne.copy(alpha = 0.32f)),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Export / Share .html",
                                    color = StudioWarmText,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.IosShare,
                                    contentDescription = null,
                                    tint = StudioChampagne,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            onClick = {
                                exportMenuExpanded = false
                                onShareHtml()
                            },
                            modifier = Modifier.testTag("studio_share_html_action")
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Run on Termux",
                                    color = StudioWarmText,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Terminal,
                                    contentDescription = null,
                                    tint = StudioChampagneBright,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            onClick = {
                                exportMenuExpanded = false
                                onRunOnTermux()
                            },
                            modifier = Modifier.testTag("studio_run_termux_action")
                        )
                    }
                }
            }
        }

        HorizontalDivider(
            thickness = 0.6.dp,
            color = StudioChampagne.copy(alpha = 0.14f)
        )

        // ==================== STATUS / FEEDBACK STRIP ====================
        if (state.isGenerating) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                BrainDotsThinkingIndicator(
                    isThinking = true,
                    statusSubtitle = state.statusStepText.ifBlank { "กำลังสร้างเว็บ..." }
                )
            }
        } else if (!state.feedbackMessage.isNullOrBlank()) {
            StudioStatusPill(
                text = state.feedbackMessage,
                isError = state.isFeedbackError,
                onDismiss = onDismissFeedback,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("studio_feedback_pill")
            )
        } else if (state.lastSummaryChip.isNotBlank() && state.htmlCode.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = StudioSurface,
                    border = BorderStroke(0.7.dp, StudioChampagne.copy(alpha = 0.28f)),
                    modifier = Modifier.testTag("studio_summary_chip")
                ) {
                    Text(
                        text = state.lastSummaryChip,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = StudioChampagneBright,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }

                if (viewMode == StudioViewMode.CODE) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = StudioButtonSurface,
                        border = BorderStroke(0.8.dp, StudioChampagne.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(onClick = onCopyAllCode)
                            .testTag("studio_copy_code_button")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = stringResource(R.string.cd_studio_copy_all),
                                tint = StudioChampagneBright,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Copy All",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = StudioWarmText
                            )
                        }
                    }
                }
            }
        }

        // ==================== WORKSPACE BODY ====================
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .zIndex(0f)
        ) {
            if (state.htmlCode.isBlank()) {
                StudioEmptyWorkspace(
                    isGenerating = state.isGenerating,
                    onScanCamera = onScanCamera,
                    onScanScreen = onScanScreen,
                    onPickFromGallery = onPickFromGalleryEmpty
                )
            } else {
                when (viewMode) {
                    StudioViewMode.PREVIEW -> {
                        StudioLiveWebPreview(
                            htmlCode = state.htmlCode,
                            onWebViewReady = { webView -> activeWebViewRef[0] = webView },
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag("studio_webview_preview")
                        )
                    }

                    StudioViewMode.CODE -> {
                        StudioCodeViewer(
                            htmlCode = state.htmlCode,
                            showFloatingCopy = state.lastSummaryChip.isBlank(),
                            onCopyAll = onCopyAllCode,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }

        // ==================== BOTTOM REFINE COMPOSER ====================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .zIndex(3f)
                .background(StudioPureBlack)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (state.pendingAttachmentLabel.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = StudioButtonSurface,
                    border = BorderStroke(0.8.dp, StudioChampagne.copy(alpha = 0.35f)),
                    modifier = Modifier.testTag("studio_attachment_chip")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PhotoLibrary,
                            contentDescription = null,
                            tint = StudioChampagneBright,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = state.pendingAttachmentLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = StudioWarmText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.cd_clear_visual),
                            tint = StudioMutedText,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable(onClick = onClearAttachment)
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .athensComposerGlowBorder(
                        cornerRadius = 24.dp,
                        durationMillis = 4000
                    )
                    .clip(RoundedCornerShape(24.dp))
                    .background(StudioComposerBg)
                    .testTag("studio_refine_composer")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BasicTextField(
                        value = promptText,
                        onValueChange = onPromptChange,
                        enabled = !state.isGenerating,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = StudioWarmText,
                            fontSize = 14.5.sp,
                            lineHeight = 20.sp
                        ),
                        cursorBrush = SolidColor(StudioChampagneBright),
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { onSubmitPrompt() }),
                        decorationBox = { innerTextField ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 2.dp, vertical = 4.dp)
                            ) {
                                if (promptText.isEmpty()) {
                                    Text(
                                        text = "สั่งสร้างหรือแก้หน้าเว็บนี้...",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.5.sp),
                                        color = StudioMutedText.copy(alpha = 0.78f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                innerTextField()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("studio_prompt_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Box {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(StudioButtonSurface)
                                    .border(0.8.dp, StudioChampagne.copy(alpha = 0.30f), CircleShape)
                                    .clickable(
                                        enabled = !state.isGenerating,
                                        role = Role.Button,
                                        onClick = { attachMenuExpanded = true }
                                    )
                                    .testTag("studio_attach_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = stringResource(R.string.cd_studio_attach),
                                    tint = StudioChampagne,
                                    modifier = Modifier.size(19.dp)
                                )
                            }

                            DropdownMenu(
                                expanded = attachMenuExpanded,
                                onDismissRequest = { attachMenuExpanded = false },
                                containerColor = StudioPopoverBg,
                                border = BorderStroke(0.9.dp, StudioChampagne.copy(alpha = 0.32f)),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Scan Camera", color = StudioWarmText) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.PhotoCamera,
                                            contentDescription = null,
                                            tint = StudioChampagne,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    onClick = {
                                        attachMenuExpanded = false
                                        onScanCamera()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Scan Screen", color = StudioWarmText) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.ScreenshotMonitor,
                                            contentDescription = null,
                                            tint = StudioChampagne,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    onClick = {
                                        attachMenuExpanded = false
                                        onScanScreen()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("From Gallery", color = StudioWarmText) },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Default.PhotoLibrary,
                                            contentDescription = null,
                                            tint = StudioChampagne,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    onClick = {
                                        attachMenuExpanded = false
                                        onAttachFromGallery()
                                    }
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isDictating) StudioChampagneBright.copy(alpha = 0.22f)
                                        else StudioButtonSurface
                                    )
                                    .border(
                                        0.8.dp,
                                        if (isDictating) StudioChampagneBright else StudioChampagne.copy(alpha = 0.28f),
                                        CircleShape
                                    )
                                    .clickable(
                                        enabled = !state.isGenerating,
                                        role = Role.Button,
                                        onClick = onToggleDictation
                                    )
                                    .testTag("studio_mic_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = stringResource(R.string.cd_voice_mic),
                                    tint = if (isDictating) StudioChampagneBright else StudioChampagne,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            val canSend = !state.isGenerating &&
                                (promptText.isNotBlank() || state.pendingVisualAttachment != null)
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (canSend) {
                                            Brush.linearGradient(
                                                colors = listOf(StudioMetallicStart, StudioMetallicEnd)
                                            )
                                        } else {
                                            SolidColor(StudioButtonSurface)
                                        }
                                    )
                                    .border(
                                        0.8.dp,
                                        if (canSend) StudioMetallicStart.copy(alpha = 0.7f)
                                        else StudioChampagne.copy(alpha = 0.22f),
                                        CircleShape
                                    )
                                    .clickable(
                                        enabled = canSend,
                                        role = Role.Button,
                                        onClick = onSubmitPrompt
                                    )
                                    .testTag("studio_send_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.Send,
                                    contentDescription = stringResource(R.string.cd_studio_send),
                                    tint = if (canSend) StudioPureBlack else StudioMutedText.copy(alpha = 0.5f),
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioModeToggleCapsule(
    selectedMode: StudioViewMode,
    onSelectMode: (StudioViewMode) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = StudioSurface,
        border = BorderStroke(0.9.dp, StudioChampagne.copy(alpha = 0.42f))
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            StudioCapsuleTab(
                label = "Preview",
                icon = Icons.Default.Visibility,
                selected = selectedMode == StudioViewMode.PREVIEW,
                onClick = { onSelectMode(StudioViewMode.PREVIEW) },
                testTagName = "studio_mode_preview"
            )
            StudioCapsuleTab(
                label = "Code",
                icon = Icons.Default.Code,
                selected = selectedMode == StudioViewMode.CODE,
                onClick = { onSelectMode(StudioViewMode.CODE) },
                testTagName = "studio_mode_code"
            )
        }
    }
}

@Composable
private fun StudioCapsuleTab(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    testTagName: String
) {
    val bgColor = if (selected) StudioChampagne.copy(alpha = 0.18f) else Color.Transparent
    val textColor = if (selected) StudioChampagneBright else StudioMutedText

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
            .testTag(testTagName)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = textColor,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 12.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                letterSpacing = 0.4.sp
            ),
            color = textColor,
            maxLines = 1
        )
    }
}

@Composable
private fun StudioEmptyWorkspace(
    isGenerating: Boolean,
    onScanCamera: () -> Unit,
    onScanScreen: () -> Unit,
    onPickFromGallery: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center
        ) {
            AthensWireframeMonogramCanvas(
                isActive = isGenerating,
                strokeDp = 1.1.dp,
                showRadialGlow = true,
                modifier = Modifier.size(44.dp)
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Text(
            text = "ATHENS STUDIO",
            style = MaterialTheme.typography.titleLarge.copy(
                fontSize = 19.sp,
                letterSpacing = 3.0.sp,
                fontWeight = FontWeight.SemiBold
            ),
            color = StudioChampagneBright,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("studio_empty_title")
        )

        Spacer(modifier = Modifier.height(4.dp))

        Text(
            text = "Vision-to-Live-Web • สแกนกล้อง หน้าจอ หรือเลือกรูปภาพ\nเพื่อสร้างหน้าเว็บ HTML5 ใช้งานจริงได้ทันที",
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 12.5.sp,
                lineHeight = 18.sp
            ),
            color = StudioMutedText,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 360.dp)
        )

        Spacer(modifier = Modifier.height(18.dp))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 380.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            StudioEmptyActionButton(
                title = "Scan Camera",
                subtitle = "ถ่ายภาพสเก็ตช์หรือหน้าจอด้วย CameraX",
                icon = Icons.Default.PhotoCamera,
                enabled = !isGenerating,
                onClick = onScanCamera,
                testTagName = "studio_scan_camera_button"
            )
            StudioEmptyActionButton(
                title = "Scan Screen",
                subtitle = "จับภาพหน้าจอแอปอื่นด้วย MediaProjection",
                icon = Icons.Default.ScreenshotMonitor,
                enabled = !isGenerating,
                onClick = onScanScreen,
                testTagName = "studio_scan_screen_button"
            )
            StudioEmptyActionButton(
                title = "From Gallery",
                subtitle = "เลือกรูปภาพ UI หรือไวร์เฟรมจากแกลเลอรี",
                icon = Icons.Default.PhotoLibrary,
                enabled = !isGenerating,
                onClick = onPickFromGallery,
                testTagName = "studio_from_gallery_button"
            )
        }
    }
}

@Composable
private fun StudioEmptyActionButton(
    title: String,
    subtitle: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
    testTagName: String
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = StudioButtonSurface,
        border = BorderStroke(
            width = 0.9.dp,
            color = if (enabled) StudioChampagne.copy(alpha = 0.38f) else StudioChampagne.copy(alpha = 0.14f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(testTagName)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(StudioChampagne.copy(alpha = 0.12f))
                    .border(0.7.dp, StudioChampagne.copy(alpha = 0.32f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = StudioChampagneBright,
                    modifier = Modifier.size(20.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.3.sp
                    ),
                    color = StudioWarmText
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = StudioMutedText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private const val WEBVIEW_DESTROYED_TAG = "athens_studio_webview_destroyed"

private fun releaseWebViewSafely(webView: WebView) {
    if (webView.tag == WEBVIEW_DESTROYED_TAG) return
    webView.tag = WEBVIEW_DESTROYED_TAG
    runCatching {
        webView.stopLoading()
        webView.onPause()
        webView.webChromeClient = null
        webView.webViewClient = WebViewClient()
        webView.clearHistory()
        webView.removeAllViews()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun StudioLiveWebPreview(
    htmlCode: String,
    onWebViewReady: (WebView?) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val preparedHtml by produceState(initialValue = "", key1 = htmlCode) {
        value = withContext(Dispatchers.IO) {
            StudioWebGenerator.extractCleanHtml(htmlCode).ifBlank { htmlCode }
        }
    }

    val webViewHolder = remember { arrayOfNulls<WebView>(1) }
    var lastLoadedHtml by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            val current = webViewHolder[0] ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_PAUSE -> runCatching { current.onPause() }
                Lifecycle.Event.ON_RESUME -> runCatching { current.onResume() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onWebViewReady(null)
            webViewHolder[0]?.let { view ->
                webViewHolder[0] = null
                releaseWebViewSafely(view)
            }
        }
    }

    Box(
        modifier = modifier
            .background(StudioPureBlack)
            .clipToBounds()
    ) {
        if (preparedHtml.isNotBlank()) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        clipToOutline = true
                        overScrollMode = WebView.OVER_SCROLL_NEVER
                        isVerticalScrollBarEnabled = false
                        isHorizontalScrollBarEnabled = false
                        setBackgroundColor(AndroidColor.BLACK)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.builtInZoomControls = false
                        settings.displayZoomControls = false
                        settings.cacheMode = WebSettings.LOAD_NO_CACHE
                        webViewClient = WebViewClient()
                        webChromeClient = WebChromeClient()
                    }.also { created ->
                        webViewHolder[0] = created
                        onWebViewReady(created)
                    }
                },
                update = { view ->
                    if (view.tag != WEBVIEW_DESTROYED_TAG && lastLoadedHtml != preparedHtml) {
                        lastLoadedHtml = preparedHtml
                        view.loadDataWithBaseURL(
                            "https://athens.local/",
                            preparedHtml,
                            "text/html",
                            "UTF-8",
                            null
                        )
                    }
                },
                onRelease = { view ->
                    onWebViewReady(null)
                    if (webViewHolder[0] === view) {
                        webViewHolder[0] = null
                    }
                    releaseWebViewSafely(view)
                },
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
            )
        }
    }
}

@Composable
private fun StudioCodeViewer(
    htmlCode: String,
    showFloatingCopy: Boolean,
    onCopyAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .background(StudioSurface)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (showFloatingCopy) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = StudioButtonSurface,
                    border = BorderStroke(0.8.dp, StudioChampagne.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(onClick = onCopyAll)
                        .testTag("studio_copy_code_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = stringResource(R.string.cd_studio_copy_all),
                            tint = StudioChampagneBright,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Copy All",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = StudioWarmText
                        )
                    }
                }
            }
        }

        val vScroll = rememberScrollState()
        val hScroll = rememberScrollState()

        SelectionContainer(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(StudioPureBlack)
                .border(0.7.dp, StudioChampagne.copy(alpha = 0.20f), RoundedCornerShape(12.dp))
                .verticalScroll(vScroll)
                .horizontalScroll(hScroll)
                .padding(14.dp)
                .testTag("studio_code_viewer")
        ) {
            Text(
                text = htmlCode,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = JetBrainsMonoFontFamily,
                    fontSize = 12.sp,
                    lineHeight = 18.sp
                ),
                color = StudioWarmText
            )
        }
    }
}

@Composable
private fun StudioStatusPill(
    text: String,
    isError: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = if (isError) StudioErrorTint else StudioChampagneBright
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = StudioSurface,
        border = BorderStroke(0.8.dp, accent.copy(alpha = 0.40f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = accent,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Dismiss message",
                tint = StudioMutedText,
                modifier = Modifier
                    .size(16.dp)
                    .clickable(onClick = onDismiss)
            )
        }
    }
}
