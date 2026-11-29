package com.example

import android.app.Application
import com.example.core.ai.AmmsModelManager
import com.example.core.ai.GeminiRestClient
import com.example.core.ai.IntelligenceRouter
import com.example.core.ai.LocalInferenceEngine
import com.example.core.media.MediaPipelineManager
import com.example.core.media.YouTubeApiKeyStore
import com.example.core.media.YouTubeDataSource
import com.example.core.media.YouTubeMusicLauncher
import com.example.core.telemetry.DeviceTelemetryCollector
import com.example.core.telemetry.ResourceGuard
import com.example.core.tools.SovereignToolRegistry
import com.example.core.voice.VoiceCortexCoordinator
import com.example.data.local.AthensDatabase
import com.example.data.local.SovereignPreferences
import com.example.data.repository.AthensRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AthensServiceContainer(application: Application) {
    val database: AthensDatabase by lazy { AthensDatabase.build(application) }
    val preferences: SovereignPreferences by lazy { SovereignPreferences(application) }
    val telemetryCollector: DeviceTelemetryCollector by lazy { DeviceTelemetryCollector(application) }
    val resourceGuard: ResourceGuard by lazy { ResourceGuard(telemetryCollector) }

    // YouTube media credentials are encrypted with a dedicated Android Keystore key.
    // This is independent of the APK signing keystore.
    val mediaApiKeyStore: YouTubeApiKeyStore by lazy { YouTubeApiKeyStore(application) }

    val mediaPipelineManager: MediaPipelineManager by lazy {
        MediaPipelineManager(
            context = application,
            dataSource = YouTubeDataSource(mediaApiKeyStore),
            launcher = YouTubeMusicLauncher(application),
            auditLogDao = database.auditLogDao()
        )
    }

    val toolRegistry: SovereignToolRegistry by lazy {
        SovereignToolRegistry(
            telemetryCollector = telemetryCollector,
            auditLogDao = database.auditLogDao(),
            localModelDao = database.localModelDao(),
            preferences = preferences,
            mediaPipelineManager = mediaPipelineManager
        )
    }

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
            auditLogDao = database.auditLogDao()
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
            geminiRestClient = geminiRestClient
        )
    }

    val voiceCortexCoordinator: VoiceCortexCoordinator by lazy {
        VoiceCortexCoordinator(
            context = application,
            preferences = preferences,
            repository = repository,
            auditLogDao = database.auditLogDao()
        )
    }
}

class AthensApplication : Application() {
    lateinit var container: AthensServiceContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AthensServiceContainer(this)
        appScope.launch {
            container.repository.initializeDefaults()
        }
    }
}
