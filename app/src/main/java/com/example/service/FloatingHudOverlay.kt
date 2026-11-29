package com.example.service

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlin.math.roundToInt

class FloatingHudOverlay(
    private val context: Context,
    private val voiceStateFlow: StateFlow<VoiceCortexState>,
    private val onToggleMicOrBargeIn: () -> Unit,
    private val onStopVoice: () -> Unit,
    private val onSetExpanded: (Boolean) -> Unit,
    private val onCloseHud: () -> Unit,
    private val onOpenApp: () -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    val isShowing: Boolean
        get() = composeView != null

    fun show(): Boolean {
        if (composeView != null) return true
        if (!PermissionHelper.hasOverlayPermission(context)) {
            Log.w(TAG, "Cannot show Floating HUD: SYSTEM_ALERT_WINDOW not granted.")
            return false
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
            x = 28
            y = 220
        }

        val owner = OverlayLifecycleOwner().also { it.onCreate() }
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setContent {
                AthensTheme {
                    val voiceState by voiceStateFlow.collectAsStateWithLifecycle()
                    FloatingHudRoot(
                        state = voiceState,
                        onDrag = { dx, dy ->
                            params.x += dx.roundToInt()
                            params.y += dy.roundToInt()
                            runCatching {
                                if (composeView != null) {
                                    windowManager.updateViewLayout(this, params)
                                }
                            }
                        },
                        onTapOrb = {
                            if (voiceState.phase == VoicePhase.IDLE || voiceState.phase == VoicePhase.ERROR) {
                                onSetExpanded(true)
                            } else {
                                onSetExpanded(!voiceState.isHudExpanded)
                            }
                        },
                        onToggleMicOrBargeIn = onToggleMicOrBargeIn,
                        onStopVoice = onStopVoice,
                        onMinimize = { onSetExpanded(false) },
                        onCloseHud = onCloseHud,
                        onOpenApp = onOpenApp
                    )
                }
            }
        }

        return runCatching {
            windowManager.addView(view, params)
            composeView = view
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
        val view = composeView ?: return
        runCatching {
            windowManager.removeViewImmediate(view)
        }.onFailure {
            runCatching { windowManager.removeView(view) }
        }
        composeView = null
        layoutParams = null
        lifecycleOwner?.onDestroy()
        lifecycleOwner = null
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
    onDrag: (Float, Float) -> Unit,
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
                onDrag = onDrag,
                onClick = onTapOrb
            )
        } else {
            ExpandedHudPanel(
                state = state,
                accent = accent,
                onDrag = onDrag,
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
    onDrag: (Float, Float) -> Unit,
    onClick: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "orb_pulse")
    val pulse by infiniteTransition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_scale"
    )
    val dynamicScale = if (phase == VoicePhase.LISTENING) {
        1f + (rmsNormalized * 0.2f)
    } else if (phase != VoicePhase.IDLE) {
        pulse
    } else {
        1f
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(64.dp)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.x, dragAmount.y)
                }
            }
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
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
            border = BorderStroke(1.8.dp, accent),
            shadowElevation = 8.dp,
            modifier = Modifier.size(52.dp)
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
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
private fun ExpandedHudPanel(
    state: VoiceCortexState,
    accent: Color,
    onDrag: (Float, Float) -> Unit,
    onToggleMicOrBargeIn: () -> Unit,
    onStopVoice: () -> Unit,
    onMinimize: () -> Unit,
    onCloseHud: () -> Unit,
    onOpenApp: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = ObsidianVoid.copy(alpha = 0.92f),
        border = BorderStroke(1.2.dp, accent),
        shadowElevation = 12.dp,
        modifier = Modifier
            .widthIn(min = 276.dp, max = 320.dp)
            .pointerInput(Unit) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.x, dragAmount.y)
                }
            }
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "ATHENS HUD",
                        style = MaterialTheme.typography.titleSmall,
                        color = HolographicCyan
                    )
                    StatusPill(label = state.phase.name, color = accent)
                }

                Row {
                    IconButton(onClick = onOpenApp, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = stringResource(R.string.cd_hud_open_app),
                            tint = HolographicCyan,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(onClick = onMinimize, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Default.CloseFullscreen,
                            contentDescription = stringResource(R.string.cd_hud_minimize),
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    IconButton(onClick = onCloseHud, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.cd_hud_close),
                            tint = CrimsonAlert,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = state.activeToolName?.let { "Tool: $it" } ?: state.statusDetail,
                style = MaterialTheme.typography.labelMedium,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            val displayText = when {
                state.errorMessage != null -> state.errorMessage
                state.phase == VoicePhase.LISTENING && state.partialTranscript.isNotBlank() ->
                    "“${state.partialTranscript}”"
                state.activeReplyPreview.isNotBlank() -> state.activeReplyPreview
                state.lastTranscript.isNotBlank() -> "นายท่าน: ${state.lastTranscript}"
                else -> "พร้อมรับคำสั่งเสียงครับนายท่าน"
            }

            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp, max = 140.dp)
                    .background(DeepNavySurface.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                    .padding(10.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = displayText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.errorMessage != null) CrimsonAlert else MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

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
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(primaryLabel)
                }

                if (state.phase != VoicePhase.IDLE && state.phase != VoicePhase.ERROR) {
                    OutlinedButton(
                        onClick = onStopVoice,
                        border = BorderStroke(1.dp, CrimsonAlert),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = stringResource(R.string.cd_stop_generation),
                            tint = CrimsonAlert,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
