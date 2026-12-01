package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.annotation.MainThread
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.ScreenshotMonitor
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.example.R
import com.example.core.permissions.PermissionHelper
import com.example.core.vision.SensoryCortexSnapshot
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import com.example.core.voice.GeminiLiveConnectionStatus
import com.example.core.voice.GeminiLiveSessionState
import com.example.ui.components.MarkdownSanitizer
import com.example.ui.components.StatusPill
import com.example.ui.theme.AthensTheme
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.ElectricAzure
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingHudOverlay(
    private val context: Context,
    private val voiceStateFlow: StateFlow<VoiceCortexState>,
    private val sensoryStateFlow: StateFlow<SensoryCortexSnapshot> = MutableStateFlow(SensoryCortexSnapshot()),
    private val proactiveAlertFlow: StateFlow<String?> = MutableStateFlow(null),
    private val onToggleMicOrBargeIn: () -> Unit,
    private val onStopVoice: () -> Unit,
    private val onSetExpanded: (Boolean) -> Unit,
    private val onCloseHud: () -> Unit,
    private val onOpenApp: () -> Unit,
    private val onLaunchCameraX: () -> Unit = {},
    private val onCaptureScreen: () -> Unit = {},
    private val liveSessionFlow: StateFlow<GeminiLiveSessionState> = AthensAmbientService.liveSessionState,
    private val liveAmplitudeFlow: StateFlow<Float> = AthensAmbientService.liveMicAmplitude,
    private val onToggleLiveSession: () -> Unit = {},
    private val proactiveAlertRevisionFlow: StateFlow<Long> = MutableStateFlow(0L),
    private val onDismissProactiveAlert: () -> Unit = {}
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var rootContainer: DraggableOverlayContainer? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var savedX = -1
    private var savedY = -1

    val isShowing: Boolean
        get() = rootContainer != null

    @MainThread
    fun show(): Boolean {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "FloatingHudOverlay.show() must run on the main thread."
        }
        if (rootContainer != null) return true
        if (!PermissionHelper.hasOverlayPermission(context)) {
            Log.w(TAG, "Cannot show Floating HUD: SYSTEM_ALERT_WINDOW not granted.")
            return false
        }

        val density = context.resources.displayMetrics.density
        val edgeMarginPx = (12f * density).roundToInt()
        val topSafeMarginPx = (36f * density).roundToInt()
        val bottomSafeMarginPx = (56f * density).roundToInt()
        val (screenW, screenH) = currentScreenBounds()

        if (savedX < 0 || savedY < 0) {
            savedX = edgeMarginPx
            savedY = (screenH * 0.22f).roundToInt().coerceAtLeast(topSafeMarginPx)
        }

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = savedX
            y = savedY
        }

        val owner = OverlayLifecycleOwner().also { it.onCreate() }
        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                AthensTheme {
                    val voiceState by voiceStateFlow.collectAsStateWithLifecycle()
                    val sensoryState by sensoryStateFlow.collectAsStateWithLifecycle()
                    val proactiveAlert by proactiveAlertFlow.collectAsStateWithLifecycle()
                    val proactiveAlertRevision by proactiveAlertRevisionFlow.collectAsStateWithLifecycle()
                    val liveSession by liveSessionFlow.collectAsStateWithLifecycle()
                    val liveAmplitude by liveAmplitudeFlow.collectAsStateWithLifecycle()
                    FloatingHudRoot(
                        state = voiceState,
                        sensoryState = sensoryState,
                        proactiveAlert = proactiveAlert,
                        proactiveAlertRevision = proactiveAlertRevision,
                        onDismissProactiveAlert = onDismissProactiveAlert,
                        liveSessionState = liveSession,
                        liveAmplitude = liveAmplitude,
                        onToggleLiveSession = onToggleLiveSession,
                        onTapOrb = {
                            onSetExpanded(true)
                        },
                        onToggleMicOrBargeIn = onToggleMicOrBargeIn,
                        onStopVoice = onStopVoice,
                        onMinimize = { onSetExpanded(false) },
                        onCloseHud = onCloseHud,
                        onOpenApp = onOpenApp,
                        onLaunchCameraX = onLaunchCameraX,
                        onCaptureScreen = onCaptureScreen
                    )
                }
            }
        }

        val container = DraggableOverlayContainer(
            context = context,
            windowManager = windowManager,
            params = params,
            edgeMarginPx = edgeMarginPx,
            topSafeMarginPx = topSafeMarginPx,
            bottomSafeMarginPx = bottomSafeMarginPx,
            screenBoundsProvider = { currentScreenBounds() },
            onPositionCommitted = { newX, newY ->
                savedX = newX
                savedY = newY
            }
        ).apply {
            // WindowRecomposer resolves owners from the attached root view tree.
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            addView(
                composeView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                val newW = right - left
                val newH = bottom - top
                val oldW = oldRight - oldLeft
                val oldH = oldBottom - oldTop
                if (newW != oldW || newH != oldH) {
                    post { clampPositionInsideScreen(screenW, screenH) }
                }
            }
        }

        return runCatching {
            windowManager.addView(container, params)
            rootContainer = container
            lifecycleOwner = owner
            layoutParams = params
            true
        }.getOrElse { err ->
            Log.e(TAG, "Failed to attach Floating HUD overlay", err)
            owner.onDestroy()
            false
        }
    }

    fun hide() {
        val container = rootContainer ?: return
        layoutParams?.let {
            savedX = it.x
            savedY = it.y
        }
        runCatching {
            windowManager.removeViewImmediate(container)
        }.onFailure {
            runCatching { windowManager.removeView(container) }
        }
        rootContainer = null
        layoutParams = null
        lifecycleOwner?.onDestroy()
        lifecycleOwner = null
    }

    private fun currentScreenBounds(): Pair<Int, Int> {
        val displayMetrics = context.resources.displayMetrics
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.currentWindowMetrics.bounds
                bounds.width() to bounds.height()
            } else {
                displayMetrics.widthPixels to displayMetrics.heightPixels
            }
        }.getOrElse { error ->
            Log.w(TAG, "Unable to read currentWindowMetrics; falling back to displayMetrics.", error)
            displayMetrics.widthPixels to displayMetrics.heightPixels
        }
    }

    private class DraggableOverlayContainer(
        context: Context,
        private val windowManager: WindowManager,
        private val params: WindowManager.LayoutParams,
        private val edgeMarginPx: Int,
        private val topSafeMarginPx: Int,
        private val bottomSafeMarginPx: Int,
        private val screenBoundsProvider: () -> Pair<Int, Int>,
        private val onPositionCommitted: (Int, Int) -> Unit
    ) : FrameLayout(context) {

        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downRawX = 0f
        private var downRawY = 0f
        private var downParamX = 0
        private var downParamY = 0
        private var isDragging = false

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    downParamX = params.x
                    downParamY = params.y
                    isDragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(ev.rawX - downRawX)
                    val dy = abs(ev.rawY - downRawY)
                    if (dx > touchSlop || dy > touchSlop) {
                        isDragging = true
                        return true
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                }
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (isDragging) {
                        val (screenW, screenH) = screenBoundsProvider()
                        val viewW = width.coerceAtLeast(1)
                        val viewH = height.coerceAtLeast(1)
                        val maxX = (screenW - viewW - edgeMarginPx).coerceAtLeast(edgeMarginPx)
                        val maxY = (screenH - viewH - bottomSafeMarginPx).coerceAtLeast(topSafeMarginPx)

                        params.x = (downParamX + (event.rawX - downRawX).roundToInt())
                            .coerceIn(edgeMarginPx, maxX)
                        params.y = (downParamY + (event.rawY - downRawY).roundToInt())
                            .coerceIn(topSafeMarginPx, maxY)

                        runCatching {
                            if (isAttachedToWindow) {
                                windowManager.updateViewLayout(this, params)
                            }
                        }
                        onPositionCommitted(params.x, params.y)
                        return true
                    }
                }
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> {
                    if (isDragging) {
                        isDragging = false
                        onPositionCommitted(params.x, params.y)
                        return true
                    }
                }
            }
            return super.onTouchEvent(event)
        }

        fun clampPositionInsideScreen(fallbackW: Int, fallbackH: Int) {
            if (!isAttachedToWindow) return
            val (screenW, screenH) = screenBoundsProvider()
            val w = if (screenW > 0) screenW else fallbackW
            val h = if (screenH > 0) screenH else fallbackH
            val viewW = width.coerceAtLeast(1)
            val viewH = height.coerceAtLeast(1)
            val maxX = (w - viewW - edgeMarginPx).coerceAtLeast(edgeMarginPx)
            val maxY = (h - viewH - bottomSafeMarginPx).coerceAtLeast(topSafeMarginPx)
            val clampedX = params.x.coerceIn(edgeMarginPx, maxX)
            val clampedY = params.y.coerceIn(topSafeMarginPx, maxY)
            if (clampedX != params.x || clampedY != params.y) {
                params.x = clampedX
                params.y = clampedY
                runCatching { windowManager.updateViewLayout(this, params) }
                onPositionCommitted(clampedX, clampedY)
            }
        }
    }

    private class OverlayLifecycleOwner :
        LifecycleOwner,
        ViewModelStoreOwner,
        SavedStateRegistryOwner {
        private val lifecycleRegistry = LifecycleRegistry(this)
        private val store = ViewModelStore()
        private val savedStateController = SavedStateRegistryController.create(this)

        override val lifecycle: Lifecycle
            get() = lifecycleRegistry

        override val viewModelStore: ViewModelStore
            get() = store

        override val savedStateRegistry: SavedStateRegistry
            get() = savedStateController.savedStateRegistry

        fun onCreate() {
            savedStateController.performAttach()
            savedStateController.performRestore(null)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        fun onDestroy() {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
            store.clear()
        }
    }

    companion object {
        private const val TAG = "FloatingHudOverlay"
    }
}

