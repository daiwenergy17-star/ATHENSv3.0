package com.example

import android.app.Application
import com.example.core.automation.CrossAppAutomationController
import com.example.core.ai.AmmsModelManager
import com.example.core.ai.DualBrainOrchestrator
import com.example.core.ai.GeminiRestClient
import com.example.core.ai.IntelligenceRouter
import com.example.core.ai.UniversalCloudRestClient
import com.example.core.ai.LocalInferenceEngine
import com.example.core.autonomous.AutonomousTaskPlanner
import com.example.core.autonomous.AutonomousWorkScheduler
import com.example.core.autonomous.DynamicScriptSandbox
import com.example.core.autonomous.subagent.SubAgentOrchestrator
import com.example.core.autonomous.subagent.SubAgentProfileStore
import com.example.core.bridge.HttpWebhookBridge
import com.example.core.bridge.MqttIoTBridge
import com.example.core.automation.SystemIntentController
import com.example.core.bridge.TermuxSshBridge
import com.example.core.cloud.CloudSyncService
import com.example.core.cloud.FailoverManager
import com.example.core.cloud.FirestoreSyncManager
import com.example.core.cloud.McpCloudClient
import com.example.core.media.MediaPipelineManager
import com.example.core.memory.TotalRecallMemoryManager
import com.example.core.plugins.McpPluginClient
import com.example.core.plugins.OpenApiPluginImporter
import com.example.core.plugins.TermuxPluginHarvester
import com.example.core.plugins.UniversalPluginManager
import com.example.core.protocol.ProtocolEngine
import com.example.core.proactive.CalendarContextIngestor
import com.example.core.proactive.ProactiveEngineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import com.example.core.studio.StudioWebGenerator
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.ResourceGuard
import com.example.core.tools.SovereignToolRegistry
import com.example.core.vision.ScreenCaptureController
import com.example.core.vision.SensoryCortexManager
import com.example.core.voice.VoiceCortexCoordinator
import android.util.Log
import com.example.data.local.AthensDatabase
import com.example.data.local.SovereignPreferences
import com.example.data.repository.AthensRepository
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch

class AthensServiceContainer(application: Application) {
    private val databaseDelegate = lazy { AthensDatabase.build(application) }
    val database: AthensDatabase by databaseDelegate
    val preferences: SovereignPreferences by lazy { SovereignPreferences(application) }
    val telemetryCollector: DeviceTelemetryCollector by lazy { DeviceTelemetryCollector(application) }
    val resourceGuard: ResourceGuard by lazy { ResourceGuard(telemetryCollector) }

    val firestoreSyncManager: FirestoreSyncManager by lazy {
        FirestoreSyncManager(context = application)
    }

    val mcpCloudClient: McpCloudClient by lazy {
        McpCloudClient(context = application)
    }

    private val cloudSyncServiceDelegate = lazy {
        CloudSyncService(context = application)
    }
    val cloudSyncService: CloudSyncService by cloudSyncServiceDelegate

    private val failoverManagerDelegate = lazy {
        FailoverManager(cloudSyncService = cloudSyncService)
    }
    val failoverManager: FailoverManager by failoverManagerDelegate

    val calendarContextIngestor: CalendarContextIngestor by lazy { CalendarContextIngestor(application, totalRecallMemoryManager) }

    val totalRecallMemoryManager: TotalRecallMemoryManager by lazy {
        TotalRecallMemoryManager(
            memoryDao = database.memoryDao(),
            auditLogDao = database.auditLogDao(),
            selfPackageName = application.packageName,
            knowledgeGraphDao = database.knowledgeGraphDao()
        ).also { manager ->
            manager.attachFirestoreSyncManager(firestoreSyncManager)
        }
    }

    val mediaPipelineManager: MediaPipelineManager by lazy {
        MediaPipelineManager(
            context = application,
            auditLogDao = database.auditLogDao(),
            memoryManager = totalRecallMemoryManager
        )
    }

