package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.platform.testTag
import com.example.data.local.ProtocolEntity
import com.example.core.voice.GeminiLiveConnectionStatus
import com.example.core.voice.GeminiLiveSessionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin

// Luxury Minimalist Dark Palette (Obsidian & Champagne Gold)
private val ObsidianMatte = Color(0xFF0D0D10)
private val CharcoalPill = Color(0xFF17171D)
private val ChampagneGold = Color(0xFFD4C3A3)
private val ChampagneGoldDim = Color(0xFF9E8F74)
private val ChampagneGoldTint = Color(0xFF3A3124)
private val OrbCyan = Color(0xFF4FE3F5)
private val OrbEmerald = Color(0xFF52E5A8)
private val OrbAmberGlow = Color(0xFFE6C896)
private val OrbCrimson = Color(0xFFFF5A6E)
private val OrbInterrupted = Color(0xFFFF9B54)
private val TextPrimaryLight = Color(0xFFF3F1EC)
private val TextMutedLabel = Color(0xFF8B8A92)

@Immutable
data class OrbDashboardState(
    val networkBars: Int = 4,
    val networkLabel: String = "5G",
    val latencyMs: Long = 0L,
    val bottomLeftTitle: String = "BATTERY",
    val bottomLeftValue: String = "--%",
    val modelName: String = "gemini-3.5-flash-lite",
    val apiStatus: String = "Secured",
    val ramPercent: Int = 0,
    val statusTitle: String = "Ready to assist.",
    val statusSubtitle: String = "System: AI Voice Engine",
    val isListening: Boolean = false,
    val isThinking: Boolean = false,
    val isSpeaking: Boolean = false,
    val isError: Boolean = false,
    val rmsNormalized: Float = 0f,
    val isAmbientActive: Boolean = false,
    val isHudVisible: Boolean = false,
    val liveSessionState: GeminiLiveSessionState = GeminiLiveSessionState(),
    val liveMicAmplitude: Float = 0f
)

/**
 * Luxury Minimalist Main Dashboard for ATHENS v3.0.
 * Self-contained UI component — wire real state from AthensViewModel inside DashboardScreen.kt.
 */
