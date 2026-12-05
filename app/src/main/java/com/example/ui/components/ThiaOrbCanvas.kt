package com.example.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.ui.theme.AlertAmber
import com.example.ui.theme.ArcCyan
import com.example.ui.theme.PlasmaIndigo
import com.example.ui.theme.PulseEmerald
import com.example.ui.theme.SignalCoral
import com.example.ui.theme.TextMuted
import com.example.voice.AssistantMode
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Tracks BOTH [Lifecycle.State.RESUMED] AND [PowerManager.isInteractive] so animations
 * pause completely (0% GPU/CPU) whenever the app is backgrounded OR the screen turns off.
 */
@Composable
private fun rememberIsUiActiveAndScreenOn(): Boolean {
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current

    var isResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var isScreenOn by remember(context) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        mutableStateOf(pm?.isInteractive != false)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, _ ->
            isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            isScreenOn = pm?.isInteractive != false
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        val screenReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> isScreenOn = false
                    Intent.ACTION_SCREEN_ON -> isScreenOn = true
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        runCatching { context.registerReceiver(screenReceiver, filter) }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { context.unregisterReceiver(screenReceiver) }
        }
    }
    return isResumed && isScreenOn
}

/**
 * Ultra-smooth, single-canvas circular listening indicator for THIA (Tanmay's Hands-free Intelligent Assistant).
 *
 * Jank-free & low-end (Snapdragon 435) optimizations:
 * - Uses [drawWithCache] to pre-allocate [Brush], [Stroke], bounding boxes, and unit-circle
 *   trigonometric lookup tables once per size/color change (ZERO per-frame object allocations).
 * - In [liteMode] (ON by default): replaces continuous 60fps infinite transitions with a gentle
 *   low-FPS (~9-10 fps active / ~2 fps standby) stepped pulse with 8 ticks — same futuristic look,
 *   dramatically lower GPU/CPU load.
 * - Suspends all animations automatically when backgrounded OR when the screen is off.
 */
