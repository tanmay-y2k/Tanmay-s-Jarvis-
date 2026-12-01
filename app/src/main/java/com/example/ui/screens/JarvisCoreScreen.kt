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
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.WarningAmber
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.CommandLogEntity
import com.example.music.PlaybackUiState
import com.example.ui.components.JarvisOrbCanvas
import com.example.ui.theme.AlertAmber
import com.example.ui.theme.ArcCyan
import com.example.ui.theme.DeepSpace
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.PanelElevated
import com.example.ui.theme.PanelSurface
import com.example.ui.theme.PulseEmerald
import com.example.ui.theme.SignalCoral
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VoidObsidian
import com.example.voice.AssistantMode
import com.example.voice.AssistantRuntimeState

/**
 * Primary Jarvis HUD screen featuring:
 * - Animated glowing voice-reactive orb
 * - Live partial/final transcript & spoken response display
 * - Prominent Start / Stop hands-free assistant toggle
 * - Quick offline command console & sample chips
 * - Mini Now Playing strip when local music is active
 */
@Composable
fun JarvisCoreScreen(
    assistantState: AssistantRuntimeState,
    playbackState: PlaybackUiState,
    recentLogs: List<CommandLogEntity>,
    onToggleAssistant: () -> Unit,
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
            "What time is it",
            "Battery level",
            "Turn on flashlight",
            "Turn off flashlight",
            "Play my liked songs",
            "Next song"
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(VoidObsidian, DeepSpace, VoidObsidian)))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // ==================== TOP HUD TELEMETRY BAR ====================
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "J.A.R.V.I.S",
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary
                )
                Text(
                    text = "100% OFFLINE • ${assistantState.activeWakeEngineLabel.uppercase()}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ArcCyan
                )
            }

            // Live Status Pill
            val statusColor = when (assistantState.mode) {
                AssistantMode.STANDBY_WAKE_WORD, AssistantMode.LISTENING_COMMAND -> ArcCyan
                AssistantMode.SPEAKING -> PulseEmerald
                AssistantMode.MODEL_MISSING, AssistantMode.PAUSED -> AlertAmber
                AssistantMode.ERROR -> SignalCoral
                else -> TextMuted
            }
            Surface(
                color = statusColor.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(999.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (assistantState.isServiceRunning) "ONLINE" else "OFFLINE",
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor
                    )
                }
            }
        }

        // Alert Banner if Vosk Offline Speech Model isn't installed yet
        AnimatedVisibility(visible = !assistantState.isModelInstalled) {
            Card(
                colors = CardDefaults.cardColors(containerColor = AlertAmber.copy(alpha = 0.12f)),
                border = BorderStroke(1.dp, AlertAmber.copy(alpha = 0.45f)),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .clickable(onClick = onOpenSettings)
                    .testTag("missing_model_banner")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.WarningAmber,
                        contentDescription = "Offline model needed",
                        tint = AlertAmber,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Offline Vosk Model Not Installed",
                            style = MaterialTheme.typography.titleMedium,
                            color = AlertAmber
                        )
                        Text(
                            text = "Tap to import vosk-model-small-en-us-0.15.zip in Settings, or test commands below.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // ==================== FUTURISTIC GLOWING VOICE ORB ====================
        JarvisOrbCanvas(
            mode = assistantState.mode,
            amplitude = assistantState.audioAmplitude,
            onClick = onTapOrb,
            size = 244.dp
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = assistantState.mode.hudLabel,
            style = MaterialTheme.typography.labelLarge,
            color = ArcCyan
        )

        Spacer(modifier = Modifier.height(14.dp))

        // ==================== LIVE TRANSCRIPT & RESPONSE HUD CARD ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelSurface),
            border = BorderStroke(1.dp, HairlineBorder),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                val transcriptLine = when {
                    assistantState.partialTranscript.isNotBlank() -> "\"${assistantState.partialTranscript}...\""
                    assistantState.lastFinalTranscript.isNotBlank() -> "\"${assistantState.lastFinalTranscript}\""
                    else -> "Say \"Hey Jarvis\" followed by a command"
                }

                Text(
                    text = "TRANSCRIPT",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = transcriptLine,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (assistantState.partialTranscript.isNotBlank()) ArcCyan else TextPrimary,
                    modifier = Modifier.testTag("transcript_line")
                )

                Spacer(modifier = Modifier.height(12.dp))

                Text(
                    text = "JARVIS RESPONSE",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextMuted
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = assistantState.lastAssistantReply,
                    style = MaterialTheme.typography.bodyLarge,
                    color = TextSecondary,
                    modifier = Modifier.testTag("jarvis_response_text")
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // ==================== START / STOP ASSISTANT TOGGLE ====================
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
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
                    .height(54.dp)
                    .testTag("toggle_assistant_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.PowerSettingsNew,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (assistantState.isServiceRunning) "Stop Assistant" else "Start Assistant",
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
                        .height(54.dp)
                        .testTag("listen_now_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.GraphicEq,
                        contentDescription = null,
                        tint = ArcCyan,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Listen Now", color = ArcCyan)
                }
            }
        }

        // ==================== MINI NOW PLAYING BAR ====================
        playbackState.currentSong?.let { song ->
            Spacer(modifier = Modifier.height(14.dp))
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
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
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

        Spacer(modifier = Modifier.height(16.dp))

        // ==================== QUICK OFFLINE COMMAND TESTER ====================
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "QUICK COMMANDS",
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

        Spacer(modifier = Modifier.height(8.dp))

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(horizontal = 2.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(quickCommands) { cmd ->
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

        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = typedCommand,
            onValueChange = { typedCommand = it },
            placeholder = {
                Text("Type an offline command (e.g. \"call Mom\")", color = TextMuted)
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

        // Collapsible Offline Voice Command History
        AnimatedVisibility(visible = showHistory && recentLogs.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                recentLogs.take(8).forEach { log ->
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

        Spacer(modifier = Modifier.height(20.dp))
    }
}
