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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.core.voice.GeminiLiveConnectionStatus
import com.example.ui.theme.SpaceGroteskFontFamily
import kotlin.math.sin

val ObsidianBlack = Color(0xFF000000)
val ObsidianSurface = Color(0xFF0D0C0B)
val ObsidianSurfaceElevated = Color(0xFF161412)
val ObsidianToastSurface = Color(0xFF141210)
val ObsidianPopoverSurface = Color(0xFF0F0E0D)
val ObsidianDrawerSurface = Color(0xFF0C0B0A)
val ObsidianGoldPrimary = Color(0xFFD8B992)
val ObsidianGoldLight = Color(0xFFECD5B0)
val ObsidianGoldDeep = Color(0xFFBC9360)
val ObsidianTextPrimary = Color(0xFFEDE0CE)
val ObsidianTextSecondary = Color(0xFF8C7E6D)
val ObsidianReadyGreen = Color(0xFF4ADE80)

/**
 * Full-bleed authentic ATHENS 3D wireframe "A" monogram hero using the exact reference artwork
 * with subtle breathing glow/scale modulation synchronized to voice/listening state.
 */
@Composable
fun AthensHeroMonogramArtwork(
    isActive: Boolean = false,
    modifier: Modifier = Modifier
) {
    val transition = rememberInfiniteTransition(label = "athens_hero_breath")
    val breath by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isActive) 950 else 3200,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "hero_breath_val"
    )
    val scale = if (isActive) 1.01f + 0.03f * breath else 1.00f + 0.012f * breath
    val alpha = if (isActive) 0.92f + 0.08f * breath else 0.88f + 0.12f * breath

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.bg_athens_monogram),
            contentDescription = "ATHENS Monogram",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    this.alpha = alpha
                }
        )
    }
}

/**
 * Crisp miniature flat-top 3D faceted wireframe "A" drawn in Canvas (matches the hero artwork geometry)
 * for use in the Drawer header and compact emblem badges.
 */
@Composable
fun AthensWireframeMonogramCanvas(
    modifier: Modifier = Modifier,
    isActive: Boolean = false,
    strokeDp: Dp = 0.95.dp,
    showRadialGlow: Boolean = false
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
            val glowAlpha = if (isActive) 0.22f + 0.12f * breath else 0.12f + 0.06f * breath
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ObsidianGoldPrimary.copy(alpha = glowAlpha),
                        ObsidianGoldDeep.copy(alpha = glowAlpha * 0.4f),
                        Color.Transparent
                    ),
                    center = Offset(w * 0.5f, h * 0.52f),
                    radius = w.coerceAtLeast(h) * 0.54f
                ),
                radius = w.coerceAtLeast(h) * 0.54f,
                center = Offset(w * 0.5f, h * 0.52f)
            )
        }

        fun pt(nx: Float, ny: Float) = Offset(w * nx, h * ny)

        // Flat-top outer silhouette matching bg_athens_monogram.jpg
        val topL = pt(0.41f, 0.12f)
        val topR = pt(0.59f, 0.12f)
        val midOuterL = pt(0.27f, 0.58f)
        val midOuterR = pt(0.73f, 0.58f)
        val footOuterL = pt(0.14f, 0.88f)
        val footInnerL = pt(0.31f, 0.88f)
        val footOuterR = pt(0.86f, 0.88f)
        val footInnerR = pt(0.69f, 0.88f)

        // Inner triangle & horizontal crossbar
        val innerApex = pt(0.50f, 0.30f)
        val innerL = pt(0.39f, 0.58f)
        val innerR = pt(0.61f, 0.58f)
        val crossBotL = pt(0.37f, 0.70f)
        val crossBotR = pt(0.63f, 0.70f)
        val kneeL = pt(0.32f, 0.63f)
        val kneeR = pt(0.68f, 0.63f)

        val primaryAlpha = if (isActive) 0.90f + 0.10f * breath else 0.82f + 0.12f * breath
        val primaryGold = ObsidianGoldPrimary.copy(alpha = primaryAlpha)
        val softGold = ObsidianGoldPrimary.copy(alpha = primaryAlpha * 0.58f)
        val highlightGold = ObsidianGoldLight.copy(alpha = primaryAlpha * 0.96f)

        fun edge(a: Offset, b: Offset, color: Color = primaryGold, widthMul: Float = 1f) {
            drawLine(
                color = color,
                start = a,
                end = b,
                strokeWidth = strokePx * widthMul,
                cap = StrokeCap.Round
            )
        }

        // Flat top bar & outer legs
        edge(topL, topR, highlightGold, 1.15f)
        edge(topL, footOuterL, highlightGold, 1.1f)
        edge(topR, footOuterR, highlightGold, 1.1f)

        // Flat horizontal feet
        edge(footOuterL, footInnerL, highlightGold, 1.1f)
        edge(footOuterR, footInnerR, highlightGold, 1.1f)

        // Inner leg edges & lower crossbar
        edge(footInnerL, crossBotL, highlightGold, 1.05f)
        edge(crossBotL, crossBotR, highlightGold, 1.05f)
        edge(crossBotR, footInnerR, highlightGold, 1.05f)

        // Inner aperture triangle
        edge(innerApex, innerL, highlightGold, 1.05f)
        edge(innerL, innerR, highlightGold, 1.05f)
        edge(innerR, innerApex, highlightGold, 1.05f)

        // Faceted 3D diagonal struts matching reference geometry
        edge(topL, innerApex, softGold, 0.9f)
        edge(topR, innerApex, softGold, 0.9f)
        edge(topL, innerL, softGold, 0.85f)
        edge(topR, innerR, softGold, 0.85f)
        edge(midOuterL, kneeL, softGold, 0.85f)
        edge(midOuterR, kneeR, softGold, 0.85f)
        edge(kneeL, innerL, softGold, 0.85f)
        edge(kneeR, innerR, softGold, 0.85f)
        edge(kneeL, crossBotL, softGold, 0.85f)
        edge(kneeR, crossBotR, softGold, 0.85f)
        edge(kneeL, kneeR, softGold, 0.85f)
        edge(kneeL, footOuterL, softGold, 0.8f)
        edge(kneeR, footOuterR, softGold, 0.8f)
    }
}