@Composable
fun ThiaOrbCanvas(
    mode: AssistantMode,
    amplitude: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    batterySaverMode: Boolean = false,
    liteMode: Boolean = true,
    size: Dp = 224.dp
) {
    val isUiVisible = rememberIsUiActiveAndScreenOn()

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
        animationSpec = tween(if (liteMode) 180 else 280),
        label = "orbCoreColor"
    )

    val clampedAmp = if (isUiVisible) amplitude.coerceIn(0f, 1f) else 0f
    val smoothedAmp: Float = if (liteMode) {
        clampedAmp
    } else {
        val anim by animateFloatAsState(
            targetValue = clampedAmp,
            animationSpec = spring(dampingRatio = 0.72f, stiffness = 360f),
            label = "orbAmplitude"
        )
        anim
    }

    val isActive = mode != AssistantMode.OFFLINE && mode != AssistantMode.PAUSED
    val shouldAnimate = isActive && isUiVisible

    val outerAngle: Float
    val innerAngle: Float
    val breath: Float
    if (shouldAnimate && liteMode) {
        // Low-FPS stepped animation (~9 fps while active listening/speaking, calm ~2.5 fps in standby)
        var stepPhase by remember { mutableFloatStateOf(0f) }
        val isHighActivity = mode == AssistantMode.LISTENING_COMMAND ||
            mode == AssistantMode.SPEAKING ||
            mode == AssistantMode.PROCESSING
        LaunchedEffect(mode, isHighActivity) {
            val tickMs = if (isHighActivity) 110L else 380L
            val delta = if (isHighActivity) 0.24f else 0.18f
            while (true) {
                delay(tickMs)
                stepPhase = (stepPhase + delta) % (2f * PI.toFloat())
            }
        }
        outerAngle = if (isHighActivity) (stepPhase * 57.3f) % 360f else 0f
        innerAngle = if (isHighActivity) (360f - (stepPhase * 38f) % 360f) else 0f
        breath = 1.0f + sin(stepPhase) * 0.035f
    } else if (shouldAnimate) {
        val infinite = rememberInfiniteTransition(label = "thiaOrbMotion")
        val outerAnim by infinite.animateFloat(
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
        val innerAnim by infinite.animateFloat(
            initialValue = 360f,
            targetValue = 0f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = if (batterySaverMode) 14_000 else 7_500,
                    easing = LinearEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "innerRingRotation"
        )
        val breathAnim by infinite.animateFloat(
            initialValue = 0.96f,
            targetValue = 1.04f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_400, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "orbBreath"
        )
        outerAngle = outerAnim
        innerAngle = innerAnim
        breath = breathAnim
    } else {
        outerAngle = 0f
        innerAngle = 0f
        breath = 1.0f
    }

    val tickCount = when {
        liteMode -> 8
        batterySaverMode -> 10
        else -> 16
    }
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .testTag("thia_orb_button")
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
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    val cx = this.size.width / 2f
                    val cy = this.size.height / 2f
                    val center = Offset(cx, cy)
                    val maxRadius = minOf(cx, cy)

                    val outerRadius = maxRadius * 0.85f
                    val outerTopLeft = Offset(cx - outerRadius, cy - outerRadius)
                    val outerBox = Size(outerRadius * 2f, outerRadius * 2f)

                    val midRadius = maxRadius * 0.69f
                    val midTopLeft = Offset(cx - midRadius, cy - midRadius)
                    val midBox = Size(midRadius * 2f, midRadius * 2f)

                    val baseInner = maxRadius * 0.45f
                    val maxSpike = maxRadius * 0.17f
                    val coreBaseRadius = maxRadius * 0.37f

                    val outerStroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                    val innerStroke = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round)
                    val coreOutlineStroke = Stroke(width = 1.8.dp.toPx())
                    val tickStrokePx = 2.2.dp.toPx()

                    val cosTable = FloatArray(tickCount)
                    val sinTable = FloatArray(tickCount)
                    val stepRad = (2.0 * PI) / tickCount
                    for (i in 0 until tickCount) {
                        val angle = i * stepRad
                        cosTable[i] = cos(angle).toFloat()
                        sinTable[i] = sin(angle).toFloat()
                    }

                    val ambientBrush = Brush.radialGradient(
                        colors = listOf(
                            coreColor.copy(alpha = if (isActive) 0.32f else 0.08f),
                            coreColor.copy(alpha = if (isActive) 0.08f else 0.02f),
                            Color.Transparent
                        ),
                        center = center,
                        radius = maxRadius
                    )
                    val coreBrush = Brush.radialGradient(
                        colors = listOf(
                            coreColor.copy(alpha = if (isActive) 0.36f else 0.12f),
                            Color(0xFF0A1630).copy(alpha = 0.94f)
                        ),
                        center = center,
                        radius = coreBaseRadius * 1.1f
                    )

                    val outerArcColor = coreColor.copy(alpha = if (isActive) 0.72f else 0.24f)
                    val innerArcColor = PlasmaIndigo.copy(alpha = if (isActive) 0.70f else 0.20f)
                    val tickColor = coreColor.copy(alpha = if (isActive) 0.84f else 0.22f)
                    val coreBorderColor = coreColor.copy(alpha = if (isActive) 0.90f else 0.34f)

                    onDrawBehind {
                        val pulse = if (isActive) (breath + smoothedAmp * 0.09f).coerceAtMost(1.0f) else 0.96f

                        // 1. Ambient radial glow
                        drawCircle(
                            brush = ambientBrush,
                            radius = maxRadius * pulse,
                            center = center
                        )

                        // 2. Outer HUD arcs
                        for (i in 0 until 3) {
                            drawArc(
                                color = outerArcColor,
                                startAngle = outerAngle + (i * 120f),
                                sweepAngle = 72f,
                                useCenter = false,
                                topLeft = outerTopLeft,
                                size = outerBox,
                                style = outerStroke
                            )
                        }

                        // 3. Inner precision ring
                        for (i in 0 until 4) {
                            drawArc(
                                color = innerArcColor,
                                startAngle = innerAngle + (i * 90f),
                                sweepAngle = 42f,
                                useCenter = false,
                                topLeft = midTopLeft,
                                size = midBox,
                                style = innerStroke
                            )
                        }

                        // 4. Lightweight precomputed radial ticks
                        val dynamicEnergy = when (mode) {
                            AssistantMode.LISTENING_COMMAND -> 0.28f + (smoothedAmp * 0.72f)
                            AssistantMode.SPEAKING -> 0.36f + ((breath - 0.96f) * 3.5f)
                            AssistantMode.STANDBY_WAKE_WORD -> 0.10f + (smoothedAmp * 0.42f)
                            AssistantMode.PROCESSING -> 0.24f
                            else -> 0.05f
                        }
                        val waveOffset = outerAngle * 0.045f

                        for (i in 0 until tickCount) {
                            val harmonic = if (liteMode) {
                                if (i % 2 == 0) 0.9f else 0.55f
                            } else {
                                (sin(i * 0.9f + waveOffset) + 1f) * 0.5f
                            }
                            val spikeLen = maxSpike * dynamicEnergy * (0.45f + 0.55f * harmonic)
                            val c = cosTable[i]
                            val s = sinTable[i]
                            drawLine(
                                color = tickColor,
                                start = Offset(cx + baseInner * c, cy + baseInner * s),
                                end = Offset(cx + (baseInner + spikeLen) * c, cy + (baseInner + spikeLen) * s),
                                strokeWidth = tickStrokePx,
                                cap = StrokeCap.Round
                            )
                        }

                        // 5. Inner core sphere
                        val coreRadius = coreBaseRadius + (maxRadius * 0.03f * smoothedAmp)
                        drawCircle(
                            brush = coreBrush,
                            radius = coreRadius,
                            center = center
                        )
                        drawCircle(
                            color = coreBorderColor,
                            radius = coreRadius,
                            center = center,
                            style = coreOutlineStroke
                        )
                    }
                }
        )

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
 * Lightweight, allocation-free horizontal audio waveform bar visualizer.
 * Suspends animation automatically when the app is backgrounded or screen is off,
 * and drops to stepped ~9 FPS updates in [liteMode].
 */
