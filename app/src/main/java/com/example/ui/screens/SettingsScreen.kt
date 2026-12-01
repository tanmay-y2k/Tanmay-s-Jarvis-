package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.prefs.JarvisSettings
import com.example.data.prefs.WakeWordEngineType
import com.example.system.JarvisAccessibilityService
import com.example.system.JarvisDeviceAdminReceiver
import com.example.ui.theme.AlertAmber
import com.example.ui.theme.ArcCyan
import com.example.ui.theme.DeepSpace
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.PanelElevated
import com.example.ui.theme.PanelSurface
import com.example.ui.theme.PulseEmerald
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VoidObsidian
import com.example.voice.AssistantRuntimeState

/**
 * Settings screen controlling offline speech engines (Vosk + Porcupine), wake sensitivity,
 * auto-start on boot, permissions setup wizard, Device Admin, Accessibility Power Menu,
 * and OEM battery-killing prevention help.
 */
@Composable
fun SettingsScreen(
    settings: JarvisSettings,
    assistantState: AssistantRuntimeState,
    onSelectWakeEngine: (WakeWordEngineType) -> Unit,
    onSavePorcupineKey: (String) -> Unit,
    onWakeSensitivityChange: (Float) -> Unit,
    onAutoStartBootChange: (Boolean) -> Unit,
    onImportVoskZip: (Uri) -> Unit,
    onOpenPermissionsWizard: () -> Unit,
    onOpenBatteryHelp: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var porcupineKeyDraft by remember(settings.porcupineAccessKey) {
        mutableStateOf(settings.porcupineAccessKey)
    }

    val zipPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) onImportVoskZip(uri)
    }

    val isAdminActive = remember(assistantState) { JarvisDeviceAdminReceiver.isAdminActive(context) }
    val isAccessibilityActive = remember(assistantState) { JarvisAccessibilityService.isConnected() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(VoidObsidian, DeepSpace, VoidObsidian)))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineMedium,
                color = TextPrimary
            )
            Text(
                text = "OFFLINE VOICE ENGINE & SYSTEM RELIABILITY",
                style = MaterialTheme.typography.labelSmall,
                color = ArcCyan
            )
        }

        // ==================== 1. OFFLINE VOSK MODEL CARD ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelSurface),
            border = BorderStroke(
                1.dp,
                if (assistantState.isModelInstalled) PulseEmerald.copy(alpha = 0.5f) else AlertAmber.copy(alpha = 0.5f)
            ),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (assistantState.isModelInstalled) Icons.Filled.CheckCircle else Icons.Filled.WarningAmber,
                        contentDescription = null,
                        tint = if (assistantState.isModelInstalled) PulseEmerald else AlertAmber
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Offline Vosk Speech Model",
                        style = MaterialTheme.typography.titleLarge,
                        color = TextPrimary
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = assistantState.modelInfoLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (assistantState.isModelInstalled) PulseEmerald else AlertAmber
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Bundle vosk-model-small-en-us-0.15 inside app/src/main/assets/model-en-us/ before building, OR import the downloaded .zip right here on your phone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
                Spacer(modifier = Modifier.height(14.dp))
                Button(
                    onClick = {
                        zipPickerLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                    },
                    enabled = !assistantState.isImportingModel,
                    colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidObsidian),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("import_vosk_zip_button")
                ) {
                    if (assistantState.isImportingModel) {
                        CircularProgressIndicator(
                            color = VoidObsidian,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Extracting Model...")
                    } else {
                        Icon(Icons.Filled.FolderZip, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Import vosk-model-small-en-us-0.15.zip")
                    }
                }
            }
        }

        // ==================== 2. WAKE WORD ENGINE ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelSurface),
            border = BorderStroke(1.dp, HairlineBorder),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Text(
                    text = "Wake Word Engine (\"Hey Jarvis\")",
                    style = MaterialTheme.typography.titleLarge,
                    color = TextPrimary
                )
                Spacer(modifier = Modifier.height(8.dp))

                WakeWordEngineType.entries.forEach { engine ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectWakeEngine(engine) }
                            .padding(vertical = 6.dp)
                    ) {
                        RadioButton(
                            selected = settings.wakeWordEngine == engine,
                            onClick = { onSelectWakeEngine(engine) },
                            colors = RadioButtonDefaults.colors(selectedColor = ArcCyan, unselectedColor = TextMuted)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = engine.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = TextPrimary
                        )
                    }
                }

                if (settings.wakeWordEngine == WakeWordEngineType.PORCUPINE) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = porcupineKeyDraft,
                        onValueChange = { porcupineKeyDraft = it },
                        label = { Text("Picovoice AccessKey (free at console.picovoice.ai)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = ArcCyan,
                            unfocusedBorderColor = HairlineBorder,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("porcupine_key_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { onSavePorcupineKey(porcupineKeyDraft) },
                        colors = ButtonDefaults.buttonColors(containerColor = PanelElevated, contentColor = ArcCyan),
                        border = BorderStroke(1.dp, HairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .testTag("save_porcupine_key_button")
                    ) {
                        Text("Save AccessKey Locally")
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Wake Sensitivity", style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
                    Text(
                        text = "${(settings.wakeSensitivity * 100).toInt()}%",
                        style = MaterialTheme.typography.labelLarge,
                        color = ArcCyan
                    )
                }
                Slider(
                    value = settings.wakeSensitivity,
                    onValueChange = onWakeSensitivityChange,
                    valueRange = 0.2f..0.95f,
                    colors = SliderDefaults.colors(
                        thumbColor = ArcCyan,
                        activeTrackColor = ArcCyan,
                        inactiveTrackColor = PanelElevated
                    )
                )
            }
        }

        // ==================== 3. RELIABILITY & SYSTEM INTEGRATIONS ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelSurface),
            border = BorderStroke(1.dp, HairlineBorder),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(
                    text = "Reliability & Permissions",
                    style = MaterialTheme.typography.titleLarge,
                    color = TextPrimary
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Restart After Reboot", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Text(
                            "Resumes Jarvis automatically after phone restart (posts one-tap alert on Android 14+).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                    Switch(
                        checked = settings.autoStartOnBoot,
                        onCheckedChange = onAutoStartBootChange,
                        colors = SwitchDefaults.colors(checkedThumbColor = VoidObsidian, checkedTrackColor = ArcCyan),
                        modifier = Modifier.testTag("auto_start_boot_switch")
                    )
                }

                SettingsNavRow(
                    icon = Icons.Filled.Security,
                    title = "Permission Setup Wizard",
                    subtitle = "Microphone, Contacts, Phone, Audio, Device Admin, Battery",
                    onClick = onOpenPermissionsWizard,
                    testTag = "open_permissions_wizard_row"
                )

                SettingsNavRow(
                    icon = Icons.Filled.AdminPanelSettings,
                    title = "Device Admin (Lock Screen)",
                    subtitle = if (isAdminActive) "Active — \"lock screen\" enabled" else "Inactive — tap to enable",
                    onClick = {
                        runCatching {
                            context.startActivity(JarvisDeviceAdminReceiver.buildActivationIntent(context))
                        }
                    },
                    testTag = "device_admin_row"
                )

                SettingsNavRow(
                    icon = Icons.Filled.AccessibilityNew,
                    title = "Accessibility Power Menu (Optional)",
                    subtitle = if (isAccessibilityActive) "Active — \"open power menu\" enabled" else "Inactive — tap to open Accessibility settings",
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                    },
                    testTag = "accessibility_power_menu_row"
                )

                SettingsNavRow(
                    icon = Icons.Filled.BatteryAlert,
                    title = "Stop Battery Killing (Xiaomi / Oppo / Vivo / Samsung)",
                    subtitle = "Step-by-step OEM settings so Jarvis keeps listening with screen off",
                    onClick = onOpenBatteryHelp,
                    testTag = "open_battery_help_row"
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun SettingsNavRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    testTag: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp)
            .testTag(testTag)
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = ArcCyan, modifier = Modifier.size(22.dp))
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            Text(text = subtitle, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = TextMuted
        )
    }
}
