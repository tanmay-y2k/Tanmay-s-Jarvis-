package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.diagnostics.CrashLogSnapshot
import com.example.diagnostics.CrashLogger
import com.example.ui.theme.AlertAmber
import com.example.ui.theme.ArcCyan
import com.example.ui.theme.DeepSpace
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.PanelElevated
import com.example.ui.theme.PanelSurface
import com.example.ui.theme.PulseEmerald
import com.example.ui.theme.SignalCoral
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VoidObsidian
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Diagnostic Crash Log screen showing:
 * 1. Android 11+ ApplicationExitInfo (with OEM background-kill alert + Battery Settings button)
 * 2. Timestamped "play music" diagnostic ring log
 * 3. Last 5 uncaught crashes (`filesDir/last_crash.txt`)
 *
 * All text is wrapped in [SelectionContainer], with Copy, Share, and Clear actions.
 */
@Composable
fun CrashLogScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var snapshot by remember {
        mutableStateOf(
            CrashLogSnapshot(
                crashesText = "",
                exitInfoText = "",
                musicStepsText = "",
                wasKilledInBackground = false,
                backgroundKillReason = ""
            )
        )
    }
    var actionFeedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        snapshot = withContext(Dispatchers.IO) { CrashLogger.readSnapshot(context) }
    }

    val backgroundBrush = remember {
        Brush.verticalGradient(listOf(VoidObsidian, DeepSpace, VoidObsidian))
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .padding(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("crash_log_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to Settings",
                    tint = ArcCyan
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Crash Log",
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary
                )
                Text(
                    text = "CRASHES, EXIT REASONS & PLAY MUSIC LOG",
                    style = MaterialTheme.typography.labelSmall,
                    color = ArcCyan
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Action bar: Copy, Share, Clear
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedButton(
                onClick = {
                    runCatching {
                        val report = CrashLogger.buildShareableReport(context)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Thia Crash Log", report))
                        actionFeedback = "Copied full diagnostic report to clipboard."
                    }.onFailure {
                        actionFeedback = "Couldn't copy log."
                    }
                },
                border = BorderStroke(1.dp, ArcCyan.copy(alpha = 0.65f)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .testTag("crash_log_copy_button")
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, tint = ArcCyan, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text("Copy", color = ArcCyan, style = MaterialTheme.typography.labelLarge)
            }

            OutlinedButton(
                onClick = {
                    runCatching {
                        val report = CrashLogger.buildShareableReport(context)
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "Thia Crash & Music Diagnostic Log")
                            putExtra(Intent.EXTRA_TEXT, report)
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Share Thia Crash Log"))
                    }.onFailure {
                        actionFeedback = "No sharing app found on this device."
                    }
                },
                border = BorderStroke(1.dp, PulseEmerald.copy(alpha = 0.65f)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .testTag("crash_log_share_button")
            ) {
                Icon(Icons.Filled.Share, contentDescription = null, tint = PulseEmerald, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text("Share", color = PulseEmerald, style = MaterialTheme.typography.labelLarge)
            }

            OutlinedButton(
                onClick = {
                    CrashLogger.clearAllLogs(context)
                    snapshot = CrashLogger.readSnapshot(context)
                    actionFeedback = "Cleared all crash and diagnostic logs."
                },
                border = BorderStroke(1.dp, SignalCoral.copy(alpha = 0.65f)),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .testTag("crash_log_clear_button")
            ) {
                Icon(Icons.Filled.DeleteOutline, contentDescription = null, tint = SignalCoral, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text("Clear", color = SignalCoral, style = MaterialTheme.typography.labelLarge)
            }
        }

        if (!actionFeedback.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = actionFeedback.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                color = PulseEmerald
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        SelectionContainer(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            ) {
                if (snapshot.wasKilledInBackground) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = PanelElevated),
                        border = BorderStroke(1.dp, AlertAmber.copy(alpha = 0.7f)),
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.BatteryAlert, contentDescription = null, tint = AlertAmber)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "App Was Killed in Background",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = AlertAmber
                                )
                            }
                            Text(
                                text = "Android or your phone's battery manager stopped Thia in the background" +
                                    if (snapshot.backgroundKillReason.isNotBlank()) " (${snapshot.backgroundKillReason})." else "." +
                                    " Set Thia to Unrestricted battery to keep wake-word listening and music reliable.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TextPrimary
                            )
                            Button(
                                onClick = { openBatterySettingsSafe(context) },
                                colors = ButtonDefaults.buttonColors(containerColor = AlertAmber, contentColor = VoidObsidian),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(44.dp)
                                    .testTag("open_battery_settings_from_crash_log")
                            ) {
                                Text("Open Battery Settings")
                            }
                        }
                    }
                }

                DiagnosticLogCard(
                    icon = Icons.Filled.History,
                    iconTint = ArcCyan,
                    title = "Latest Process Exit Info",
                    body = snapshot.exitInfoText.ifBlank { "No process exit history recorded yet." },
                    testTag = "crash_log_exit_info_card"
                )

                DiagnosticLogCard(
                    icon = Icons.Filled.MusicNote,
                    iconTint = PulseEmerald,
                    title = "Play Music Diagnostic Steps",
                    body = snapshot.musicStepsText.ifBlank { "No \"play music\" voice commands logged yet." },
                    testTag = "crash_log_music_steps_card"
                )

                DiagnosticLogCard(
                    icon = Icons.Filled.BugReport,
                    iconTint = SignalCoral,
                    title = "Last 5 Crashes (last_crash.txt)",
                    body = snapshot.crashesText.ifBlank { "No uncaught crashes recorded." },
                    testTag = "crash_log_crashes_card"
                )

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}

@Composable
private fun DiagnosticLogCard(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    body: String,
    testTag: String
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = PanelSurface),
        border = BorderStroke(1.dp, HairlineBorder),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 17.sp
                ),
                color = TextSecondary
            )
        }
    }
}

private fun openBatterySettingsSafe(context: Context) {
    val opened = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        true
    }.getOrDefault(false)

    if (!opened) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        }
    }
}
