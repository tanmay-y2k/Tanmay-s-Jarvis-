package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.data.db.CommandLogEntity
import com.example.music.PlaybackUiState
import com.example.ui.components.AudioWaveformBar
import com.example.ui.components.ThiaOrbCanvas
import com.example.ui.theme.AlertAmber
import com.example.ui.theme.ArcCyan
import com.example.ui.theme.DeepSpace
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.PanelElevated
import com.example.ui.theme.PanelSurface
import com.example.ui.theme.PlasmaIndigo
import com.example.ui.theme.PulseEmerald
import com.example.ui.theme.SignalCoral
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VoidObsidian
import com.example.voice.AssistantMode
import com.example.voice.AssistantRuntimeState
import com.example.voice.LiveAudioTelemetry
import kotlinx.coroutines.flow.StateFlow

/**
 * Smooth, jank-free THIA (Tanmay's Hands-free Intelligent Assistant) futuristic HUD screen.
 *
 * Recomposition isolation:
 * - High-frequency live audio amplitude & partial transcript updates are collected ONLY inside
 *   [OrbAndWaveformSection] and [LiveTranscriptLine], so audio frames NEVER recompose the header,
 *   telemetry strip, buttons, mini-player, chips, input field, or command history.
 */
@Composable
fun ThiaCoreScreen(
    assistantState: AssistantRuntimeState,
    liveAudioFlow: StateFlow<LiveAudioTelemetry>,
    batterySaverMode: Boolean,
    liteMode: Boolean,
    wakeWordEnabled: Boolean,
    playbackState: PlaybackUiState,
    recentLogs: List<CommandLogEntity>,
    onToggleAssistant: () -> Unit,
    onToggleMicPause: () -> Unit,
    onTapOrb: () -> Unit,
    onExecuteTextCommand: (String) -> Unit,
    onOpenNowPlaying: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var typedCommand by remember { mutableStateOf("") }
    var showHistory by remember { mutableStateOf(false) }

    val quickCommands = remember {
        listOf(
            "YouTube kholo",
            "Torch on karo",
            "Aaj ka time kya hai",
            "Battery percentage",
            "Bluetooth on karo",
            "Study mode",
            "Volume thoda kam karo",
            "Nothing"
        )
    }

    val backgroundBrush = remember {
        Brush.verticalGradient(listOf(VoidObsidian, DeepSpace, VoidObsidian))
    }

    val displayedLogs by remember(recentLogs) {
        derivedStateOf { recentLogs.take(10) }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ==================== 1. HEADER & OFFLINE/ONLINE BADGE ====================
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "T.H.I.A",
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary
                )
                Text(
                    text = stringResource(R.string.app_full_name),
                    style = MaterialTheme.typography.labelSmall,
                    color = ArcCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = assistantState.activeWakeEngineLabel.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Surface(
                color = PulseEmerald.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, PulseEmerald.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(999.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Icon(
                        imageVector = if (assistantState.isDeviceOnline) Icons.Filled.Wifi else Icons.Filled.CloudOff,
                        contentDescription = null,
                        tint = PulseEmerald,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = if (assistantState.isDeviceOnline) "LOCAL • NET OK" else "100% OFFLINE",
                        style = MaterialTheme.typography.labelSmall,
                        color = PulseEmerald
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // ==================== 2. HARDWARE TELEMETRY STRIP ====================
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TelemetryBadge(
                icon = Icons.Filled.GraphicEq,
                label = when {
                    !assistantState.isServiceRunning -> "WAKE OFF"
                    !wakeWordEnabled -> "MANUAL ONLY"
                    assistantState.isWakeWordArmed -> "\"THIA\" ARMED"
                    else -> "WAKE IDLE"
                },
                tint = if (assistantState.isServiceRunning && wakeWordEnabled) ArcCyan else TextMuted,
                modifier = Modifier.weight(1f)
            )

            TelemetryBadge(
                icon = if (assistantState.isMicActive) Icons.Filled.Mic else Icons.Filled.MicOff,
                label = if (assistantState.isMicActive) "MIC LIVE" else "MIC IDLE",
                tint = if (assistantState.isMicActive) PulseEmerald else TextMuted,
                modifier = Modifier
                    .weight(1f)
                    .clickable(enabled = assistantState.isServiceRunning, onClick = onToggleMicPause)
            )

            val batteryText = if (assistantState.batteryPercent >= 0) {
                "${assistantState.batteryPercent}%${if (assistantState.isCharging) "+" else ""}"
            } else {
                "BAT --"
            }
            TelemetryBadge(
                icon = if (assistantState.isCharging) Icons.Filled.BatteryChargingFull else Icons.Filled.BatteryStd,
                label = batteryText,
                tint = when {
                    assistantState.batteryPercent in 0..20 -> SignalCoral
                    assistantState.isCharging -> PulseEmerald
                    else -> ArcCyan
                },
                modifier = Modifier.weight(0.85f)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ==================== 3. 3-PHASE ASSISTANT STATE PILL BAR ====================
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(PanelSurface)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            val phase = assistantState.mode.corePhase
            PhaseSegment(
                label = "STANDBY",
                active = phase == "STANDBY",
                activeColor = if (assistantState.isServiceRunning) ArcCyan else TextMuted,
                modifier = Modifier.weight(1f)
            )
            PhaseSegment(
                label = "LISTENING",
                active = phase == "LISTENING",
                activeColor = Color(0xFF3DF5FF),
                modifier = Modifier.weight(1f)
            )
            PhaseSegment(
                label = "PROCESSING",
                active = phase == "PROCESSING",
                activeColor = PlasmaIndigo,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        // ==================== 4. ISOLATED ORB + WAVEFORM (ONLY THIS RECOMPOSES ON AUDIO FRAMES) ====================
        OrbAndWaveformSection(
            mode = assistantState.mode,
            liveAudioFlow = liveAudioFlow,
            batterySaverMode = batterySaverMode,
            liteMode = liteMode,
            onTapOrb = onTapOrb
        )

        Text(
            text = assistantState.statusDetail,
            style = MaterialTheme.typography.labelMedium,
            color = if (assistantState.mode == AssistantMode.ERROR || assistantState.mode == AssistantMode.MODEL_MISSING) {
                AlertAmber
            } else {
                ArcCyan
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .padding(top = 4.dp)
                .clickable(onClick = onOpenSettings)
        )

        Spacer(modifier = Modifier.height(12.dp))

        // ==================== 5. TRANSCRIPT & CONVERSATIONAL RESPONSE CARD ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelSurface),
            border = BorderStroke(1.dp, HairlineBorder),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "VOICE TRANSCRIPT",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextMuted
                    )
                    Text(
                        text = assistantState.activeSpeechEngineLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = ArcCyan.copy(alpha = 0.8f)
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))

                // Isolated leaf composable so partial transcript updates never recompose the outer card
                LiveTranscriptLine(
                    lastFinalTranscript = assistantState.lastFinalTranscript,
                    liveAudioFlow = liveAudioFlow
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "THIA RESPONSE",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = assistantState.lastAssistantReply,
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextSecondary,
                    modifier = Modifier.testTag("thia_response_text")
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ==================== 6. PRIMARY CONTROLS (START/STOP + LISTEN + PRIVACY MUTE) ====================
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onToggleAssistant,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (assistantState.isServiceRunning) SignalCoral else ArcCyan,
                    contentColor = VoidObsidian
                ),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .weight(1.3f)
                    .height(52.dp)
                    .testTag("toggle_assistant_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.PowerSettingsNew,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (assistantState.isServiceRunning) "Stop Thia" else "Start Thia",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            if (assistantState.isServiceRunning) {
                OutlinedButton(
                    onClick = onTapOrb,
                    border = BorderStroke(1.dp, ArcCyan.copy(alpha = 0.6f)),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .testTag("listen_now_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Mic,
                        contentDescription = null,
                        tint = ArcCyan,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("Speak", color = ArcCyan)
                }

                OutlinedButton(
                    onClick = onToggleMicPause,
                    border = BorderStroke(
                        1.dp,
                        if (assistantState.mode == AssistantMode.PAUSED) PulseEmerald else AlertAmber.copy(alpha = 0.6f)
                    ),
                    shape = MaterialTheme.shapes.medium,
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier
                        .height(52.dp)
                        .testTag("mic_privacy_pause_button")
                ) {
                    Icon(
                        imageVector = if (assistantState.mode == AssistantMode.PAUSED) Icons.Filled.Mic else Icons.Filled.MicOff,
                        contentDescription = if (assistantState.mode == AssistantMode.PAUSED) "Resume microphone" else "Pause microphone for privacy",
                        tint = if (assistantState.mode == AssistantMode.PAUSED) PulseEmerald else AlertAmber
                    )
                }
            }
        }

        // ==================== 7. MINI NOW PLAYING BAR ====================
        playbackState.currentSong?.let { song ->
            Spacer(modifier = Modifier.height(12.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = PanelElevated),
                border = BorderStroke(1.dp, ArcCyan.copy(alpha = 0.35f)),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenNowPlaying)
                    .testTag("mini_now_playing_card")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.MusicNote,
                        contentDescription = "Now playing",
                        tint = ArcCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = song.artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onTogglePlayPause,
                        modifier = Modifier.testTag("mini_player_play_pause")
                    ) {
                        Icon(
                            imageVector = if (playbackState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (playbackState.isPlaying) "Pause" else "Play",
                            tint = ArcCyan
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // ==================== 8. QUICK INDIAN ENGLISH / HINGLISH TESTER & HISTORY ====================
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "TRY ENGLISH / HINGLISH COMMANDS",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary
            )
            Text(
                text = if (showHistory) "Hide History" else "History (${recentLogs.size})",
                style = MaterialTheme.typography.labelMedium,
                color = ArcCyan,
                modifier = Modifier
                    .clickable { showHistory = !showHistory }
                    .padding(vertical = 4.dp)
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(quickCommands, key = { it }) { cmd ->
                AssistChip(
                    onClick = { onExecuteTextCommand(cmd) },
                    label = { Text(cmd, style = MaterialTheme.typography.bodyMedium) },
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = PanelSurface,
                        labelColor = TextPrimary
                    ),
                    border = BorderStroke(1.dp, HairlineBorder)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        OutlinedTextField(
            value = typedCommand,
            onValueChange = { typedCommand = it },
            placeholder = {
                Text("Type English or Hinglish (e.g. \"YouTube kholo\")", color = TextMuted)
            },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ArcCyan,
                unfocusedBorderColor = HairlineBorder,
                focusedContainerColor = PanelSurface,
                unfocusedContainerColor = PanelSurface,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(
                onSend = {
                    if (typedCommand.isNotBlank()) {
                        onExecuteTextCommand(typedCommand)
                        typedCommand = ""
                    }
                }
            ),
            trailingIcon = {
                IconButton(
                    onClick = {
                        if (typedCommand.isNotBlank()) {
                            onExecuteTextCommand(typedCommand)
                            typedCommand = ""
                        }
                    },
                    modifier = Modifier.testTag("send_command_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send command",
                        tint = ArcCyan
                    )
                }
            },
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("command_text_input")
        )

        AnimatedVisibility(visible = showHistory && displayedLogs.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                displayedLogs.forEach { log ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = PanelSurface),
                        border = BorderStroke(1.dp, HairlineBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                imageVector = Icons.Filled.History,
                                contentDescription = null,
                                tint = TextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Text(
                                    text = "\"${log.spokenText}\"",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ArcCyan
                                )
                                Text(
                                    text = log.responseText,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

/**
 * Isolated leaf composable collecting 15 FPS microphone amplitude for the orb and waveform only.
 */
@Composable
private fun OrbAndWaveformSection(
    mode: AssistantMode,
    liveAudioFlow: StateFlow<LiveAudioTelemetry>,
    batterySaverMode: Boolean,
    liteMode: Boolean,
    onTapOrb: () -> Unit
) {
    val liveAudio by liveAudioFlow.collectAsStateWithLifecycle()
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        ThiaOrbCanvas(
            mode = mode,
            amplitude = liveAudio.audioAmplitude,
            batterySaverMode = batterySaverMode,
            liteMode = liteMode,
            onClick = onTapOrb,
            size = 224.dp
        )
        Spacer(modifier = Modifier.height(4.dp))
        AudioWaveformBar(
            mode = mode,
            amplitude = liveAudio.audioAmplitude,
            batterySaverMode = batterySaverMode,
            liteMode = liteMode,
            modifier = Modifier.padding(horizontal = 24.dp)
        )
    }
}

/**
 * Isolated leaf composable collecting 15 FPS partial transcripts so only this Text recomposes.
 */
@Composable
private fun LiveTranscriptLine(
    lastFinalTranscript: String,
    liveAudioFlow: StateFlow<LiveAudioTelemetry>
) {
    val liveAudio by liveAudioFlow.collectAsStateWithLifecycle()
    val partial = liveAudio.partialTranscript
    val transcriptLine = when {
        partial.isNotBlank() -> "\"$partial...\""
        lastFinalTranscript.isNotBlank() -> "\"$lastFinalTranscript\""
        else -> "Say \"Thia\" • Say \"nothing\" to stop accidental wake-ups"
    }
    Text(
        text = transcriptLine,
        style = MaterialTheme.typography.titleMedium,
        color = if (partial.isNotBlank()) ArcCyan else TextPrimary,
        modifier = Modifier.testTag("transcript_line")
    )
}

@Composable
private fun TelemetryBadge(
    icon: ImageVector,
    label: String,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = PanelSurface,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun PhaseSegment(
    label: String,
    active: Boolean,
    activeColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (active) activeColor.copy(alpha = 0.18f) else Color.Transparent)
            .padding(vertical = 7.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (active) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(activeColor)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (active) activeColor else TextMuted
            )
        }
    }
}
