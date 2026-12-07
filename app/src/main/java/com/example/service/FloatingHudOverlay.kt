package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.annotation.MainThread
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.ScreenshotMonitor
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import com.example.core.voice.GeminiLiveConnectionStatus
import com.example.core.voice.GeminiLiveSessionState
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
import com.example.ui.components.AthensWireframeMonogramCanvas
import com.example.ui.theme.AthensTheme
import com.example.ui.theme.CrimsonAlert
import com.example.ui.theme.EmeraldNominal
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

private val HudObsidianMatte = Color(0xFF0A0908)
private val HudObsidianChip = Color(0xFF12100E)
private val HudChampagneGold = Color(0xFFE6C687)
private val HudChampagneSoft = Color(0xFFD8B992)
private val HudChampagneBright = Color(0xFFF5DFB5)
private val HudWarmText = Color(0xFFEDE0CE)
private val HudMutedText = Color(0xFF9C8F7E)

class FloatingHudOverlay(
    private val context: Context,
    private val voiceStateFlow: StateFlow<VoiceCortexState>,
    private val sensoryStateFlow: StateFlow<SensoryCortexSnapshot> = MutableStateFlow(SensoryCortexSnapshot()),
    private val proactiveAlertFlow: StateFlow<String?> = MutableStateFlow(null),
    @Suppress("unused")
    private val onToggleMicOrBargeIn: () -> Unit = {},
    private val onStopVoice: () -> Unit = {},
    private val onSetExpanded: (Boolean) -> Unit,
    private val onCloseHud: () -> Unit,
    private val onOpenApp: () -> Unit,
    private val onLaunchCameraX: () -> Unit = {},
    private val onCaptureScreen: () -> Unit = {},
    private val onCloneToStudio: () -> Unit = {},
    private val liveSessionFlow: StateFlow<GeminiLiveSessionState> = AthensAmbientService.liveSessionState,
    private val liveAmplitudeFlow: StateFlow<Float> = AthensAmbientService.liveMicAmplitude,
    private val onToggleLiveSession: () -> Unit = {},
    private val proactiveAlertRevisionFlow: StateFlow<Long> = MutableStateFlow(0L),
    private val onDismissProactiveAlert: () -> Unit = {}
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var rootContainer: DraggableOverlayContainer? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var savedX = -1
    private var savedY = -1

    val isShowing: Boolean
        get() = rootContainer != null

    fun show(): Boolean {
        if (!PermissionHelper.hasOverlayPermission(context)) {
            Log.w(TAG, "Cannot show Floating HUD: SYSTEM_ALERT_WINDOW not granted.")
            return false
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return attachOverlayOnMainThread()
        }
        mainHandler.post { attachOverlayOnMainThread() }
        return true
    }

    @MainThread
    private fun attachOverlayOnMainThread(): Boolean {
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
                        onToggleExpanded = { onSetExpanded(!voiceState.isHudExpanded) },
                        onCollapse = { onSetExpanded(false) },
                        onToggleLiveSession = onToggleLiveSession,
                        onStopVoice = onStopVoice,
                        onCloseHud = onCloseHud,
                        onOpenApp = onOpenApp,
                        onLaunchCameraX = onLaunchCameraX,
                        onCaptureScreen = onCaptureScreen,
                        onCloneToStudio = onCloneToStudio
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
            // Bind ViewTree owners on the root WindowManager container before addView.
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
        if (Looper.myLooper() == Looper.getMainLooper()) {
            detachOverlayOnMainThread()
        } else {
            mainHandler.post { detachOverlayOnMainThread() }
        }
    }

    @MainThread
    private fun detachOverlayOnMainThread() {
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
internal fun FloatingHudRoot(
    state: VoiceCortexState,
    sensoryState: SensoryCortexSnapshot = SensoryCortexSnapshot(),
    proactiveAlert: String? = null,
    proactiveAlertRevision: Long = 0L,
    onDismissProactiveAlert: () -> Unit = {},
    liveSessionState: GeminiLiveSessionState = GeminiLiveSessionState(),
    liveAmplitude: Float = 0f,
    onToggleExpanded: () -> Unit,
    onCollapse: () -> Unit = {},
    onToggleLiveSession: () -> Unit,
    onStopVoice: () -> Unit = {},
    onCloseHud: () -> Unit,
    onOpenApp: () -> Unit,
    onLaunchCameraX: () -> Unit,
    onCaptureScreen: () -> Unit,
    onCloneToStudio: () -> Unit = {}
) {
    val isLiveActive = liveSessionState.status != GeminiLiveConnectionStatus.Disconnected &&
        liveSessionState.status != GeminiLiveConnectionStatus.Idle
    val isError = liveSessionState.status == GeminiLiveConnectionStatus.Error ||
        state.phase == VoicePhase.ERROR
    val isActive = isLiveActive || (state.phase != VoicePhase.IDLE && state.phase != VoicePhase.ERROR)

    val brightnessTarget = when {
        isError -> 0.86f
        liveSessionState.status == GeminiLiveConnectionStatus.Speaking ||
            state.phase == VoicePhase.SPEAKING -> 1.0f
        liveSessionState.status == GeminiLiveConnectionStatus.Listening ||
            state.phase == VoicePhase.LISTENING -> 0.94f
        liveSessionState.status == GeminiLiveConnectionStatus.Connecting ||
            state.phase == VoicePhase.THINKING ||
            state.phase == VoicePhase.RETRYING_CLOUD -> 0.84f
        state.isHudExpanded -> 0.78f
        else -> 0.48f
    }

    val orbAccent = when {
        isError -> CrimsonAlert
        liveSessionState.status == GeminiLiveConnectionStatus.Speaking ||
            state.phase == VoicePhase.SPEAKING -> HudChampagneBright
        liveSessionState.status == GeminiLiveConnectionStatus.Listening ||
            state.phase == VoicePhase.LISTENING -> HudChampagneGold
        isActive -> HudChampagneGold
        else -> HudChampagneSoft
    }

    val effectiveAmplitude = when (liveSessionState.status) {
        GeminiLiveConnectionStatus.Listening -> liveAmplitude
        GeminiLiveConnectionStatus.Speaking -> liveSessionState.outputAmplitude
        else -> state.rmsNormalized
    }

    Column(
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        ProactiveAlertBanner(
            alertText = proactiveAlert,
            revision = proactiveAlertRevision,
            onDismiss = onDismissProactiveAlert
        )

        FloatingAthensOrb(
            accent = orbAccent,
            brightnessTarget = brightnessTarget,
            isActive = isActive,
            isLiveListening = liveSessionState.status == GeminiLiveConnectionStatus.Listening,
            isExpanded = state.isHudExpanded,
            amplitude = effectiveAmplitude,
            onClick = onToggleExpanded
        )

        AnimatedVisibility(
            visible = state.isHudExpanded,
            enter = fadeIn(tween(150)) + expandVertically(tween(170)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(140))
        ) {
            HudDirectActionRail(
                liveSessionState = liveSessionState,
                isVoiceBusy = state.phase != VoicePhase.IDLE && state.phase != VoicePhase.ERROR,
                isScreenProjectionActive = sensoryState.isScreenProjectionActive,
                onToggleLiveSession = onToggleLiveSession,
                onStopVoice = onStopVoice,
                onLaunchCameraX = {
                    onCollapse()
                    onLaunchCameraX()
                },
                onCaptureScreen = {
                    onCollapse()
                    onCaptureScreen()
                },
                onCloneToStudio = {
                    onCollapse()
                    onCloneToStudio()
                },
                onOpenApp = {
                    onCollapse()
                    onOpenApp()
                },
                onCloseHud = onCloseHud
            )
        }
    }
}

@Composable
private fun FloatingAthensOrb(
    accent: Color,
    brightnessTarget: Float,
    isActive: Boolean,
    isLiveListening: Boolean,
    isExpanded: Boolean,
    amplitude: Float,
    onClick: () -> Unit
) {
    val smoothBrightness by animateFloatAsState(
        targetValue = brightnessTarget,
        animationSpec = tween(durationMillis = 220),
        label = "hud_orb_brightness"
    )
    val transition = rememberInfiniteTransition(label = "hud_orb_glow")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isActive) 850 else 2800,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "hud_orb_pulse"
    )

    val dynamicScale = when {
        isLiveListening -> 1f + (amplitude.coerceIn(0f, 1f) * 0.10f)
        isActive -> 1f + (0.045f * pulse)
        else -> 1f
    }
    val haloAlpha = (smoothBrightness * (if (isActive) 0.24f + 0.16f * pulse else 0.08f + 0.05f * pulse))
        .coerceIn(0.04f, 0.46f)
    val borderAlpha = (smoothBrightness * (if (isActive || isExpanded) 0.92f else 0.72f))
        .coerceIn(0.32f, 1.0f)
    val orbCd = stringResource(R.string.cd_hud_orb)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(58.dp)
            .clip(CircleShape)
            .semantics { contentDescription = orbCd }
            .clickable(onClick = onClick)
            .testTag("hud_orb_button")
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .graphicsLayer {
                    scaleX = dynamicScale
                    scaleY = dynamicScale
                }
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            accent.copy(alpha = haloAlpha),
                            HudObsidianMatte.copy(alpha = 0.0f)
                        )
                    )
                )
        )

        Surface(
            shape = CircleShape,
            color = HudObsidianMatte.copy(alpha = 0.96f),
            border = BorderStroke(
                width = if (isActive || isExpanded) 1.35.dp else 1.0.dp,
                color = accent.copy(alpha = borderAlpha)
            ),
            shadowElevation = if (isActive) 10.dp else 6.dp,
            modifier = Modifier.size(52.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                AthensWireframeMonogramCanvas(
                    isActive = isActive || isExpanded,
                    strokeDp = 1.05.dp,
                    showRadialGlow = isActive,
                    modifier = Modifier
                        .size(28.dp)
                        .graphicsLayer {
                            alpha = (0.55f + 0.45f * smoothBrightness).coerceIn(0.55f, 1f)
                        }
                )
                if (isLiveListening) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = 8.dp)
                            .size(6.dp)
                            .background(EmeraldNominal, CircleShape)
                    )
                }
            }
        }
    }
}

