package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.voice.GeminiLiveConnectionStatus
import com.example.ui.theme.JetBrainsMonoFontFamily
import kotlin.math.sin

val ObsidianBlack = Color(0xFF000000)
val ObsidianSurface = Color(0xFF0F0E0D)
val ObsidianSurfaceElevated = Color(0xFF151311)
val ObsidianToastSurface = Color(0xFF141210)
val ObsidianPopoverSurface = Color(0xFF11100F)
val ObsidianDrawerSurface = Color(0xFF0D0C0B)
val ObsidianGoldPrimary = Color(0xFFD8B992)
val ObsidianGoldLight = Color(0xFFF2DCB8)
val ObsidianGoldDeep = Color(0xFFC59B68)
val ObsidianTextPrimary = Color(0xFFEDE0CE)
val ObsidianTextSecondary = Color(0xFF8C7E6D)
val ObsidianReadyGreen = Color(0xFF4ADE80)

/**
 * 3D Faceted Geometric Wireframe "A" drawn cleanly in Compose Canvas with warm Champagne Gold glow.
 */
@Composable
fun AthensWireframeMonogramCanvas(
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    strokeDp: Dp = 1.25.dp,
    showRadialGlow: Boolean = true
) {
    val transition = rememberInfiniteTransition(label = "obsidian_a_breath")
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isActive) 900 else 2800,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "a_breath_factor"
    )

    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokePx = strokeDp.toPx()

        if (showRadialGlow) {
            val glowAlpha = if (isActive) 0.24f + 0.14f * breath else 0.14f + 0.08f * breath
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ObsidianGoldPrimary.copy(alpha = glowAlpha),
                        ObsidianGoldDeep.copy(alpha = glowAlpha * 0.45f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.54f),
                    radius = w.coerceAtLeast(h) * 0.58f
                ),
                radius = w.coerceAtLeast(h) * 0.58f,
                center = Offset(w * 0.5f, h * 0.54f)
            )
        }

        fun pt(nx: Float, ny: Float) = Offset(w * nx, h * ny)

        // Outer silhouette vertices
        val apexTop = pt(0.50f, 0.12f)
        val apexFront = pt(0.50f, 0.21f)
        val shoulderL = pt(0.39f, 0.34f)
        val shoulderR = pt(0.61f, 0.34f)
        val outerMidL = pt(0.29f, 0.58f)
        val outerMidR = pt(0.71f, 0.58f)
        val footOuterL = pt(0.18f, 0.85f)
        val footSpineL = pt(0.24f, 0.88f)
        val footInnerL = pt(0.30f, 0.85f)
        val footOuterR = pt(0.82f, 0.85f)
        val footSpineR = pt(0.76f, 0.88f)
        val footInnerR = pt(0.70f, 0.85f)

        // Inner triangular cutout & spine vertices
        val innerTop = pt(0.50f, 0.35f)
        val innerL = pt(0.41f, 0.56f)
        val innerR = pt(0.59f, 0.56f)

        // Crossbar lower bevel vertices
        val crossBotL = pt(0.37f, 0.67f)
        val crossCenter = pt(0.50f, 0.615f)
        val crossBotR = pt(0.63f, 0.67f)

        // 3D leg spine nodes
        val spineUpperL = pt(0.42f, 0.38f)
        val spineLowerL = pt(0.33f, 0.60f)
        val spineUpperR = pt(0.58f, 0.38f)
        val spineLowerR = pt(0.67f, 0.60f)

        val primaryAlpha = if (isActive) 0.88f + 0.12f * breath else 0.72f + 0.16f * breath
        val primaryGold = ObsidianGoldPrimary.copy(alpha = primaryAlpha)
        val softGold = ObsidianGoldPrimary.copy(alpha = primaryAlpha * 0.52f)
        val highlightGold = ObsidianGoldLight.copy(alpha = primaryAlpha * 0.92f)

        fun edge(a: Offset, b: Offset, color: Color = primaryGold, widthMul: Float = 1f) {
            drawLine(
                color = color,
                start = a,
                end = b,
                strokeWidth = strokePx * widthMul,
                cap = StrokeCap.Round
            )
        }

        // Primary outer frame
        edge(apexTop, shoulderL, highlightGold, 1.15f)
        edge(shoulderL, outerMidL, highlightGold, 1.1f)
        edge(outerMidL, footOuterL, highlightGold, 1.1f)
        edge(apexTop, shoulderR, highlightGold, 1.15f)
        edge(shoulderR, outerMidR, highlightGold, 1.1f)
        edge(outerMidR, footOuterR, highlightGold, 1.1f)

        // Feet base facets
        edge(footOuterL, footSpineL, highlightGold, 1.05f)
        edge(footSpineL, footInnerL, primaryGold, 1.0f)
        edge(footOuterL, footInnerL, softGold, 0.85f)
        edge(footOuterR, footSpineR, highlightGold, 1.05f)
        edge(footSpineR, footInnerR, primaryGold, 1.0f)
        edge(footOuterR, footInnerR, softGold, 0.85f)

        // Inner legs to crossbar
        edge(footInnerL, crossBotL, highlightGold, 1.05f)
        edge(crossBotL, crossBotR, highlightGold, 1.1f)
        edge(crossBotR, footInnerR, highlightGold, 1.05f)

        // Inner window triangle
        edge(innerTop, innerL, highlightGold, 1.1f)
        edge(innerL, innerR, highlightGold, 1.1f)
        edge(innerR, innerTop, highlightGold, 1.1f)

        // 3D apex & spine ridges
        edge(apexTop, apexFront, primaryGold, 1.0f)
        edge(apexFront, innerTop, primaryGold, 0.95f)
        edge(apexFront, spineUpperL, primaryGold, 0.95f)
        edge(apexFront, spineUpperR, primaryGold, 0.95f)
        edge(shoulderL, apexFront, softGold, 0.85f)
        edge(shoulderR, apexFront, softGold, 0.85f)
        edge(shoulderL, spineUpperL, softGold, 0.85f)
        edge(shoulderR, spineUpperR, softGold, 0.85f)
        edge(spineUpperL, innerTop, softGold, 0.85f)
        edge(spineUpperR, innerTop, softGold, 0.85f)

        // Left leg 3D faceted triangulation
        edge(spineUpperL, innerL, softGold, 0.85f)
        edge(spineUpperL, spineLowerL, primaryGold, 1.0f)
        edge(shoulderL, spineLowerL, softGold, 0.78f)
        edge(outerMidL, spineLowerL, softGold, 0.85f)
        edge(spineLowerL, innerL, softGold, 0.85f)
        edge(spineLowerL, crossBotL, softGold, 0.85f)
        edge(outerMidL, footSpineL, softGold, 0.78f)
        edge(spineLowerL, footSpineL, primaryGold, 0.95f)
        edge(spineLowerL, footInnerL, softGold, 0.78f)
        edge(crossBotL, footSpineL, softGold, 0.75f)

        // Right leg 3D faceted triangulation
        edge(spineUpperR, innerR, softGold, 0.85f)
        edge(spineUpperR, spineLowerR, primaryGold, 1.0f)
        edge(shoulderR, spineLowerR, softGold, 0.78f)
        edge(outerMidR, spineLowerR, softGold, 0.85f)
        edge(spineLowerR, innerR, softGold, 0.85f)
        edge(spineLowerR, crossBotR, softGold, 0.85f)
        edge(outerMidR, footSpineR, softGold, 0.78f)
        edge(spineLowerR, footSpineR, primaryGold, 0.95f)
        edge(spineLowerR, footInnerR, softGold, 0.78f)
        edge(crossBotR, footSpineR, softGold, 0.75f)

        // Crossbar 3D facets
        edge(innerL, crossBotL, softGold, 0.9f)
        edge(innerR, crossBotR, softGold, 0.9f)
        edge(innerL, crossCenter, softGold, 0.85f)
        edge(innerR, crossCenter, softGold, 0.85f)
        edge(crossCenter, crossBotL, softGold, 0.85f)
        edge(crossCenter, crossBotR, softGold, 0.85f)
    }
}

