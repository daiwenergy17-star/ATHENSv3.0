package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.core.omni.ShizukuUid2000Bridge
import com.example.core.permissions.PermissionHelper
import com.example.core.permissions.PermissionSnapshot
import com.example.core.studio.StudioCaptureBus
import com.example.core.vision.CameraXCaptureActivity
import com.example.service.AthensAccessibilityService
import com.example.service.AthensAmbientService
import com.example.ui.AthensScreenDestination
import com.example.ui.AthensUiEvent
import com.example.ui.AthensViewModel
import com.example.ui.components.AthensChampagneGold
import com.example.ui.screens.AthensStudioScreen
import com.example.ui.screens.AuditLogScreen
import com.example.ui.screens.ModelsScreen
import com.example.ui.screens.PureSettingsScreen
import com.example.ui.screens.UnifiedAthensChatScreen
import com.example.ui.theme.AthensTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        Log.i("ShizukuUid2000Bridge", "Shizuku binder received")
        lifecycleScope.launch(Dispatchers.IO) {
            if (!ShizukuUid2000Bridge.refreshReady()) {
                ShizukuUid2000Bridge.requestPermissionSuspending()
            }
        }
    }

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == 2000) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                Log.i("ShizukuUid2000Bridge", "Shizuku permission result: granted=$granted")
            }
        }

    private val _openStudioPending = MutableStateFlow(false)
    private val openStudioPending: StateFlow<Boolean> = _openStudioPending.asStateFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val shouldOpenStudio = shouldConsumeStudioLaunchIntent(intent, savedInstanceState)
        intent?.removeExtra(EXTRA_OPEN_STUDIO)
        if (shouldOpenStudio) {
            _openStudioPending.value = true
        } else {
            _openStudioPending.value = false
            StudioCaptureBus.clear()
        }
        ShizukuUid2000Bridge.init(applicationContext)
        runCatching {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
        }
        val app = application as AthensApplication
        if (!isRunningUnderTest()) {
            app.container.cloudSyncService.connect()
            app.container.failoverManager.startMonitoring()
        }
        setContent {
            AthensTheme {
                val viewModel: AthensViewModel = viewModel(
                    factory = AthensViewModel.provideFactory(
                        repository = app.container.repository,
                        voiceCortexCoordinator = app.container.voiceCortexCoordinator
                    )
                )
                AthensCommandShell(
                    viewModel = viewModel,
                    openStudioPending = openStudioPending,
                    onConsumeOpenStudio = { _openStudioPending.value = false },
                    onClearStudioLaunchIntent = {
                        _openStudioPending.value = false
                        intent?.removeExtra(EXTRA_OPEN_STUDIO)
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val shouldOpenStudio = shouldConsumeStudioLaunchIntent(intent, savedInstanceState = null)
        intent.removeExtra(EXTRA_OPEN_STUDIO)
        if (shouldOpenStudio) {
            _openStudioPending.value = true
        }
    }

    override fun onDestroy() {
        if (!isRunningUnderTest()) {
            val app = application as? AthensApplication
            runCatching { app?.container?.failoverManager?.stopMonitoring() }
            runCatching { app?.container?.cloudSyncService?.disconnect() }
        }
        runCatching {
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_OPEN_STUDIO = "extra_open_studio"

        internal fun isRunningUnderTest(): Boolean {
            if (Build.FINGERPRINT.orEmpty().equals("robolectric", ignoreCase = true)) {
                return true
            }
            return runCatching {
                Class.forName("org.robolectric.Robolectric")
                true
            }.getOrDefault(false)
        }

        internal fun shouldConsumeStudioLaunchIntent(
            intent: Intent?,
            savedInstanceState: Bundle?
        ): Boolean {
            if (intent == null) return false
            if (!intent.getBooleanExtra(EXTRA_OPEN_STUDIO, false)) return false
            if (savedInstanceState != null) return false
            val launchedFromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
            if (launchedFromHistory) return false
            if (intent.action == Intent.ACTION_MAIN) return false
            return true
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AthensCommandShell(
    viewModel: AthensViewModel,
    openStudioPending: StateFlow<Boolean> = remember { MutableStateFlow(false) },
    onConsumeOpenStudio: () -> Unit = {},
    onClearStudioLaunchIntent: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val currentDestination by viewModel.currentDestination.collectAsStateWithLifecycle()
    val selectedModelsSection by viewModel.selectedModelsSection.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val isShizukuConnected by viewModel.isShizukuConnected.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val localEngineState by viewModel.localEngineState.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val ammsFeedback by viewModel.ammsFeedback.collectAsStateWithLifecycle()
    val auditLogs by viewModel.auditLogs.collectAsStateWithLifecycle()
    val auditFilter by viewModel.auditFilter.collectAsStateWithLifecycle()
    val connectionTestState by viewModel.connectionTestState.collectAsStateWithLifecycle()
    val memoryCount by viewModel.memoryCount.collectAsStateWithLifecycle()
    val cloudHubState by viewModel.universalCloudHubState.collectAsStateWithLifecycle()
    val recentMemories by viewModel.recentMemories.collectAsStateWithLifecycle()
    val protocols by viewModel.protocols.collectAsStateWithLifecycle()
    val activeProtocolId by viewModel.activeProtocolId.collectAsStateWithLifecycle()
    val autonomousState by viewModel.autonomousState.collectAsStateWithLifecycle()
    val omniState by viewModel.omniState.collectAsStateWithLifecycle()
    val evolutionState by viewModel.evolutionState.collectAsStateWithLifecycle()
    val pluginState by viewModel.pluginState.collectAsStateWithLifecycle()
    val accessibilityState by AthensAccessibilityService.state.collectAsStateWithLifecycle()

    var permissionSnapshot by remember {
        mutableStateOf(
            PermissionSnapshot(
                hasRecordAudio = false,
                hasOverlay = false,
                hasNotifications = false,
                hasNotificationListener = false,
                hasCamera = false
            )
        )
    }
    var pendingMicStartVoice by remember { mutableStateOf(false) }
    var pendingLiveSessionStart by remember { mutableStateOf(false) }
    var pendingOverlayShowHud by remember { mutableStateOf(false) }

    fun refreshPermissionSnapshot(
        onUpdated: ((PermissionSnapshot) -> Unit)? = null
    ) {
        lifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val snapshot = runCatching {
                PermissionHelper.capture(context)
            }.getOrElse {
                PermissionSnapshot(false, false, false, false, false)
            }
            withContext(Dispatchers.Main.immediate) {
                permissionSnapshot = snapshot
                onUpdated?.invoke(snapshot)
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshPermissionSnapshot()
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshPermissionSnapshot()
                viewModel.refreshShizukuStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshPermissionSnapshot { snapshot ->
            if (granted && snapshot.hasRecordAudio && pendingMicStartVoice) viewModel.toggleVoiceInput()
            if (granted && snapshot.hasRecordAudio && pendingLiveSessionStart) viewModel.startLiveSession(context)
            pendingMicStartVoice = false
            pendingLiveSessionStart = false
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        refreshPermissionSnapshot { _ -> }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        refreshPermissionSnapshot { _ -> }
    }

    val contextPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissionSnapshot { _ -> }
    }

    val overlaySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        refreshPermissionSnapshot { snapshot ->
            if (pendingOverlayShowHud && snapshot.hasOverlay) {
                AthensAmbientService.startAmbient(context, showHud = true)
            }
            pendingOverlayShowHud = false
        }
    }

    fun requestNotificationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !permissionSnapshot.hasNotifications
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun toggleAmbientServiceAction() {
        if (voiceState.isServiceRunning) {
            AthensAmbientService.sendAction(context, AthensAmbientService.ACTION_STOP_SERVICE)
        } else {
            requestNotificationIfNeeded()
            AthensAmbientService.startAmbient(context, showHud = false)
        }
    }

    fun toggleFloatingHudAction() {
        val enabled = !settings.floatingHudEnabled
        viewModel.setFloatingHudEnabled(enabled)
        if (enabled) {
            if (!permissionSnapshot.hasOverlay) {
                pendingOverlayShowHud = true
                overlaySettingsLauncher.launch(PermissionHelper.createOverlaySettingsIntent(context))
            } else {
                requestNotificationIfNeeded()
                AthensAmbientService.startAmbient(context, showHud = true)
            }
        } else if (voiceState.isHudVisible) {
            AthensAmbientService.sendAction(context, AthensAmbientService.ACTION_HIDE_HUD)
        }
    }

    fun setFloatingHudAction(enabled: Boolean) {
        viewModel.setFloatingHudEnabled(enabled)
        if (enabled) {
            if (!PermissionHelper.hasOverlayPermission(context)) {
                pendingOverlayShowHud = true
                overlaySettingsLauncher.launch(PermissionHelper.createOverlaySettingsIntent(context))
            } else {
                requestNotificationIfNeeded()
                AthensAmbientService.startAmbient(context, showHud = true)
            }
        } else if (voiceState.isHudVisible) {
            AthensAmbientService.sendAction(context, AthensAmbientService.ACTION_HIDE_HUD)
        }
    }

    fun startLiveSessionWithPermission() {
        if (permissionSnapshot.hasRecordAudio) {
            viewModel.startLiveSession(context)
        } else {
            pendingLiveSessionStart = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun triggerDictationWithPermission() {
        if (permissionSnapshot.hasRecordAudio) {
            viewModel.toggleVoiceInput()
        } else {
            pendingMicStartVoice = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(openStudioPending) {
        openStudioPending.collect { pending ->
            if (pending) {
                onConsumeOpenStudio()
                viewModel.openStudio()
            }
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.uiEvents.collect { event ->
            when (event) {
                AthensUiEvent.LaunchCameraCapture -> {
                    context.startActivity(
                        CameraXCaptureActivity.createIntent(context, autoAnalyze = true)
                    )
                }
                AthensUiEvent.LaunchScreenCapture -> {
                    requestNotificationIfNeeded()
                    AthensAmbientService.captureScreenOrRequestConsent(
                        context = context,
                        autoAnalyze = true
                    )
                }
                AthensUiEvent.LaunchStudioCameraCapture -> {
                    context.startActivity(
                        CameraXCaptureActivity.createIntent(
                            context = context,
                            autoAnalyze = false,
                            targetStudio = true
                        )
                    )
                }
                AthensUiEvent.LaunchStudioScreenCapture -> {
                    requestNotificationIfNeeded()
                    AthensAmbientService.captureScreenForStudio(context = context)
                }
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = Color(0xFF000000)
    ) {
        if (currentDestination == AthensScreenDestination.ATHENS_STUDIO) {
            // Render Studio outside Crossfade so its native WebView is immediately torn down
            // when navigating back to chat without ghost overlays or touch interception.
            AthensStudioScreen(
                viewModel = viewModel,
                onToggleDictation = ::triggerDictationWithPermission,
                onBack = {
                    onClearStudioLaunchIntent()
                    viewModel.exitStudio()
                }
            )
        } else {
            Crossfade(
                targetState = currentDestination,
                animationSpec = tween(durationMillis = 180),
                label = "athens_screen_crossfade"
            ) { destination ->
                when (destination) {
                    AthensScreenDestination.UNIFIED_CHAT,
                    AthensScreenDestination.ATHENS_STUDIO -> {
                        UnifiedAthensChatScreen(
                            viewModel = viewModel,
                            onStartLiveVoice = ::startLiveSessionWithPermission,
                            onStopLiveVoice = { viewModel.stopLiveSession(context) },
                            onToggleDictation = ::triggerDictationWithPermission,
                            onToggleFloatingHud = ::toggleFloatingHudAction
                        )
                    }

                AthensScreenDestination.PURE_SETTINGS -> {
                    PureSettingsScreen(
                        settings = settings,
                        voiceState = voiceState,
                        isShizukuConnected = isShizukuConnected,
                        memoryCount = memoryCount,
                        evolutionState = evolutionState,
                        onBack = viewModel::navigateBackToChat,
                        onToggleSovereignOverride = viewModel::setSovereignOverrideEnabled,
                        onRequestShizukuPermission = viewModel::requestShizukuPermission,
                        onToggleHandsFreeBargeIn = viewModel::setHandsFreeBargeIn,
                        onToggleAmbientLoop = ::toggleAmbientServiceAction,
                        onToggleProactiveWorker = viewModel::setProactiveAlertsEnabled,
                        onOpenAdvancedModels = { section -> viewModel.openAdvancedModels(section) },
                        onToggleFloatingHud = ::setFloatingHudAction,
                        onSelectRoutingPolicy = viewModel::setRoutingPolicy,
                        onOpenAuditLogs = viewModel::openAuditLogs,
                        onOpenTerminalConsole = {
                            viewModel.openTerminalConsole()
                            viewModel.navigateBackToChat()
                        },
                        activeLocalModelName = models.firstOrNull { it.isActive }?.name ?: "Not loaded",
                        permissionsSummary = if (
                            permissionSnapshot.hasRecordAudio &&
                            permissionSnapshot.hasOverlay &&
                            permissionSnapshot.hasNotifications &&
                            permissionSnapshot.hasNotificationListener &&
                            permissionSnapshot.hasCamera
                        ) "All Granted" else "Review Needed",
                        onOpenPermissions = {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:${context.packageName}")
                                )
                            )
                        },
                        cloudHubState = cloudHubState,
                        onSelectCloudRoutingPriority = viewModel::setCloudRoutingPriority,
                        onSelectActiveProvider = viewModel::setActiveCloudProvider,
                        onSelectSecondaryFailoverProvider = viewModel::setSecondaryFailoverProvider,
                        onSaveProviderApiKey = viewModel::saveCloudProviderApiKey,
                        onClearProviderApiKey = viewModel::clearCloudProviderApiKey,
                        onSaveCustomCloudBaseUrl = viewModel::setCustomCloudBaseUrl,
                        onSelectPrimaryModel = viewModel::setPrimaryCloudModel,
                        onSelectFastFallbackModel = viewModel::setFastFallbackCloudModel,
                        onSyncProviderModels = viewModel::syncProviderModels
                    )
                }

                AthensScreenDestination.AUDIT_LOGS -> {
                    BackHandler { viewModel.navigateBackToChat() }
                    Column(modifier = Modifier.fillMaxSize()) {
                        TopAppBar(
                            title = {
                                Text(
                                    text = "บันทึกวินิจฉัย • Audit Logs",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color.White
                                )
                            },
                            navigationIcon = {
                                IconButton(
                                    onClick = viewModel::navigateBackToChat,
                                    modifier = Modifier.testTag("audit_back_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = stringResource(R.string.cd_navigate_back),
                                        tint = AthensChampagneGold
                                    )
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color(0xFF000000),
                                titleContentColor = Color.White
                            )
                        )
                        AuditLogScreen(
                            logs = auditLogs,
                            activeFilter = auditFilter,
                            onSelectFilter = viewModel::setAuditFilter,
                            onClearLogs = viewModel::clearAuditLogs,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                AthensScreenDestination.ADVANCED_MODELS -> {
                    BackHandler { viewModel.openSettings() }
                    Column(modifier = Modifier.fillMaxSize()) {
                        TopAppBar(
                            title = {
                                Text(
                                    text = "AMMS & Advanced Engine",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color.White
                                )
                            },
                            navigationIcon = {
                                IconButton(
                                    onClick = viewModel::openSettings,
                                    modifier = Modifier.testTag("models_back_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                        contentDescription = stringResource(R.string.cd_navigate_back),
                                        tint = AthensChampagneGold
                                    )
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color(0xFF000000),
                                titleContentColor = Color.White
                            )
                        )
                        ModelsScreen(
                            settings = settings,
                            models = models,
                            localEngineState = localEngineState,
                            downloadProgress = downloadProgress,
                            ammsFeedback = ammsFeedback,
                            connectionTestState = connectionTestState,
                            voiceState = voiceState,
                            permissionSnapshot = permissionSnapshot,
                            telemetryOnline = telemetry.isOnline,
                            onSelectRoutingPolicy = viewModel::setRoutingPolicy,
                            onSelectWitLevel = viewModel::setWitLevel,
                            onRequestMicPermission = {
                                pendingMicStartVoice = false
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            onRequestOverlayPermission = {
                                pendingOverlayShowHud = false
                                overlaySettingsLauncher.launch(PermissionHelper.createOverlaySettingsIntent(context))
                            },
                            onRequestNotificationPermission = { requestNotificationIfNeeded() },
                            onToggleAmbientService = ::toggleAmbientServiceAction,
                            onToggleFloatingHud = ::toggleFloatingHudAction,
                            onToggleVoiceAutoSpeak = viewModel::setVoiceAutoSpeak,
                            onToggleHandsFreeBargeIn = viewModel::setHandsFreeBargeIn,
                            onToggleProactiveAlerts = viewModel::setProactiveAlertsEnabled,
                            onRequestContextPermissions = {
                                contextPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.READ_CALENDAR,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                            },
                            onSelectVoiceLanguage = viewModel::setVoiceLanguageTag,
                            onSelectGeminiModel = viewModel::setGeminiModelId,
                            onSelectLiveModel = viewModel::setLiveModelId,
                            onSaveApiKey = viewModel::saveCustomGeminiApiKey,
                            onTestGeminiConnection = viewModel::testGeminiConnection,
                            onSelectBackend = viewModel::setPreferredBackend,
                            onImportModel = viewModel::importLocalModel,
                            onDownloadModel = viewModel::downloadModel,
                            onCancelDownload = viewModel::cancelDownload,
                            onLoadModel = viewModel::loadModel,
                            onUnloadModel = viewModel::unloadModel,
                            onDeleteModel = viewModel::deleteLocalModel,
                            onDismissFeedback = viewModel::clearAmmsFeedback,
                            memoryCount = memoryCount,
                            recentMemories = recentMemories,
                            onOpenNotificationListenerSettings = {
                                context.startActivity(
                                    PermissionHelper.createNotificationListenerSettingsIntent(context)
                                )
                            },
                            onClearMemories = viewModel::clearMemories,
                            onRequestCameraPermission = {
                                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            },
                            importProgress = importProgress,
                            protocols = protocols,
                            activeProtocolId = activeProtocolId,
                            onRunProtocol = viewModel::runProtocol,
                            onDeleteProtocol = viewModel::deleteProtocol,
                            onCreateProtocol = viewModel::createCustomProtocol,
                            onSaveWebhookConfig = viewModel::saveWebhookBridgeConfig,
                            onTestWebhook = viewModel::testWebhookBridge,
                            onSaveSshConfig = viewModel::saveSshBridgeConfig,
                            onTestSsh = viewModel::testSshBridge,
                            accessibilityConnected = accessibilityState.connected,
                            activeAccessibilityPackage = accessibilityState.activePackageName,
                            onOpenAccessibilitySettings = {
                                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            autonomousState = autonomousState,
                            onRunAutonomousGoal = viewModel::runAutonomousGoal,
                            onEnqueueAutonomousGoal = viewModel::enqueueAutonomousGoal,
                            onCancelAutonomousWork = viewModel::cancelAutonomousWork,
                            onRunSandboxScript = viewModel::runSandboxScript,
                            omniState = omniState,
                            onFetchGlobalWeather = viewModel::fetchGlobalWeather,
                            onAddRemoteCamera = viewModel::addRemoteCamera,
                            onRemoveRemoteCamera = viewModel::removeRemoteCamera,
                            onCaptureRemoteCamera = viewModel::captureRemoteCamera,
                            onScanLocalNetwork = viewModel::scanLocalNetwork,
                            onExecuteSystemShell = viewModel::executeSystemShell,
                            onProbeAccessTiers = viewModel::probeAccessTiers,
                            onExecuteWithEscalation = viewModel::executeWithEscalation,
                            evolutionState = evolutionState,
                            onSaveGitHubConfig = viewModel::saveGitHubEvolutionConfig,
                            onTestGitHubConnection = viewModel::testGitHubConnection,
                            onCheckCiBuildStatus = viewModel::checkCiBuildStatus,
                            onTriggerSelfOtaUpdate = viewModel::triggerSelfOtaUpdate,
                            pluginState = pluginState,
                            onInstallPlugin = viewModel::installUniversalPlugin,
                            onTogglePlugin = viewModel::toggleUniversalPlugin,
                            onRemovePlugin = viewModel::removeUniversalPlugin,
                            initialSection = selectedModelsSection,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
        }
    }
}
