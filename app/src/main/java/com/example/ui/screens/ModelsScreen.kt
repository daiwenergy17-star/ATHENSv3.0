package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.core.permissions.PermissionSnapshot
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import com.example.data.local.BritishWitLevel
import com.example.data.local.RoutingPolicy
import com.example.core.ai.AmmsModelManager
import com.example.core.ai.LocalEngineState
import com.example.core.ai.ModelDownloadProgress
import com.example.core.ai.ModelImportProgress
import com.example.core.autonomous.AutonomousEngineState
import com.example.core.autonomous.SandboxLanguage
import com.example.core.evolution.EvolutionSuiteState
import com.example.core.omni.OmniSuiteState
import com.example.core.plugins.UniversalPluginState
import com.example.core.protocol.ProtocolStep
import com.example.data.local.LocalModelEntity
import com.example.data.local.MemoryEntryEntity
import com.example.data.local.ProtocolEntity
import com.example.data.local.SovereignSettings
import com.example.ui.AmmsFeedback
import com.example.ui.ConnectionTestState
import com.example.ui.ModelsSection
import com.example.ui.components.HolographicCard
import com.example.ui.components.StatusPill
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.ElectricAzure
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelsScreen(
    settings: SovereignSettings,
    models: List<LocalModelEntity>,
    localEngineState: LocalEngineState,
    downloadProgress: ModelDownloadProgress?,
    ammsFeedback: AmmsFeedback?,
    connectionTestState: ConnectionTestState,
    voiceState: VoiceCortexState,
    permissionSnapshot: PermissionSnapshot,
    telemetryOnline: Boolean,
    onSelectRoutingPolicy: (RoutingPolicy) -> Unit,
    onSelectWitLevel: (BritishWitLevel) -> Unit,
    onRequestMicPermission: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onToggleAmbientService: () -> Unit,
    onToggleFloatingHud: () -> Unit,
    onToggleVoiceAutoSpeak: (Boolean) -> Unit,
    onToggleHandsFreeBargeIn: (Boolean) -> Unit,
    onToggleProactiveAlerts: (Boolean) -> Unit,
    onRequestContextPermissions: () -> Unit,
    onSelectVoiceLanguage: (String) -> Unit,
    onSelectGeminiModel: (String) -> Unit,
    onSelectLiveModel: (String) -> Unit = {},
    onSaveApiKey: (String) -> Unit,
    onTestGeminiConnection: () -> Unit,
    onSelectBackend: (String) -> Unit,
    onImportModel: (Uri, String, String) -> Unit,
    onDownloadModel: (String, String?, String, String, String) -> Unit,
    onCancelDownload: () -> Unit,
    onLoadModel: (String, String?) -> Unit,
    onUnloadModel: () -> Unit,
    onDeleteModel: (String) -> Unit,
    onDismissFeedback: () -> Unit,
    memoryCount: Int = 0,
    recentMemories: List<MemoryEntryEntity> = emptyList(),
    onOpenNotificationListenerSettings: () -> Unit = {},
    onClearMemories: () -> Unit = {},
    onRequestCameraPermission: () -> Unit = {},
    importProgress: ModelImportProgress? = null,
    protocols: List<ProtocolEntity> = emptyList(),
    activeProtocolId: String? = null,
    onRunProtocol: (String) -> Unit = {},
    onDeleteProtocol: (String) -> Unit = {},
    onCreateProtocol: (String, String, String, List<ProtocolStep>, Boolean, Boolean) -> Unit = { _, _, _, _, _, _ -> },
    onSaveWebhookConfig: (String, String) -> Unit = { _, _ -> },
    onTestWebhook: (String) -> Unit = {},
    onSaveSshConfig: (String, Int, String, String) -> Unit = { _, _, _, _ -> },
    onTestSsh: (String) -> Unit = {},
    accessibilityConnected: Boolean = false,
    activeAccessibilityPackage: String? = null,
    onOpenAccessibilitySettings: () -> Unit = {},
    autonomousState: AutonomousEngineState = AutonomousEngineState(),
    onRunAutonomousGoal: (String) -> Unit = {},
    onEnqueueAutonomousGoal: (String) -> Unit = {},
    onCancelAutonomousWork: () -> Unit = {},
    onRunSandboxScript: (String, SandboxLanguage, Long) -> Unit = { _, _, _ -> },
    omniState: OmniSuiteState = OmniSuiteState(),
    onFetchGlobalWeather: (String) -> Unit = {},
    onFetchSatelliteLayer: (String, Boolean) -> Unit = { _, _ -> },
    onAddRemoteCamera: (String, String, String) -> Unit = { _, _, _ -> },
    onRemoveRemoteCamera: (String) -> Unit = {},
    onCaptureRemoteCamera: (String, Boolean) -> Unit = { _, _ -> },
    onScanLocalNetwork: (String) -> Unit = {},
    onExecuteSystemShell: (String, String) -> Unit = { _, _ -> },
    onProbeAccessTiers: () -> Unit = {},
    onExecuteWithEscalation: (String, String, String) -> Unit = { _, _, _ -> },
    evolutionState: EvolutionSuiteState = EvolutionSuiteState(),
    onSaveGitHubConfig: (String, String) -> Unit = { _, _ -> },
    onTestGitHubConnection: (String, String) -> Unit = { _, _ -> },
    onCheckCiBuildStatus: (String) -> Unit = {},
    onTriggerSelfOtaUpdate: (String, String) -> Unit = { _, _ -> },
    pluginState: UniversalPluginState = UniversalPluginState(),
    onInstallPlugin: (String, String, String, String) -> Unit = { _, _, _, _ -> },
    onTogglePlugin: (String, Boolean) -> Unit = { _, _ -> },
    onRemovePlugin: (String) -> Unit = {},
    initialSection: ModelsSection = ModelsSection.OVERVIEW,
    modifier: Modifier = Modifier
) {
    var apiKeyInput by rememberSaveable(settings.customGeminiApiKey) {
        mutableStateOf(settings.customGeminiApiKey)
    }
    var showApiKey by rememberSaveable { mutableStateOf(false) }
    var expectedShaInput by rememberSaveable { mutableStateOf("") }
    var showCustomDownloadDialog by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onImportModel(uri, expectedShaInput, settings.preferredBackend)
        }
    }

    LaunchedEffect(initialSection, models.size, ammsFeedback != null) {
        val targetKey = when (initialSection) {
            ModelsSection.OVERVIEW -> null
            ModelsSection.AMMS_MODELS -> "section_amms_models"
            ModelsSection.ROUTING -> "section_routing"
            ModelsSection.VOICE_AUDIO -> "section_voice_audio"
            ModelsSection.MEMORY_VAULT -> "section_memory_vault"
            ModelsSection.AGENTS_PLUGINS -> "section_protocols"
        }
        if (targetKey != null) {
            val baseOffset = if (ammsFeedback != null) 1 else 0
            val index = when (targetKey) {
                "section_amms_models" -> 2 + baseOffset
                "section_routing" -> 3 + baseOffset + models.size
                "section_voice_audio" -> 4 + baseOffset + models.size
                "section_memory_vault" -> 5 + baseOffset + models.size
                "section_protocols" -> 6 + baseOffset + models.size
                else -> 0
            }
            listState.scrollToItem(index.coerceAtLeast(0))
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("models_screen_list"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(key = "section_accessibility") {
                HolographicCard(modifier = Modifier.fillMaxWidth()) {
                    Text("CROSS-APP AUTOMATION • ACCESSIBILITY", style = MaterialTheme.typography.titleSmall, color = SovereignAmber)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = if (accessibilityConnected) "ATHENS Accessibility Service: CONNECTED" else "ATHENS Accessibility Service: DISABLED",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (accessibilityConnected) EmeraldNominal else TextSecondary
                    )
                    if (activeAccessibilityPackage != null) {
                        Text("Active app: $activeAccessibilityPackage", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        "เปิดสิทธิ์ด้วยตนเองก่อนใช้งาน หากติดตั้ง APK บน Android 13–17 แล้วระบบบล็อก ให้ไปที่ข้อมูลแอป ATHENS > เมนู ⋮ > Allow restricted settings แล้วกลับมาเปิด Accessibility อีกครั้ง เนื้อหาหน้าจอที่อ่านได้อาจถูกส่งให้ AI Engine ปัจจุบันเมื่อสั่งงาน ควรหลีกเลี่ยงหน้าจอข้อมูลอ่อนไหว",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(onClick = onOpenAccessibilitySettings, modifier = Modifier.fillMaxWidth().testTag("open_accessibility_settings")) {
                        Text("เปิดการตั้งค่า Accessibility")
                    }
                }
            }
            if (ammsFeedback != null) {
                item(key = "section_amms_feedback") {
                    val color = if (ammsFeedback.isError) CrimsonAlert else EmeraldNominal
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = color.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, color),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = ammsFeedback.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = color,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onDismissFeedback) {
                                Text("OK", color = color)
                            }
                        }
                    }
                }
            }

            item(key = "section_cloud_gemini") {
                HolographicCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Cloud,
                            contentDescription = null,
                            tint = HolographicCyan
                        )
                        Text(
                            text = "CLOUD GEMINI REST CONFIGURATION",
                            style = MaterialTheme.typography.titleSmall,
                            color = HolographicCyan
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    val restModels = listOf(
                        SovereignSettings.DEFAULT_GEMINI_MODEL to "gemini-3.5-flash-lite (Default)",
                        "gemini-3.5-flash" to "gemini-3.5-flash",
                        "gemini-2.5-flash" to "gemini-2.5-flash",
                        "gemini-2.5-pro" to "gemini-2.5-pro"
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        restModels.forEach { (id, label) ->
                            FilterChip(
                                selected = settings.geminiModelId == id,
                                onClick = { onSelectGeminiModel(id) },
                                label = { Text(label) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("gemini_model_$id")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "GEMINI LIVE VOICE MODEL (BIDIRECTIONAL AUDIO + TOOLS)",
                        style = MaterialTheme.typography.labelSmall,
                        color = HolographicCyan
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    val liveModels = listOf(
                        SovereignSettings.DEFAULT_LIVE_MODEL to "gemini-3.8-live (Default)",
                        "models/gemini-2.5-flash-native-audio-preview-12-2025" to "gemini-2.5-flash-native-audio",
                        "models/gemini-3.1-flash-live-preview" to "gemini-3.1-flash-live"
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        liveModels.forEach { (id, label) ->
                            val cleanTag = id.removePrefix("models/")
                            FilterChip(
                                selected = settings.liveModelId == id,
                                onClick = { onSelectLiveModel(id) },
                                label = { Text(label) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("live_model_$cleanTag")
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Direct Gemini REST (${settings.geminiModelId}) • Live (${settings.liveModelId.removePrefix("models/")}) • 503 Auto-Retry 2x",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text("User Gemini API Key (overrides Secrets Panel)") },
                        placeholder = {
                            Text(
                                if (settings.hasValidGeminiKey) "Key active from Secrets/DataStore"
                                else "Paste AIza... key here"
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                        leadingIcon = {
                            Icon(imageVector = Icons.Default.Key, contentDescription = null)
                        },
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = stringResource(R.string.cd_toggle_key_visibility)
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("gemini_api_key_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { onSaveApiKey(apiKeyInput) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("save_api_key_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HolographicCyan,
                                contentColor = ObsidianVoid
                            )
                        ) {
                            Text("Save API Key")
                        }
                        OutlinedButton(
                            onClick = onTestGeminiConnection,
                            enabled = connectionTestState !is ConnectionTestState.Testing,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("test_gemini_connection_button")
                        ) {
                            Text(
                                if (connectionTestState is ConnectionTestState.Testing) "Testing..."
                                else "Test Connection"
                            )
                        }
                    }

                    when (connectionTestState) {
                        is ConnectionTestState.Success -> {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Verified: ${connectionTestState.reply}",
                                style = MaterialTheme.typography.bodySmall,
                                color = EmeraldNominal
                            )
                        }
                        is ConnectionTestState.Failure -> {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Error: ${connectionTestState.error}",
                                style = MaterialTheme.typography.bodySmall,
                                color = CrimsonAlert
                            )
                        }
                        else -> Unit
                    }
                }
            }

            item(key = "section_amms_models") {
                HolographicCard(
                    modifier = Modifier.fillMaxWidth(),
                    isHighlighted = localEngineState.isLoaded
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Memory,
                                contentDescription = null,
                                tint = EmeraldNominal
                            )
                            Text(
                                text = "AMMS • LITERT-LM RUNTIME",
                                style = MaterialTheme.typography.titleSmall,
                                color = EmeraldNominal,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                        StatusPill(
                            label = when {
                                localEngineState.isInitializing -> "LOADING RAM"
                                localEngineState.isLoaded -> "LOADED (${localEngineState.backend})"
                                else -> "IDLE"
                            },
                            color = when {
                                localEngineState.isInitializing -> SovereignAmber
                                localEngineState.isLoaded -> EmeraldNominal
                                else -> SovereignAmber
                            },
                            modifier = Modifier.widthIn(max = 185.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = when {
                            localEngineState.isInitializing ->
                                "กำลังโหลดโมเดล LiteRT-LM เข้าสู่หน่วยความจำ RAM แบบ Asynchronous กรุณารอสักครู่ครับนายท่าน..."
                            localEngineState.isLoaded ->
                                "Active Session: ${localEngineState.activeModelName}"
                            else ->
                                "ยังไม่มีโมเดล Local โหลดอยู่ใน RAM สามารถ Import ไฟล์ .litertlm / BIN (เช่น Qwen3.5-4B) เพื่อคัดลอกลงโฟลเดอร์ models และ Load เข้า RAM ได้ครับนายท่าน"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Backend:",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextSecondary
                        )
                        listOf("AUTO", "CPU", "GPU").forEach { backend ->
                            FilterChip(
                                selected = settings.preferredBackend == backend,
                                onClick = { onSelectBackend(backend) },
                                label = { Text(if (backend == "AUTO") "AUTO (GPU → CPU)" else backend) },
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("backend_${backend.lowercase()}")
                            )
                        }
                        if (localEngineState.isLoaded) {
                            Spacer(modifier = Modifier.weight(1f))
                            OutlinedButton(
                                onClick = onUnloadModel,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("unload_model_button")
                            ) {
                                Icon(Icons.Default.StopCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Unload")
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = expectedShaInput,
                        onValueChange = { expectedShaInput = it },
                        label = { Text("Optional Expected SHA-256 for Import") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("import_sha256_input")
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    if (importProgress != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp)
                        ) {
                            if (importProgress.totalBytes > 0L) {
                                LinearProgressIndicator(
                                    progress = { importProgress.fraction },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("import_progress_bar"),
                                    color = HolographicCyan
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("import_progress_bar"),
                                    color = HolographicCyan
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            val copiedStr = AmmsModelManager.formatBytes(importProgress.bytesCopied)
                            val totalStr = if (importProgress.totalBytes > 0L) {
                                " / ${AmmsModelManager.formatBytes(importProgress.totalBytes)}"
                            } else ""
                            Text(
                                text = "Copying ${importProgress.fileName} ($copiedStr$totalStr)...",
                                style = MaterialTheme.typography.labelSmall,
                                color = SovereignAmber
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { openDocumentLauncher.launch(arrayOf("*/*")) },
                            enabled = importProgress == null && !localEngineState.isInitializing,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("import_litert_button"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ElectricAzure,
                                contentColor = MaterialTheme.colorScheme.onSecondary
                            )
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = stringResource(R.string.cd_import_model))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (importProgress != null) "Copying..." else "Import Model",
                                maxLines = 1,
                                softWrap = false,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }

                        OutlinedButton(
                            onClick = { showCustomDownloadDialog = true },
                            enabled = importProgress == null,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("custom_url_download_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Custom URL",
                                maxLines = 1,
                                softWrap = false,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            items(models, key = { it.id }) { model ->
                AmmsModelCard(
                    model = model,
                    downloadProgress = downloadProgress?.takeIf { it.modelId == model.id },
                    preferredBackend = settings.preferredBackend,
                    isEngineInitializing = localEngineState.isInitializing,
                    onDownload = {
                        onDownloadModel(
                            model.id,
                            model.name,
                            model.downloadUrl,
                            model.expectedSha256,
                            settings.preferredBackend
                        )
                    },
                    onCancelDownload = onCancelDownload,
                    onLoad = { onLoadModel(model.id, settings.preferredBackend) },
                    onUnload = onUnloadModel,
                    onDelete = { onDeleteModel(model.id) }
                )
            }

            item(key = "section_routing") {
                HybridRouterSettingsCard(
                    settings = settings,
                    telemetryOnline = telemetryOnline,
                    localEngineState = localEngineState,
                    onSelectRoutingPolicy = onSelectRoutingPolicy,
                    onSelectWitLevel = onSelectWitLevel
                )
            }

            item(key = "section_voice_audio") {
                AmbientVoiceControlCard(
                    settings = settings,
                    voiceState = voiceState,
                    permissions = permissionSnapshot,
                    onRequestMicPermission = onRequestMicPermission,
                    onRequestOverlayPermission = onRequestOverlayPermission,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onRequestCameraPermission = onRequestCameraPermission,
                    onToggleAmbientService = onToggleAmbientService,
                    onToggleFloatingHud = onToggleFloatingHud,
                    onToggleVoiceAutoSpeak = onToggleVoiceAutoSpeak,
                    onToggleHandsFreeBargeIn = onToggleHandsFreeBargeIn,
                    onToggleProactiveAlerts = onToggleProactiveAlerts,
                    onRequestContextPermissions = onRequestContextPermissions,
                    onSelectVoiceLanguage = onSelectVoiceLanguage
                )
            }

            item(key = "section_memory_vault") {
                TotalRecallMemoryCard(
                    hasListenerPermission = permissionSnapshot.hasNotificationListener,
                    memoryCount = memoryCount,
                    recentMemories = recentMemories,
                    onOpenNotificationListenerSettings = onOpenNotificationListenerSettings,
                    onClearMemories = onClearMemories
                )
            }

            item(key = "section_protocols") {
                ProtocolAndBridgeStudioCard(
                    protocols = protocols,
                    activeProtocolId = activeProtocolId,
                    settings = settings,
                    onRunProtocol = onRunProtocol,
                    onDeleteProtocol = onDeleteProtocol,
                    onCreateProtocol = onCreateProtocol,
                    onSaveWebhookConfig = onSaveWebhookConfig,
                    onTestWebhook = onTestWebhook,
                    onSaveSshConfig = onSaveSshConfig,
                    onTestSsh = onTestSsh
                )
            }

            item(key = "section_autonomous") {
                AutonomousSandboxStudioCard(
                    autonomousState = autonomousState,
                    onRunAutonomousGoal = onRunAutonomousGoal,
                    onEnqueueAutonomousGoal = onEnqueueAutonomousGoal,
                    onCancelAutonomousWork = onCancelAutonomousWork,
                    onRunSandboxScript = onRunSandboxScript
                )
            }

            item(key = "section_omni_eye") {
                OmniEyeStudioCard(
                    omniState = omniState,
                    onFetchGlobalWeather = onFetchGlobalWeather,
                    onFetchSatelliteLayer = onFetchSatelliteLayer,
                    onAddRemoteCamera = onAddRemoteCamera,
                    onRemoveRemoteCamera = onRemoveRemoteCamera,
                    onCaptureRemoteCamera = onCaptureRemoteCamera,
                    onScanLocalNetwork = onScanLocalNetwork,
                    onExecuteSystemShell = onExecuteSystemShell,
                    onProbeAccessTiers = onProbeAccessTiers,
                    onExecuteWithEscalation = onExecuteWithEscalation
                )
            }

            item(key = "section_self_evolution") {
                SelfEvolutionCard(
                    settings = settings,
                    evolutionState = evolutionState,
                    onSaveGitHubConfig = onSaveGitHubConfig,
                    onTestGitHubConnection = onTestGitHubConnection,
                    onCheckCiBuildStatus = onCheckCiBuildStatus,
                    onTriggerSelfOtaUpdate = onTriggerSelfOtaUpdate
                )
            }

            item(key = "section_universal_plugins") {
                UniversalPluginHubCard(
                    pluginState = pluginState,
                    onInstallPlugin = onInstallPlugin,
                    onTogglePlugin = onTogglePlugin,
                    onRemovePlugin = onRemovePlugin
                )
            }
        }
    }

    if (showCustomDownloadDialog) {
        CustomDownloadDialog(
            defaultBackend = settings.preferredBackend,
            onDismiss = { showCustomDownloadDialog = false },
            onConfirm = { name, url, sha ->
                showCustomDownloadDialog = false
                onDownloadModel(
                    "custom_${System.currentTimeMillis()}",
                    name,
                    url,
                    sha,
                    settings.preferredBackend
                )
            }
        )
    }
}

@Composable
private fun AmmsModelCard(
    model: LocalModelEntity,
    downloadProgress: ModelDownloadProgress?,
    preferredBackend: String,
    isEngineInitializing: Boolean = false,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onDelete: () -> Unit
) {
    val statusColor = when (model.status) {
        "LOADED" -> EmeraldNominal
        "VERIFIED" -> HolographicCyan
        "DOWNLOADING" -> SovereignAmber
        "ERROR" -> CrimsonAlert
        else -> TextSecondary
    }

    HolographicCard(
        modifier = Modifier.fillMaxWidth(),
        isHighlighted = model.isActive
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = model.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = model.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            StatusPill(label = model.status, color = statusColor)
        }

        if (model.filePath.isNotBlank() || model.fileSizeBytes > 0L) {
            Spacer(modifier = Modifier.height(6.dp))
            val fileLabel = model.filePath.substringAfterLast('/').ifBlank { model.name }
            val sizeLabel = AmmsModelManager.formatBytes(model.fileSizeBytes)
            Text(
                text = "File: $fileLabel • $sizeLabel",
                style = MaterialTheme.typography.labelSmall,
                color = HolographicCyan
            )
        }

        if (model.actualSha256.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "SHA-256: ${model.actualSha256.take(24)}...",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
        }

        if (model.errorMessage.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = model.errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = CrimsonAlert
            )
        }

        if (downloadProgress != null) {
            Spacer(modifier = Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { downloadProgress.fraction },
                modifier = Modifier.fillMaxWidth(),
                color = HolographicCyan
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Downloading ${AmmsModelManager.formatBytes(downloadProgress.bytesRead)}...",
                style = MaterialTheme.typography.labelSmall,
                color = SovereignAmber
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                downloadProgress != null -> {
                    OutlinedButton(
                        onClick = onCancelDownload,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text("Cancel")
                    }
                }
                model.filePath.isBlank() && model.downloadUrl.isNotBlank() -> {
                    Button(
                        onClick = onDownload,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("download_model_${model.id}"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ElectricAzure,
                            contentColor = MaterialTheme.colorScheme.onSecondary
                        )
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Download")
                    }
                }
                model.isActive -> {
                    OutlinedButton(
                        onClick = onUnload,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("unload_${model.id}")
                    ) {
                        Icon(Icons.Default.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Unload RAM")
                    }
                }
                model.filePath.isNotBlank() -> {
                    Button(
                        onClick = onLoad,
                        enabled = !isEngineInitializing,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("load_model_${model.id}"),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EmeraldNominal,
                            contentColor = ObsidianVoid
                        )
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (isEngineInitializing) "Loading RAM..." else "Load ($preferredBackend)")
                    }
                }
            }

            if (model.filePath.isNotBlank()) {
                IconButton(
                    onClick = onDelete,
                    enabled = !isEngineInitializing,
                    modifier = Modifier.testTag("delete_model_${model.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete local model file",
                        tint = CrimsonAlert
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomDownloadDialog(
    defaultBackend: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, url: String, sha256: String) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var sha256 by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download .litertlm Model ($defaultBackend)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Model Name") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Direct .litertlm URL") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = sha256,
                    onValueChange = { sha256 = it },
                    label = { Text("Expected SHA-256 (Optional)") },
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name.ifBlank { "Custom LiteRT-LM" }, url, sha256) },
                enabled = url.startsWith("http")
            ) {
                Text("Download")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HybridRouterSettingsCard(
    settings: SovereignSettings,
    telemetryOnline: Boolean,
    localEngineState: LocalEngineState,
    onSelectRoutingPolicy: (RoutingPolicy) -> Unit,
    onSelectWitLevel: (BritishWitLevel) -> Unit
) {
    HolographicCard(modifier = Modifier.fillMaxWidth(), isHighlighted = true) {
        Text(
            text = "HYBRID INTELLIGENCE ROUTER",
            style = MaterialTheme.typography.titleSmall,
            color = HolographicCyan
        )
        Spacer(modifier = Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RoutingPolicy.entries.forEach { policy ->
                FilterChip(
                    selected = settings.routingPolicy == policy,
                    onClick = { onSelectRoutingPolicy(policy) },
                    label = { Text(policy.displayLabel) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("router_policy_${policy.name.lowercase()}"),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = HolographicCyan.copy(alpha = 0.2f),
                        selectedLabelColor = HolographicCyan
                    )
                )
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("CLOUD GEMINI REST", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Text(
                    when {
                        !settings.hasValidGeminiKey -> "Missing API key"
                        !telemetryOnline -> "Offline • API key saved"
                        else -> "${settings.geminiModelId} • Key ready"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (telemetryOnline && settings.hasValidGeminiKey) EmeraldNominal else SovereignAmber
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("LOCAL LITERT-LM", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Text(
                    localEngineState.activeModelName ?: "No model loaded",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (localEngineState.isLoaded) EmeraldNominal else TextSecondary
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "BRITISH GENTLEMAN PERSONA",
            style = MaterialTheme.typography.labelMedium,
            color = TextSecondary
        )
        Spacer(modifier = Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BritishWitLevel.entries.forEach { level ->
                FilterChip(
                    selected = settings.witLevel == level,
                    onClick = { onSelectWitLevel(level) },
                    label = { Text(level.displayLabel) },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("wit_level_${level.name.lowercase()}"),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ElectricAzure.copy(alpha = 0.25f),
                        selectedLabelColor = MaterialTheme.colorScheme.onBackground
                    )
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AmbientVoiceControlCard(
    settings: SovereignSettings,
    voiceState: VoiceCortexState,
    permissions: PermissionSnapshot,
    onRequestMicPermission: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onToggleAmbientService: () -> Unit,
    onToggleFloatingHud: () -> Unit,
    onToggleVoiceAutoSpeak: (Boolean) -> Unit,
    onToggleHandsFreeBargeIn: (Boolean) -> Unit,
    onToggleProactiveAlerts: (Boolean) -> Unit = {},
    onRequestContextPermissions: () -> Unit = {},
    onSelectVoiceLanguage: (String) -> Unit
) {
    HolographicCard(
        modifier = Modifier.fillMaxWidth(),
        isHighlighted = voiceState.isServiceRunning || voiceState.isHudVisible,
        accentColor = if (voiceState.isHudVisible) EmeraldNominal else HolographicCyan
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("VOICE CORTEX & FLOATING HUD", style = MaterialTheme.typography.titleSmall, color = HolographicCyan)
            StatusPill(
                label = when {
                    voiceState.isHudVisible -> "HUD ACTIVE"
                    voiceState.isServiceRunning -> "AMBIENT ON"
                    else -> "STANDBY"
                },
                color = when {
                    voiceState.isHudVisible -> EmeraldNominal
                    voiceState.isServiceRunning -> ElectricAzure
                    else -> TextSecondary
                }
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = permissions.hasRecordAudio,
                onClick = { if (!permissions.hasRecordAudio) onRequestMicPermission() },
                label = { Text(if (permissions.hasRecordAudio) "MIC: GRANTED" else "GRANT MIC") },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("perm_mic_chip")
            )
            FilterChip(
                selected = permissions.hasOverlay,
                onClick = { if (!permissions.hasOverlay) onRequestOverlayPermission() },
                label = { Text(if (permissions.hasOverlay) "OVERLAY: GRANTED" else "GRANT OVERLAY") },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("perm_overlay_chip")
            )
            FilterChip(
                selected = permissions.hasNotifications,
                onClick = { if (!permissions.hasNotifications) onRequestNotificationPermission() },
                label = { Text(if (permissions.hasNotifications) "NOTIF: GRANTED" else "GRANT NOTIF") },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("perm_notif_chip")
            )
            FilterChip(
                selected = permissions.hasCamera,
                onClick = { if (!permissions.hasCamera) onRequestCameraPermission() },
                label = { Text(if (permissions.hasCamera) "CAMERA: GRANTED" else "GRANT CAMERA") },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("perm_camera_chip")
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onToggleAmbientService,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (voiceState.isServiceRunning) CrimsonAlert else HolographicCyan,
                    contentColor = ObsidianVoid
                ),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("ambient_service_toggle_button")
            ) {
                Text(if (voiceState.isServiceRunning) "Stop Ambient" else "Start Ambient")
            }
            OutlinedButton(
                onClick = onToggleFloatingHud,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("floating_hud_toggle_button")
            ) {
                Text(if (voiceState.isHudVisible) "Hide HUD" else "Show Floating HUD")
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = settings.voiceAutoSpeak,
                onClick = { onToggleVoiceAutoSpeak(!settings.voiceAutoSpeak) },
                label = { Text("Auto-Speak TTS") },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("toggle_auto_speak_chip")
            )
            FilterChip(
                selected = settings.handsFreeBargeIn,
                onClick = { onToggleHandsFreeBargeIn(!settings.handsFreeBargeIn) },
                label = { Text("Hands-Free Barge-in") },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("toggle_barge_in_chip")
            )
            FilterChip(
                selected = settings.proactiveAlertsEnabled,
                onClick = { onToggleProactiveAlerts(!settings.proactiveAlertsEnabled) },
                label = { Text("Proactive Alerts") },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("toggle_proactive_alerts_chip")
            )
            OutlinedButton(onClick = onRequestContextPermissions) {
                Text("Grant Calendar / Location")
            }
            FilterChip(
                selected = settings.voiceLanguageTag == "th-TH",
                onClick = { onSelectVoiceLanguage("th-TH") },
                label = { Text("ไทย / Mixed") },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("voice_lang_th")
            )
            FilterChip(
                selected = settings.voiceLanguageTag == "en-GB",
                onClick = { onSelectVoiceLanguage("en-GB") },
                label = { Text("British EN") },
                modifier = Modifier.minimumInteractiveComponentSize().testTag("voice_lang_en")
            )
        }
        if (voiceState.phase != VoicePhase.IDLE) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Voice State: ${voiceState.phase.name} • ${voiceState.statusDetail}",
                style = MaterialTheme.typography.labelMedium,
                color = if (voiceState.phase == VoicePhase.ERROR) CrimsonAlert else EmeraldNominal
            )
        }
    }
}

@Composable
private fun TotalRecallMemoryCard(
    hasListenerPermission: Boolean,
    memoryCount: Int,
    recentMemories: List<MemoryEntryEntity>,
    onOpenNotificationListenerSettings: () -> Unit,
    onClearMemories: () -> Unit
) {
    HolographicCard(
        modifier = Modifier.fillMaxWidth(),
        isHighlighted = hasListenerPermission,
        accentColor = if (hasListenerPermission) EmeraldNominal else SovereignAmber
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "TOTAL RECALL MEMORY (FTS5)",
                style = MaterialTheme.typography.titleSmall,
                color = SovereignAmber
            )
            StatusPill(
                label = if (hasListenerPermission) "LISTENER ACTIVE" else "ACCESS OFF",
                color = if (hasListenerPermission) EmeraldNominal else SovereignAmber
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "เก็บความจำระยะยาวและบริบทจากการแจ้งเตือนอัตโนมัติ (กรอง OTP, PIN, รหัสผ่าน และข้อความซ้ำออกอัตโนมัติก่อนบันทึกลง Room FTS5)",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
        )

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "Stored Memories: $memoryCount entries",
            style = MaterialTheme.typography.labelMedium,
            color = HolographicCyan
        )

        if (recentMemories.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                recentMemories.take(3).forEach { entry ->
                    Text(
                        text = "• [${entry.sourceAppLabel.ifBlank { entry.sourceType }}] ${entry.title}: ${entry.content.take(72)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onOpenNotificationListenerSettings,
                colors = ButtonDefaults.buttonColors(
                    containerColor = SovereignAmber,
                    contentColor = ObsidianVoid
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("open_notification_listener_settings_button")
            ) {
                Text(if (hasListenerPermission) "Notification Access OK" else "Enable Notification Access")
            }
            OutlinedButton(
                onClick = onClearMemories,
                enabled = memoryCount > 0,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("clear_memories_button")
            ) {
                Text("Clear")
            }
        }
    }
}

