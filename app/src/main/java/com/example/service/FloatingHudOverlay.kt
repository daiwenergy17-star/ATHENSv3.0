package com.example.service

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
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
import androidx.compose.material.icons.filled.RecordVoiceOver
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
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
import com.example.core.voice.VoiceCortexState
import com.example.core.voice.VoicePhase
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
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

class FloatingHudOverlay(
    private val context: Context,
    private val voiceStateFlow: StateFlow<VoiceCortexState>,
    private val onToggleMicOrBargeIn: () -> Unit,
    private val onStopVoice: () -> Unit,
    private val onSetExpanded: (Boolean) -> Unit,
    private val onCloseHud: () -> Unit,
    private val onOpenApp: () -> Unit,
    private val onOverlayError: (String, Throwable) -> Unit
) {
    private val windowManager: WindowManager by lazy(LazyThreadSafetyMode.NONE) {
        context.getSystemService(WindowManager::class.java)
            ?: error("WindowManager service is unavailable")
    }
    private var rootContainer: DraggableOverlayContainer? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var isAttaching = false

    private var savedX = -1
    private var savedY = -1

    val isShowing: Boolean
        get() = rootContainer?.isAttachedToWindow == true

    fun show(): Boolean {
        if (rootContainer?.isAttachedToWindow == true) return true
        if (isAttaching) return false
        if (rootContainer != null) {
            rootContainer = null
            layoutParams = null
            runCatching { lifecycleOwner?.onDestroy() }
            lifecycleOwner = null
        }
        if (!PermissionHelper.hasOverlayPermission(context)) {
            Log.w(TAG, "Cannot show Floating HUD: SYSTEM_ALERT_WINDOW not granted.")
            return false
        }
        isAttaching = true
        var owner: OverlayLifecycleOwner? = null
        var container: DraggableOverlayContainer? = null
        return try {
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
            val lifecycle = OverlayLifecycleOwner().also { it.onCreate() }
            owner = lifecycle
            val composeView = ComposeView(context).apply {
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setViewTreeLifecycleOwner(lifecycle)
                setViewTreeViewModelStoreOwner(lifecycle)
                setViewTreeSavedStateRegistryOwner(lifecycle)
                setContent {
                    AthensTheme {
                        val voiceState by voiceStateFlow.collectAsStateWithLifecycle()
                        FloatingHudRoot(
                            state = voiceState,
                            onTapOrb = { onSetExpanded(true) },
                            onToggleMicOrBargeIn = onToggleMicOrBargeIn,
                            onStopVoice = onStopVoice,
                            onMinimize = { onSetExpanded(false) },
                            onCloseHud = onCloseHud,
                            onOpenApp = onOpenApp
                        )
                    }
                }
            }
            val overlay = DraggableOverlayContainer(
                context = context,
                windowManager = windowManager,
                params = params,
                edgeMarginPx = edgeMarginPx,
                topSafeMarginPx = topSafeMarginPx,
                bottomSafeMarginPx = bottomSafeMarginPx,
                screenBoundsProvider = { currentScreenBounds() },
                onError = { action, error -> onOverlayError(action, error) },
                onPositionCommitted = { newX, newY ->
                    savedX = newX
                    savedY = newY
                }
            ).apply {
                setViewTreeLifecycleOwner(lifecycle)
                setViewTreeViewModelStoreOwner(lifecycle)
                setViewTreeSavedStateRegistryOwner(lifecycle)
                addView(composeView, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ))
                addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                    if ((right - left) != (oldRight - oldLeft) || (bottom - top) != (oldBottom - oldTop)) {
                        post { runCatching { clampPositionInsideScreen(screenW, screenH) } }
                    }
                }
            }
            container = overlay
            // Reserve before addView so repeated app/notification actions cannot attach twice.
            rootContainer = overlay
            lifecycleOwner = lifecycle
            layoutParams = params
            windowManager.addView(overlay, params)
            true
        } catch (error: Throwable) {
            container?.let { failed ->
                runCatching { if (failed.isAttachedToWindow) windowManager.removeViewImmediate(failed) }
            }
            rootContainer = null
            layoutParams = null
            lifecycleOwner = null
            runCatching { owner?.onDestroy() }
            Log.e(TAG, "Failed to show Floating HUD", error)
            runCatching { onOverlayError("attach", error) }
            false
        } finally {
            isAttaching = false
        }
    }

    fun hide() {
        val container = rootContainer ?: return
        layoutParams?.let { savedX = it.x; savedY = it.y }
        try {
            if (container.isAttachedToWindow) windowManager.removeViewImmediate(container)
        } catch (error: Throwable) {
            Log.e(TAG, "Failed to remove Floating HUD cleanly", error)
            runCatching { onOverlayError("remove", error) }
            runCatching {
                if (container.isAttachedToWindow) windowManager.removeView(container)
            }.onFailure { fallbackError ->
                Log.e(TAG, "Floating HUD fallback removal failed", fallbackError)
                runCatching { onOverlayError("remove_fallback", fallbackError) }
            }
        } finally {
            if (!container.isAttachedToWindow) {
                rootContainer = null
                layoutParams = null
                runCatching { lifecycleOwner?.onDestroy() }
                lifecycleOwner = null
            }
        }
    }

    private fun currentScreenBounds(): Pair<Int, Int> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = windowManager.currentWindowMetrics.bounds
                bounds.width() to bounds.height()
            } else {
                val dm = context.resources.displayMetrics
                dm.widthPixels to dm.heightPixels
            }
        }.getOrElse {
            Log.w(TAG, "Unable to read current WindowMetrics; falling back to display metrics", it)
            val dm = context.resources.displayMetrics
            dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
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
        private val onError: (String, Throwable) -> Unit,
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
                            if (isAttachedToWindow) windowManager.updateViewLayout(this, params)
                        }.onFailure { onError("drag_update", it) }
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
                    .onFailure { onError("clamp_update", it) }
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
    onTapOrb: () -> Unit,
    onToggleMicOrBargeIn: () -> Unit,
    onStopVoice: () -> Unit,
    onMinimize: () -> Unit,
    onCloseHud: () -> Unit,
    onOpenApp: () -> Unit
) {
    val accent = when (state.phase) {
        VoicePhase.LISTENING -> EmeraldNominal
        VoicePhase.THINKING,
        VoicePhase.RETRYING_CLOUD -> SovereignAmber
        VoicePhase.SPEAKING -> ElectricAzure
        VoicePhase.ERROR -> CrimsonAlert
        VoicePhase.IDLE -> HolographicCyan
    }

    AnimatedContent(
        targetState = state.isHudExpanded,
        label = "hud_expand"
    ) { expanded ->
        if (!expanded) {
            CollapsedHudOrb(
                phase = state.phase,
                rmsNormalized = state.rmsNormalized,
                accent = accent,
                onClick = onTapOrb
            )
        } else {
            ExpandedHudPanel(
                state = state,
                accent = accent,
                onToggleMicOrBargeIn = onToggleMicOrBargeIn,
                onStopVoice = onStopVoice,
                onMinimize = onMinimize,
                onCloseHud = onCloseHud,
                onOpenApp = onOpenApp
            )
        }
    }
}

@Composable
private fun CollapsedHudOrb(
    phase: VoicePhase,
    rmsNormalized: Float,
    accent: Color,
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
    val dynamicScale = if (phase == VoicePhase.LISTENING) {
        1f + (rmsNormalized * 0.18f)
    } else if (phase != VoicePhase.IDLE) {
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
    accent: Color,
    onToggleMicOrBargeIn: () -> Unit,
    onStopVoice: () -> Unit,
    onMinimize: () -> Unit,
    onCloseHud: () -> Unit,
    onOpenApp: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ObsidianVoid.copy(alpha = 0.92f),
        border = BorderStroke(1.2.dp, accent),
        shadowElevation = 10.dp,
        modifier = Modifier.widthIn(min = 224.dp, max = 264.dp).heightIn(max = 360.dp)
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
                        modifier = Modifier.size(36.dp)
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
                        modifier = Modifier.size(48.dp)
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
                        .heightIn(min = 48.dp)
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
        }
    }
}