@Composable
fun AthensOrbDashboard(
    state: OrbDashboardState,
    onOrbClick: () -> Unit,
    onToggleAmbient: () -> Unit,
    onToggleHud: () -> Unit,
    onToggleLiveSession: () -> Unit = {},
    quickProtocols: List<ProtocolEntity> = emptyList(),
    activeProtocolId: String? = null,
    protocolFeedback: String? = null,
    onRunProtocol: (String) -> Unit = {},
    onDismissProtocolFeedback: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val liveStatus = state.liveSessionState.status
    val activeAccent = when {
        liveStatus == GeminiLiveConnectionStatus.Connecting -> OrbCyan
        liveStatus == GeminiLiveConnectionStatus.Listening -> OrbEmerald
        liveStatus == GeminiLiveConnectionStatus.Speaking -> ChampagneGold
        liveStatus == GeminiLiveConnectionStatus.Interrupted -> OrbInterrupted
        liveStatus == GeminiLiveConnectionStatus.Error || state.isError -> OrbCrimson
        state.isListening -> OrbEmerald
        state.isThinking -> OrbAmberGlow
        state.isSpeaking -> OrbCyan
        else -> ChampagneGold
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianMatte)
    ) {
        // Subtle ambient radial glow behind the orb
        Canvas(modifier = Modifier.fillMaxSize()) {
            val orbCenter = Offset(size.width * 0.5f, size.height * 0.43f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        activeAccent.copy(alpha = 0.09f),
                        OrbCyan.copy(alpha = 0.03f),
                        Color.Transparent
                    ),
                    center = orbCenter,
                    radius = size.width * 0.65f
                ),
                radius = size.width * 0.65f,
                center = orbCenter
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.weight(0.9f))

            // Middle Hero Section: Left Telemetry | Holographic Orb | Right Telemetry
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Left Telemetry Column
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 6.dp),
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    TelemetryBlock(
                        label = "NETWORK:",
                        value = buildSignalBarString(state.networkBars),
                        alignEnd = false
                    )
                    TelemetryBlock(
                        label = "LATENCY:",
                        value = if (state.latencyMs > 0L) "${state.latencyMs}ms" else "--ms",
                        alignEnd = false
                    )
                    TelemetryBlock(
                        label = "${state.bottomLeftTitle}:",
                        value = state.bottomLeftValue,
                        alignEnd = false
                    )
                }

                // Center Interactive Holographic Voice Orb
                HolographicVoiceOrb(
                    isListening = state.isListening || liveStatus == GeminiLiveConnectionStatus.Listening,
                    isThinking = state.isThinking || liveStatus == GeminiLiveConnectionStatus.Connecting,
                    isSpeaking = state.isSpeaking || liveStatus == GeminiLiveConnectionStatus.Speaking,
                    isError = state.isError || liveStatus == GeminiLiveConnectionStatus.Error,
                    rmsNormalized = when (liveStatus) {
                        GeminiLiveConnectionStatus.Listening -> state.liveMicAmplitude
                        GeminiLiveConnectionStatus.Speaking -> state.liveSessionState.outputAmplitude
                        else -> state.rmsNormalized
                    },
                    liveStatus = liveStatus,
                    orbSize = 176.dp,
                    onClick = onOrbClick
                )

                // Right Telemetry Column
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 6.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    TelemetryBlock(
                        label = "MODEL:",
                        value = state.modelName.removePrefix("models/"),
                        alignEnd = true
                    )
                    TelemetryBlock(
                        label = "API CALL:",
                        value = state.apiStatus,
                        alignEnd = true
                    )
                    TelemetryBlock(
                        label = "RAM:",
                        value = if (state.ramPercent > 0) "${state.ramPercent}%" else "--%",
                        alignEnd = true
                    )
                }
            }

            Spacer(modifier = Modifier.height(30.dp))

            // Brand Title: ATHENS (Champagne Gold Serif)
            Text(
                text = "ATHENS",
                color = ChampagneGold,
                fontSize = 34.sp,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Normal,
                letterSpacing = 7.sp,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(10.dp))

            // Status Headline
            Text(
                text = state.statusTitle,
                color = if (state.isError) OrbCrimson else TextPrimaryLight,
                fontSize = 18.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.4.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp)
            )

            Spacer(modifier = Modifier.height(6.dp))

            // System Subtitle
            Text(
                text = state.statusSubtitle,
                color = ChampagneGoldDim,
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 0.6.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(modifier = Modifier.weight(1f))

            if (!protocolFeedback.isNullOrBlank()) {
                Surface(
                    onClick = onDismissProtocolFeedback,
                    shape = RoundedCornerShape(12.dp),
                    color = ChampagneGoldTint.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, ChampagneGold.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .padding(bottom = 10.dp)
                        .testTag("dashboard_protocol_feedback")
                ) {
                    Text(
                        text = protocolFeedback,
                        color = TextPrimaryLight,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }

            if (quickProtocols.isNotEmpty()) {
                Text(
                    text = "QUICK PROTOCOLS",
                    color = TextMutedLabel,
                    fontSize = 9.sp,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 1.4.sp
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    quickProtocols.take(5).forEach { protocol ->
                        val isRunning = activeProtocolId == protocol.id
                        MinimalControlPill(
                            label = if (isRunning) "${protocol.name}..." else protocol.name,
                            active = isRunning,
                            activeColor = OrbAmberGlow,
                            onClick = { onRunProtocol(protocol.id) },
                            modifier = Modifier.testTag("quick_protocol_${protocol.id}")
                        )
                    }
                }
            }

            // Minimalist Translucent Action Pills (Ambient & HUD)
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                MinimalControlPill(
                    label = if (state.isAmbientActive) "Ambient: ON" else "Ambient",
                    active = state.isAmbientActive,
                    activeColor = OrbEmerald,
                    onClick = onToggleAmbient
                )
                MinimalControlPill(
                    label = if (state.isHudVisible) "HUD: ON" else "HUD",
                    active = state.isHudVisible,
                    activeColor = ChampagneGold,
                    onClick = onToggleHud
                )
                MinimalControlPill(
                    label = when (liveStatus) {
                        GeminiLiveConnectionStatus.Connecting -> "Live: CONNECTING"
                        GeminiLiveConnectionStatus.Listening -> "Live: LISTENING"
                        GeminiLiveConnectionStatus.Speaking -> "Live: SPEAKING"
                        GeminiLiveConnectionStatus.Interrupted -> "Live: INTERRUPTED"
                        GeminiLiveConnectionStatus.Error -> "Live: ERROR"
                        else -> "Live Mode"
                    },
                    active = liveStatus != GeminiLiveConnectionStatus.Disconnected,
                    activeColor = activeAccent,
                    onClick = onToggleLiveSession
                )
            }
        }
    }
}