/**
 * Iconic ATHENS Space Invader emblem used in the top-right 44.dp HUD toggle button
 * and beside the Founder label in the Navigation Drawer footer.
 */
@Composable
fun AthensInvaderIcon(
    modifier: Modifier = Modifier.size(22.dp),
    tint: Color = Color(0xFFD8B992)
) {
    Canvas(modifier = modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val stroke = Stroke(
            width = 1.6.dp.toPx(),
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )

        // เสาอากาศซ้าย-ขวา
        drawLine(tint, Offset(7.5f * sx, 5.2f * sy), Offset(9.5f * sx, 8.2f * sy), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(tint, Offset(16.5f * sx, 5.2f * sy), Offset(14.5f * sx, 8.2f * sy), strokeWidth = stroke.width, cap = StrokeCap.Round)

        // โครงตัว + แขนข้าง (Space Invader)
        val body = Path().apply {
            moveTo(8.2f * sx, 8.2f * sy)
            lineTo(15.8f * sx, 8.2f * sy)
            lineTo(17.5f * sx, 10.6f * sy)
            lineTo(19.6f * sx, 11.4f * sy)
            lineTo(20.2f * sx, 15.2f * sy)
            lineTo(18.2f * sx, 15.2f * sy)
            lineTo(17.6f * sx, 13.0f * sy)
            lineTo(16.6f * sx, 15.6f * sy)
            lineTo(7.4f * sx, 15.6f * sy)
            lineTo(6.4f * sx, 13.0f * sy)
            lineTo(5.8f * sx, 15.2f * sy)
            lineTo(3.8f * sx, 15.2f * sy)
            lineTo(4.4f * sx, 11.4f * sy)
            lineTo(6.5f * sx, 10.6f * sy)
            close()
        }
        drawPath(body, color = tint, style = stroke)

        // ขาด้านล่าง 2 ข้าง
        drawLine(tint, Offset(9.2f * sx, 15.8f * sy), Offset(7.8f * sx, 18.4f * sy), strokeWidth = stroke.width, cap = StrokeCap.Round)
        drawLine(tint, Offset(14.8f * sx, 15.8f * sy), Offset(16.2f * sx, 18.4f * sy), strokeWidth = stroke.width, cap = StrokeCap.Round)

        // ตา 2 ข้าง
        drawCircle(tint, radius = 1.15f * sx, center = Offset(9.6f * sx, 11.9f * sy), style = stroke)
        drawCircle(tint, radius = 1.15f * sx, center = Offset(14.4f * sx, 11.9f * sy), style = stroke)
    }
}

/**
 * Custom symmetric ATHENS Sentinel / Athena Owl Crest emblem.
 */
@Composable
fun AthensSentinelEmblemCanvas(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokePx = (size.minDimension * 0.085f).coerceAtLeast(1.3f)

        // Central crest / owl-sentinel mask silhouette
        val maskPath = Path().apply {
            moveTo(w * 0.50f, h * 0.14f) // central crown peak
            lineTo(w * 0.62f, h * 0.28f)
            lineTo(w * 0.78f, h * 0.24f) // right crest ear
            lineTo(w * 0.82f, h * 0.44f)
            lineTo(w * 0.93f, h * 0.52f) // right side wing/ear
            lineTo(w * 0.84f, h * 0.66f)
            lineTo(w * 0.72f, h * 0.76f)
            lineTo(w * 0.50f, h * 0.86f) // chin point
            lineTo(w * 0.28f, h * 0.76f)
            lineTo(w * 0.16f, h * 0.66f)
            lineTo(w * 0.07f, h * 0.52f) // left side wing/ear
            lineTo(w * 0.18f, h * 0.44f)
            lineTo(w * 0.22f, h * 0.24f) // left crest ear
            lineTo(w * 0.38f, h * 0.28f)
            close()
        }

        drawPath(
            path = maskPath,
            color = tint.copy(alpha = 0.20f)
        )
        drawPath(
            path = maskPath,
            color = tint,
            style = Stroke(
                width = strokePx,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        // Two crisp symmetric eyes
        val eyeRadius = size.minDimension * 0.075f
        drawCircle(
            color = tint,
            radius = eyeRadius,
            center = Offset(w * 0.37f, h * 0.50f)
        )
        drawCircle(
            color = tint,
            radius = eyeRadius,
            center = Offset(w * 0.63f, h * 0.50f)
        )

        // Minimal central beak/node bar
        drawLine(
            color = tint,
            start = Offset(w * 0.50f, h * 0.56f),
            end = Offset(w * 0.50f, h * 0.69f),
            strokeWidth = strokePx,
            cap = StrokeCap.Round
        )
    }
}

/**
 * Clean minimalist vertical Memory Vault icon matching both the Action Popover "Memory" item
 * and the Drawer "Memory Vault" row.
 */
@Composable
fun MemoryVaultIconCanvas(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokePx = (size.minDimension * 0.08f).coerceAtLeast(1.3f)

        // Outer rounded capsule/book frame
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.18f, h * 0.12f),
            size = Size(w * 0.64f, h * 0.76f),
            cornerRadius = CornerRadius(w * 0.14f, w * 0.14f),
            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        // Top header ridge
        drawLine(
            color = tint,
            start = Offset(w * 0.34f, h * 0.34f),
            end = Offset(w * 0.66f, h * 0.34f),
            strokeWidth = strokePx,
            cap = StrokeCap.Round
        )
        // Middle data line
        drawLine(
            color = tint,
            start = Offset(w * 0.34f, h * 0.52f),
            end = Offset(w * 0.66f, h * 0.52f),
            strokeWidth = strokePx,
            cap = StrokeCap.Round
        )
        // Lower short line
        drawLine(
            color = tint,
            start = Offset(w * 0.34f, h * 0.69f),
            end = Offset(w * 0.54f, h * 0.69f),
            strokeWidth = strokePx,
            cap = StrokeCap.Round
        )
    }
}

