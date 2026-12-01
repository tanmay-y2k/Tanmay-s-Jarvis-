package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.AlertAmber
import com.example.ui.theme.ArcCyan
import com.example.ui.theme.PlasmaIndigo
import com.example.ui.theme.PulseEmerald
import com.example.ui.theme.SignalCoral
import com.example.ui.theme.TextMuted
import com.example.voice.AssistantMode
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lightweight Iron Man-inspired circular listening indicator for THIA.
 * Optimized for entry-level Android devices: uses pure 2D Canvas strokes without expensive blur
 * shaders, and simplifies animation cycles when [batterySaverMode] is enabled.
 */
@Composable
fun JarvisOrbCanvas(
    mode: AssistantMode,
    amplitude: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    batterySaverMode: Boolean = false,
    size: Dp = 228.dp
) {
    val targetColor = when (mode) {
        AssistantMode.STANDBY_WAKE_WORD -> ArcCyan
        AssistantMode.LISTENING_COMMAND -> Color(0xFF3DF5FF)
        AssistantMode.PROCESSING, AssistantMode.INITIALIZING -> PlasmaIndigo
        AssistantMode.SPEAKING -> PulseEmerald
        AssistantMode.MODEL_MISSING, AssistantMode.PAUSED -> AlertAmber
        AssistantMode.ERROR -> SignalCoral
        AssistantMode.OFFLINE -> TextMuted
    }

    val coreColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(350),
        label = "orbCoreColor"
    )

    val smoothedAmp by animateFloatAsState(
        targetValue = amplitude.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.70f, stiffness = 320f),
        label = "orbAmplitude"
    )

    val isActive = mode != AssistantMode.OFFLINE && mode != AssistantMode.PAUSED
    val infinite = rememberInfiniteTransition(label = "thiaOrbMotion")
    val outerAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (batterySaverMode) 18_000 else 11_000,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "outerRingRotation"
    )
    val innerAngle by infinite.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (batterySaverMode) 14_000 else 7_000,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "innerRingRotation"
    )
    val breath by infinite.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbBreath"
    )

    val interactionSource = remember { MutableInteractionSource() }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .testTag("jarvis_orb_button")
            .semantics {
                contentDescription = if (isActive) {
                    "Thia core orb, phase ${mode.corePhase}. Tap to speak a command."
                } else {
                    "Thia core orb offline. Tap to start assistant."
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
    ) {
        Canvas(modifier = Modifier.size(size)) {
            val cx = this.size.width / 2f
            val cy = this.size.height / 2f
            val center = Offset(cx, cy)
            val maxRadius = minOf(cx, cy)
            val pulse = if (isActive) breath + (smoothedAmp * 0.12f) else 0.96f

            // 1. Ambient radial glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = if (isActive) 0.28f + smoothedAmp * 0.20f else 0.08f),
                        coreColor.copy(alpha = if (isActive) 0.07f else 0.02f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = maxRadius * pulse
                ),
                radius = maxRadius * pulse,
                center = center
            )

            // 2. Outer rotating HUD segments
            val outerRadius = maxRadius * 0.85f
            val outerTopLeft = Offset(cx - outerRadius, cy - outerRadius)
            val outerBox = Size(outerRadius * 2f, outerRadius * 2f)
            val rotOuter = if (isActive) outerAngle else 0f
            for (i in 0 until 3) {
                drawArc(
                    color = coreColor.copy(alpha = if (isActive) 0.70f else 0.24f),
                    startAngle = rotOuter + (i * 120f),
                    sweepAngle = 72f,
                    useCenter = false,
                    topLeft = outerTopLeft,
                    size = outerBox,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // 3. Counter-rotating inner precision ring
            val midRadius = maxRadius * 0.69f
            val midTopLeft = Offset(cx - midRadius, cy - midRadius)
            val midBox = Size(midRadius * 2f, midRadius * 2f)
            val rotInner = if (isActive) innerAngle else 0f
            for (i in 0 until 4) {
                drawArc(
                    color = PlasmaIndigo.copy(alpha = if (isActive) 0.72f else 0.20f),
                    startAngle = rotInner + (i * 90f),
                    sweepAngle = 42f,
                    useCenter = false,
                    topLeft = midTopLeft,
                    size = midBox,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // 4. Lightweight radial bars (fewer bars in battery-saver mode)
            val barCount = if (batterySaverMode) 18 else 30
            val baseInner = maxRadius * 0.45f
            val dynamicEnergy = when (mode) {
                AssistantMode.LISTENING_COMMAND -> 0.24f + (smoothedAmp * 0.82f)
                AssistantMode.SPEAKING -> 0.34f + ((breath - 0.95f) * 3.0f)
                AssistantMode.STANDBY_WAKE_WORD -> 0.08f + (smoothedAmp * 0.42f)
                AssistantMode.PROCESSING -> 0.22f
                else -> 0.04f
            }

            for (i in 0 until barCount) {
                val angleRad = ((i * (360.0 / barCount)) + (rotOuter * 0.25)) * (PI / 180.0)
                val harmonic = (sin((i * 0.8) + (rotOuter * 0.06)).toFloat() + 1f) * 0.5f
                val spikeLen = (maxRadius * 0.18f) * dynamicEnergy * (0.45f + 0.55f * harmonic)
                drawLine(
                    color = coreColor.copy(alpha = if (isActive) 0.85f else 0.22f),
                    start = Offset(
                        x = cx + (baseInner * cos(angleRad)).toFloat(),
                        y = cy + (baseInner * sin(angleRad)).toFloat()
                    ),
                    end = Offset(
                        x = cx + ((baseInner + spikeLen) * cos(angleRad)).toFloat(),
                        y = cy + ((baseInner + spikeLen) * sin(angleRad)).toFloat()
                    ),
                    strokeWidth = 2.4.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // 5. Inner core sphere
            val coreRadius = maxRadius * (0.37f + smoothedAmp * 0.035f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = if (isActive) 0.38f else 0.12f),
                        Color(0xFF0A1630).copy(alpha = 0.94f)
                    ),
                    center = center,
                    radius = coreRadius
                ),
                radius = coreRadius,
                center = center
            )
            drawCircle(
                color = coreColor.copy(alpha = if (isActive) 0.92f else 0.34f),
                radius = coreRadius,
                center = center,
                style = Stroke(width = 1.8.dp.toPx())
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val icon = when (mode) {
                AssistantMode.LISTENING_COMMAND, AssistantMode.SPEAKING -> Icons.Filled.GraphicEq
                AssistantMode.OFFLINE -> Icons.Filled.PowerSettingsNew
                AssistantMode.PAUSED -> Icons.Filled.MicOff
                else -> Icons.Filled.Mic
            }
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = coreColor,
                modifier = Modifier.size(32.dp)
            )
            Text(
                text = when (mode) {
                    AssistantMode.OFFLINE -> "TAP TO START"
                    AssistantMode.LISTENING_COMMAND -> "SPEAK NOW"
                    AssistantMode.SPEAKING -> "SPEAKING"
                    AssistantMode.PROCESSING -> "PROCESSING"
                    AssistantMode.PAUSED -> "MIC MUTED"
                    else -> "SAY \"THIA\""
                },
                style = MaterialTheme.typography.labelSmall,
                color = coreColor.copy(alpha = 0.92f)
            )
        }
    }
}

/**
 * Lightweight horizontal audio waveform bar visualizer reactive to live microphone amplitude.
 */
@Composable
fun AudioWaveformBar(
    mode: AssistantMode,
    amplitude: Float,
    batterySaverMode: Boolean = false,
    modifier: Modifier = Modifier
) {
    val barColor = when (mode) {
        AssistantMode.LISTENING_COMMAND -> ArcCyan
        AssistantMode.SPEAKING -> PulseEmerald
        AssistantMode.PROCESSING -> PlasmaIndigo
        AssistantMode.STANDBY_WAKE_WORD -> ArcCyan.copy(alpha = 0.55f)
        else -> TextMuted.copy(alpha = 0.35f)
    }

    val isAnimating = mode == AssistantMode.LISTENING_COMMAND ||
        mode == AssistantMode.SPEAKING ||
        mode == AssistantMode.PROCESSING

    val infinite = rememberInfiniteTransition(label = "waveformPhase")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(if (batterySaverMode) 1_600 else 950, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "waveShift"
    )

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
    ) {
        val barCount = if (batterySaverMode) 17 else 25
        val spacing = size.width / barCount
        val barWidth = (spacing * 0.48f).coerceAtLeast(3.dp.toPx())
        val centerY = size.height / 2f
        val energy = when (mode) {
            AssistantMode.LISTENING_COMMAND -> (0.28f + amplitude * 0.72f).coerceIn(0.25f, 1f)
            AssistantMode.SPEAKING -> 0.65f
            AssistantMode.PROCESSING -> 0.42f
            AssistantMode.STANDBY_WAKE_WORD -> (0.12f + amplitude * 0.4f).coerceIn(0.10f, 0.55f)
            else -> 0.08f
        }

        for (i in 0 until barCount) {
            val centerDist = 1f - (kotlin.math.abs(i - barCount / 2f) / (barCount / 2f))
            val wave = if (isAnimating) {
                (sin(phase + i * 0.65f) * 0.5f + 0.5f)
            } else {
                0.35f
            }
            val h = (size.height * (0.16f + 0.84f * centerDist * energy * (0.35f + 0.65f * wave)))
                .coerceAtLeast(4.dp.toPx())
            val x = i * spacing + (spacing - barWidth) / 2f
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, centerY - h / 2f),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}
