package com.example.ui

import android.net.Uri
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.core.ai.AmmsModelManager
import com.example.core.ai.CloudProviderPreset
import com.example.core.ai.CloudRoutingPriority
import com.example.core.ai.DualBrainPipelineReport
import com.example.core.ai.DualBrainStatus
import com.example.core.ai.LocalEngineState
import com.example.core.ai.ModelDownloadProgress
import com.example.core.ai.ModelImportProgress
import com.example.core.ai.ResolvedEngine
import com.example.core.ai.RouterStreamEvent
import com.example.core.autonomous.AutonomousEngineState
import com.example.core.autonomous.SandboxExecutionRequest
import com.example.core.autonomous.SandboxLanguage
import com.example.core.autonomous.subagent.SubAgentRunState
import com.example.core.evolution.EvolutionSuiteState
import com.example.core.omni.OmniSuiteState
import com.example.core.plugins.UniversalPluginState
import com.example.core.protocol.ProtocolActionType
import com.example.core.protocol.ProtocolExecutionReport
import com.example.core.protocol.ProtocolJsonCodec
import com.example.core.protocol.ProtocolStep
import android.graphics.BitmapFactory
import com.example.core.studio.StudioCaptureBus
import com.example.core.studio.StudioIncomingCapture
import com.example.core.studio.StudioWebGenerator
import com.example.core.studio.StudioProjectLoadResult
import com.example.core.studio.StudioProjectLoadGate
import com.example.core.studio.StudioGenerationResult
import com.example.core.telemetry.DeviceTelemetrySnapshot
import com.example.core.tools.ToolExecutionEvent
import com.example.core.vision.SensoryCortexSnapshot
import com.example.core.vision.VisualContextAttachment
import java.io.File
import com.example.core.voice.VoiceCortexCoordinator
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.GeminiLiveConnectionStatus
import com.example.core.voice.GeminiLiveSessionState
import com.example.service.AthensAmbientService
import com.example.data.local.AuditLogEntity
import com.example.data.local.BritishWitLevel
import com.example.data.local.ChatMessageEntity
import com.example.data.local.LocalModelEntity
import com.example.data.local.MemoryEntryEntity
import com.example.data.local.ProtocolEntity
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignSettings
import com.example.data.repository.AthensRepository
import com.example.core.omni.ShizukuUid2000Bridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

enum class AthensScreenDestination {
    UNIFIED_CHAT,
    ATHENS_STUDIO,
    PURE_SETTINGS,
    AUDIT_LOGS,
    ADVANCED_MODELS
}

enum class ModelsSection {
    OVERVIEW,
    AMMS_MODELS,
    ROUTING,
    VOICE_AUDIO,
    MEMORY_VAULT,
    AGENTS_PLUGINS
}

data class AttachedFileContext(
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val summaryContext: String
)

data class UniversalCloudHubUiState(
    val cloudRoutingPriority: CloudRoutingPriority = CloudRoutingPriority.GEMINI_FIRST,
    val activeProvider: CloudProviderPreset = CloudProviderPreset.NVIDIA_NIM,
    val secondaryFailoverProvider: CloudProviderPreset? = null,
    val providerApiKeyAvailability: Map<String, Boolean> = emptyMap(),
    val providerModelCache: Map<String, List<String>> = emptyMap(),
    val syncingProvider: CloudProviderPreset? = null,
    val syncStatusMessage: String? = null,
    val syncIsError: Boolean = false
)

data class StudioUiState(
    val projectId: String = StudioWebGenerator.DEFAULT_PROJECT_ID,
    val htmlCode: String = "",
    val versionHistory: List<String> = emptyList(),
    val versionNumber: Int = 0,
    val isGenerating: Boolean = false,
    val statusStepText: String = "",
    val lastSummaryChip: String = "",
    val pendingVisualAttachment: VisualContextAttachment? = null,
    val pendingAttachmentLabel: String = "",
    val savedFilePath: String = "",
    val feedbackMessage: String? = null,
    val isFeedbackError: Boolean = false,
    val lastError: String? = null
) {
    val canUndo: Boolean get() = versionHistory.isNotEmpty() && !isGenerating
}

sealed interface AthensUiEvent {
    data object LaunchCameraCapture : AthensUiEvent
    data object LaunchScreenCapture : AthensUiEvent
    data object LaunchStudioCameraCapture : AthensUiEvent
    data object LaunchStudioScreenCapture : AthensUiEvent
}

sealed interface ChatStreamUiState {
    data object Idle : ChatStreamUiState
    data class Routing(
        val message: String,
        val badge: String = "ATHENS THINKING"
    ) : ChatStreamUiState
    data class ExecutingTool(
        val toolName: String,
        val toolsSoFar: List<ToolExecutionEvent>,
        val friendlyStatus: String = ChatStatusFormatter.friendlyToolStatus(toolName),
        val badge: String = ChatStatusFormatter.badgeForTool(toolName)
    ) : ChatStreamUiState
    data class Streaming(
        val engine: ResolvedEngine,
        val partialText: String,
        val toolsUsed: List<ToolExecutionEvent>
    ) : ChatStreamUiState
    data class Error(val message: String) : ChatStreamUiState
}

object ChatStatusFormatter {
    fun badgeForTool(toolName: String): String = when (toolName.trim()) {
        "delegate_to_qwen_coder" -> "QWEN CODER"
        "verify_code_with_gemini" -> "GEMINI ANALYST"
        "search_web_live", "fetch_webpage_text" -> "LIVE WEB"
        "termux_api_action" -> "TERMUX API"
        "type_text_on_screen", "tap_element_by_text" -> "LIVE GUI"
        "delegate_to_opencode" -> "OPENCODE BRIDGE"
        "run_closed_loop_swarm" -> "CLOSED-LOOP SWARM"
        "install_universal_plugin", "list_installed_plugins", "remove_or_toggle_plugin", "execute_dynamic_plugin_tool" -> "PLUGIN ENGINE"
        "check_ci_build_status", "propose_self_patch", "trigger_self_ota_update", "inspect_self_code" -> "SELF-EVOLUTION"
        else -> when {
            toolName.startsWith("mcp_") || toolName.startsWith("api_") || toolName.startsWith("cli_") -> "PLUGIN TOOL"
            else -> "AUTO TOOL"
        }
    }

    fun friendlyToolStatus(toolName: String): String = when (toolName.trim()) {
        "search_web_live", "fetch_webpage_text" -> "กำลังค้นหา/อ่านเว็บสดบนอินเทอร์เน็ต..."
        "termux_api_action" -> "กำลังเรียก Termux:API บนเครื่อง..."
        "type_text_on_screen", "tap_element_by_text" -> "กำลังพิมพ์/แตะบนหน้าจอสด..."
        "delegate_to_opencode" -> "กำลังส่งงานให้ OpenCode..."
        "run_closed_loop_swarm" -> "กำลังสั่งฝูง 4 หน่อแบบวงจรปิด..."
        "check_ci_build_status" -> "กำลังเช็ก CI Build ล่าสุด..."
        "propose_self_patch" -> "กำลังสร้าง Branch & PR..."
        "trigger_self_ota_update" -> "กำลังโหลดและติดตั้ง OTA..."
        "inspect_self_code" -> "กำลังตรวจสอบซอร์สโค้ดใน Repo..."
        "delegate_to_qwen_coder" -> "QWEN CODER กำลังร่างสคริปต์..."
        "verify_code_with_gemini" -> "GEMINI ANALYST กำลังตรวจแก้โค้ด..."
        "install_universal_plugin" -> "กำลังติดตั้งและ Hot-Load Plugin..."
        "list_installed_plugins" -> "กำลังตรวจสอบรายการ Plugin..."
        "remove_or_toggle_plugin" -> "กำลังอัปเดตสถานะ Plugin..."
        "execute_dynamic_plugin_tool" -> "กำลังเรียกใช้ Plugin Tool..."
        "get_device_telemetry" -> "กำลังอ่านค่า Telemetry เครื่อง..."
        "get_current_datetime" -> "กำลังตรวจสอบวันและเวลา..."
        "search_total_recall_memory", "query_knowledge_graph" -> "กำลังค้นหา Total Recall Memory..."
        "run_protocol" -> "กำลังรัน Protocol..."
        "run_autonomous_task" -> "กำลังวางแผนและดำเนินภารกิจอัตโนมัติ..."
        "execute_sandbox_script" -> "กำลังรันสคริปต์ใน Sandbox..."
        "execute_system_shell", "execute_with_escalation" -> "กำลังสั่งการระดับระบบ..."
        else -> "กำลังเรียกใช้ $toolName..."
    }
}