/**
 * Geometric 5-bar waveform icon used in both the metallic gold Live Voice button and the Orb.
 */
@Composable
fun GoldenWaveformBars(
    amplitude: Float,
    barColor: Color,
    modifier: Modifier = Modifier,
    animateIdleWave: Boolean = false,
    barCount: Int = 5
) {
    val transition = rememberInfiniteTransition(label = "waveform_idle")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (Math.PI * 2.0).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "waveform_phase"
    )
    val smoothAmp by animateFloatAsState(
        targetValue = amplitude.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 110),
        label = "smooth_amp"
    )

    Canvas(modifier = modifier) {
        val barWidth = size.width / (barCount * 2f - 1f)
        val corner = CornerRadius(barWidth / 2f, barWidth / 2f)
        val centerIdx = (barCount - 1) / 2f

        for (i in 0 until barCount) {
            val distNorm = kotlin.math.abs(i - centerIdx) / centerIdx.coerceAtLeast(1f)
            val baseRatio = when (barCount) {
                5 -> when (i) {
                    0, 4 -> 0.30f
                    1, 3 -> 0.62f
                    else -> 0.95f
                }
                else -> (1f - distNorm * 0.65f).coerceIn(0.28f, 0.96f)
            }
            val waveMod = if (animateIdleWave) {
                val wave = (sin(phase + i * 0.95f) + 1f) * 0.5f
                val activeBoost = smoothAmp * 0.42f
                (baseRatio * (0.55f + 0.35f * wave) + activeBoost * (1f - distNorm * 0.35f)).coerceIn(0.22f, 1f)
            } else {
                baseRatio
            }
            val barH = (size.height * waveMod).coerceAtLeast(barWidth)
            val x = i * barWidth * 2f
            val y = (size.height - barH) / 2f
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, y),
                size = Size(barWidth, barH),
                cornerRadius = corner
            )
        }
    }
}

