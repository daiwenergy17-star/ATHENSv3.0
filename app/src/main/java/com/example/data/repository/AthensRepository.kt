package com.example.data.repository

import android.net.Uri
import com.example.core.ai.AmmsModelManager
import com.example.core.ai.DualBrainOrchestrator
import com.example.core.ai.DualBrainPipeline
import com.example.core.ai.DualBrainPipelineReport
import com.example.core.ai.DualBrainStatus
import com.example.core.ai.CloudProviderPreset
import com.example.core.ai.CloudRoutingPriority
import com.example.core.ai.UniversalCloudRestClient
import com.example.core.ai.GeminiRestClient
import com.example.core.ai.IntelligenceRouter
import com.example.core.ai.LocalEngineState
import com.example.core.ai.LocalInferenceEngine
import com.example.core.ai.ModelDownloadProgress
import com.example.core.ai.ModelImportProgress
import com.example.core.ai.RouterStreamEvent
import com.example.core.autonomous.AutonomousEngineState
import com.example.core.autonomous.AutonomousExecutionReport
import com.example.core.autonomous.AutonomousTaskPlanner
import com.example.core.autonomous.AutonomousWorkScheduler
import com.example.core.autonomous.DynamicScriptSandbox
import com.example.core.autonomous.SandboxExecutionRequest
import com.example.core.autonomous.SandboxExecutionResult
import com.example.core.autonomous.SandboxLanguage
import com.example.core.bridge.HttpWebhookBridge
import com.example.core.bridge.SshExecutionResult
import com.example.core.bridge.TermuxSshBridge
import com.example.core.bridge.WebhookResult
import com.example.core.evolution.CiBuildMonitor
import com.example.core.evolution.CiStatusReport
import com.example.core.evolution.EvolutionSuiteState
import com.example.core.evolution.GitHubConnectionResult
import com.example.core.evolution.GitHubEvolutionClient
import com.example.core.evolution.OtaInstallMethod
import com.example.core.evolution.OtaUpdateReport
import com.example.core.evolution.SelfOtaInstaller
import com.example.core.memory.MemoryIngestResult
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.omni.AccessTier
import com.example.core.omni.AccessTierProbeReport
import com.example.core.omni.AdaptiveExecutionLoop
import com.example.core.omni.AdaptiveExecutionReport
import com.example.core.omni.AdaptiveExecutionRequest
import com.example.core.omni.GlobalWeatherClient
import com.example.core.omni.GlobalWeatherReport
import com.example.core.omni.LanScanReport
import com.example.core.omni.NetworkDiscoveryEngine
import com.example.core.omni.OmniStreamHarvester
import com.example.core.omni.OmniSuiteState
import com.example.core.omni.RemoteCameraNode
import com.example.core.omni.RootEscalationEngine
import com.example.core.omni.SatelliteLayerReport
import com.example.core.omni.ShellExecutionMode
import com.example.core.omni.StreamCaptureResult
import com.example.core.omni.SystemShellBridge
import com.example.core.omni.SystemShellResult
import com.example.core.plugins.PluginInstallResult
import com.example.core.plugins.UniversalPluginManager
import com.example.core.plugins.UniversalPluginState
import com.example.core.protocol.ProtocolEngine
import com.example.core.protocol.ProtocolExecutionReport
import com.example.core.autonomous.subagent.SubAgentOrchestrator
import com.example.core.autonomous.subagent.SubAgentRunState
import com.example.core.studio.StudioGenerationResult
import com.example.core.studio.StudioProjectSnapshot
import com.example.core.studio.StudioProjectLoadResult
import com.example.core.studio.StudioWebGenerator
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.DeviceTelemetrySnapshot
import com.example.core.vision.SensoryCortexManager
import com.example.core.vision.SensoryCortexSnapshot
import com.example.core.vision.VisualContextAttachment
import java.io.File
import com.example.data.local.AthensDatabase
import com.example.data.local.AuditLogEntity
import com.example.data.local.BritishWitLevel
import com.example.data.local.ChatMessageEntity
import com.example.data.local.LocalModelEntity
import com.example.data.local.MemoryEntryEntity
import com.example.data.local.ProtocolEntity
import com.example.data.local.RoutingPolicy
import com.example.data.local.SovereignPreferences
import com.example.data.local.SovereignSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AthensRepository(
    private val database: AthensDatabase,
    private val preferences: SovereignPreferences,
    private val telemetryCollector: DeviceTelemetryCollector,
    private val router: IntelligenceRouter,
    private val ammsModelManager: AmmsModelManager,
    private val localInferenceEngine: LocalInferenceEngine,
    private val geminiRestClient: GeminiRestClient,
    private val totalRecallMemoryManager: TotalRecallMemoryManager,
    private val sensoryCortexManager: SensoryCortexManager? = null,
    private val protocolEngine: ProtocolEngine? = null,
    private val httpWebhookBridge: HttpWebhookBridge? = null,
    private val termuxSshBridge: TermuxSshBridge? = null,
    private val dynamicScriptSandbox: DynamicScriptSandbox? = null,
    private val autonomousTaskPlanner: AutonomousTaskPlanner? = null,
    private val autonomousWorkScheduler: AutonomousWorkScheduler? = null,
    private val globalWeatherClient: GlobalWeatherClient? = null,
    private val omniStreamHarvester: OmniStreamHarvester? = null,
    private val networkDiscoveryEngine: NetworkDiscoveryEngine? = null,
    private val systemShellBridge: SystemShellBridge? = null,
    private val rootEscalationEngine: RootEscalationEngine? = null,
    private val adaptiveExecutionLoop: AdaptiveExecutionLoop? = null,
    private val gitHubEvolutionClient: GitHubEvolutionClient? = null,
    private val ciBuildMonitor: CiBuildMonitor? = null,
    private val selfOtaInstaller: SelfOtaInstaller? = null,
    private val universalPluginManager: UniversalPluginManager? = null,
    private val dualBrainOrchestrator: DualBrainOrchestrator? = null,
    private val studioWebGenerator: StudioWebGenerator? = null,
    private val subAgentOrchestrator: SubAgentOrchestrator? = null,
    private val universalCloudRestClient: UniversalCloudRestClient? = null
) {
    val settingsFlow: Flow<SovereignSettings> = preferences.settingsFlow
    val chatMessagesFlow: Flow<List<ChatMessageEntity>> = database.chatDao().observeMessages()
    val modelsFlow: Flow<List<LocalModelEntity>> = ammsModelManager.modelsFlow
    val auditLogsFlow: Flow<List<AuditLogEntity>> = database.auditLogDao().observeAuditLogs()
    val recentMemoriesFlow: Flow<List<MemoryEntryEntity>> = totalRecallMemoryManager.recentMemoriesFlow
    val memoryCountFlow: Flow<Int> = totalRecallMemoryManager.memoryCountFlow
    val protocolsFlow: Flow<List<ProtocolEntity>> = database.protocolDao().observeProtocols()
    val pinnedProtocolsFlow: Flow<List<ProtocolEntity>> = database.protocolDao().observePinnedProtocols()
    val activeProtocolId: StateFlow<String?> = protocolEngine?.activeProtocolId
        ?: MutableStateFlow<String?>(null).asStateFlow()
    val lastProtocolReport: StateFlow<ProtocolExecutionReport?> = protocolEngine?.lastReport
        ?: MutableStateFlow<ProtocolExecutionReport?>(null).asStateFlow()
    val autonomousState: StateFlow<AutonomousEngineState> = autonomousTaskPlanner?.state
        ?: MutableStateFlow(AutonomousEngineState()).asStateFlow()
    val pluginState: StateFlow<UniversalPluginState> = universalPluginManager?.state
        ?: MutableStateFlow(UniversalPluginState()).asStateFlow()
    val dualBrainState: StateFlow<DualBrainStatus> = dualBrainOrchestrator?.status
        ?: MutableStateFlow(DualBrainStatus()).asStateFlow()
    val subAgentRunState: StateFlow<SubAgentRunState> = subAgentOrchestrator?.runState
        ?: MutableStateFlow(SubAgentRunState()).asStateFlow()
    val sensorySnapshot: StateFlow<SensoryCortexSnapshot> = sensoryCortexManager?.snapshot
        ?: MutableStateFlow(SensoryCortexSnapshot()).asStateFlow()
    val localEngineState: StateFlow<LocalEngineState> = localInferenceEngine.state
    val downloadProgress: StateFlow<ModelDownloadProgress?> = ammsModelManager.downloadProgress
    val importProgress: StateFlow<ModelImportProgress?> = ammsModelManager.importProgress

    private val _omniState = MutableStateFlow(OmniSuiteState())
    val omniState: StateFlow<OmniSuiteState> = _omniState.asStateFlow()

    private val _evolutionState = MutableStateFlow(EvolutionSuiteState())
    val evolutionState: StateFlow<EvolutionSuiteState> = _evolutionState.asStateFlow()

    suspend fun initializeDefaults() {
        ammsModelManager.ensureSeedCatalog(AthensDatabase.defaultCatalogModels)
        database.protocolDao().insertIfAbsent(AthensDatabase.defaultProtocols)
        refreshOmniCameras()
        universalPluginManager?.refreshFromDb()
    }

    fun captureTelemetry(): DeviceTelemetrySnapshot = telemetryCollector.capture()

    suspend fun checkAndEnforceRamGuard(): Boolean {
        if (!localInferenceEngine.state.value.isLoaded) return false
        val snap = telemetryCollector.capture()
        if (snap.isLowMemory || snap.availableRamMb < com.example.core.telemetry.ResourceGuard.CRITICAL_RAM_EVICT_MB) {
            return ammsModelManager.unloadOnLowMemory(
                "Telemetry low RAM (${snap.availableRamMb} MB available)"
            )
        }
        return false
    }

    suspend fun setRoutingPolicy(policy: RoutingPolicy) = preferences.setRoutingPolicy(policy)
    suspend fun setGeminiModelId(modelId: String) = preferences.setGeminiModelId(modelId)
    suspend fun setLiveModelId(modelId: String) = preferences.setLiveModelId(modelId)
    suspend fun setCustomGeminiApiKey(apiKey: String) = preferences.setCustomGeminiApiKey(apiKey)
    suspend fun setPreferredBackend(backend: String) = preferences.setPreferredBackend(backend)
    suspend fun setWitLevel(level: BritishWitLevel) = preferences.setWitLevel(level)
    suspend fun setVoiceAutoSpeak(enabled: Boolean) = preferences.setVoiceAutoSpeak(enabled)
    suspend fun setHandsFreeBargeIn(enabled: Boolean) = preferences.setHandsFreeBargeIn(enabled)
    suspend fun setVoiceLanguageTag(tag: String) = preferences.setVoiceLanguageTag(tag)
    suspend fun setFloatingHudEnabled(enabled: Boolean) = preferences.setFloatingHudEnabled(enabled)
    suspend fun setProactiveAlertsEnabled(enabled: Boolean) = preferences.setProactiveAlertsEnabled(enabled)
    suspend fun setSovereignOverrideEnabled(enabled: Boolean) = preferences.setSovereignOverrideEnabled(enabled)

    suspend fun setCloudProviderApiKey(provider: CloudProviderPreset, apiKey: String) =
        withContext(Dispatchers.IO) { preferences.setCloudProviderApiKey(provider, apiKey.trim()) }

    suspend fun getCloudProviderApiKey(provider: CloudProviderPreset): String =
        withContext(Dispatchers.IO) { preferences.getCloudProviderApiKey(provider) }

    suspend fun setCloudRoutingPriority(priority: CloudRoutingPriority) =
        withContext(Dispatchers.IO) { preferences.setCloudRoutingPriority(priority) }

    suspend fun setActiveCloudProvider(provider: CloudProviderPreset) =
        withContext(Dispatchers.IO) { preferences.setActiveProvider(provider) }

    suspend fun setSecondaryFailoverProvider(provider: CloudProviderPreset?) =
        withContext(Dispatchers.IO) { preferences.setSecondaryFailoverProvider(provider) }

    suspend fun setCustomCloudBaseUrl(baseUrl: String) =
        withContext(Dispatchers.IO) { preferences.setCustomCloudBaseUrl(baseUrl) }

    suspend fun setPrimaryCloudModel(modelId: String) =
        withContext(Dispatchers.IO) { preferences.setPrimaryModel(modelId) }

    suspend fun setFastFallbackCloudModel(modelId: String) =
        withContext(Dispatchers.IO) { preferences.setFastFallbackModel(modelId) }

    suspend fun syncProviderModels(provider: CloudProviderPreset): List<String> =
        withContext(Dispatchers.IO) {
            val client = universalCloudRestClient
                ?: throw IllegalStateException("UniversalCloudRestClient is not configured")
            val settings = preferences.currentSettings()
            val baseUrl = if (provider == CloudProviderPreset.CUSTOM_OPENAI) {
                settings.customCloudBaseUrl
            } else {
                provider.defaultBaseUrl
            }
            val apiKey = preferences.getCloudProviderApiKey(provider)
            client.fetchAvailableChatModels(provider, baseUrl, apiKey).also { models ->
                preferences.setProviderModelCache(provider, models)
            }
        }

    suspend fun testGeminiConnection(): Result<String> {
        val settings = preferences.currentSettings()
        return geminiRestClient.testConnection(
            apiKey = settings.resolveEffectiveApiKey(),
            modelId = settings.geminiModelId
        )
    }

    suspend fun sendUserMessageAndStream(prompt: String): Flow<RouterStreamEvent> {
        val history = database.chatDao().getRecentMessages(14).reversed()
        database.chatDao().insertMessage(
            ChatMessageEntity(
                role = "user",
                content = prompt,
                engineSource = "SYSTEM"
            )
        )
        return router.dispatch(prompt, history)
    }

    suspend fun persistModelResponse(
        content: String,
        engineSource: String,
        toolCallsJson: String,
        latencyMs: Long
    ) {
        database.chatDao().insertMessage(
            ChatMessageEntity(
                role = "model",
                content = content,
                engineSource = engineSource,
                toolCallsJson = toolCallsJson,
                latencyMs = latencyMs
            )
        )
    }

    suspend fun clearChatHistory() = database.chatDao().clearMessages()

    suspend fun searchMemories(query: String, limit: Int = 10): List<MemoryEntryEntity> =
        totalRecallMemoryManager.searchMemories(query, limit)

    suspend fun saveMemoryNote(title: String, content: String): MemoryIngestResult =
        totalRecallMemoryManager.saveManualOrSystemMemory(
            title = title,
            content = content,
            sourceType = "MANUAL"
        )

    suspend fun clearAllMemories() = totalRecallMemoryManager.clearAllMemories()

    fun clearPendingVisualAttachment() {
        sensoryCortexManager?.clearPendingAttachment()
    }

    suspend fun attachVisualBitmap(
        bitmap: android.graphics.Bitmap,
        sourceType: String,
        label: String
    ): com.example.core.vision.VisualContextAttachment? {
        return sensoryCortexManager?.attachCapturedBitmap(
            bitmap = bitmap,
            sourceType = sourceType,
            label = label
        )
    }

    suspend fun ingestAttachedDocument(
        fileName: String,
        previewContent: String
    ): MemoryIngestResult = totalRecallMemoryManager.saveManualOrSystemMemory(
        title = "File: $fileName",
        content = previewContent,
        sourceType = "FILE",
        sourceAppLabel = "Document Picker",
        tags = "file,attachment,context",
        importance = 3
    )

    suspend fun importLocalModel(uri: Uri, expectedSha256: String, backend: String) =
        ammsModelManager.importModelFromUri(uri, expectedSha256, backend)

    suspend fun downloadModel(
        modelId: String,
        customName: String? = null,
        url: String,
        expectedSha256: String = "",
        backend: String = "CPU"
    ) = ammsModelManager.downloadAndVerifyModel(modelId, customName, url, expectedSha256, backend)

    suspend fun loadModel(modelId: String, backendOverride: String? = null) =
        ammsModelManager.loadModel(modelId, backendOverride)

    suspend fun unloadModel() = ammsModelManager.unloadActiveModel()

    suspend fun deleteLocalModel(modelId: String) = ammsModelManager.deleteLocalFile(modelId)

    suspend fun runProtocol(idOrName: String): Result<ProtocolExecutionReport> {
        val engine = protocolEngine
            ?: return Result.failure(IllegalStateException("ProtocolEngine not initialized"))
        return engine.executeProtocolByNameOrId(idOrName)
    }

    suspend fun saveProtocol(protocol: ProtocolEntity) {
        database.protocolDao().upsertProtocol(protocol)
    }

    suspend fun deleteProtocol(id: String) {
        database.protocolDao().deleteProtocol(id)
    }

    suspend fun setWebhookBridgeConfig(baseUrl: String, bearerToken: String) {
        preferences.setWebhookBridgeConfig(baseUrl, bearerToken)
    }

    suspend fun setSshBridgeConfig(
        host: String,
        port: Int,
        username: String,
        password: String,
        privateKey: String = ""
    ) {
        preferences.setSshBridgeConfig(host, port, username, password, privateKey)
    }

    suspend fun testWebhookBridge(url: String, method: String = "GET", bodyJson: String = ""): WebhookResult {
        val bridge = httpWebhookBridge
            ?: return WebhookResult(false, 0, url, method, "", 1L, "HttpWebhookBridge unavailable")
        return bridge.executeRequest(url = url, method = method, bodyJson = bodyJson)
    }

    suspend fun testSshBridge(command: String): SshExecutionResult {
        val bridge = termuxSshBridge
            ?: return SshExecutionResult(false, "", 0, "", command, -1, "", "", 1L, "TermuxSshBridge unavailable")
        return bridge.executeCommand(command = command)
    }

    suspend fun runAutonomousGoal(
        goal: String,
        stepsJson: String = "",
        timeoutMs: Long = 60_000L
    ): Result<AutonomousExecutionReport> {
        val planner = autonomousTaskPlanner
            ?: return Result.failure(IllegalStateException("AutonomousTaskPlanner unavailable"))
        val settings = preferences.currentSettings()
        val offlineOnly = settings.routingPolicy == RoutingPolicy.LOCAL_ONLY
        return runCatching {
            planner.planAndExecute(
                goal = goal,
                stepsJson = stepsJson,
                offlineOnly = offlineOnly,
                overallTimeoutMs = timeoutMs
            )
        }
    }

    suspend fun enqueueAutonomousGoal(
        goal: String,
        stepsJson: String = "",
        timeoutMs: Long = 45_000L
    ): Result<String> {
        val scheduler = autonomousWorkScheduler
            ?: return Result.failure(IllegalStateException("AutonomousWorkScheduler unavailable"))
        val settings = preferences.currentSettings()
        val offlineOnly = settings.routingPolicy == RoutingPolicy.LOCAL_ONLY
        return scheduler.enqueueGoal(
            goal = goal,
            stepsJson = stepsJson,
            offlineOnly = offlineOnly,
            timeoutMs = timeoutMs
        )
    }

    fun cancelAutonomousWork(): Result<Unit> {
        val scheduler = autonomousWorkScheduler
            ?: return Result.failure(IllegalStateException("AutonomousWorkScheduler unavailable"))
        return scheduler.cancelAll()
    }

    suspend fun runSandboxScript(
        script: String,
        language: SandboxLanguage = SandboxLanguage.ATHENS_SCRIPT,
        timeoutMs: Long = SandboxExecutionRequest.DEFAULT_SANDBOX_TIMEOUT_MS
    ): SandboxExecutionResult {
        val sandbox = dynamicScriptSandbox
            ?: return SandboxExecutionResult(false, language, "", errorMessage = "DynamicScriptSandbox unavailable")
        val settings = preferences.currentSettings()
        val res = sandbox.execute(
            SandboxExecutionRequest(
                script = script,
                language = language,
                timeoutMs = timeoutMs,
                offlineOnly = settings.routingPolicy == RoutingPolicy.LOCAL_ONLY
            )
        )
        autonomousTaskPlanner?.recordSandboxResult(res)
        return res
    }

    suspend fun refreshOmniCameras() {
        val cams = omniStreamHarvester?.listCameras().orEmpty()
        _omniState.value = _omniState.value.copy(cameras = cams)
    }

    suspend fun fetchGlobalWeather(location: String): GlobalWeatherReport {
        val client = globalWeatherClient
            ?: return GlobalWeatherReport(false, location, errorMessage = "GlobalWeatherClient unavailable")
        _omniState.value = _omniState.value.copy(isBusy = true, activeOperation = "Global Weather: $location")
        return try {
            val report = client.getGlobalWeather(location)
            _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "", lastWeather = report)
            report
        } finally {
            if (_omniState.value.isBusy) {
                _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun fetchSatelliteLayer(
        location: String,
        layerType: String = "radar_cloud",
        attachToVision: Boolean = false
    ): SatelliteLayerReport {
        val client = globalWeatherClient
            ?: return SatelliteLayerReport(false, location, errorMessage = "GlobalWeatherClient unavailable")
        _omniState.value = _omniState.value.copy(isBusy = true, activeOperation = "Satellite Layer: $location")
        return try {
            val report = client.fetchSatelliteLayer(location, layerType, attachToVision)
            _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "", lastSatellite = report)
            report
        } finally {
            if (_omniState.value.isBusy) {
                _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun addRemoteCamera(
        name: String,
        url: String,
        locationTag: String = "",
        kind: String = ""
    ): Result<RemoteCameraNode> {
        val harvester = omniStreamHarvester
            ?: return Result.failure(IllegalStateException("OmniStreamHarvester unavailable"))
        return runCatching {
            val added = harvester.upsertCamera(name = name, streamUrl = url, kind = kind, locationTag = locationTag)
            val updated = harvester.listCameras()
            _omniState.value = _omniState.value.copy(cameras = updated)
            added
        }
    }

    suspend fun removeRemoteCamera(idOrName: String): Boolean {
        val harvester = omniStreamHarvester ?: return false
        val removed = harvester.removeCamera(idOrName)
        _omniState.value = _omniState.value.copy(cameras = harvester.listCameras())
        return removed
    }

    suspend fun captureRemoteCamera(
        cameraIdOrUrl: String,
        attachToVision: Boolean = true
    ): StreamCaptureResult {
        val harvester = omniStreamHarvester
            ?: return StreamCaptureResult(
                success = false,
                cameraId = "none",
                cameraName = "Omni Stream",
                streamUrl = cameraIdOrUrl,
                sourceKind = com.example.core.omni.RemoteCameraKind.HTTP_SNAPSHOT,
                errorMessage = "OmniStreamHarvester unavailable"
            )
        _omniState.value = _omniState.value.copy(isBusy = true, activeOperation = "Capturing Feed: $cameraIdOrUrl")
        return try {
            val res = harvester.captureStreamFeed(cameraIdOrUrl, attachToVision)
            _omniState.value = _omniState.value.copy(
                isBusy = false,
                activeOperation = "",
                cameras = harvester.listCameras(),
                lastStreamCapture = res
            )
            res
        } finally {
            if (_omniState.value.isBusy) {
                _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun scanLocalNetwork(
        target: String = "",
        ports: List<Int> = NetworkDiscoveryEngine.DEFAULT_SCAN_PORTS
    ): LanScanReport {
        val engine = networkDiscoveryEngine
            ?: return LanScanReport(false, errorMessage = "NetworkDiscoveryEngine unavailable")
        _omniState.value = _omniState.value.copy(isBusy = true, activeOperation = "Scanning LAN/IoT...")
        return try {
            val report = engine.scanLocalNetwork(targetCidrOrHost = target, ports = ports)
            _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "", lastLanScan = report)
            report
        } finally {
            if (_omniState.value.isBusy) {
                _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun executeSystemShell(
        command: String,
        mode: String = "AUTO"
    ): SystemShellResult {
        val bridge = systemShellBridge
            ?: return SystemShellResult(
                success = false,
                modeUsed = ShellExecutionMode.fromString(mode),
                command = command,
                errorMessage = "SystemShellBridge unavailable"
            )
        _omniState.value = _omniState.value.copy(isBusy = true, activeOperation = "Shell: ${command.take(30)}")
        return try {
            val settings = preferences.currentSettings()
            val offlineOnly = settings.routingPolicy == RoutingPolicy.LOCAL_ONLY
            val res = bridge.executeCommand(command = command, modeRaw = mode, offlineOnly = offlineOnly)
            _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "", lastShellResult = res)
            res
        } finally {
            if (_omniState.value.isBusy) {
                _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun probeAccessTiers(verifyRootLive: Boolean = true): AccessTierProbeReport {
        val engine = rootEscalationEngine
            ?: return AccessTierProbeReport(
                probedAtMs = System.currentTimeMillis(),
                highestAvailableTier = AccessTier.APP_INTENT,
                isRootVerified = false,
                hasAccessibilityService = false,
                hasShizuku = false,
                hasAdbShell = false,
                hasTermuxSsh = false,
                summary = "RootEscalationEngine unavailable"
            )
        _omniState.value = _omniState.value.copy(isBusy = true, activeOperation = "Probing 4 Access Tiers...")
        return try {
            val offlineOnly = preferences.currentSettings().routingPolicy == RoutingPolicy.LOCAL_ONLY
            val report = engine.probeAvailableTiers(verifyRootLive = verifyRootLive, offlineOnly = offlineOnly)
            _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "", lastTierProbe = report)
            report
        } finally {
            if (_omniState.value.isBusy) {
                _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun executeWithEscalation(
        targetAction: String,
        commandOrPayload: String = "",
        preferredStartTier: String = "AUTO",
        remoteUrl: String = "",
        remoteHost: String = "",
        remotePort: Int = 0
    ): AdaptiveExecutionReport {
        val loop = adaptiveExecutionLoop
            ?: return AdaptiveExecutionReport(
                success = false,
                action = targetAction,
                stoppedReason = "UNAVAILABLE",
                summary = "AdaptiveExecutionLoop unavailable"
            )
        _omniState.value = _omniState.value.copy(isBusy = true, activeOperation = "Escalating: ${targetAction.take(30)}")
        return try {
            val offlineOnly = preferences.currentSettings().routingPolicy == RoutingPolicy.LOCAL_ONLY
            val report = loop.execute(
                AdaptiveExecutionRequest(
                    targetAction = targetAction,
                    commandOrPayload = commandOrPayload,
                    remoteUrl = remoteUrl,
                    remoteHost = remoteHost,
                    remotePort = remotePort,
                    preferredStartTier = AccessTier.fromString(preferredStartTier),
                    offlineOnly = offlineOnly
                )
            )
            _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "", lastEscalationReport = report)
            report
        } finally {
            if (_omniState.value.isBusy) {
                _omniState.value = _omniState.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun saveGitHubEvolutionConfig(pat: String, repo: String) {
        preferences.setGitHubEvolutionConfig(pat, repo)
    }

    suspend fun testGitHubConnection(repoOverride: String = "", patOverride: String = ""): GitHubConnectionResult {
        val client = gitHubEvolutionClient
            ?: return GitHubConnectionResult(false, repoOverride, errorMessage = "GitHubEvolutionClient unavailable")
        _evolutionState.value = _evolutionState.value.copy(isBusy = true, activeOperation = "Testing GitHub API...")
        return try {
            val res = client.testConnection(repoOverride = repoOverride, patOverride = patOverride)
            _evolutionState.value = _evolutionState.value.copy(isBusy = false, activeOperation = "", lastConnection = res)
            res
        } finally {
            if (_evolutionState.value.isBusy) {
                _evolutionState.value = _evolutionState.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun checkCiBuildStatus(branch: String = "main"): CiStatusReport {
        val monitor = ciBuildMonitor
            ?: return CiStatusReport(false, "", branch, errorMessage = "CiBuildMonitor unavailable")
        _evolutionState.value = _evolutionState.value.copy(isBusy = true, activeOperation = "Checking GitHub Actions CI...")
        return try {
            val report = monitor.checkCiStatus(branch = branch)
            _evolutionState.value = _evolutionState.value.copy(isBusy = false, activeOperation = "", lastCiStatus = report)
            report
        } finally {
            if (_evolutionState.value.isBusy) {
                _evolutionState.value = _evolutionState.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun triggerSelfOtaUpdate(artifactUrl: String = "", branch: String = "main"): OtaUpdateReport {
        val installer = selfOtaInstaller
            ?: return OtaUpdateReport(false, OtaInstallMethod.FAILED, errorMessage = "SelfOtaInstaller unavailable")
        _evolutionState.value = _evolutionState.value.copy(isBusy = true, activeOperation = "Downloading & Installing OTA APK...")
        return try {
            val report = installer.downloadAndInstallOta(artifactUrl = artifactUrl, branch = branch)
            _evolutionState.value = _evolutionState.value.copy(isBusy = false, activeOperation = "", lastOtaResult = report)
            report
        } finally {
            if (_evolutionState.value.isBusy) {
                _evolutionState.value = _evolutionState.value.copy(isBusy = false, activeOperation = "")
            }
        }
    }

    suspend fun installUniversalPlugin(
        sourceType: String,
        endpointOrSpec: String,
        customName: String = "",
        authHeaderJson: String = ""
    ): PluginInstallResult {
        val mgr = universalPluginManager
            ?: return PluginInstallResult(false, errorMessage = "UniversalPluginManager unavailable")
        val offlineOnly = preferences.currentSettings().routingPolicy == RoutingPolicy.LOCAL_ONLY
        return mgr.installPlugin(
            sourceTypeRaw = sourceType,
            endpointOrSpec = endpointOrSpec,
            customName = customName,
            authHeaderJson = authHeaderJson,
            offlineOnly = offlineOnly
        )
    }

    suspend fun toggleUniversalPlugin(pluginId: String, enabled: Boolean): Boolean =
        universalPluginManager?.togglePlugin(pluginId, enabled) ?: false

    suspend fun removeUniversalPlugin(pluginId: String): Boolean =
        universalPluginManager?.removePlugin(pluginId) ?: false

    suspend fun runDualBrainPipeline(
        modeRaw: String,
        prompt: String,
        language: String = "ATHENS_SCRIPT",
        executeSandbox: Boolean = false
    ): DualBrainPipelineReport {
        val orchestrator = dualBrainOrchestrator
            ?: return DualBrainPipelineReport(
                success = false,
                pipeline = DualBrainPipeline.ANALYZE_THEN_CODE,
                finalAnswer = "DualBrainOrchestrator unavailable"
            )
        return orchestrator.runPipeline(
            mode = DualBrainPipeline.fromString(modeRaw),
            prompt = prompt,
            language = language,
            executeSandbox = executeSandbox
        )
    }

    suspend fun loadStudioProject(
        projectId: String = StudioWebGenerator.DEFAULT_PROJECT_ID
    ): StudioProjectSnapshot? = studioWebGenerator?.loadProject(projectId)

    suspend fun loadStudioProjectResult(
        projectId: String = StudioWebGenerator.DEFAULT_PROJECT_ID
    ): StudioProjectLoadResult {
        val generator = studioWebGenerator
            ?: return StudioProjectLoadResult.LoadFailed("ATHENS Studio Engine ยังไม่พร้อมใช้งาน")
        return generator.loadProjectResult(projectId)
    }

    suspend fun generateStudioWeb(
        projectId: String = StudioWebGenerator.DEFAULT_PROJECT_ID,
        userPrompt: String = "",
        visualAttachment: VisualContextAttachment? = null,
        existingHistory: List<String> = emptyList(),
        previousHtml: String = "",
        onStatusStep: (String) -> Unit = {}
    ): StudioGenerationResult {
        val generator = studioWebGenerator
            ?: return StudioGenerationResult(
                success = false,
                errorMessage = "ATHENS Studio Engine ยังไม่พร้อมใช้งานครับนายท่าน"
            )
        return generator.generateFromVisionOrPrompt(
            projectId = projectId,
            userPrompt = userPrompt,
            visualAttachment = visualAttachment,
            existingHistory = existingHistory,
            previousHtml = previousHtml,
            onStatusStep = onStatusStep
        )
    }

    suspend fun refineStudioWeb(
        projectId: String = StudioWebGenerator.DEFAULT_PROJECT_ID,
        currentHtml: String,
        refineInstruction: String,
        existingHistory: List<String> = emptyList(),
        visualAttachment: VisualContextAttachment? = null,
        onStatusStep: (String) -> Unit = {}
    ): StudioGenerationResult {
        val generator = studioWebGenerator
            ?: return StudioGenerationResult(
                success = false,
                errorMessage = "ATHENS Studio Engine ยังไม่พร้อมใช้งานครับนายท่าน"
            )
        return generator.refineWebProject(
            projectId = projectId,
            currentHtml = currentHtml,
            refineInstruction = refineInstruction,
            existingHistory = existingHistory,
            visualAttachment = visualAttachment,
            onStatusStep = onStatusStep
        )
    }

    suspend fun undoStudioVersion(
        projectId: String = StudioWebGenerator.DEFAULT_PROJECT_ID
    ): StudioProjectSnapshot? = studioWebGenerator?.undoVersion(projectId)

    suspend fun syncStudioToTermux(
        projectId: String = StudioWebGenerator.DEFAULT_PROJECT_ID,
        htmlCode: String
    ): SshExecutionResult {
        val generator = studioWebGenerator
            ?: return SshExecutionResult(
                success = false,
                host = "",
                port = 0,
                username = "",
                command = "sync_studio",
                exitStatus = -1,
                stdout = "",
                stderr = "",
                durationMs = 1L,
                errorMessage = "ATHENS Studio Engine ยังไม่พร้อมใช้งานครับนายท่าน"
            )
        return generator.syncProjectToTermux(projectId = projectId, htmlCode = htmlCode)
    }

    fun studioProjectIndexFile(
        projectId: String = StudioWebGenerator.DEFAULT_PROJECT_ID
    ): File? = studioWebGenerator?.projectIndexFile(projectId)

    fun cancelSubAgents(): Boolean = subAgentOrchestrator?.cancelCurrentMission() ?: false

    suspend fun clearAuditLogs() = database.auditLogDao().clearLogs()
}