@Composable
private fun FloatingHudRoot(
    state: VoiceCortexState,
    sensoryState: SensoryCortexSnapshot,
    proactiveAlert: String?,
    proactiveAlertRevision: Long = 0L,
    onDismissProactiveAlert: () -> Unit = {},
    liveSessionState: GeminiLiveSessionState,
    liveAmplitude: Float,
    onToggleLiveSession: () -> Unit,
    onTapOrb: () -> Unit,
    onToggleMicOrBargeIn: () -> Unit,
    onStopVoice: () -> Unit,
    onMinimize: () -> Unit,
    onCloseHud: () -> Unit,
    onOpenApp: () -> Unit,
    onLaunchCameraX: () -> Unit,
    onCaptureScreen: () -> Unit
) {
    val accent = when (liveSessionState.status) {
        GeminiLiveConnectionStatus.Connecting -> HolographicCyan
        GeminiLiveConnectionStatus.Listening -> EmeraldNominal
        GeminiLiveConnectionStatus.Speaking -> SovereignAmber
        GeminiLiveConnectionStatus.Interrupted -> Color(0xFFFF9B54)
        GeminiLiveConnectionStatus.Error -> CrimsonAlert
        GeminiLiveConnectionStatus.Disconnected,
        GeminiLiveConnectionStatus.Idle -> when (state.phase) {
            VoicePhase.LISTENING -> EmeraldNominal
            VoicePhase.THINKING, VoicePhase.RETRYING_CLOUD -> SovereignAmber
            VoicePhase.SPEAKING -> ElectricAzure
            VoicePhase.ERROR -> CrimsonAlert
            VoicePhase.IDLE -> HolographicCyan
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ProactiveAlertBanner(
            alertText = proactiveAlert,
            revision = proactiveAlertRevision,
            onDismiss = onDismissProactiveAlert
        )
        AnimatedContent(
        targetState = state.isHudExpanded,
        label = "hud_expand"
    ) { expanded ->
        if (!expanded) {
            CollapsedHudOrb(
                phase = state.phase,
                rmsNormalized = when (liveSessionState.status) {
                    GeminiLiveConnectionStatus.Listening -> liveAmplitude
                    GeminiLiveConnectionStatus.Speaking -> liveSessionState.outputAmplitude
                    else -> state.rmsNormalized
                },
                accent = accent,
                liveStatus = liveSessionState.status,
                onClick = onTapOrb
            )
        } else {
            ExpandedHudPanel(
                state = state,
                sensoryState = sensoryState,
                accent = accent,
                liveSessionState = liveSessionState,
                onToggleLiveSession = onToggleLiveSession,
                onToggleMicOrBargeIn = onToggleMicOrBargeIn,
                onStopVoice = onStopVoice,
                onMinimize = onMinimize,
                onCloseHud = onCloseHud,
                onOpenApp = onOpenApp,
                onLaunchCameraX = onLaunchCameraX,
                onCaptureScreen = onCaptureScreen
            )
        }
        }
    }
}

@Composable
private fun CollapsedHudOrb(
    phase: VoicePhase,
    rmsNormalized: Float,
    accent: Color,
    liveStatus: GeminiLiveConnectionStatus = GeminiLiveConnectionStatus.Disconnected,
    onClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "orb_pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_scale"
    )
    val dynamicScale = if (liveStatus == GeminiLiveConnectionStatus.Listening || phase == VoicePhase.LISTENING) {
        1f + (rmsNormalized * 0.18f)
    } else if (liveStatus == GeminiLiveConnectionStatus.Speaking || phase != VoicePhase.IDLE) {
        pulse
    } else {
        1f
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(50.dp)
                .scale(dynamicScale)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(accent.copy(alpha = 0.35f), ObsidianVoid.copy(alpha = 0.92f))
                    )
                )
        )
        Surface(
            shape = CircleShape,
            color = DeepNavySurface.copy(alpha = 0.94f),
            border = BorderStroke(1.6.dp, accent),
            shadowElevation = 8.dp,
            modifier = Modifier.size(48.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                val icon = when (phase) {
                    VoicePhase.LISTENING -> Icons.Default.GraphicEq
                    VoicePhase.SPEAKING -> Icons.Default.RecordVoiceOver
                    VoicePhase.THINKING, VoicePhase.RETRYING_CLOUD -> Icons.Default.AutoAwesome
                    else -> Icons.Default.Mic
                }
                Icon(
                    imageVector = icon,
                    contentDescription = stringResource(R.string.cd_hud_orb),
                    tint = accent,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
private fun ExpandedHudPanel(
    state: VoiceCortexState,
    sensoryState: SensoryCortexSnapshot,
    accent: Color,
    onToggleMicOrBargeIn: () -> Unit,
    onStopVoice: () -> Unit,
    onMinimize: () -> Unit,
    onCloseHud: () -> Unit,
    onOpenApp: () -> Unit,
    onLaunchCameraX: () -> Unit,
    onCaptureScreen: () -> Unit,
    liveSessionState: GeminiLiveSessionState,
    onToggleLiveSession: () -> Unit
) {
    val liveAccent = when (liveSessionState.status) {
        GeminiLiveConnectionStatus.Connecting -> HolographicCyan
        GeminiLiveConnectionStatus.Listening -> EmeraldNominal
        GeminiLiveConnectionStatus.Speaking -> SovereignAmber
        GeminiLiveConnectionStatus.Interrupted -> Color(0xFFFF9B54)
        GeminiLiveConnectionStatus.Error -> CrimsonAlert
        GeminiLiveConnectionStatus.Disconnected,
        GeminiLiveConnectionStatus.Idle -> accent
    }
    val livePulseTransition = rememberInfiniteTransition(label = "hud_live_glow")
    val livePulse by livePulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "hud_live_pulse"
    )
    val liveActive = liveSessionState.status != GeminiLiveConnectionStatus.Disconnected &&
        liveSessionState.status != GeminiLiveConnectionStatus.Idle
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ObsidianVoid.copy(alpha = 0.92f),
        border = BorderStroke(
            if (liveActive) 1.5.dp else 1.2.dp,
            if (liveActive) liveAccent.copy(alpha = livePulse) else accent
        ),
        shadowElevation = 10.dp,
        modifier = Modifier.widthIn(min = 248.dp, max = 280.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "ATHENS",
                        style = MaterialTheme.typography.titleSmall,
                        color = HolographicCyan
                    )
                    StatusPill(label = state.phase.name, color = accent)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(
                        onClick = onOpenApp,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.cd_hud_open_app),
                            tint = HolographicCyan,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onMinimize,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloseFullscreen,
                            contentDescription = stringResource(R.string.cd_hud_minimize),
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(
                        onClick = onCloseHud,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.cd_hud_close),
                            tint = CrimsonAlert,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = state.activeToolName?.let { "Tool: $it" } ?: state.statusDetail,
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (sensoryState.pendingAttachment != null || sensoryState.isScreenProjectionActive) {
                Text(
                    text = if (sensoryState.pendingAttachment != null) {
                        "Sensory: ${sensoryState.pendingAttachment.sourceType} frame attached"
                    } else {
                        "Sensory: MediaProjection ready"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = SovereignAmber,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val rawDisplayText = when {
                state.errorMessage != null -> state.errorMessage
                state.phase == VoicePhase.LISTENING && state.partialTranscript.isNotBlank() ->
                    "“${state.partialTranscript}”"
                state.activeReplyPreview.isNotBlank() -> state.activeReplyPreview
                state.lastTranscript.isNotBlank() -> "นายท่าน: ${state.lastTranscript}"
                else -> "พร้อมรับคำสั่งเสียงครับนายท่าน"
            }
            val cleanDisplayText = MarkdownSanitizer.stripForDisplay(rawDisplayText)
                .ifBlank { "พร้อมรับคำสั่งเสียงครับนายท่าน" }

            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 36.dp, max = 92.dp)
                    .background(DeepNavySurface.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = cleanDisplayText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.errorMessage != null) CrimsonAlert else MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            OutlinedButton(
                onClick = onToggleLiveSession,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                border = BorderStroke(1.dp, liveAccent.copy(alpha = 0.85f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .testTag("hud_live_mode_toggle")
            ) {
                Icon(
                    imageVector = Icons.Default.GraphicEq,
                    contentDescription = null,
                    tint = liveAccent,
                    modifier = Modifier.size(17.dp)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Text(
                    text = when (liveSessionState.status) {
                        GeminiLiveConnectionStatus.Connecting -> "Live Mode • Connecting"
                        GeminiLiveConnectionStatus.Listening -> "Live Mode • Listening"
                        GeminiLiveConnectionStatus.Speaking -> "Live Mode • Speaking"
                        GeminiLiveConnectionStatus.Interrupted -> "Live Mode • Interrupted"
                        GeminiLiveConnectionStatus.Error -> "Live Mode • Error"
                        GeminiLiveConnectionStatus.Disconnected,
                        GeminiLiveConnectionStatus.Idle -> "Start Live Mode"
                    },
                    color = liveAccent,
                    style = MaterialTheme.typography.labelLarge
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val primaryLabel = when (state.phase) {
                    VoicePhase.LISTENING -> "Listening..."
                    VoicePhase.SPEAKING, VoicePhase.THINKING, VoicePhase.RETRYING_CLOUD -> "Barge-in"
                    else -> "Speak"
                }
                Button(
                    onClick = onToggleMicOrBargeIn,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = ObsidianVoid
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 42.dp)
                ) {
                    Icon(
                        imageVector = if (state.phase == VoicePhase.LISTENING) Icons.Default.GraphicEq else Icons.Default.Mic,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(primaryLabel, style = MaterialTheme.typography.labelLarge)
                }

                if (state.phase != VoicePhase.IDLE && state.phase != VoicePhase.ERROR) {
                    OutlinedButton(
                        onClick = onStopVoice,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        border = BorderStroke(1.dp, CrimsonAlert),
                        modifier = Modifier.heightIn(min = 42.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = stringResource(R.string.cd_stop_generation),
                            tint = CrimsonAlert,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onLaunchCameraX,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    border = BorderStroke(1.dp, SovereignAmber.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .testTag("hud_camerax_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.PhotoCamera,
                        contentDescription = null,
                        tint = SovereignAmber,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "CameraX",
                        style = MaterialTheme.typography.labelMedium,
                        color = SovereignAmber,
                        maxLines = 1
                    )
                }

                OutlinedButton(
                    onClick = onCaptureScreen,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (sensoryState.isScreenProjectionActive) EmeraldNominal else HolographicCyan.copy(alpha = 0.7f)
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .testTag("hud_screen_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.ScreenshotMonitor,
                        contentDescription = null,
                        tint = if (sensoryState.isScreenProjectionActive) EmeraldNominal else HolographicCyan,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (sensoryState.isScreenProjectionActive) "Screen Live" else "Screen",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (sensoryState.isScreenProjectionActive) EmeraldNominal else HolographicCyan,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

internal const val PROACTIVE_BANNER_AUTO_DISMISS_MS = 9_000L

@Composable
internal fun ProactiveAlertBanner(
    alertText: String?,
    revision: Long = 0L,
    autoDismissMillis: Long = PROACTIVE_BANNER_AUTO_DISMISS_MS,
    onDismiss: () -> Unit
) {
    if (alertText.isNullOrBlank()) return

    LaunchedEffect(alertText, revision) {
        delay(autoDismissMillis)
        onDismiss()
    }

    Surface(
        color = DeepNavySurface,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, SovereignAmber.copy(alpha = 0.65f)),
        modifier = Modifier
            .widthIn(max = 300.dp)
            .testTag("hud_proactive_banner")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Text(
                text = alertText,
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(40.dp)
                    .testTag("hud_proactive_dismiss_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss proactive alert",
                    tint = SovereignAmber,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