/**
 * Geometric vertical waveform bars used in both the metallic gold Live Voice button (5 bars)
 * and the Fullscreen Live Voice Orb (7 slender bars).
 */
@Composable
fun GoldenWaveformBars(
    amplitude: Float,
    barColor: Color,
    modifier: Modifier = Modifier,
    animateIdleWave: Boolean = false,
    barCount: Int = 5,
    barWidthDp: Dp? = null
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
        val step = if (barCount > 1) size.width / barCount else size.width
        val computedBarWidth = barWidthDp?.toPx()?.coerceAtMost(step * 0.68f)
            ?: (size.width / (barCount * 2.15f - 1.15f))
        val totalBarsSpan = computedBarWidth * barCount
        val gap = if (barCount > 1) {
            ((size.width - totalBarsSpan) / (barCount - 1)).coerceAtLeast(1f)
        } else 0f
        val corner = CornerRadius(computedBarWidth / 2f, computedBarWidth / 2f)
        val centerIdx = (barCount - 1) / 2f

        for (i in 0 until barCount) {
            val distNorm = kotlin.math.abs(i - centerIdx) / centerIdx.coerceAtLeast(1f)
            val baseRatio = when (barCount) {
                7 -> when (i) {
                    0, 6 -> 0.14f
                    1, 5 -> 0.34f
                    2, 4 -> 0.64f
                    else -> 0.96f
                }
                5 -> when (i) {
                    0, 4 -> 0.28f
                    1, 3 -> 0.58f
                    else -> 0.94f
                }
                else -> (1f - distNorm * 0.72f).coerceIn(0.18f, 0.96f)
            }
            val waveMod = if (animateIdleWave) {
                val wave = (sin(phase + i * 0.85f) + 1f) * 0.5f
                val activeBoost = smoothAmp * 0.40f
                (baseRatio * (0.62f + 0.32f * wave) + activeBoost * (1f - distNorm * 0.35f)).coerceIn(0.14f, 1f)
            } else {
                baseRatio
            }
            val barH = (size.height * waveMod).coerceAtLeast(computedBarWidth)
            val x = i * (computedBarWidth + gap)
            val y = (size.height - barH) / 2f
            val barAlpha = if (barCount == 7 && (i == 0 || i == 6)) 0.60f else 1f
            drawRoundRect(
                color = barColor.copy(alpha = barColor.alpha * barAlpha),
                topLeft = Offset(x, y),
                size = Size(computedBarWidth, barH),
                cornerRadius = corner
            )
        }
    }
}