    val sensoryCortexManager: SensoryCortexManager by lazy {
        SensoryCortexManager(
            auditLogDao = database.auditLogDao(),
            memoryManager = totalRecallMemoryManager
        )
    }

    val screenCaptureController: ScreenCaptureController by lazy {
        ScreenCaptureController(
            context = application,
            sensoryCortexManager = sensoryCortexManager
        )
    }

    val crossAppAutomationController: CrossAppAutomationController by lazy {
        CrossAppAutomationController(application, database.auditLogDao())
    }

    val systemIntentController: SystemIntentController by lazy {
        SystemIntentController(application, database.auditLogDao())
    }

    val mqttIoTBridge: MqttIoTBridge by lazy {
        MqttIoTBridge(database.auditLogDao())
    }

    val httpWebhookBridge: HttpWebhookBridge by lazy {
        HttpWebhookBridge(
            preferences = preferences,
            auditLogDao = database.auditLogDao()
        )
    }

    val termuxSshBridge: TermuxSshBridge by lazy {
        TermuxSshBridge(
            preferences = preferences,
            auditLogDao = database.auditLogDao()
        )
    }

    val protocolEngine: ProtocolEngine by lazy {
        ProtocolEngine(
            context = application,
            protocolDao = database.protocolDao(),
            auditLogDao = database.auditLogDao(),
            telemetryCollector = telemetryCollector,
            localModelDao = database.localModelDao(),
            preferences = preferences,
            memoryManager = totalRecallMemoryManager,
            mediaPipelineManager = mediaPipelineManager,
            httpWebhookBridge = httpWebhookBridge,
            termuxSshBridge = termuxSshBridge,
            onSpeakSummary = { text -> voiceCortexCoordinator.speakAnnouncement(text) },
            automationController = crossAppAutomationController,
            systemIntentController = systemIntentController,
            mqttIoTBridge = mqttIoTBridge
        )
    }

    val dynamicScriptSandbox: DynamicScriptSandbox by lazy {
        DynamicScriptSandbox(
            telemetryCollector = telemetryCollector,
            auditLogDao = database.auditLogDao(),
            memoryManager = totalRecallMemoryManager,
            protocolEngine = protocolEngine,
            httpWebhookBridge = httpWebhookBridge,
            termuxSshBridge = termuxSshBridge,
            toolExecutor = { toolName, args, offline ->
                if (offline) toolRegistry.executeOfflineTool(toolName, args)
                else toolRegistry.executeCloudTool(toolName, args)
            }
        )
    }

    val autonomousWorkScheduler: AutonomousWorkScheduler by lazy {
        AutonomousWorkScheduler(application)
    }

    val autonomousTaskPlanner: AutonomousTaskPlanner by lazy {
        AutonomousTaskPlanner(
            auditLogDao = database.auditLogDao(),
            dynamicScriptSandbox = dynamicScriptSandbox,
            memoryManager = totalRecallMemoryManager,
            protocolEngine = protocolEngine,
            httpWebhookBridge = httpWebhookBridge,
            termuxSshBridge = termuxSshBridge,
            onSpeakSummary = { text -> voiceCortexCoordinator.speakAnnouncement(text) },
            toolExecutor = { toolName, args, offline ->
                if (offline) toolRegistry.executeOfflineTool(toolName, args)
                else toolRegistry.executeCloudTool(toolName, args)
            }
        )
    }

    val networkDiscoveryEngine: com.example.core.omni.NetworkDiscoveryEngine by lazy {
        com.example.core.omni.NetworkDiscoveryEngine(
            context = application,
            auditLogDao = database.auditLogDao()
        )
    }

    val globalWeatherClient: com.example.core.omni.GlobalWeatherClient by lazy {
        com.example.core.omni.GlobalWeatherClient(
            auditLogDao = database.auditLogDao(),
            sensoryCortexManager = sensoryCortexManager
        )
    }