sealed interface ConnectionTestState {
    data object Idle : ConnectionTestState
    data object Testing : ConnectionTestState
    data class Success(val reply: String) : ConnectionTestState
    data class Failure(val error: String) : ConnectionTestState
}

data class AmmsFeedback(
    val message: String,
    val isError: Boolean
)

class AthensViewModel(
    private val repository: AthensRepository,
    private val voiceCortexCoordinator: VoiceCortexCoordinator
) : ViewModel() {

    val voiceState: StateFlow<VoiceCortexState> = voiceCortexCoordinator.state
    val liveSessionState: StateFlow<GeminiLiveSessionState> = AthensAmbientService.liveSessionState
    val liveMicAmplitude: StateFlow<Float> = AthensAmbientService.liveMicAmplitude

    @Volatile
    private var activeGenerationJob: Job? = null
    private var activeDownloadJob: Job? = null
    private var memorySearchJob: Job? = null
    @Volatile
    private var studioGenerationJob: Job? = null
    private var studioLoadJob: Job? = null
    private val studioProjectLoadGate = StudioProjectLoadGate { repository.loadStudioProjectResult() }

    private val _telemetry = MutableStateFlow(
        DeviceTelemetrySnapshot(
            deviceModel = "Loading",
            androidVersion = "Loading",
            cpuCores = 0,
            availableRamMb = 0L,
            totalRamMb = 0L,
            ramUsagePercent = 0,
            isLowMemory = false,
            freeStorageGb = 0.0,
            totalStorageGb = 0.0,
            batteryPercent = 0,
            isCharging = false,
            batteryTempCelsius = 0.0,
            networkStatus = "UNKNOWN",
            isOnline = false
        )
    )
    val telemetry: StateFlow<DeviceTelemetrySnapshot> = _telemetry.asStateFlow()

    val settings: StateFlow<SovereignSettings> = repository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SovereignSettings())

    private val _cloudHubSyncState = MutableStateFlow(UniversalCloudHubUiState())
    val universalCloudHubState: StateFlow<UniversalCloudHubUiState> = combine(
        settings,
        _cloudHubSyncState
    ) { current, sync ->
        sync.copy(
            cloudRoutingPriority = current.cloudRoutingPriority,
            activeProvider = current.activeProvider,
            secondaryFailoverProvider = current.secondaryFailoverProvider,
            providerApiKeyAvailability = current.providerApiKeyAvailability.toMap(),
            providerModelCache = current.providerModelCache.toMap()
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UniversalCloudHubUiState())

    val chatMessages: StateFlow<List<ChatMessageEntity>> = repository.chatMessagesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val models: StateFlow<List<LocalModelEntity>> = repository.modelsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val localEngineState: StateFlow<LocalEngineState> = repository.localEngineState
    val downloadProgress: StateFlow<ModelDownloadProgress?> = repository.downloadProgress
    val importProgress: StateFlow<ModelImportProgress?> = repository.importProgress

    val recentMemories: StateFlow<List<MemoryEntryEntity>> = repository.recentMemoriesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _memorySearchResults = MutableStateFlow<List<MemoryEntryEntity>>(emptyList())
    val memorySearchResults: StateFlow<List<MemoryEntryEntity>> = _memorySearchResults.asStateFlow()

    val memoryCount: StateFlow<Int> = repository.memoryCountFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val protocols: StateFlow<List<ProtocolEntity>> = repository.protocolsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val pinnedProtocols: StateFlow<List<ProtocolEntity>> = repository.pinnedProtocolsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeProtocolId: StateFlow<String?> = repository.activeProtocolId
    val lastProtocolReport: StateFlow<ProtocolExecutionReport?> = repository.lastProtocolReport
    val autonomousState: StateFlow<AutonomousEngineState> = repository.autonomousState
    val omniState: StateFlow<OmniSuiteState> = repository.omniState
    val evolutionState: StateFlow<EvolutionSuiteState> = repository.evolutionState
    val pluginState: StateFlow<UniversalPluginState> = repository.pluginState
    val dualBrainState: StateFlow<DualBrainStatus> = repository.dualBrainState
    val subAgentRunState: StateFlow<SubAgentRunState> = repository.subAgentRunState

    val sensorySnapshot: StateFlow<SensoryCortexSnapshot> = repository.sensorySnapshot

    private val _auditFilter = MutableStateFlow("ALL")
    val auditFilter: StateFlow<String> = _auditFilter.asStateFlow()

    val auditLogs: StateFlow<List<AuditLogEntity>> = combine(
        repository.auditLogsFlow,
        _auditFilter
    ) { logs, filter ->
        if (filter == "ALL") logs else logs.filter { it.category == filter }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _chatStreamState = MutableStateFlow<ChatStreamUiState>(ChatStreamUiState.Idle)
    internal var chatStreamOverrideForTests: (suspend (String) -> Flow<RouterStreamEvent>)? = null
    internal var studioGenerationOverrideForTests: (suspend (StudioUiState) -> StudioGenerationResult)? = null
    val chatStreamState: StateFlow<ChatStreamUiState> = _chatStreamState.asStateFlow()

    private val _connectionTestState = MutableStateFlow<ConnectionTestState>(ConnectionTestState.Idle)
    val connectionTestState: StateFlow<ConnectionTestState> = _connectionTestState.asStateFlow()

    private val _ammsFeedback = MutableStateFlow<AmmsFeedback?>(null)
    val ammsFeedback: StateFlow<AmmsFeedback?> = _ammsFeedback.asStateFlow()

    private val _protocolFeedback = MutableStateFlow<String?>(null)
    val protocolFeedback: StateFlow<String?> = _protocolFeedback.asStateFlow()

    private val _currentDestination = MutableStateFlow(AthensScreenDestination.UNIFIED_CHAT)
    val currentDestination: StateFlow<AthensScreenDestination> = _currentDestination.asStateFlow()

    private val _selectedModelsSection = MutableStateFlow(ModelsSection.OVERVIEW)
    val selectedModelsSection: StateFlow<ModelsSection> = _selectedModelsSection.asStateFlow()

    private val _pendingFileAttachment = MutableStateFlow<AttachedFileContext?>(null)
    val pendingFileAttachment: StateFlow<AttachedFileContext?> = _pendingFileAttachment.asStateFlow()

    private val _showTerminalConsole = MutableStateFlow(false)
    val showTerminalConsole: StateFlow<Boolean> = _showTerminalConsole.asStateFlow()

    private val _isShizukuConnected = MutableStateFlow(false)
    val isShizukuConnected: StateFlow<Boolean> = _isShizukuConnected.asStateFlow()

    private val _studioState = MutableStateFlow(StudioUiState())
    val studioState: StateFlow<StudioUiState> = _studioState.asStateFlow()

    private val _uiEvents = MutableSharedFlow<AthensUiEvent>(extraBufferCapacity = 8)
    val uiEvents: SharedFlow<AthensUiEvent> = _uiEvents.asSharedFlow()

    init {
        // Device services, filesystem statistics and RAM guard work never run on Main.
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                runCatching {
                    _telemetry.value = repository.captureTelemetry()
                    if (repository.checkAndEnforceRamGuard()) {
                        _ammsFeedback.value = AmmsFeedback(
                            "RAM ใกล้เต็ม ระบบคืนหน่วยความจำจากโมเดล Local อัตโนมัติเพื่อรักษาเสถียรภาพครับนายท่าน",
                            true
                        )
                    }
                }
                delay(4000L)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            StudioCaptureBus.pendingCapture.collect { pending ->
                if (pending != null) {
                    _currentDestination.value = AthensScreenDestination.ATHENS_STUDIO
                    processPendingStudioCapture()
                }
            }
        }
        refreshShizukuStatus()
    }

    fun refreshTelemetry() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { repository.captureTelemetry() }
                .onSuccess { _telemetry.value = it }
        }
    }

    fun searchMemories(query: String) {
        val cleanQuery = query.trim()
        memorySearchJob?.cancel()
        if (cleanQuery.isBlank()) {
            _memorySearchResults.value = emptyList()
            return
        }
        memorySearchJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val results = withTimeout(3_000L) {
                    repository.searchMemories(cleanQuery, limit = 8)
                }
                _memorySearchResults.value = results
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _memorySearchResults.value = emptyList()
            }
        }
    }

    fun setRoutingPolicy(policy: RoutingPolicy) {
        viewModelScope.launch(Dispatchers.IO) { repository.setRoutingPolicy(policy) }
    }

    fun toggleQuickRoutingMode(): RoutingPolicy {
        val next = if (settings.value.routingPolicy == RoutingPolicy.LOCAL_ONLY) {
            RoutingPolicy.AUTO
        } else {
            RoutingPolicy.LOCAL_ONLY
        }
        viewModelScope.launch(Dispatchers.IO) { repository.setRoutingPolicy(next) }
        return next
    }

    fun setGeminiModelId(modelId: String) {
        viewModelScope.launch(Dispatchers.IO) { repository.setGeminiModelId(modelId) }
    }

    fun setLiveModelId(modelId: String) {
        viewModelScope.launch(Dispatchers.IO) { repository.setLiveModelId(modelId) }
    }

    fun saveCustomGeminiApiKey(apiKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.setCustomGeminiApiKey(apiKey)
            _ammsFeedback.value = if (apiKey.trim().isBlank()) {
                AmmsFeedback("ล้าง Custom API Key แล้ว (กลับไปใช้ค่าจาก Secrets Panel หากมี)", false)
            } else {
                AmmsFeedback("บันทึก Gemini API Key แล้วครับนายท่าน", false)
            }
        }
    }

    fun setCloudRoutingPriority(priority: CloudRoutingPriority) {
        viewModelScope.launch(Dispatchers.IO) { repository.setCloudRoutingPriority(priority) }
    }

    fun setActiveCloudProvider(provider: CloudProviderPreset) {
        viewModelScope.launch(Dispatchers.IO) { repository.setActiveCloudProvider(provider) }
    }

    fun setSecondaryFailoverProvider(provider: CloudProviderPreset?) {
        viewModelScope.launch(Dispatchers.IO) { repository.setSecondaryFailoverProvider(provider) }
    }

    fun saveCloudProviderApiKey(provider: CloudProviderPreset, apiKey: String) {
        val cleanKey = apiKey.trim()
        viewModelScope.launch(Dispatchers.IO) {
            repository.setCloudProviderApiKey(provider, cleanKey)
            _cloudHubSyncState.value = _cloudHubSyncState.value.copy(
                syncStatusMessage = if (cleanKey.isBlank()) "API Key cleared" else "${provider.displayName} API Key saved",
                syncIsError = false
            )
        }
    }

    fun clearCloudProviderApiKey(provider: CloudProviderPreset) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.setCloudProviderApiKey(provider, "")
            _cloudHubSyncState.value = _cloudHubSyncState.value.copy(
                syncStatusMessage = "${provider.displayName} API Key cleared",
                syncIsError = false
            )
        }
    }

    fun setCustomCloudBaseUrl(baseUrl: String) {
        val normalized = baseUrl.trim().trimEnd('/')
        val hasHttpScheme = normalized.startsWith("https://", ignoreCase = true) ||
            normalized.startsWith("http://", ignoreCase = true)
        if (normalized.isNotBlank() &&
            (!hasHttpScheme || normalized.substringAfter("://", "").isBlank())
        ) {
            _cloudHubSyncState.value = _cloudHubSyncState.value.copy(
                syncStatusMessage = "Custom Base URL must use HTTP or HTTPS and include a host",
                syncIsError = true
            )
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            repository.setCustomCloudBaseUrl(normalized)
            _cloudHubSyncState.value = _cloudHubSyncState.value.copy(
                syncStatusMessage = "Custom Base URL saved",
                syncIsError = false
            )
        }
    }

    fun setPrimaryCloudModel(modelId: String) {
        viewModelScope.launch(Dispatchers.IO) { repository.setPrimaryCloudModel(modelId.trim()) }
    }

    fun setFastFallbackCloudModel(modelId: String) {
        viewModelScope.launch(Dispatchers.IO) { repository.setFastFallbackCloudModel(modelId.trim()) }
    }

    fun syncProviderModels(provider: CloudProviderPreset = settings.value.activeProvider) {
        viewModelScope.launch(Dispatchers.IO) {
            _cloudHubSyncState.value = _cloudHubSyncState.value.copy(
                syncingProvider = provider,
                syncStatusMessage = "Syncing models for ${provider.displayName}...",
                syncIsError = false
            )
            try {
                val models = repository.syncProviderModels(provider)
                _cloudHubSyncState.value = _cloudHubSyncState.value.copy(
                    syncingProvider = null,
                    syncStatusMessage = if (models.isEmpty()) "No models returned" else "Synced ${models.size} models",
                    syncIsError = models.isEmpty()
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _cloudHubSyncState.value = _cloudHubSyncState.value.copy(
                    syncingProvider = null,
                    syncStatusMessage = error.localizedMessage ?: "Model sync failed",
                    syncIsError = true
                )
            }
        }
    }

    fun setPreferredBackend(backend: String) {
        viewModelScope.launch(Dispatchers.IO) { repository.setPreferredBackend(backend) }
    }

    fun setWitLevel(level: BritishWitLevel) {
        viewModelScope.launch(Dispatchers.IO) { repository.setWitLevel(level) }
    }

    fun setVoiceAutoSpeak(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { repository.setVoiceAutoSpeak(enabled) }
    }

    fun setHandsFreeBargeIn(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { repository.setHandsFreeBargeIn(enabled) }
    }

    fun setFloatingHudEnabled(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { repository.setFloatingHudEnabled(enabled) }
    }

    fun setVoiceLanguageTag(tag: String) {
        viewModelScope.launch(Dispatchers.IO) { repository.setVoiceLanguageTag(tag) }
    }

    fun setProactiveAlertsEnabled(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { repository.setProactiveAlertsEnabled(enabled) }
    }

    fun setSovereignOverrideEnabled(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) { repository.setSovereignOverrideEnabled(enabled) }
    }

    fun refreshShizukuStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val ready = runCatching {
                ShizukuUid2000Bridge.refreshReady()
            }.getOrDefault(false)
            _isShizukuConnected.value = ready
        }
    }

    fun requestShizukuPermission() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { ShizukuUid2000Bridge.requestPermissionSuspending() }
            val ready = runCatching { ShizukuUid2000Bridge.refreshReady() }
                .getOrDefault(false)
            _isShizukuConnected.value = ready
        }
    }

    fun openSettings() {
        refreshShizukuStatus()
        _currentDestination.value = AthensScreenDestination.PURE_SETTINGS
    }

    fun openAuditLogs() {
        _currentDestination.value = AthensScreenDestination.AUDIT_LOGS
    }

    fun openAdvancedModels() {
        openAdvancedModels(ModelsSection.OVERVIEW)
    }

    fun openAdvancedModels(section: ModelsSection) {
        _selectedModelsSection.value = section
        _currentDestination.value = AthensScreenDestination.ADVANCED_MODELS
    }

    fun openAgents() = openAdvancedModels(ModelsSection.AGENTS_PLUGINS)

    fun openMemoryVault() = openAdvancedModels(ModelsSection.MEMORY_VAULT)

    fun openVoiceSettings() = openAdvancedModels(ModelsSection.VOICE_AUDIO)

    fun navigateBackToChat() {
        _currentDestination.value = AthensScreenDestination.UNIFIED_CHAT
    }

    fun triggerCameraCapture() {
        _uiEvents.tryEmit(AthensUiEvent.LaunchCameraCapture)
    }

    fun triggerScreenCapture() {
        _uiEvents.tryEmit(AthensUiEvent.LaunchScreenCapture)
    }

    fun triggerLanScan(context: android.content.Context? = null) {
        // Bug #6: Fail-fast on 4G / non-Wi-Fi — do not scan LAN on cellular networks
        // If context == null (called from ModelsScreen.kt without arg), skip Wi-Fi check and let
        // NetworkDiscoveryEngine.scanLocalNetwork() handle fail-fast via localIps.isEmpty() check.
        if (context != null) {
            val connectivityManager = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            val activeNetwork = connectivityManager?.activeNetwork
            val capabilities = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }
            val isWifi = capabilities?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
            if (!isWifi) {
                _ammsFeedback.value = AmmsFeedback(
                    "ไม่สามารถสแกน LAN ได้บนเครือข่ายมือถือ (4G/5G) กรุณาเชื่อมต่อ Wi-Fi ก่อน",
                    true
                )
                return
            }
        }
        _ammsFeedback.value = AmmsFeedback("กำลังสแกนเครือข่าย LAN...", false)
        scanLocalNetwork("")
    }

    fun openTerminalConsole() {
        refreshShizukuStatus()
        _showTerminalConsole.value = true
    }

    fun closeTerminalConsole() {
        _showTerminalConsole.value = false
    }

    fun toggleVoiceInput() {
        voiceCortexCoordinator.toggleVoiceInput()
    }

    fun stopVoiceActivity() {
        voiceCortexCoordinator.stopAllVoiceActivity()
    }

    fun toggleLiveSession(context: Context) {
        val status = liveSessionState.value.status
        val action = if (
            status == GeminiLiveConnectionStatus.Disconnected ||
            status == GeminiLiveConnectionStatus.Error
        ) {
            AthensAmbientService.ACTION_LIVE_START
        } else {
            AthensAmbientService.ACTION_LIVE_STOP
        }
        AthensAmbientService.sendAction(context.applicationContext, action)
    }

    fun startLiveSession(context: Context) {
        val status = liveSessionState.value.status
        if (status == GeminiLiveConnectionStatus.Disconnected ||
            status == GeminiLiveConnectionStatus.Error
        ) {
            AthensAmbientService.sendAction(context.applicationContext, AthensAmbientService.ACTION_LIVE_START)
        }
    }

    fun stopLiveSession(context: Context) {
        val status = liveSessionState.value.status
        if (status != GeminiLiveConnectionStatus.Disconnected) {
            AthensAmbientService.sendAction(context.applicationContext, AthensAmbientService.ACTION_LIVE_STOP)
        }
        voiceCortexCoordinator.stopAllVoiceActivity()
    }

    fun testGeminiConnection() {
        viewModelScope.launch(Dispatchers.IO) {
            _connectionTestState.value = ConnectionTestState.Testing
            val result = repository.testGeminiConnection()
            _connectionTestState.value = result.fold(
                onSuccess = { ConnectionTestState.Success(it) },
                onFailure = { ConnectionTestState.Failure(it.localizedMessage ?: "Connection failed") }
            )
        }
    }

    fun sendPrompt(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return
        val current = _chatStreamState.value
        val alreadyBusy = activeGenerationJob?.isActive == true ||
            current is ChatStreamUiState.Routing ||
            current is ChatStreamUiState.ExecutingTool ||
            current is ChatStreamUiState.Streaming
        if (alreadyBusy) return

        val attachedFile = _pendingFileAttachment.value
        val effectivePrompt = if (attachedFile != null) {
            _pendingFileAttachment.value = null
            "$trimmed\n\n[Attached File: ${attachedFile.fileName} (${attachedFile.mimeType})]\n${attachedFile.summaryContext}"
        } else trimmed

        voiceCortexCoordinator.stopSpeakingOnly()
        lateinit var ownerJob: Job
        ownerJob = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val toolsUsed = mutableListOf<ToolExecutionEvent>()
            val accumulatedText = StringBuilder()
            var resolvedEngine = ResolvedEngine.CLOUD_GEMINI
            var terminalStateWritten = false

            fun finish(state: ChatStreamUiState) {
                if (activeGenerationJob === ownerJob) {
                    activeGenerationJob = null
                    _chatStreamState.value = state
                }
            }

            try {
                val stream = chatStreamOverrideForTests?.invoke(effectivePrompt)
                    ?: repository.sendUserMessageAndStream(effectivePrompt)
                stream.collect { event ->
                    if (activeGenerationJob !== ownerJob) return@collect
                    when (event) {
                        is RouterStreamEvent.RouteSelected -> {
                            resolvedEngine = event.engine
                            val badge = when (event.engine) {
                                ResolvedEngine.CLOUD_GEMINI -> "GEMINI ANALYST"
                                ResolvedEngine.CLOUD_UNIVERSAL -> "UNIVERSAL CLOUD"
                                ResolvedEngine.LOCAL_LITERT -> "LOCAL_ENGINE"
                            }
                            val friendly = when (event.engine) {
                                ResolvedEngine.CLOUD_GEMINI -> "กำลังวิเคราะห์ด้วย Gemini Cloud..."
                                ResolvedEngine.CLOUD_UNIVERSAL -> "กำลังเลือก Cloud Provider..."
                                ResolvedEngine.LOCAL_LITERT -> "กำลังประมวลผลด้วย Local Qwen บนเครื่อง..."
                            }
                            _chatStreamState.value = ChatStreamUiState.Routing(friendly, badge = badge)
                        }
                        is RouterStreamEvent.StatusPhase -> {
                            _chatStreamState.value = ChatStreamUiState.Routing(message = event.message, badge = event.badge)
                        }
                        is RouterStreamEvent.Retrying -> {
                            _chatStreamState.value = ChatStreamUiState.Routing(message = event.message, badge = "RETRYING")
                        }
                        is RouterStreamEvent.ToolExecuted -> {
                            toolsUsed.add(event.event)
                            _chatStreamState.value = ChatStreamUiState.ExecutingTool(
                                toolName = event.event.toolName,
                                toolsSoFar = toolsUsed.toList()
                            )
                        }
                        is RouterStreamEvent.TextDelta -> {
                            accumulatedText.append(event.chunk)
                            _chatStreamState.value = ChatStreamUiState.Streaming(
                                engine = resolvedEngine,
                                partialText = accumulatedText.toString(),
                                toolsUsed = toolsUsed.toList()
                            )
                        }
                        is RouterStreamEvent.Completed -> {
                            val summaryJson = if (event.toolsUsed.isEmpty()) "" else
                                Json.encodeToString(event.toolsUsed.map { "${it.toolName} (${it.durationMs}ms)" })
                            repository.persistModelResponse(
                                content = event.fullText,
                                engineSource = event.engine.name,
                                toolCallsJson = summaryJson,
                                latencyMs = event.latencyMs
                            )
                            finish(ChatStreamUiState.Idle)
                            terminalStateWritten = true
                        }
                        is RouterStreamEvent.Failed -> {
                            finish(ChatStreamUiState.Error(event.errorMessage))
                            terminalStateWritten = true
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                finish(ChatStreamUiState.Idle)
                terminalStateWritten = true
                throw cancelled
            } catch (error: Exception) {
                finish(ChatStreamUiState.Error(
                    error.localizedMessage ?: "เกิดข้อผิดพลาดในการประมวลผลครับนายท่าน"
                ))
                terminalStateWritten = true
            } finally {
                if (activeGenerationJob === ownerJob) {
                    activeGenerationJob = null
                    if (!terminalStateWritten) _chatStreamState.value = ChatStreamUiState.Idle
                }
            }
        }

        activeGenerationJob = ownerJob
        _chatStreamState.value = ChatStreamUiState.Routing("กำลังคิดและวิเคราะห์...", badge = "ATHENS THINKING")
        ownerJob.start()
    }

    fun stopGeneration() {
        val ownerJob = activeGenerationJob
        activeGenerationJob = null
        ownerJob?.cancel()
        repository.cancelSubAgents()
        _chatStreamState.value = ChatStreamUiState.Idle
    }

    fun cancelSubAgents() {
        repository.cancelSubAgents()
    }

    fun dismissChatError() {
        if (_chatStreamState.value is ChatStreamUiState.Error) {
            _chatStreamState.value = ChatStreamUiState.Idle
        }
    }

    fun clearChatHistory() {
        viewModelScope.launch(Dispatchers.IO) { repository.clearChatHistory() }
    }

    fun importLocalModel(uri: Uri, expectedSha256: String, backend: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _ammsFeedback.value = AmmsFeedback("กำลังคัดลอกโมเดลเข้าโฟลเดอร์ models และคำนวณ SHA-256...", false)
            val result = repository.importLocalModel(uri, expectedSha256, backend)
            _ammsFeedback.value = result.fold(
                onSuccess = {
                    val sizeLabel = AmmsModelManager.formatBytes(it.fileSizeBytes)
                    AmmsFeedback("นำเข้า ${it.name} ($sizeLabel) สำเร็จ พร้อมโหลดเข้า RAM แล้วครับนายท่าน", false)
                },
                onFailure = { AmmsFeedback(it.localizedMessage ?: "นำเข้าโมเดลไม่สำเร็จ", true) }
            )
        }
    }

    fun downloadModel(
        modelId: String,
        customName: String?,
        url: String,
        expectedSha256: String,
        backend: String
    ) {
        activeDownloadJob?.cancel()
        activeDownloadJob = viewModelScope.launch(Dispatchers.IO) {
            val result = repository.downloadModel(modelId, customName, url, expectedSha256, backend)
            _ammsFeedback.value = result.fold(
                onSuccess = { AmmsFeedback("ดาวน์โหลดและตรวจสอบ SHA-256 ของ ${it.name} เสร็จสมบูรณ์", false) },
                onFailure = { AmmsFeedback(it.localizedMessage ?: "ดาวน์โหลดโมเดลไม่สำเร็จ", true) }
            )
        }
    }

    fun cancelDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
    }

    fun loadModel(modelId: String, backendOverride: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = repository.loadModel(modelId, backendOverride)
            _ammsFeedback.value = result.fold(
                onSuccess = { AmmsFeedback("โหลดโมเดลพร้อมใช้งาน: $it", false) },
                onFailure = { AmmsFeedback(it.localizedMessage ?: "โหลดโมเดลไม่สำเร็จ", true) }
            )
        }
    }

    fun unloadModel() {
        viewModelScope.launch(Dispatchers.IO) {
            repository.unloadModel()
            _ammsFeedback.value = AmmsFeedback("ปลดปล่อยหน่วยความจำ Local Engine แล้วครับนายท่าน", false)
        }
    }

    fun deleteLocalModel(modelId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteLocalModel(modelId)
            _ammsFeedback.value = AmmsFeedback("ลบไฟล์โมเดลเรียบร้อยแล้ว", false)
        }
    }

    fun clearAmmsFeedback() {
        _ammsFeedback.value = null
    }

    fun setAuditFilter(category: String) {
        _auditFilter.value = category
    }

    fun clearAuditLogs() {
        viewModelScope.launch(Dispatchers.IO) { repository.clearAuditLogs() }
    }

    fun clearMemories() {
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearAllMemories()
            _ammsFeedback.value = AmmsFeedback("ล้างข้อมูล Total Recall Memory แล้วครับนายท่าน", false)
        }
    }

    fun clearPendingVisualAttachment() {
        repository.clearPendingVisualAttachment()
    }

    fun clearPendingFileAttachment() {
        _pendingFileAttachment.value = null
    }

    fun attachGalleryImage(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val appCtx = context.applicationContext
            runCatching {
                val resolver = appCtx.contentResolver
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { stream ->
                    android.graphics.BitmapFactory.decodeStream(stream, null, bounds)
                }
                var sampleSize = 1
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
                while (maxDim / sampleSize > 1280) {
                    sampleSize *= 2
                }
                val decodeOpts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sampleSize }
                val bitmap = resolver.openInputStream(uri)?.use { stream ->
                    android.graphics.BitmapFactory.decodeStream(stream, null, decodeOpts)
                } ?: error("ไม่สามารถอ่านไฟล์ภาพที่เลือกได้")
                val label = resolveUriDisplayName(appCtx, uri) ?: "Gallery Image"
                try {
                    repository.attachVisualBitmap(bitmap, sourceType = "GALLERY", label = label)
                } finally {
                    bitmap.recycle()
                }
                _ammsFeedback.value = AmmsFeedback("แนบภาพ $label พร้อมส่งวิเคราะห์แล้วครับนายท่าน", false)
            }.onFailure { err ->
                _ammsFeedback.value = AmmsFeedback("แนบภาพไม่สำเร็จ: ${err.localizedMessage ?: "Unknown error"}", true)
            }
        }
    }

    fun attachDocumentFile(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val appCtx = context.applicationContext
            runCatching {
                val resolver = appCtx.contentResolver
                val name = resolveUriDisplayName(appCtx, uri) ?: "document"
                val mime = resolver.getType(uri) ?: "application/octet-stream"
                var sizeBytes = 0L
                resolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                        if (idx >= 0 && !cursor.isNull(idx)) sizeBytes = cursor.getLong(idx)
                    }
                }
                val isTextLike = mime.startsWith("text/") ||
                    mime.contains("json") ||
                    mime.contains("xml") ||
                    mime.contains("yaml") ||
                    name.endsWith(".txt", true) ||
                    name.endsWith(".md", true) ||
                    name.endsWith(".kt", true) ||
                    name.endsWith(".py", true) ||
                    name.endsWith(".json", true) ||
                    name.endsWith(".csv", true) ||
                    name.endsWith(".log", true)

                val preview = if (isTextLike) {
                    resolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                        val buf = CharArray(3200)
                        val count = reader.read(buf)
                        if (count > 0) String(buf, 0, count) else "(empty file)"
                    } ?: "(unreadable)"
                } else {
                    "Binary file ($mime, $sizeBytes bytes)"
                }
                _pendingFileAttachment.value = AttachedFileContext(
                    fileName = name,
                    mimeType = mime,
                    sizeBytes = sizeBytes,
                    summaryContext = preview
                )
                repository.ingestAttachedDocument(name, preview.take(400))
                _ammsFeedback.value = AmmsFeedback("แนบไฟล์ $name เข้าบริบทแล้วครับนายท่าน", false)
            }.onFailure { err ->
                _ammsFeedback.value = AmmsFeedback("อ่านไฟล์ไม่สำเร็จ: ${err.localizedMessage ?: "Unknown error"}", true)
            }
        }
    }

    private fun resolveUriDisplayName(context: Context, uri: Uri): String? {
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !cursor.isNull(idx)) return cursor.getString(idx)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    fun runProtocol(idOrName: String) {
        if (activeProtocolId.value != null) return
        viewModelScope.launch(Dispatchers.IO) {
            _protocolFeedback.value = "กำลังรันโปรโตคอล $idOrName..."
            val result = repository.runProtocol(idOrName)
            result.fold(
                onSuccess = { report ->
                    val statusTag = if (report.success) "สำเร็จ" else "เสร็จสิ้น (มีขั้นตอนแจ้งเตือน)"
                    _protocolFeedback.value = "${report.protocolName}: $statusTag (${report.totalDurationMs}ms)"
                    _ammsFeedback.value = AmmsFeedback(report.spokenSummary, !report.success)
                },
                onFailure = { err ->
                    val msg = err.localizedMessage ?: "รันโปรโตคอลไม่สำเร็จ"
                    _protocolFeedback.value = msg
                    _ammsFeedback.value = AmmsFeedback(msg, true)
                }
            )
        }
    }

    fun clearProtocolFeedback() {
        _protocolFeedback.value = null
    }

    fun createCustomProtocol(
        name: String,
        aliases: String,
        description: String,
        steps: List<ProtocolStep>,
        runConcurrently: Boolean,
        speakSummary: Boolean
    ) {
        val cleanName = name.trim()
        if (cleanName.isBlank() || steps.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val slug = cleanName.lowercase(java.util.Locale.US)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .ifBlank { "macro_${System.currentTimeMillis()}" }
            val entity = ProtocolEntity(
                id = "proto_${slug}_${System.currentTimeMillis() % 10000}",
                name = cleanName,
                aliases = aliases.ifBlank { cleanName.lowercase() },
                description = description.ifBlank { "Custom ATHENS macro (${steps.size} steps)" },
                stepsJson = ProtocolJsonCodec.encodeSteps(steps),
                runConcurrently = runConcurrently,
                speakSummary = speakSummary,
                iconKey = when {
                    steps.any { it.type == ProtocolActionType.SSH_COMMAND } -> "terminal"
                    steps.any { it.type == ProtocolActionType.YOUTUBE_MUSIC } -> "music"
                    else -> "bolt"
                },
                isPinned = true,
                isBuiltIn = false
            )
            repository.saveProtocol(entity)
            _ammsFeedback.value = AmmsFeedback("บันทึกโปรโตคอล $cleanName เรียบร้อยแล้วครับนายท่าน", false)
        }
    }

    fun deleteProtocol(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.deleteProtocol(id)
            _ammsFeedback.value = AmmsFeedback("ลบโปรโตคอลเรียบร้อยแล้วครับ", false)
        }
    }

    fun saveWebhookBridgeConfig(baseUrl: String, bearerToken: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.setWebhookBridgeConfig(baseUrl, bearerToken)
            _ammsFeedback.value = AmmsFeedback("บันทึกการตั้งค่า HTTP/Webhook Bridge แล้วครับนายท่าน", false)
        }
    }

    fun saveSshBridgeConfig(host: String, port: Int, username: String, password: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.setSshBridgeConfig(host, port, username, password)
            _ammsFeedback.value = AmmsFeedback("บันทึกการตั้งค่า Termux/SSH Bridge แล้วครับนายท่าน", false)
        }
    }

    fun testWebhookBridge(url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _ammsFeedback.value = AmmsFeedback("กำลังทดสอบ HTTP/Webhook Bridge...", false)
            val res = repository.testWebhookBridge(url = url, method = "GET")
            _ammsFeedback.value = if (res.success) {
                AmmsFeedback("Webhook HTTP ${res.statusCode} สำเร็จ (${res.durationMs}ms)", false)
            } else {
                AmmsFeedback("Webhook ล้มเหลว: ${res.errorMessage}", true)
            }
        }
    }

    fun testSshBridge(command: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _ammsFeedback.value = AmmsFeedback("กำลังทดสอบเชื่อมต่อ Termux/SSH...", false)
            val res = repository.testSshBridge(command.ifBlank { "uname -a" })
            _ammsFeedback.value = if (res.success) {
                AmmsFeedback("SSH OK (${res.durationMs}ms): ${res.stdout.take(120).ifBlank { "exit=0" }}", false)
            } else {
                AmmsFeedback("SSH ล้มเหลว: ${res.errorMessage}", true)
            }
        }
    }

    fun runAutonomousGoal(goal: String, timeoutMs: Long = 60_000L) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            _ammsFeedback.value = AmmsFeedback("ATHENS กำลังวางแผนและดำเนินภารกิจอัตโนมัติ: $cleanGoal", false)
            val result = repository.runAutonomousGoal(goal = cleanGoal, timeoutMs = timeoutMs)
            _ammsFeedback.value = result.fold(
                onSuccess = { report ->
                    val isErr = report.status == com.example.core.autonomous.AutonomousTaskStatus.FAILED ||
                        report.status == com.example.core.autonomous.AutonomousTaskStatus.TIMED_OUT
                    AmmsFeedback(report.butlerSummary, isErr)
                },
                onFailure = { err ->
                    AmmsFeedback(err.localizedMessage ?: "ดำเนินภารกิจอัตโนมัติไม่สำเร็จ", true)
                }
            )
        }
    }

    fun enqueueAutonomousGoal(goal: String, timeoutMs: Long = 45_000L) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val result = repository.enqueueAutonomousGoal(goal = cleanGoal, timeoutMs = timeoutMs)
            _ammsFeedback.value = result.fold(
                onSuccess = { taskId ->
                    AmmsFeedback("ส่งภารกิจ $taskId เข้า WorkManager เบื้องหลังแล้วครับนายท่าน", false)
                },
                onFailure = { err ->
                    AmmsFeedback(err.localizedMessage ?: "จัดคิวงานเบื้องหลังไม่สำเร็จ", true)
                }
            )
        }
    }

    fun cancelAutonomousWork() {
        viewModelScope.launch(Dispatchers.IO) {
            val result = repository.cancelAutonomousWork()
            _ammsFeedback.value = result.fold(
                onSuccess = { AmmsFeedback("ยกเลิกคิวงาน Autonomous R&D ใน WorkManager แล้วครับนายท่าน", false) },
                onFailure = { err -> AmmsFeedback(err.localizedMessage ?: "ยกเลิกงานเบื้องหลังไม่สำเร็จ", true) }
            )
        }
    }

    fun runSandboxScript(
        script: String,
        language: SandboxLanguage = SandboxLanguage.ATHENS_SCRIPT,
        timeoutMs: Long = SandboxExecutionRequest.DEFAULT_SANDBOX_TIMEOUT_MS
    ) {
        val cleanScript = script.trim()
        if (cleanScript.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val res = repository.runSandboxScript(
                script = cleanScript,
                language = language,
                timeoutMs = timeoutMs
            )
            _ammsFeedback.value = if (res.success) {
                AmmsFeedback("Sandbox (${language.displayLabel}) สำเร็จ (${res.durationMs}ms): ${res.output.take(140)}", false)
            } else {
                AmmsFeedback("Sandbox (${language.displayLabel}) ${if (res.timedOut) "TIMEOUT" else "ล้มเหลว"}: ${res.errorMessage}", true)
            }
        }
    }

    fun fetchGlobalWeather(location: String) {
        val clean = location.trim().ifBlank { "Bangkok" }
        viewModelScope.launch(Dispatchers.IO) {
            val r = repository.fetchGlobalWeather(clean)
            _ammsFeedback.value = if (r.success) {
                AmmsFeedback(
                    "${r.locationName}: ${r.temperatureC}°C (${r.conditionLabel}), ลม ${r.windSpeedKmh} km/h, เมฆ ${r.cloudCoverPercent}%",
                    false
                )
            } else {
                AmmsFeedback("ดึงสภาพอากาศล้มเหลว: ${r.errorMessage}", true)
            }
        }
    }

    fun addRemoteCamera(name: String, url: String, locationTag: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            repository.addRemoteCamera(name, url, locationTag).fold(
                onSuccess = { cam ->
                    _ammsFeedback.value = AmmsFeedback("เพิ่มกล้อง '${cam.name}' (${cam.kind.displayLabel}) แล้วครับนายท่าน", false)
                },
                onFailure = { err ->
                    _ammsFeedback.value = AmmsFeedback(err.localizedMessage ?: "เพิ่มกล้องไม่สำเร็จ", true)
                }
            )
        }
    }

    fun removeRemoteCamera(idOrName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (repository.removeRemoteCamera(idOrName)) {
                _ammsFeedback.value = AmmsFeedback("ลบโหนดกล้องเรียบร้อยแล้วครับ", false)
            }
        }
    }

    fun captureRemoteCamera(cameraIdOrUrl: String, attachToVision: Boolean = true) {
        val target = cameraIdOrUrl.trim()
        if (target.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val res = repository.captureRemoteCamera(target, attachToVision)
            _ammsFeedback.value = if (res.success) {
                val visMsg = if (res.attachedToVision) " • ส่งเฟรมเข้า Vision เรียบร้อย" else ""
                AmmsFeedback("ตาเทพจับภาพ ${res.cameraName} (${res.widthPx}x${res.heightPx})$visMsg", false)
            } else {
                AmmsFeedback("จับภาพกล้องไม่สำเร็จ: ${res.errorMessage}", true)
            }
        }
    }

    fun scanLocalNetwork(target: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            val report = repository.scanLocalNetwork(target)
            _ammsFeedback.value = if (report.success) {
                AmmsFeedback("สแกน ${report.hostsScannedCount} โฮสต์ พบ ${report.hosts.size} อุปกรณ์ที่ตอบสนองครับนายท่าน", false)
            } else {
                AmmsFeedback("สแกน LAN ล้มเหลว: ${report.errorMessage}", true)
            }
        }
    }

    fun executeSystemShell(command: String, mode: String = "AUTO") {
        val clean = command.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val res = repository.executeSystemShell(clean, mode)
            _ammsFeedback.value = if (res.success) {
                AmmsFeedback("Shell (${res.modeUsed.displayLabel}) OK: ${res.stdout.take(120).ifBlank { "exit=${res.exitCode}" }}", false)
            } else {
                AmmsFeedback("Shell ล้มเหลว: ${res.errorMessage}", true)
            }
        }
    }

    fun probeAccessTiers() {
        viewModelScope.launch(Dispatchers.IO) {
            val report = repository.probeAccessTiers(verifyRootLive = true)
            val rootTag = if (report.isRootVerified) "Root UID 0 (${report.rootFlavor})" else "Unrooted"
            _ammsFeedback.value = AmmsFeedback(
                "ตรวจสิทธิ์สูงสุด: ${report.highestAvailableTier.name} • $rootTag • Shizuku=${report.hasShizuku} • ADB=${report.hasAdbShell}",
                false
            )
            // Bug #3: Auto-dismiss status banner after 8 seconds
            viewModelScope.launch {
                kotlinx.coroutines.delay(8000L)
                if (_ammsFeedback.value?.message == "ตรวจสิทธิ์สูงสุด: ${report.highestAvailableTier.name} • $rootTag • Shizuku=${report.hasShizuku} • ADB=${report.hasAdbShell}") {
                    _ammsFeedback.value = null
                }
            }
        }
    }

    fun executeWithEscalation(
        targetAction: String,
        commandOrPayload: String = "",
        preferredStartTier: String = "AUTO"
    ) {
        val cleanAction = targetAction.trim()
        val cleanCmd = commandOrPayload.trim()
        if (cleanAction.isEmpty() && cleanCmd.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val report = repository.executeWithEscalation(
                targetAction = cleanAction.ifBlank { cleanCmd.take(40) },
                commandOrPayload = cleanCmd,
                preferredStartTier = preferredStartTier
            )
            _ammsFeedback.value = AmmsFeedback(report.summary, !report.success)
        }
    }

    fun saveGitHubEvolutionConfig(pat: String, repo: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repository.saveGitHubEvolutionConfig(pat, repo)
            _ammsFeedback.value = AmmsFeedback("บันทึกการตั้งค่า GitHub Self-Evolution แล้วครับนายท่าน", false)
        }
    }

    fun testGitHubConnection(repoOverride: String = "", patOverride: String = "") {
        viewModelScope.launch(Dispatchers.IO) {
            val res = repository.testGitHubConnection(repoOverride, patOverride)
            _ammsFeedback.value = if (res.success) {
                AmmsFeedback("เชื่อมต่อ GitHub (${res.repo}) สำเร็จ • ${res.permissionsSummary}", false)
            } else {
                AmmsFeedback("เชื่อมต่อ GitHub ล้มเหลว: ${res.errorMessage}", true)
            }
        }
    }

    fun checkCiBuildStatus(branch: String = "main") {
        viewModelScope.launch(Dispatchers.IO) {
            val report = repository.checkCiBuildStatus(branch.ifBlank { "main" })
            _ammsFeedback.value = if (report.success) {
                AmmsFeedback(report.message, report.shouldHealRetry)
            } else {
                AmmsFeedback("ตรวจสอบ CI ล้มเหลว: ${report.errorMessage}", true)
            }
        }
    }

    fun triggerSelfOtaUpdate(artifactUrl: String = "", branch: String = "main") {
        viewModelScope.launch(Dispatchers.IO) {
            val report = repository.triggerSelfOtaUpdate(artifactUrl, branch.ifBlank { "main" })
            _ammsFeedback.value = if (report.success) {
                AmmsFeedback(report.message, false)
            } else {
                AmmsFeedback(report.message.ifBlank { report.errorMessage }, report.methodUsed == com.example.core.evolution.OtaInstallMethod.FAILED)
            }
        }
    }

    fun installUniversalPlugin(
        sourceType: String,
        endpointOrSpec: String,
        customName: String = "",
        authHeaderJson: String = ""
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = repository.installUniversalPlugin(sourceType, endpointOrSpec, customName, authHeaderJson)
            _ammsFeedback.value = if (res.success) {
                AmmsFeedback(res.message, false)
            } else {
                AmmsFeedback("ติดตั้ง Plugin ไม่สำเร็จ: ${res.errorMessage}", true)
            }
        }
    }

    fun toggleUniversalPlugin(pluginId: String, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            if (repository.toggleUniversalPlugin(pluginId, enabled)) {
                _ammsFeedback.value = AmmsFeedback(
                    if (enabled) "เปิดใช้งาน Plugin $pluginId แล้วครับ" else "ปิดใช้งาน Plugin $pluginId แล้วครับ",
                    false
                )
            }
        }
    }

    fun removeUniversalPlugin(pluginId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            if (repository.removeUniversalPlugin(pluginId)) {
                _ammsFeedback.value = AmmsFeedback("ลบ Plugin $pluginId เรียบร้อยแล้วครับ", false)
            }
        }
    }

    fun runDualBrainPipeline(
        modeRaw: String,
        prompt: String,
        language: String = "ATHENS_SCRIPT",
        executeSandbox: Boolean = false
    ) {
        if (prompt.isBlank()) return

        val current = _chatStreamState.value
        val alreadyBusy = activeGenerationJob?.isActive == true ||
            current is ChatStreamUiState.Routing ||
            current is ChatStreamUiState.ExecutingTool ||
            current is ChatStreamUiState.Streaming
        if (alreadyBusy) return

        val job = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val ownerJob = kotlinx.coroutines.currentCoroutineContext()[Job] ?: return@launch
            try {
                if (activeGenerationJob !== ownerJob) return@launch

                _chatStreamState.value = ChatStreamUiState.Routing(
                    message = "DUAL-BRAIN กำลังส่งต่องาน ($modeRaw)...",
                    badge = "DUAL-BRAIN"
                )
                val report = repository.runDualBrainPipeline(modeRaw, prompt, language, executeSandbox)
                repository.persistModelResponse(
                    content = report.finalAnswer,
                    engineSource = if (modeRaw == "OFFLINE_DIRECT") "LOCAL_LITERT" else "CLOUD_GEMINI",
                    toolCallsJson = "[\"DualBrain:${report.pipeline.name}\"]",
                    latencyMs = report.durationMs
                )

                if (activeGenerationJob === ownerJob) {
                    activeGenerationJob = null
                    _chatStreamState.value = ChatStreamUiState.Idle
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (activeGenerationJob === ownerJob) {
                    activeGenerationJob = null
                    _chatStreamState.value = ChatStreamUiState.Error(
                        error.localizedMessage ?: "DUAL-BRAIN ทำงานไม่สำเร็จครับนายท่าน"
                    )
                }
            } finally {
                // A cancelled/finished older job must never reset a newer job's UI state.
                if (activeGenerationJob === ownerJob) {
                    activeGenerationJob = null
                    if (_chatStreamState.value is ChatStreamUiState.Routing) {
                        _chatStreamState.value = ChatStreamUiState.Idle
                    }
                }
            }
        }
        activeGenerationJob = job
        job.start()
    }

    // ==================== ATHENS STUDIO (VISION-TO-LIVE-WEB) ====================

    fun openStudio() {
        _currentDestination.value = AthensScreenDestination.ATHENS_STUDIO
        studioLoadJob?.cancel()
        studioLoadJob = viewModelScope.launch(Dispatchers.IO) {
            if (ensureStudioProjectLoaded()) processPendingStudioCapture()
        }
    }

    private suspend fun ensureStudioProjectLoaded(): Boolean {
        return when (val result = studioProjectLoadGate.ensureLoaded()) {
            is StudioProjectLoadResult.Loaded -> {
                val snapshot = result.snapshot
                if (_studioState.value.htmlCode.isBlank()) {
                    _studioState.value = _studioState.value.copy(
                        projectId = snapshot.projectId,
                        htmlCode = snapshot.htmlCode,
                        versionHistory = snapshot.versionHistory,
                        versionNumber = snapshot.versionNumber,
                        savedFilePath = snapshot.savedFile.absolutePath,
                        lastSummaryChip = "โหลดโปรเจกต์ v${snapshot.versionNumber}"
                    )
                }
                true
            }
            StudioProjectLoadResult.NotFound -> true
            is StudioProjectLoadResult.LoadFailed -> {
                showStudioFeedback(
                    "โหลดโปรเจกต์ไม่สำเร็จ: ${result.errorMessage} (ระบบจะลองใหม่เมื่อมีคำสั่งถัดไป)",
                    isError = true
                )
                false
            }
        }
    }

    private suspend fun processPendingStudioCapture() {
        val pending = StudioCaptureBus.pendingCapture.value ?: return
        if (!ensureStudioProjectLoaded()) return
        val consumed = StudioCaptureBus.consumeCapture(pending.capturedAtMs) ?: return
        generateStudioFromCapture(consumed)
    }

    fun exitStudio() {
        _currentDestination.value = AthensScreenDestination.UNIFIED_CHAT
        StudioCaptureBus.clear()
        studioLoadJob?.cancel()
        studioLoadJob = null
        studioGenerationJob?.cancel()
        studioGenerationJob = null
        _studioState.value = _studioState.value.copy(
            isGenerating = false,
            statusStepText = "",
            pendingVisualAttachment = null,
            pendingAttachmentLabel = "",
            feedbackMessage = null,
            isFeedbackError = false
        )
    }

    fun triggerStudioCameraCapture() {
        _uiEvents.tryEmit(AthensUiEvent.LaunchStudioCameraCapture)
    }

    fun triggerStudioScreenCapture() {
        _uiEvents.tryEmit(AthensUiEvent.LaunchStudioScreenCapture)
    }

    fun clearStudioAttachment() {
        _studioState.value = _studioState.value.copy(
            pendingVisualAttachment = null,
            pendingAttachmentLabel = ""
        )
    }

    fun dismissStudioFeedback() {
        _studioState.value = _studioState.value.copy(feedbackMessage = null)
    }

    fun showStudioFeedback(message: String, isError: Boolean = false) {
        _studioState.value = _studioState.value.copy(
            feedbackMessage = message,
            isFeedbackError = isError
        )
    }

    fun studioProjectFile(): File? {
        val current = _studioState.value
        val existingPath = current.savedFilePath
        if (existingPath.isNotBlank()) {
            val file = File(existingPath)
            if (file.exists()) return file
        }
        return repository.studioProjectIndexFile(current.projectId)
    }

    fun importStudioGalleryImage(
        context: Context,
        uri: Uri,
        autoGenerate: Boolean
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
                if (decoded == null) {
                    showStudioFeedback("ไม่สามารถอ่านไฟล์รูปภาพที่เลือกได้ครับนายท่าน", isError = true)
                    return@launch
                }
                val encoded = try {
                    StudioWebGenerator.encodeBitmapForStudio(decoded)
                } finally {
                    decoded.recycle()
                }
                val attachment = VisualContextAttachment(
                    sourceType = "GALLERY",
                    imageBase64 = encoded,
                    mimeType = "image/jpeg"
                )
                if (autoGenerate) {
                    runStudioGeneration(
                        userPrompt = "",
                        visualAttachment = attachment,
                        isRefine = false,
                        sourceLabel = "Gallery"
                    )
                } else {
                    _studioState.value = _studioState.value.copy(
                        pendingVisualAttachment = attachment,
                        pendingAttachmentLabel = "แนบภาพจากแกลเลอรีแล้ว",
                        feedbackMessage = null
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                showStudioFeedback(
                    "นำเข้าภาพไม่สำเร็จ: ${t.localizedMessage ?: "เกิดข้อผิดพลาด"}",
                    isError = true
                )
            }
        }
    }

    fun submitStudioPrompt(prompt: String) {
        val clean = prompt.trim()
        val current = _studioState.value
        val attachment = current.pendingVisualAttachment
        if (clean.isBlank() && attachment == null) return

        val shouldRefine = current.htmlCode.isNotBlank()
        _studioState.value = current.copy(
            pendingVisualAttachment = null,
            pendingAttachmentLabel = "",
            feedbackMessage = null
        )
        runStudioGeneration(
            userPrompt = clean,
            visualAttachment = attachment,
            isRefine = shouldRefine,
            sourceLabel = if (shouldRefine) "Refine" else if (attachment != null) attachment.sourceType else "Prompt"
        )
    }

    private fun generateStudioFromCapture(capture: StudioIncomingCapture) {
        val attachment = VisualContextAttachment(
            sourceType = capture.sourceType,
            imageBase64 = capture.imageBase64,
            mimeType = capture.mimeType
        )
        val sourceLabel = when (capture.sourceType.uppercase()) {
            "CAMERA" -> "Camera"
            "SCREEN" -> "Screen"
            else -> "Vision"
        }
        runStudioGeneration(
            userPrompt = capture.prompt,
            visualAttachment = attachment,
            isRefine = false,
            sourceLabel = sourceLabel
        )
    }

    private fun runStudioGeneration(
        userPrompt: String,
        visualAttachment: VisualContextAttachment?,
        isRefine: Boolean,
        sourceLabel: String
    ) {
        studioGenerationJob?.cancel()
        lateinit var ownerJob: Job
        ownerJob = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            fun finish(state: StudioUiState) {
                if (studioGenerationJob === ownerJob) {
                    studioGenerationJob = null
                    _studioState.value = state
                }
            }

            try {
                if (!ensureStudioProjectLoaded() || studioGenerationJob !== ownerJob) return@launch
                val snapshot = _studioState.value
                val initialStep = when {
                    isRefine -> "กำลังปรับแก้หน้าเว็บ..."
                    visualAttachment != null -> "กำลังวิเคราะห์ภาพ..."
                    else -> "กำลังสร้างเว็บ..."
                }
                _studioState.value = snapshot.copy(
                    isGenerating = true,
                    statusStepText = initialStep,
                    feedbackMessage = null,
                    isFeedbackError = false,
                    lastError = null
                )

                val result = studioGenerationOverrideForTests?.invoke(snapshot) ?: if (isRefine) {
                    repository.refineStudioWeb(
                        projectId = snapshot.projectId,
                        currentHtml = snapshot.htmlCode,
                        refineInstruction = userPrompt.ifBlank { "ปรับปรุงและอัปเดตหน้าเว็บตามภาพที่แนบให้สวยงามและโต้ตอบได้ดีขึ้น" },
                        existingHistory = snapshot.versionHistory,
                        visualAttachment = visualAttachment,
                        onStatusStep = { step ->
                            if (studioGenerationJob === ownerJob && isActive &&
                                _currentDestination.value == AthensScreenDestination.ATHENS_STUDIO
                            ) _studioState.value = _studioState.value.copy(statusStepText = step)
                        }
                    )
                } else {
                    repository.generateStudioWeb(
                        projectId = snapshot.projectId,
                        userPrompt = userPrompt,
                        visualAttachment = visualAttachment,
                        existingHistory = snapshot.versionHistory,
                        previousHtml = snapshot.htmlCode,
                        onStatusStep = { step ->
                            if (studioGenerationJob === ownerJob && isActive &&
                                _currentDestination.value == AthensScreenDestination.ATHENS_STUDIO
                            ) _studioState.value = _studioState.value.copy(statusStepText = step)
                        }
                    )
                }

                if (!isActive || studioGenerationJob !== ownerJob ||
                    _currentDestination.value != AthensScreenDestination.ATHENS_STUDIO
                ) return@launch

                if (result.success && result.project != null) {
                    val proj = result.project
                    val sec = String.format(java.util.Locale.US, "%.1fs", result.durationMs / 1000.0)
                    val summary = if (isRefine) "ปรับแก้ v${proj.versionNumber} สำเร็จ ($sec)"
                        else "สร้างจาก $sourceLabel • v${proj.versionNumber} ($sec)"
                    finish(_studioState.value.copy(
                        projectId = proj.projectId,
                        htmlCode = proj.htmlCode,
                        versionHistory = proj.versionHistory,
                        versionNumber = proj.versionNumber,
                        savedFilePath = proj.savedFile.absolutePath,
                        isGenerating = false,
                        statusStepText = "",
                        lastSummaryChip = summary,
                        feedbackMessage = null,
                        isFeedbackError = false,
                        lastError = null
                    ))
                } else {
                    val message = result.errorMessage.ifBlank { "สร้างหน้าเว็บไม่สำเร็จครับนายท่าน" }
                    finish(_studioState.value.copy(
                        isGenerating = false,
                        statusStepText = "",
                        feedbackMessage = message,
                        isFeedbackError = true,
                        lastError = message
                    ))
                }
            } catch (cancelled: CancellationException) {
                finish(_studioState.value.copy(
                    isGenerating = false,
                    statusStepText = "",
                    feedbackMessage = null,
                    isFeedbackError = false,
                    lastError = null
                ))
                throw cancelled
            } catch (error: Exception) {
                val message = error.localizedMessage ?: "เกิดข้อผิดพลาดในการสร้าง ATHENS Studio"
                finish(_studioState.value.copy(
                    isGenerating = false,
                    statusStepText = "",
                    feedbackMessage = message,
                    isFeedbackError = true,
                    lastError = message
                ))
            } finally {
                if (studioGenerationJob === ownerJob) {
                    studioGenerationJob = null
                    if (_studioState.value.isGenerating) {
                        _studioState.value = _studioState.value.copy(isGenerating = false, statusStepText = "")
                    }
                }
            }
        }
        studioGenerationJob = ownerJob
        ownerJob.start()
    }

    fun undoStudioVersion() {
        if (_studioState.value.isGenerating) return
        viewModelScope.launch(Dispatchers.IO) {
            val restored = repository.undoStudioVersion(_studioState.value.projectId)
            if (restored != null) {
                _studioState.value = _studioState.value.copy(
                    htmlCode = restored.htmlCode,
                    versionHistory = restored.versionHistory,
                    versionNumber = restored.versionNumber,
                    savedFilePath = restored.savedFile.absolutePath,
                    lastSummaryChip = "ย้อนกลับเป็น v${restored.versionNumber}",
                    feedbackMessage = null,
                    isFeedbackError = false
                )
            } else {
                showStudioFeedback("ไม่มีเวอร์ชันก่อนหน้าให้ย้อนกลับครับนายท่าน", isError = true)
            }
        }
    }

    fun syncStudioToTermux() {
        val current = _studioState.value
        if (current.htmlCode.isBlank()) {
            showStudioFeedback("ยังไม่มีหน้าเว็บให้ซิงก์ไปยัง Termux ครับนายท่าน", isError = true)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _studioState.value = _studioState.value.copy(
                feedbackMessage = "กำลังซิงก์ไปยัง ~/athens-studio/...",
                isFeedbackError = false
            )
            val result = repository.syncStudioToTermux(
                projectId = current.projectId,
                htmlCode = current.htmlCode
            )
            if (result.success) {
                showStudioFeedback(
                    "ซิงก์ไป ~/athens-studio/${current.projectId}/index.html สำเร็จครับนายท่าน",
                    isError = false
                )
            } else {
                showStudioFeedback(
                    "ซิงก์ Termux ไม่สำเร็จ: ${result.errorMessage.ifBlank { result.stderr }}",
                    isError = true
                )
            }
        }
    }

    companion object {
        fun provideFactory(
            repository: AthensRepository,
            voiceCortexCoordinator: VoiceCortexCoordinator
        ): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return AthensViewModel(repository, voiceCortexCoordinator) as T
                }
            }
        }
    }
}
