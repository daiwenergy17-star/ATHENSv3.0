package com.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.core.permissions.PermissionHelper
import com.example.core.vision.CameraXCaptureActivity
import com.example.service.AthensAmbientService
import com.example.service.AthensAccessibilityService
import com.example.ui.AthensViewModel
import com.example.ui.navigation.AuditRoute
import com.example.ui.navigation.ChatRoute
import com.example.ui.navigation.DashboardRoute
import com.example.ui.navigation.ModelsRoute
import com.example.ui.screens.AuditLogScreen
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.ModelsScreen
import com.example.ui.theme.AthensTheme
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary
import android.content.pm.PackageManager
import android.util.Log
import com.example.core.omni.ShizukuUid2000Bridge
import rikka.shizuku.Shizuku

class MainActivity : ComponentActivity() {
    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        Log.i("ShizukuUid2000Bridge", "Shizuku binder received")
        if (!ShizukuUid2000Bridge.isReady()) {
            ShizukuUid2000Bridge.requestPermission()
        }
    }

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == 2000) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                Log.i("ShizukuUid2000Bridge", "Shizuku permission result: granted=$granted")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ShizukuUid2000Bridge.init(applicationContext)
        runCatching {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
        }
        val app = application as AthensApplication
        setContent {
            AthensTheme {
                val viewModel: AthensViewModel = viewModel(
                    factory = AthensViewModel.provideFactory(
                        repository = app.container.repository,
                        voiceCortexCoordinator = app.container.voiceCortexCoordinator
                    )
                )
                AthensCommandShell(viewModel = viewModel)
            }
        }
    }

    override fun onDestroy() {
        runCatching {
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        }
        super.onDestroy()
    }
}