@Composable
private fun TelemetryBlock(
    label: String,
    value: String,
    alignEnd: Boolean
) {
    Column(
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start
    ) {
        Text(
            text = label,
            color = TextMutedLabel,
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 0.8.sp,
            maxLines = 1,
            softWrap = false
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            color = TextPrimaryLight.copy(alpha = 0.90f),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            textAlign = if (alignEnd) TextAlign.End else TextAlign.Start,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MinimalControlPill(
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (active) ChampagneGoldTint.copy(alpha = 0.65f) else CharcoalPill.copy(alpha = 0.85f),
        border = BorderStroke(
            width = 1.dp,
            color = if (active) activeColor.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.08f)
        ),
        modifier = modifier.minimumInteractiveComponentSize()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(if (active) activeColor else TextMutedLabel.copy(alpha = 0.5f))
            )
            Text(
                text = label,
                color = if (active) TextPrimaryLight else ChampagneGoldDim,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.4.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
fun HolographicVoiceOrb(
    isListening: Boolean,
    isThinking: Boolean,
    isSpeaking: Boolean,
    isError: Boolean,
    rmsNormalized: Float,
    orbSize: Dp = 176.dp,
    onClick: () -> Unit,
    liveStatus: GeminiLiveConnectionStatus? = null
) {
    val infiniteTransition = rememberInfiniteTransition(label = "athens_orb")

    val rotationSlow by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isThinking) 4500 else 14000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_rot_slow"
    )

    val wavePhase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isListening || isSpeaking) 1400 else 3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_wave_phase"
    )

    val breathe by infiniteTransition.animateFloat(
        initialValue = 0.97f,
        targetValue = 1.03f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_breathe"
    )

    val smoothRms by animateFloatAsState(
        targetValue = rmsNormalized.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 120),
        label = "orb_rms"
    )

    val dynamicScale = when {
        isListening -> 1f + (smoothRms * 0.14f)
        isSpeaking -> 1.01f + (0.025f * ((sin(wavePhase) + 1f) * 0.5f)) + (smoothRms * 0.04f)
        isThinking -> breathe
        else -> breathe
    }

    val primaryGlow = when {
        isError -> OrbCrimson
        liveStatus == GeminiLiveConnectionStatus.Interrupted -> OrbInterrupted
        liveStatus == GeminiLiveConnectionStatus.Speaking -> ChampagneGold
        liveStatus == GeminiLiveConnectionStatus.Listening -> OrbEmerald
        else -> OrbCyan
    }
    val secondaryGlow = when {
        isError -> OrbCrimson.copy(alpha = 0.6f)
        liveStatus == GeminiLiveConnectionStatus.Interrupted -> OrbInterrupted.copy(alpha = 0.65f)
        liveStatus == GeminiLiveConnectionStatus.Speaking -> ChampagneGold.copy(alpha = 0.68f)
        else -> OrbEmerald
    }
    val warmGlow = if (isError) OrbCrimson.copy(alpha = 0.45f) else ChampagneGold

    val interactionSource = remember { MutableInteractionSource() }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(orbSize)
            .scale(dynamicScale)
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val radius = size.minDimension * 0.44f
            val center = Offset(size.width / 2f, size.height / 2f)

            // 1. Soft outer halo
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        primaryGlow.copy(alpha = 0.24f),
                        warmGlow.copy(alpha = 0.12f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = size.minDimension * 0.50f
                ),
                radius = size.minDimension * 0.50f,
                center = center
            )

            // 2. Sphere interior clipped
            val spherePath = Path().apply {
                addOval(
                    androidx.compose.ui.geometry.Rect(
                        center = center,
                        radius = radius
                    )
                )
            }

            clipPath(spherePath) {
                // Deep glass sphere base
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF152530),
                            Color(0xFF0E151C),
                            ObsidianMatte
                        ),
                        center = Offset(center.x - radius * 0.15f, center.y - radius * 0.15f),
                        radius = radius * 1.15f
                    ),
                    radius = radius,
                    center = center
                )

                // Rotating holographic aurora rings inside the sphere
                rotate(degrees = rotationSlow, pivot = center) {
                    drawOval(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                primaryGlow.copy(alpha = 0.48f),
                                secondaryGlow.copy(alpha = 0.35f),
                                Color.Transparent
                            )
                        ),
                        topLeft = Offset(center.x - radius * 0.92f, center.y - radius * 0.56f),
                        size = Size(radius * 1.84f, radius * 1.12f),
                        style = Stroke(width = 3.2.dp.toPx()),
                        blendMode = BlendMode.Screen
                    )
                }

                rotate(degrees = -rotationSlow * 0.75f + 42f, pivot = center) {
                    drawOval(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.Transparent,
                                secondaryGlow.copy(alpha = 0.42f),
                                warmGlow.copy(alpha = 0.55f)
                            )
                        ),
                        topLeft = Offset(center.x - radius * 0.85f, center.y - radius * 0.48f),
                        size = Size(radius * 1.70f, radius * 0.96f),
                        style = Stroke(width = 2.6.dp.toPx()),
                        blendMode = BlendMode.Screen
                    )
                }

                // Dynamic horizontal soundwave ribbons across the center
                val amplitudeBoost = when {
                    isListening -> 0.24f + (smoothRms * 0.26f)
                    isSpeaking -> 0.22f + (smoothRms * 0.18f)
                    isThinking -> 0.18f
                    else -> 0.12f
                }

                val waveBrush = Brush.horizontalGradient(
                    colors = listOf(
                        primaryGlow,
                        secondaryGlow,
                        warmGlow
                    ),
                    startX = center.x - radius,
                    endX = center.x + radius
                )

                val steps = 64
                val wavePath1 = Path()
                val wavePath2 = Path()

                for (i in 0..steps) {
                    val t = i.toFloat() / steps.toFloat() // 0..1
                    val x = (center.x - radius) + (t * radius * 2f)
                    // Envelope tapers smoothly to 0 at left and right edges
                    val envelope = sin(t * PI).toFloat()
                    val yOffset1 = sin((t * 4.5f * PI).toFloat() + wavePhase) *
                        radius * amplitudeBoost * envelope
                    val yOffset2 = sin((t * 3.5f * PI).toFloat() - wavePhase * 1.2f) *
                        radius * (amplitudeBoost * 0.75f) * envelope

                    if (i == 0) {
                        wavePath1.moveTo(x, center.y + yOffset1)
                        wavePath2.moveTo(x, center.y + yOffset2)
                    } else {
                        wavePath1.lineTo(x, center.y + yOffset1)
                        wavePath2.lineTo(x, center.y + yOffset2)
                    }
                }

                // Soft glow under the wave
                drawPath(
                    path = wavePath1,
                    brush = waveBrush,
                    alpha = 0.35f,
                    style = Stroke(width = 6.dp.toPx(), cap = StrokeCap.Round),
                    blendMode = BlendMode.Screen
                )
                // Crisp primary wave
                drawPath(
                    path = wavePath1,
                    brush = waveBrush,
                    alpha = 0.95f,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                    blendMode = BlendMode.Screen
                )
                // Counter-wave
                drawPath(
                    path = wavePath2,
                    brush = waveBrush,
                    alpha = 0.70f,
                    style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round),
                    blendMode = BlendMode.Screen
                )

                // Center core sparkle line
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = 0.75f),
                            Color.Transparent
                        ),
                        startX = center.x - radius * 0.85f,
                        endX = center.x + radius * 0.85f
                    ),
                    start = Offset(center.x - radius * 0.85f, center.y),
                    end = Offset(center.x + radius * 0.85f, center.y),
                    strokeWidth = 1.2.dp.toPx(),
                    blendMode = BlendMode.Screen
                )
            }

            // 3. Glassmorphic outer rim highlight (Cyan top-left -> Champagne Gold bottom-right)
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(
                        primaryGlow.copy(alpha = 0.85f),
                        secondaryGlow.copy(alpha = 0.45f),
                        warmGlow.copy(alpha = 0.90f)
                    ),
                    start = Offset(center.x - radius, center.y - radius),
                    end = Offset(center.x + radius, center.y + radius)
                ),
                radius = radius,
                center = center,
                style = Stroke(width = 1.8.dp.toPx())
            )
        }
    }
}

private fun buildSignalBarString(bars: Int): String {
    val clamped = bars.coerceIn(0, 5)
    val filled = "▪".repeat(clamped)
    val empty = "▫".repeat(5 - clamped)
    return "| $filled$empty |"
}