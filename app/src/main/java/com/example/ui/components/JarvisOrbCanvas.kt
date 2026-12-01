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
 * Animated futuristic Jarvis Neural Orb rendered with Compose [Canvas].
 * Pulses rhythmically in standby, rotates segmented holographic HUD arcs,
 * and expands voice-reactive radial waveform spikes in real time as you speak.
 */
@Composable
fun JarvisOrbCanvas(
    mode: AssistantMode,
    amplitude: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 248.dp
) {
    val targetColor = when (mode) {
        AssistantMode.STANDBY_WAKE_WORD -> ArcCyan
        AssistantMode.LISTENING_COMMAND -> Color(0xFF3DF5FF)
        AssistantMode.PROCESSING -> PlasmaIndigo
        AssistantMode.SPEAKING -> PulseEmerald
        AssistantMode.INITIALIZING -> PlasmaIndigo
        AssistantMode.MODEL_MISSING, AssistantMode.PAUSED -> AlertAmber
        AssistantMode.ERROR -> SignalCoral
        AssistantMode.OFFLINE -> TextMuted
    }

    val coreColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(420),
        label = "orbCoreColor"
    )

    val smoothedAmp by animateFloatAsState(
        targetValue = amplitude.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.65f, stiffness = 360f),
        label = "orbAmplitude"
    )

    val infinite = rememberInfiniteTransition(label = "jarvisOrbMotion")
    val outerAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "outerRingRotation"
    )
    val innerAngle by infinite.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 7_500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "innerRingRotation"
    )
    val breath by infinite.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.06f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orbBreath"
    )

    val isActive = mode != AssistantMode.OFFLINE && mode != AssistantMode.PAUSED
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .testTag("jarvis_orb_button")
            .semantics {
                contentDescription = if (isActive) {
                    "Jarvis core orb, status ${mode.hudLabel}. Tap to speak a command."
                } else {
                    "Jarvis core orb offline. Tap to start Jarvis assistant."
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

            val pulseFactor = if (isActive) breath + (smoothedAmp * 0.14f) else 0.96f

            // 1. Ambient atmospheric radial glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = if (isActive) 0.30f + (smoothedAmp * 0.22f) else 0.10f),
                        coreColor.copy(alpha = if (isActive) 0.08f else 0.02f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = maxRadius * pulseFactor
                ),
                radius = maxRadius * pulseFactor,
                center = center
            )

            // 2. Outer rotating segmented holographic arc ring
            val outerRadius = maxRadius * 0.84f
            val outerTopLeft = Offset(cx - outerRadius, cy - outerRadius)
            val outerBox = Size(outerRadius * 2f, outerRadius * 2f)
            for (i in 0 until 3) {
                drawArc(
                    color = coreColor.copy(alpha = if (isActive) 0.65f else 0.25f),
                    startAngle = outerAngle + (i * 120f),
                    sweepAngle = 74f,
                    useCenter = false,
                    topLeft = outerTopLeft,
                    size = outerBox,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // 3. Counter-rotating precision inner ring
            val midRadius = maxRadius * 0.68f
            val midTopLeft = Offset(cx - midRadius, cy - midRadius)
            val midBox = Size(midRadius * 2f, midRadius * 2f)
            for (i in 0 until 4) {
                drawArc(
                    color = PlasmaIndigo.copy(alpha = if (isActive) 0.72f else 0.22f),
                    startAngle = innerAngle + (i * 90f),
                    sweepAngle = 44f,
                    useCenter = false,
                    topLeft = midTopLeft,
                    size = midBox,
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // 4. Voice-reactive radial equalizer spikes (36 bars around the core)
            val barCount = 36
            val baseInner = maxRadius * 0.44f
            val dynamicEnergy = when (mode) {
                AssistantMode.LISTENING_COMMAND -> 0.22f + (smoothedAmp * 0.85f)
                AssistantMode.SPEAKING -> 0.35f + ((breath - 0.94f) * 3.0f)
                AssistantMode.STANDBY_WAKE_WORD -> 0.08f + (smoothedAmp * 0.45f)
                AssistantMode.PROCESSING -> 0.20f
                else -> 0.04f
            }

            for (i in 0 until barCount) {
                val angleRad = ((i * (360.0 / barCount)) + (outerAngle * 0.35)) * (PI / 180.0)
                val waveHarmonic = (sin((i * 0.75) + (outerAngle * 0.08)).toFloat() + 1f) * 0.5f
                val spikeLen = (maxRadius * 0.19f) * dynamicEnergy * (0.45f + 0.55f * waveHarmonic)
                val start = Offset(
                    x = cx + (baseInner * cos(angleRad)).toFloat(),
                    y = cy + (baseInner * sin(angleRad)).toFloat()
                )
                val end = Offset(
                    x = cx + ((baseInner + spikeLen) * cos(angleRad)).toFloat(),
                    y = cy + ((baseInner + spikeLen) * sin(angleRad)).toFloat()
                )
                drawLine(
                    color = coreColor.copy(alpha = if (isActive) 0.85f else 0.25f),
                    start = start,
                    end = end,
                    strokeWidth = 2.5.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }

            // 5. Inner glowing core sphere
            val coreRadius = maxRadius * (0.37f + smoothedAmp * 0.04f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        coreColor.copy(alpha = if (isActive) 0.40f else 0.14f),
                        Color(0xFF0A1630).copy(alpha = 0.92f)
                    ),
                    center = center,
                    radius = coreRadius
                ),
                radius = coreRadius,
                center = center
            )
            drawCircle(
                color = coreColor.copy(alpha = if (isActive) 0.90f else 0.35f),
                radius = coreRadius,
                center = center,
                style = Stroke(width = 1.8.dp.toPx())
            )
        }

        // Center icon & tap prompt inside the orb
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
                modifier = Modifier.size(34.dp)
            )
            Text(
                text = when (mode) {
                    AssistantMode.OFFLINE -> "TAP TO START"
                    AssistantMode.LISTENING_COMMAND -> "SPEAK NOW"
                    AssistantMode.SPEAKING -> "SPEAKING"
                    AssistantMode.PROCESSING -> "THINKING"
                    else -> "TAP TO SPEAK"
                },
                style = MaterialTheme.typography.labelSmall,
                color = coreColor.copy(alpha = 0.9f)
            )
        }
    }
}