/**
 * State 4: Fullscreen ATHENS LIVE VOICE overlay matching the ultra-clean Obsidian Gold design
 * (subtle halo orb, 7 slender golden waveform bars, ATHENS LIVE VOICE label, and pill close button).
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
            .background(ObsidianBlack.copy(alpha = 0.96f))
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
                modifier = Modifier.size(188.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val glowAlpha = 0.12f + 0.11f * effectiveAmp
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                ObsidianGoldPrimary.copy(alpha = glowAlpha),
                                ObsidianGoldDeep.copy(alpha = glowAlpha * 0.30f),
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
                        .size(126.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    Color(0xFF15120E),
                                    Color(0xFF0A0908)
                                )
                            )
                        )
                        .border(
                            width = 0.85.dp,
                            color = ObsidianGoldPrimary.copy(alpha = 0.26f + 0.24f * effectiveAmp),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    GoldenWaveformBars(
                        amplitude = effectiveAmp,
                        barColor = ObsidianGoldPrimary,
                        animateIdleWave = true,
                        barCount = 7,
                        barWidthDp = 2.2.dp,
                        modifier = Modifier
                            .width(46.dp)
                            .height(34.dp)
                            .testTag("live_voice_orb_waveform")
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "ATHENS LIVE VOICE",
                color = Color(0xFFA09484),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 2.8.sp,
                fontFamily = SpaceGroteskFontFamily
            )

            // Only show secondary status line during active connection/error/transcription
            val transientCaption = when {
                liveStatus == GeminiLiveConnectionStatus.Connecting -> "กำลังเชื่อมต่อเสียงสด..."
                liveStatus == GeminiLiveConnectionStatus.Error -> statusSubtitle.ifBlank { "กำลังเชื่อมต่อใหม่..." }
                statusSubtitle.isNotBlank() -> statusSubtitle
                else -> null
            }
            if (transientCaption != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = transientCaption,
                    color = ObsidianTextSecondary,
                    fontSize = 11.sp,
                    maxLines = 2
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            OutlinedButton(
                onClick = onClose,
                shape = RoundedCornerShape(50),
                border = BorderStroke(0.9.dp, ObsidianGoldPrimary.copy(alpha = 0.24f)),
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
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}