/**
 * State 4: Fullscreen ATHENS LIVE VOICE overlay connected to Gemini Live audio session & amplitude.
 */
@Composable
fun AthensLiveVoiceOverlay(
    liveStatus: GeminiLiveConnectionStatus,
    amplitude: Float,
    statusSubtitle: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onClose)

    val transition = rememberInfiniteTransition(label = "live_orb_pulse")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "live_orb_alpha"
    )
    val effectiveAmp = (amplitude.coerceIn(0f, 1f) + 0.14f * pulse).coerceIn(0f, 1f)
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBlack)
            .statusBarsPadding()
            .navigationBarsPadding()
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {}
            )
            .testTag("live_voice_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 24.dp)
        ) {
            Box(
                modifier = Modifier.size(220.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val glowAlpha = 0.16f + 0.14f * effectiveAmp
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                ObsidianGoldPrimary.copy(alpha = glowAlpha),
                                ObsidianGoldDeep.copy(alpha = glowAlpha * 0.35f),
                                Color.Transparent
                            ),
                            center = center,
                            radius = size.minDimension * 0.50f
                        ),
                        radius = size.minDimension * 0.50f,
                        center = center
                    )
                }

                Box(
                    modifier = Modifier
                        .size(138.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    Color(0xFF1A1611),
                                    Color(0xFF0C0B09)
                                )
                            )
                        )
                        .border(
                            width = 1.dp,
                            color = ObsidianGoldPrimary.copy(alpha = 0.36f + 0.25f * effectiveAmp),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    GoldenWaveformBars(
                        amplitude = effectiveAmp,
                        barColor = ObsidianGoldPrimary,
                        animateIdleWave = true,
                        barCount = 5,
                        modifier = Modifier
                            .width(44.dp)
                            .height(44.dp)
                            .testTag("live_voice_orb_waveform")
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Text(
                text = "ATHENS LIVE VOICE",
                color = ObsidianGoldPrimary.copy(alpha = 0.85f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 3.2.sp,
                fontFamily = JetBrainsMonoFontFamily
            )

            val stateLine = when (liveStatus) {
                GeminiLiveConnectionStatus.Connecting -> "CONNECTING..."
                GeminiLiveConnectionStatus.Idle -> "CONNECTED • READY"
                GeminiLiveConnectionStatus.Listening -> "LISTENING"
                GeminiLiveConnectionStatus.Speaking -> "SPEAKING"
                GeminiLiveConnectionStatus.Interrupted -> "BARGE-IN"
                GeminiLiveConnectionStatus.Error -> statusSubtitle.ifBlank { "RECONNECTING" }
                GeminiLiveConnectionStatus.Disconnected -> statusSubtitle.ifBlank { "VOICE READY" }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stateLine,
                color = ObsidianTextSecondary,
                fontSize = 10.sp,
                letterSpacing = 1.6.sp,
                fontFamily = JetBrainsMonoFontFamily
            )

            Spacer(modifier = Modifier.height(24.dp))

            OutlinedButton(
                onClick = onClose,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, ObsidianGoldPrimary.copy(alpha = 0.34f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = ObsidianToastSurface,
                    contentColor = ObsidianTextPrimary
                ),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("close_live_voice_button")
            ) {
                Text(
                    text = "ปิดโหมดเสียง",
                    color = ObsidianTextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}