    val omniStreamHarvester: com.example.core.omni.OmniStreamHarvester by lazy {
        com.example.core.omni.OmniStreamHarvester(
            preferences = preferences,
            auditLogDao = database.auditLogDao(),
            sensoryCortexManager = sensoryCortexManager
        )
    }

    val systemShellBridge: com.example.core.omni.SystemShellBridge by lazy {
        com.example.core.omni.SystemShellBridge(
            preferences = preferences,
            auditLogDao = database.auditLogDao(),
            termuxSshBridge = termuxSshBridge
        )
    }

    val rootEscalationEngine: com.example.core.omni.RootEscalationEngine by lazy {
        com.example.core.omni.RootEscalationEngine(
            context = application,
            preferences = preferences,
            auditLogDao = database.auditLogDao(),
            systemShellBridge = systemShellBridge,
            automationController = crossAppAutomationController,
            systemIntentController = systemIntentController,
            httpWebhookBridge = httpWebhookBridge,
            termuxSshBridge = termuxSshBridge,
            networkDiscoveryEngine = networkDiscoveryEngine,
            omniStreamHarvester = omniStreamHarvester
        )
    }

    val adaptiveExecutionLoop: com.example.core.omni.AdaptiveExecutionLoop by lazy {
        com.example.core.omni.AdaptiveExecutionLoop(
            escalationEngine = rootEscalationEngine,
            auditLogDao = database.auditLogDao(),
            memoryManager = totalRecallMemoryManager
        )
    }

    val gitHubEvolutionClient: com.example.core.evolution.GitHubEvolutionClient by lazy {
        com.example.core.evolution.GitHubEvolutionClient(
            preferences = preferences,
            auditLogDao = database.auditLogDao()
        )
    }

    val ciBuildMonitor: com.example.core.evolution.CiBuildMonitor by lazy {
        com.example.core.evolution.CiBuildMonitor(
            preferences = preferences,
            auditLogDao = database.auditLogDao(),
            memoryManager = totalRecallMemoryManager
        )
    }

    val selfOtaInstaller: com.example.core.evolution.SelfOtaInstaller by lazy {
        com.example.core.evolution.SelfOtaInstaller(
            context = application,
            preferences = preferences,
            auditLogDao = database.auditLogDao(),
            rootEscalationEngine = rootEscalationEngine,
            memoryManager = totalRecallMemoryManager,
            ciBuildMonitor = ciBuildMonitor
        )
    }

    val universalPluginManager: UniversalPluginManager by lazy {
        UniversalPluginManager(
            pluginDao = database.pluginDao(),
            auditLogDao = database.auditLogDao(),
            mcpClient = McpPluginClient(),
            openApiImporter = OpenApiPluginImporter(),
            termuxHarvester = TermuxPluginHarvester(systemShellBridge = systemShellBridge)
        )
    }

    val toolRegistry: SovereignToolRegistry by lazy {
        SovereignToolRegistry(
            telemetryCollector = telemetryCollector,
            auditLogDao = database.auditLogDao(),
            localModelDao = database.localModelDao(),
            preferences = preferences,
            memoryManager = totalRecallMemoryManager,
            mediaPipelineManager = mediaPipelineManager,
            context = application,
            protocolEngine = protocolEngine,
            protocolDao = database.protocolDao(),
            httpWebhookBridge = httpWebhookBridge,
            termuxSshBridge = termuxSshBridge,
            automationController = crossAppAutomationController,
            systemIntentController = systemIntentController,
            mqttIoTBridge = mqttIoTBridge,
            dynamicScriptSandbox = dynamicScriptSandbox,
            autonomousTaskPlanner = autonomousTaskPlanner,
            autonomousWorkScheduler = autonomousWorkScheduler,
            globalWeatherClient = globalWeatherClient,
            omniStreamHarvester = omniStreamHarvester,
            networkDiscoveryEngine = networkDiscoveryEngine,
            systemShellBridge = systemShellBridge,
            rootEscalationEngine = rootEscalationEngine,
            adaptiveExecutionLoop = adaptiveExecutionLoop,
            gitHubEvolutionClient = gitHubEvolutionClient,
            ciBuildMonitor = ciBuildMonitor,
            selfOtaInstaller = selfOtaInstaller,
            universalPluginManager = universalPluginManager
        )
    }