private data class NavItem(
    val route: Any,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AthensCommandShell(viewModel: AthensViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination

    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val chatMessages by viewModel.chatMessages.collectAsStateWithLifecycle()
    // ChatMessageEntity stores the measured RouterStreamEvent latency for each completed response.
    // Restrict the dashboard metric to Gemini REST responses and retain the latest successful value.
    val latestGeminiLatencyMs = chatMessages.lastOrNull {
        it.role == "model" && it.engineSource == "CLOUD_GEMINI" && it.latencyMs > 0L
    }?.latencyMs ?: 0L
    val chatStreamState by viewModel.chatStreamState.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val liveSessionState by viewModel.liveSessionState.collectAsStateWithLifecycle()
    val liveMicAmplitude by viewModel.liveMicAmplitude.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val localEngineState by viewModel.localEngineState.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    val importProgress by viewModel.importProgress.collectAsStateWithLifecycle()
    val ammsFeedback by viewModel.ammsFeedback.collectAsStateWithLifecycle()
    val auditLogs by viewModel.auditLogs.collectAsStateWithLifecycle()
    val auditFilter by viewModel.auditFilter.collectAsStateWithLifecycle()
    val connectionTestState by viewModel.connectionTestState.collectAsStateWithLifecycle()
    val memoryCount by viewModel.memoryCount.collectAsStateWithLifecycle()
    val recentMemories by viewModel.recentMemories.collectAsStateWithLifecycle()
    val sensorySnapshot by viewModel.sensorySnapshot.collectAsStateWithLifecycle()
    val protocols by viewModel.protocols.collectAsStateWithLifecycle()
    val pinnedProtocols by viewModel.pinnedProtocols.collectAsStateWithLifecycle()
    val activeProtocolId by viewModel.activeProtocolId.collectAsStateWithLifecycle()
    val protocolFeedback by viewModel.protocolFeedback.collectAsStateWithLifecycle()
    val autonomousState by viewModel.autonomousState.collectAsStateWithLifecycle()
    val omniState by viewModel.omniState.collectAsStateWithLifecycle()
    val evolutionState by viewModel.evolutionState.collectAsStateWithLifecycle()
    val pluginState by viewModel.pluginState.collectAsStateWithLifecycle()
    val accessibilityState by AthensAccessibilityService.state.collectAsStateWithLifecycle()

    var permissionSnapshot by remember { mutableStateOf(PermissionHelper.capture(context)) }
    var pendingMicStartVoice by remember { mutableStateOf(false) }
    var pendingLiveSessionStart by remember { mutableStateOf(false) }
    var pendingOverlayShowHud by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionSnapshot = PermissionHelper.capture(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionSnapshot = PermissionHelper.capture(context)
        if (granted && pendingMicStartVoice) {
            viewModel.toggleVoiceInput()
        }
        if (granted && pendingLiveSessionStart) {
            viewModel.toggleLiveSession(context)
        }
        pendingMicStartVoice = false
        pendingLiveSessionStart = false
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        permissionSnapshot = PermissionHelper.capture(context)
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        permissionSnapshot = PermissionHelper.capture(context)
    }

    val contextPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionSnapshot = PermissionHelper.capture(context)
    }

    val overlaySettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        permissionSnapshot = PermissionHelper.capture(context)
        if (pendingOverlayShowHud && PermissionHelper.hasOverlayPermission(context)) {
            AthensAmbientService.startAmbient(context, showHud = true)
        }
        pendingOverlayShowHud = false
    }

    fun requestNotificationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !PermissionHelper.hasNotificationPermission(context)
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
        if (voiceState.isHudVisible) {
            AthensAmbientService.sendAction(context, AthensAmbientService.ACTION_HIDE_HUD)
        } else if (!PermissionHelper.hasOverlayPermission(context)) {
            pendingOverlayShowHud = true
            overlaySettingsLauncher.launch(PermissionHelper.createOverlaySettingsIntent(context))
        } else {
            requestNotificationIfNeeded()
            AthensAmbientService.startAmbient(context, showHud = true)
        }
    }

    fun triggerVoiceMicWithPermission() {
        if (PermissionHelper.hasRecordAudioPermission(context)) {
            viewModel.toggleVoiceInput()
        } else {
            pendingMicStartVoice = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun triggerLiveSessionWithPermission() {
        if (PermissionHelper.hasRecordAudioPermission(context)) {
            viewModel.toggleLiveSession(context)
        } else {
            pendingLiveSessionStart = true
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    val navItems = listOf(
        NavItem(
            route = DashboardRoute,
            labelRes = R.string.nav_dashboard,
            selectedIcon = Icons.Filled.Dashboard,
            unselectedIcon = Icons.Outlined.Dashboard,
            testTag = "nav_dashboard"
        ),
        NavItem(
            route = ChatRoute,
            labelRes = R.string.nav_chat,
            selectedIcon = Icons.AutoMirrored.Filled.Chat,
            unselectedIcon = Icons.AutoMirrored.Outlined.Chat,
            testTag = "nav_chat"
        ),
        NavItem(
            route = ModelsRoute,
            labelRes = R.string.nav_models,
            selectedIcon = Icons.Filled.Memory,
            unselectedIcon = Icons.Outlined.Memory,
            testTag = "nav_models"
        ),
        NavItem(
            route = AuditRoute,
            labelRes = R.string.nav_audit,
            selectedIcon = Icons.AutoMirrored.Filled.ReceiptLong,
            unselectedIcon = Icons.AutoMirrored.Outlined.ReceiptLong,
            testTag = "nav_audit"
        )
    )

    fun navigateTo(route: Any) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = ObsidianVoid,
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                // The Orb dashboard already carries the ATHENS brand lockup below the orb.
                // Keep the shared app bar on Chat, Settings, and Audit/Diagnostics only.
                if (currentDestination?.hasRoute(DashboardRoute::class) != true) {
                    CenterAlignedTopAppBar(
                        title = {
                            Text(
                                text = "A.T.H.E.N.S.",
                                style = MaterialTheme.typography.titleLarge,
                                color = SovereignAmber
                            )
                        },
                        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                            containerColor = ObsidianVoid,
                            titleContentColor = SovereignAmber
                        )
                    )
                }
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = DeepNavySurface,
                        windowInsets = WindowInsets.navigationBars
                    ) {
                        navItems.forEach { item ->
                            val selected = currentDestination?.hasRoute(item.route::class) == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes)
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = SovereignAmber,
                                    selectedTextColor = SovereignAmber,
                                    indicatorColor = Color(0x603A3124),
                                    unselectedIconColor = TextSecondary,
                                    unselectedTextColor = TextSecondary
                                ),
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(containerColor = DeepNavySurface) {
                        navItems.forEach { item ->
                            val selected = currentDestination?.hasRoute(item.route::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes)
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = HolographicCyan,
                                    selectedTextColor = HolographicCyan,
                                    indicatorColor = HolographicCyan.copy(alpha = 0.16f),
                                    unselectedIconColor = TextSecondary,
                                    unselectedTextColor = TextSecondary
                                ),
                                modifier = Modifier.testTag(item.testTag)
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = DashboardRoute,
                    modifier = Modifier.weight(1f)
                ) {
                    composable<DashboardRoute> {
                        DashboardScreen(
                            telemetry = telemetry,
                            settings = settings,
                            voiceState = voiceState,
                            liveSessionState = liveSessionState,
                            liveMicAmplitude = liveMicAmplitude,
                            latencyMs = latestGeminiLatencyMs,
                            onOrbClick = { triggerVoiceMicWithPermission() },
                            onToggleAmbientService = ::toggleAmbientServiceAction,
                            onToggleFloatingHud = ::toggleFloatingHudAction,
                            onToggleLiveSession = ::triggerLiveSessionWithPermission,
                            quickProtocols = pinnedProtocols,
                            activeProtocolId = activeProtocolId,
                            protocolFeedback = protocolFeedback,
                            onRunProtocol = viewModel::runProtocol,
                            onDismissProtocolFeedback = viewModel::clearProtocolFeedback
                        )
                    }
                    composable<ChatRoute> {
                        ChatScreen(
                            messages = chatMessages,
                            streamState = chatStreamState,
                            voiceState = voiceState,
                            settings = settings,
                            onSendPrompt = viewModel::sendPrompt,
                            onStopGeneration = viewModel::stopGeneration,
                            onToggleVoiceMic = { triggerVoiceMicWithPermission() },
                            onStopVoice = viewModel::stopVoiceActivity,
                            onClearHistory = viewModel::clearChatHistory,
                            onDismissError = viewModel::dismissChatError,
                            sensorySnapshot = sensorySnapshot,
                            onLaunchCameraX = {
                                context.startActivity(
                                    CameraXCaptureActivity.createIntent(context, autoAnalyze = true)
                                )
                            },
                            onCaptureScreen = {
                                requestNotificationIfNeeded()
                                AthensAmbientService.captureScreenOrRequestConsent(
                                    context = context,
                                    autoAnalyze = true
                                )
                            },
                            onClearVisualAttachment = viewModel::clearPendingVisualAttachment
                        )
                    }
                    composable<ModelsRoute> {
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
                                contextPermissionLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.ACCESS_COARSE_LOCATION))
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
                                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            },
                            autonomousState = autonomousState,
                            onRunAutonomousGoal = viewModel::runAutonomousGoal,
                            onEnqueueAutonomousGoal = viewModel::enqueueAutonomousGoal,
                            onCancelAutonomousWork = viewModel::cancelAutonomousWork,
                            onRunSandboxScript = viewModel::runSandboxScript,
                            omniState = omniState,
                            onFetchGlobalWeather = viewModel::fetchGlobalWeather,
                            onFetchSatelliteLayer = viewModel::fetchSatelliteLayer,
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
                            onRemovePlugin = viewModel::removeUniversalPlugin
                        )
                    }
                    composable<AuditRoute> {
                        AuditLogScreen(
                            logs = auditLogs,
                            activeFilter = auditFilter,
                            onSelectFilter = viewModel::setAuditFilter,
                            onClearLogs = viewModel::clearAuditLogs
                        )
                    }
                }
            }
        }
    }
}