@Composable
fun AudioWaveformBar(
    mode: AssistantMode,
    amplitude: Float,
    batterySaverMode: Boolean = false,
    liteMode: Boolean = true,
    modifier: Modifier = Modifier
) {
    val isUiVisible = rememberIsUiActiveAndScreenOn()

    val barColor = when (mode) {
        AssistantMode.LISTENING_COMMAND -> ArcCyan
        AssistantMode.SPEAKING -> PulseEmerald
        AssistantMode.PROCESSING -> PlasmaIndigo
        AssistantMode.STANDBY_WAKE_WORD -> ArcCyan.copy(alpha = 0.55f)
        else -> TextMuted.copy(alpha = 0.35f)
    }

    val isAnimating = isUiVisible && (
        mode == AssistantMode.LISTENING_COMMAND ||
            mode == AssistantMode.SPEAKING ||
            mode == AssistantMode.PROCESSING
        )

    val phase: Float = if (isAnimating && liteMode) {
        var stepped by remember { mutableFloatStateOf(0f) }
        LaunchedEffect(mode) {
            while (true) {
                delay(110L)
                stepped = (stepped + 0.65f) % (2f * PI.toFloat())
            }
        }
        stepped
    } else if (isAnimating) {
        val infinite = rememberInfiniteTransition(label = "waveformPhase")
        val anim by infinite.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(if (batterySaverMode) 1_600 else 1_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "waveShift"
        )
        anim
    } else {
        0f
    }

    val barCount = when {
        liteMode -> 9
        batterySaverMode -> 11
        else -> 15
    }

    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(30.dp)
            .drawWithCache {
                val spacing = size.width / barCount
                val barWidth = (spacing * 0.44f).coerceAtLeast(3.dp.toPx())
                val minHeight = 4.dp.toPx()
                val centerY = size.height / 2f
                val corner = CornerRadius(barWidth / 2f, barWidth / 2f)

                val xPositions = FloatArray(barCount) { i ->
                    i * spacing + (spacing - barWidth) / 2f
                }
                val centerWeights = FloatArray(barCount) { i ->
                    1f - (abs(i - barCount / 2f) / (barCount / 2f))
                }

                onDrawBehind {
                    val energy = when (mode) {
                        AssistantMode.LISTENING_COMMAND -> (0.28f + amplitude * 0.72f).coerceIn(0.25f, 1f)
                        AssistantMode.SPEAKING -> 0.65f
                        AssistantMode.PROCESSING -> 0.42f
                        AssistantMode.STANDBY_WAKE_WORD -> (0.12f + amplitude * 0.42f).coerceIn(0.10f, 0.55f)
                        else -> 0.08f
                    }

                    for (i in 0 until barCount) {
                        val wave = if (isAnimating) {
                            (sin(phase + i * 0.72f) * 0.5f + 0.5f)
                        } else {
                            0.35f
                        }
                        val h = (size.height * (0.16f + 0.84f * centerWeights[i] * energy * (0.35f + 0.65f * wave)))
                            .coerceAtLeast(minHeight)
                        drawRoundRect(
                            color = barColor,
                            topLeft = Offset(xPositions[i], centerY - h / 2f),
                            size = Size(barWidth, h),
                            cornerRadius = corner
                        )
                    }
                }
            }
    )
}