    val universalCloudRestClient: UniversalCloudRestClient by lazy {
        UniversalCloudRestClient(toolRegistry = toolRegistry)
    }

    val dualBrainOrchestrator: DualBrainOrchestrator by lazy {
        DualBrainOrchestrator(
            preferences = preferences,
            telemetryCollector = telemetryCollector,
            geminiRestClient = geminiRestClient,
            localInferenceEngine = localInferenceEngine,
            auditLogDao = database.auditLogDao(),
            dynamicScriptSandbox = dynamicScriptSandbox
        ).also { orchestrator ->
            toolRegistry.attachDualBrainOrchestrator(orchestrator)
        }
    }

    val subAgentProfileStore: SubAgentProfileStore by lazy {
        SubAgentProfileStore(context = application)
    }

    private val subAgentOrchestratorDelegate = lazy {
        SubAgentOrchestrator(
            profileStore = subAgentProfileStore,
            toolRegistry = toolRegistry,
            preferences = preferences,
            localInferenceEngine = localInferenceEngine,
            auditLogDao = database.auditLogDao(),
            universalCloudRestClient = universalCloudRestClient
        ).also { orchestrator ->
            toolRegistry.attachSubAgentOrchestrator(orchestrator)
        }
    }
    val subAgentOrchestrator: SubAgentOrchestrator by subAgentOrchestratorDelegate

    val geminiRestClient: GeminiRestClient by lazy {
        GeminiRestClient(
            toolRegistry = toolRegistry,
            auditLogDao = database.auditLogDao()
        )
    }

    val localInferenceEngine: LocalInferenceEngine by lazy {
        LocalInferenceEngine(
            resourceGuard = resourceGuard,
            toolRegistry = toolRegistry
        )
    }

    val ammsModelManager: AmmsModelManager by lazy {
        AmmsModelManager(
            context = application,
            localModelDao = database.localModelDao(),
            auditLogDao = database.auditLogDao(),
            resourceGuard = resourceGuard,
            localInferenceEngine = localInferenceEngine
        )
    }

    val intelligenceRouter: IntelligenceRouter by lazy {
        IntelligenceRouter(
            preferences = preferences,
            telemetryCollector = telemetryCollector,
            geminiRestClient = geminiRestClient,
            localInferenceEngine = localInferenceEngine,
            auditLogDao = database.auditLogDao(),
            totalRecallMemoryManager = totalRecallMemoryManager,
            sensoryCortexManager = sensoryCortexManager,
            toolRegistry = toolRegistry,
            universalCloudRestClient = universalCloudRestClient
        )
    }

    val studioWebGenerator: StudioWebGenerator by lazy {
        StudioWebGenerator(
            storageRootDir = java.io.File(application.filesDir, StudioWebGenerator.STUDIO_DIR_NAME),
            preferences = preferences,
            geminiRestClient = geminiRestClient,
            termuxSshBridge = termuxSshBridge,
            auditLogDao = database.auditLogDao(),
            universalCloudRestClient = universalCloudRestClient
        )
    }

