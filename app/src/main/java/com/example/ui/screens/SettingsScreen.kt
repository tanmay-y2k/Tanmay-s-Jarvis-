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
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.prefs.JarvisSettings
import com.example.data.prefs.ResponseLanguage
import com.example.data.prefs.SpeechEngineType
import com.example.data.prefs.SpeechLanguage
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
import com.example.voice.OfflineVoiceOption

/**
 * Settings screen controlling THIA's custom "Thia" wake-word `.ppn` model, spoken wake reply toggle
 * (OFF by default), whisper-tuned wake sensitivity, Indian English/Hindi/Hinglish offline STT,
 * configurable local TTS voice, Battery-Saving Mode, microphone privacy, and OEM reliability guides.
 */
@Composable
fun SettingsScreen(
    settings: JarvisSettings,
    assistantState: AssistantRuntimeState,
    availableVoices: List<OfflineVoiceOption>,
    onToggleWakeWordEnabled: (Boolean) -> Unit,
    onToggleSpeakWakeReply: (Boolean) -> Unit,
    onSelectWakeEngine: (WakeWordEngineType) -> Unit,
    onSelectSpeechEngine: (SpeechEngineType) -> Unit,
    onSelectSpeechLanguage: (SpeechLanguage) -> Unit,
    onSelectResponseLanguage: (ResponseLanguage) -> Unit,
    onSavePorcupineKey: (String) -> Unit,
    onWakeSensitivityChange: (Float) -> Unit,
    onSelectTtsVoice: (String) -> Unit,
    onSpeechRateChange: (Float) -> Unit,
    onTtsPitchChange: (Float) -> Unit,
    onBatterySaverChange: (Boolean) -> Unit,
    onAutoStartBootChange: (Boolean) -> Unit,
    onImportCustomPpn: (Uri) -> Unit,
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
    ) { uri -> if (uri != null) onImportVoskZip(uri) }

    val ppnPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onImportCustomPpn(uri) }

    val isAdminActive = remember(assistantState.isServiceRunning) { JarvisDeviceAdminReceiver.isAdminActive(context) }
    val isAccessibilityActive = remember(assistantState.isServiceRunning) { JarvisAccessibilityService.isConnected() }
    val backgroundBrush = remember {
        Brush.verticalGradient(listOf(VoidObsidian, DeepSpace, VoidObsidian))
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(backgroundBrush)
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
                text = "THIA WAKE WORD, INDIAN STT, VOICE & BATTERY",
                style = MaterialTheme.typography.labelSmall,
                color = ArcCyan
            )
        }

        // ==================== 1. CUSTOM "THIA" WAKE WORD ENGINE ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelSurface),
            border = BorderStroke(1.dp, HairlineBorder),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Filled.GraphicEq, contentDescription = null, tint = ArcCyan)
                    Spacer(modifier = Modifier.width(8.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Wake Word (\"Thia\")",
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary
                        )
                        Text(
                            text = "100% local on-device detection • Say \"nothing\" to cancel accidental wakes",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                    Switch(
                        checked = settings.wakeWordEnabled,
                        onCheckedChange = onToggleWakeWordEnabled,
                        colors = SwitchDefaults.colors(checkedThumbColor = VoidObsidian, checkedTrackColor = ArcCyan),
                        modifier = Modifier.testTag("wake_word_enabled_switch")
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Speak a reply after wake word (OFF by default -> chime only & instant listening)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Speak a reply after wake word",
                            style = MaterialTheme.typography.titleMedium,
                            color = TextPrimary
                        )
                        Text(
                            text = "OFF (fastest): plays only a short chime and starts listening immediately.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                    Switch(
                        checked = settings.speakWakeReply,
                        onCheckedChange = onToggleSpeakWakeReply,
                        colors = SwitchDefaults.colors(checkedThumbColor = VoidObsidian, checkedTrackColor = ArcCyan),
                        modifier = Modifier.testTag("speak_wake_reply_switch")
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                WakeWordEngineType.entries.forEach { engine ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectWakeEngine(engine) }
                            .padding(vertical = 4.dp)
                    ) {
                        RadioButton(
                            selected = settings.wakeWordEngine == engine,
                            onClick = { onSelectWakeEngine(engine) },
                            colors = RadioButtonDefaults.colors(selectedColor = ArcCyan, unselectedColor = TextMuted)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(engine.label, style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Custom trained .ppn file status + Import button
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (assistantState.hasCustomPpnModel) Icons.Filled.CheckCircle else Icons.Filled.WarningAmber,
                        contentDescription = null,
                        tint = if (assistantState.hasCustomPpnModel) PulseEmerald else AlertAmber,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = assistantState.ppnInfoLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (assistantState.hasCustomPpnModel) PulseEmerald else AlertAmber
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                OutlinedButton(
                    onClick = { ppnPickerLauncher.launch(arrayOf("*/*")) },
                    border = BorderStroke(1.dp, ArcCyan.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(46.dp)
                        .testTag("import_thia_ppn_button")
                ) {
                    Text("Import Custom thia_en_android.ppn", color = ArcCyan)
                }

                if (settings.wakeWordEngine == WakeWordEngineType.PORCUPINE_CUSTOM_THIA) {
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = porcupineKeyDraft,
                        onValueChange = { porcupineKeyDraft = it },
                        label = { Text("Picovoice AccessKey (stored locally)") },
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
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = { onSavePorcupineKey(porcupineKeyDraft) },
                        colors = ButtonDefaults.buttonColors(containerColor = PanelElevated, contentColor = ArcCyan),
                        border = BorderStroke(1.dp, HairlineBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .testTag("save_porcupine_key_button")
                    ) {
                        Text("Save AccessKey Locally")
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Wake Sensitivity (Whisper Boost)", style = MaterialTheme.typography.bodyLarge, color = TextPrimary)
                    Text("${(settings.wakeSensitivity * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, color = ArcCyan)
                }
                Text(
                    text = "Higher boosts whispered/soft voices & relaxes Indian English matching; lower reduces false triggers in loud rooms.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
                Slider(
                    value = settings.wakeSensitivity.coerceIn(0.15f, 0.95f),
                    onValueChange = onWakeSensitivityChange,
                    valueRange = 0.15f..0.95f,
                    colors = SliderDefaults.colors(thumbColor = ArcCyan, activeTrackColor = ArcCyan, inactiveTrackColor = PanelElevated),
                    modifier = Modifier.testTag("wake_sensitivity_slider")
                )
            }
        }

        // ==================== 2. INDIAN ACCENT & HINGLISH SPEECH RECOGNITION ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelSurface),
            border = BorderStroke(1.dp, HairlineBorder),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Translate, contentDescription = null, tint = ArcCyan)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Indian Accent & Hinglish STT",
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
                    text = "Recommended offline Indian English model: vosk-model-small-en-in-0.4.zip (or Hindi vosk-model-small-hi-0.22.zip). Falls back automatically to Android Offline SpeechRecognizer (en-IN / hi-IN).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text("Recognition Engine", style = MaterialTheme.typography.labelMedium, color = ArcCyan)
                SpeechEngineType.entries.forEach { eng ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectSpeechEngine(eng) }
                            .padding(vertical = 3.dp)
                    ) {
                        RadioButton(
                            selected = settings.speechEngine == eng,
                            onClick = { onSelectSpeechEngine(eng) },
                            colors = RadioButtonDefaults.colors(selectedColor = ArcCyan, unselectedColor = TextMuted)
                        )
                        Text(eng.label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text("Spoken Language", style = MaterialTheme.typography.labelMedium, color = ArcCyan)
                SpeechLanguage.entries.forEach { lang ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectSpeechLanguage(lang) }
                            .padding(vertical = 3.dp)
                    ) {
                        RadioButton(
                            selected = settings.speechLanguage == lang,
                            onClick = { onSelectSpeechLanguage(lang) },
                            colors = RadioButtonDefaults.colors(selectedColor = ArcCyan, unselectedColor = TextMuted)
                        )
                        Text(lang.label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text("Thia Reply Language", style = MaterialTheme.typography.labelMedium, color = ArcCyan)
                ResponseLanguage.entries.forEach { respLang ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectResponseLanguage(respLang) }
                            .padding(vertical = 3.dp)
                    ) {
                        RadioButton(
                            selected = settings.responseLanguage == respLang,
                            onClick = { onSelectResponseLanguage(respLang) },
                            colors = RadioButtonDefaults.colors(selectedColor = ArcCyan, unselectedColor = TextMuted)
                        )
                        Text(respLang.label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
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
                        CircularProgressIndicator(color = VoidObsidian, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Extracting Model...")
                    } else {
                        Icon(Icons.Filled.FolderZip, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Import Offline Vosk ZIP (en-IN / hi-IN)")
                    }
                }
            }
        }

        // ==================== 3. CONFIGURABLE ASSISTANT VOICE (OFFLINE TTS) ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelSurface),
            border = BorderStroke(1.dp, HairlineBorder),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.RecordVoiceOver, contentDescription = null, tint = ArcCyan)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Assistant Voice (Offline TTS)", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
                }

                Spacer(modifier = Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Speech Speed", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                    Text("${"%.2f".format(settings.speechRate)}x", style = MaterialTheme.typography.labelMedium, color = ArcCyan)
                }
                Slider(
                    value = settings.speechRate.coerceIn(0.7f, 1.4f),
                    onValueChange = onSpeechRateChange,
                    valueRange = 0.7f..1.4f,
                    colors = SliderDefaults.colors(thumbColor = ArcCyan, activeTrackColor = ArcCyan, inactiveTrackColor = PanelElevated)
                )

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Voice Pitch", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                    Text("${"%.2f".format(settings.ttsPitch)}", style = MaterialTheme.typography.labelMedium, color = ArcCyan)
                }
                Slider(
                    value = settings.ttsPitch.coerceIn(0.75f, 1.25f),
                    onValueChange = onTtsPitchChange,
                    valueRange = 0.75f..1.25f,
                    colors = SliderDefaults.colors(thumbColor = ArcCyan, activeTrackColor = ArcCyan, inactiveTrackColor = PanelElevated)
                )

                if (availableVoices.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Installed Offline Voices", style = MaterialTheme.typography.labelMedium, color = ArcCyan)
                    availableVoices.take(6).forEach { voice ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectTtsVoice(voice.name) }
                                .padding(vertical = 3.dp)
                        ) {
                            RadioButton(
                                selected = settings.selectedTtsVoiceName == voice.name,
                                onClick = { onSelectTtsVoice(voice.name) },
                                colors = RadioButtonDefaults.colors(selectedColor = ArcCyan, unselectedColor = TextMuted)
                            )
                            Text(voice.displayLabel, style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                        }
                    }
                }
            }
        }

        // ==================== 4. BATTERY OPTIMIZATION, PRIVACY & RELIABILITY ====================
        Card(
            colors = CardDefaults.cardColors(containerColor = PanelSurface),
            border = BorderStroke(1.dp, HairlineBorder),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Performance, Privacy & Reliability", style = MaterialTheme.typography.titleLarge, color = TextPrimary)

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.BatterySaver, contentDescription = null, tint = PulseEmerald, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Battery-Saving Mode (Low-End Phones)", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Text(
                            "Reduces HUD animation density, enlarges audio buffers, and avoids continuous CPU wake locks.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                    Switch(
                        checked = settings.batterySaverMode,
                        onCheckedChange = onBatterySaverChange,
                        colors = SwitchDefaults.colors(checkedThumbColor = VoidObsidian, checkedTrackColor = PulseEmerald),
                        modifier = Modifier.testTag("battery_saver_switch")
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Restart After Reboot", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
                        Text(
                            "Resumes Thia after reboot (posts a one-tap alert on Android 14/15/16 per OS mic rules).",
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
                        runCatching { context.startActivity(JarvisDeviceAdminReceiver.buildActivationIntent(context)) }
                    },
                    testTag = "device_admin_row"
                )

                SettingsNavRow(
                    icon = Icons.Filled.AccessibilityNew,
                    title = "Accessibility Helper (Power Menu & Recents)",
                    subtitle = if (isAccessibilityActive) "Active — power menu & recents enabled" else "Inactive — optional, tap to enable",
                    onClick = {
                        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    },
                    testTag = "accessibility_power_menu_row"
                )

                SettingsNavRow(
                    icon = Icons.Filled.BatteryAlert,
                    title = "Stop Battery Killing (Xiaomi / Oppo / Vivo / Samsung)",
                    subtitle = "OEM setup steps for reliable locked-screen listening",
                    onClick = onOpenBatteryHelp,
                    testTag = "open_battery_help_row"
                )

                Row(verticalAlignment = Alignment.Top) {
                    Icon(Icons.Filled.PrivacyTip, contentDescription = null, tint = PulseEmerald, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Privacy Guarantee: Thia never performs hidden recording and never uploads microphone audio to any server. Stopping or pausing Thia immediately releases the hardware microphone.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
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