@Composable
private fun HudDirectActionRail(
    liveSessionState: GeminiLiveSessionState,
    isVoiceBusy: Boolean,
    isScreenProjectionActive: Boolean,
    onToggleLiveSession: () -> Unit,
    onStopVoice: () -> Unit,
    onLaunchCameraX: () -> Unit,
    onCaptureScreen: () -> Unit,
    onCloneToStudio: () -> Unit,
    onOpenApp: () -> Unit,
    onCloseHud: () -> Unit
) {
    val isLiveActive = liveSessionState.status != GeminiLiveConnectionStatus.Disconnected &&
        liveSessionState.status != GeminiLiveConnectionStatus.Idle
    val liveLabel = when (liveSessionState.status) {
        GeminiLiveConnectionStatus.Connecting -> "Live • Connecting"
        GeminiLiveConnectionStatus.Listening -> "Live • Listening"
        GeminiLiveConnectionStatus.Speaking -> "Live • Speaking"
        GeminiLiveConnectionStatus.Interrupted -> "Live • Active"
        GeminiLiveConnectionStatus.Error -> "Live • Retry"
        GeminiLiveConnectionStatus.Disconnected,
        GeminiLiveConnectionStatus.Idle -> "Live Voice"
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF11100F).copy(alpha = 0.96f),
        border = BorderStroke(1.dp, HudChampagneSoft.copy(alpha = 0.45f)),
        shadowElevation = 10.dp,
        modifier = Modifier
            .widthIn(min = 186.dp, max = 216.dp)
            .testTag("hud_action_menu")
    ) {
        Column(
            modifier = Modifier.padding(vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 6.dp)
            ) {
                HudPopoverActionRow(
                    label = liveLabel,
                    icon = Icons.Default.GraphicEq,
                    highlighted = isLiveActive,
                    accentColor = if (liveSessionState.status == GeminiLiveConnectionStatus.Error) {
                        CrimsonAlert
                    } else {
                        HudChampagneGold
                    },
                    testTag = "hud_live_mode_toggle",
                    onClick = onToggleLiveSession,
                    modifier = Modifier.weight(1f)
                )
                if (isLiveActive || isVoiceBusy) {
                    HudCompactIconButton(
                        icon = Icons.Default.Stop,
                        contentDescription = stringResource(R.string.cd_stop_generation),
                        tint = CrimsonAlert,
                        borderColor = CrimsonAlert.copy(alpha = 0.55f),
                        testTag = "hud_stop_button",
                        onClick = {
                            if (isLiveActive) onToggleLiveSession()
                            if (isVoiceBusy) onStopVoice()
                        }
                    )
                }
            }

            HudPopoverActionRow(
                label = "CameraX Vision",
                icon = Icons.Default.PhotoCamera,
                highlighted = false,
                accentColor = HudChampagneGold,
                testTag = "hud_camerax_button",
                onClick = onLaunchCameraX
            )

            HudPopoverActionRow(
                label = if (isScreenProjectionActive) "Screen Live" else "Read Screen",
                icon = Icons.Default.ScreenshotMonitor,
                highlighted = isScreenProjectionActive,
                accentColor = if (isScreenProjectionActive) EmeraldNominal else HudChampagneGold,
                testTag = "hud_screen_button",
                onClick = onCaptureScreen
            )

            HudPopoverActionRow(
                label = "Clone to Studio",
                icon = Icons.Default.Web,
                highlighted = false,
                accentColor = HudChampagneBright,
                testTag = "hud_clone_studio_button",
                onClick = onCloneToStudio
            )

            Box(
                modifier = Modifier
                    .padding(horizontal = 14.dp, vertical = 4.dp)
                    .widthIn(min = 156.dp)
                    .size(width = 160.dp, height = 0.8.dp)
                    .background(HudChampagneSoft.copy(alpha = 0.16f))
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(end = 6.dp)
            ) {
                HudPopoverActionRow(
                    label = "Open ATHENS",
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    highlighted = false,
                    accentColor = HudChampagneSoft,
                    testTag = "hud_open_app_button",
                    onClick = onOpenApp,
                    modifier = Modifier.weight(1f)
                )
                HudCompactIconButton(
                    icon = Icons.Default.Close,
                    contentDescription = stringResource(R.string.cd_hud_close),
                    tint = HudMutedText,
                    borderColor = HudChampagneSoft.copy(alpha = 0.24f),
                    testTag = "hud_close_button",
                    onClick = onCloseHud
                )
            }
        }
    }
}

@Composable
private fun HudPopoverActionRow(
    label: String,
    icon: ImageVector,
    highlighted: Boolean,
    accentColor: Color,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp)
            .testTag(testTag)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accentColor,
            modifier = Modifier.size(17.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = label,
            color = if (highlighted) HudChampagneBright else HudWarmText,
            style = MaterialTheme.typography.labelMedium.copy(
                fontSize = 13.sp,
                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HudCompactIconButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    borderColor: Color,
    testTag: String,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(HudObsidianChip.copy(alpha = 0.94f))
            .border(0.85.dp, borderColor, CircleShape)
            .semantics { this.contentDescription = contentDescription }
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(15.dp)
        )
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
        color = HudObsidianMatte.copy(alpha = 0.95f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.9.dp, HudChampagneGold.copy(alpha = 0.58f)),
        shadowElevation = 8.dp,
        modifier = Modifier
            .widthIn(max = 280.dp)
            .testTag("hud_proactive_banner")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Text(
                text = alertText,
                color = HudWarmText,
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
                    tint = HudChampagneGold,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