    val repository: AthensRepository by lazy {
        AthensRepository(
            database = database,
            preferences = preferences,
            telemetryCollector = telemetryCollector,
            router = intelligenceRouter,
            ammsModelManager = ammsModelManager,
            localInferenceEngine = localInferenceEngine,
            geminiRestClient = geminiRestClient,
            totalRecallMemoryManager = totalRecallMemoryManager,
            sensoryCortexManager = sensoryCortexManager,
            protocolEngine = protocolEngine,
            httpWebhookBridge = httpWebhookBridge,
            termuxSshBridge = termuxSshBridge,
            dynamicScriptSandbox = dynamicScriptSandbox,
            autonomousTaskPlanner = autonomousTaskPlanner,
            autonomousWorkScheduler = autonomousWorkScheduler,
            globalWeatherClient = globalWeatherClient,
            omniStreamHarvester = omniStreamHarvester,
            networkDiscoveryEngine = networkDiscoveryEngine,
            systemShellBridge = systemShellBridge,
            rootEscalationEngine = rootEscalationEngine,
            adaptiveExecutionLoop = adaptiveExecutionLoop,
            gitHubEvolutionClient = gitHubEvolutionClient,
            ciBuildMonitor = ciBuildMonitor,
            selfOtaInstaller = selfOtaInstaller,
            universalPluginManager = universalPluginManager,
            dualBrainOrchestrator = dualBrainOrchestrator,
            studioWebGenerator = studioWebGenerator,
            subAgentOrchestrator = subAgentOrchestrator,
            universalCloudRestClient = universalCloudRestClient
        )
    }

    private val voiceCortexCoordinatorDelegate = lazy {
        VoiceCortexCoordinator(
            context = application,
            preferences = preferences,
            repository = repository,
            auditLogDao = database.auditLogDao()
        )
    }
    val voiceCortexCoordinator: VoiceCortexCoordinator by voiceCortexCoordinatorDelegate

    internal fun closeForTests() {
        if (failoverManagerDelegate.isInitialized()) {
            runCatching { failoverManager.stopMonitoring() }
        }
        if (cloudSyncServiceDelegate.isInitialized()) {
            runCatching { cloudSyncService.disconnect() }
        }
        if (subAgentOrchestratorDelegate.isInitialized()) {
            runCatching { subAgentOrchestrator.cancelCurrentMission() }
        }
        if (voiceCortexCoordinatorDelegate.isInitialized()) {
            runCatching { voiceCortexCoordinator.shutdownForTests() }
        }
        if (databaseDelegate.isInitialized()) {
            runCatching { database.close() }
        }
    }
}

class AthensApplication : Application() {
    lateinit var container: AthensServiceContainer
        private set

    private val appExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "Background appScope error caught", throwable)
    }

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + appExceptionHandler)

    override fun onCreate() {
        super.onCreate()
        container = AthensServiceContainer(this)
        val proactiveWork = PeriodicWorkRequestBuilder<ProactiveEngineWorker>(15, TimeUnit.MINUTES).build()
        runCatching {
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                PROACTIVE_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, proactiveWork
            )
        }
        appScope.launch {
            runCatching {
                container.repository.initializeDefaults()
            }.onFailure { err ->
                Log.w(TAG, "Repository default initialization failed", err)
            }
        }
    }

    internal suspend fun shutdownForTests() {
        runCatching {
            WorkManager.getInstance(this).cancelUniqueWork(PROACTIVE_WORK_NAME)
        }
        try {
            runCatching {
                appScope.coroutineContext[Job]?.cancelAndJoin()
            }
        } finally {
            if (::container.isInitialized) {
                runCatching { container.closeForTests() }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_CRITICAL_LEVEL &&
            ::container.isInitialized &&
            container.localInferenceEngine.state.value.isLoaded
        ) {
            appScope.launch {
                runCatching {
                    container.ammsModelManager.unloadOnLowMemory("Android onTrimMemory level=$level")
                }
            }
        }
    }

    companion object {
        private const val TAG = "AthensApplication"
        private const val PROACTIVE_WORK_NAME = "athens-proactive-engine"
        private const val TRIM_MEMORY_RUNNING_CRITICAL_LEVEL = 15
    }
}
