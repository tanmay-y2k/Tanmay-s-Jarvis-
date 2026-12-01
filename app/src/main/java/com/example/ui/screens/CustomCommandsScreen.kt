package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.db.CustomCommandEntity
import com.example.data.db.RoutineToggle
import com.example.system.InstalledApp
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

/**
 * Custom Command & Multi-Step Routine Studio stored offline in Room.
 * Users can create, edit, delete, toggle, and run voice commands like "Study mode"
 * with custom voice aliases (e.g. "padhai mode, focus time"), Do Not Disturb, Flashlight,
 * Installed App Launch, Timer, Volume, and custom spoken replies.
 */
@Composable
fun CustomCommandsScreen(
    commands: List<CustomCommandEntity>,
    installedApps: List<InstalledApp>,
    onSaveCommand: (CustomCommandEntity) -> Unit,
    onDeleteCommand: (Long) -> Unit,
    onRunCommand: (String) -> Unit,
    onRefreshApps: () -> Unit,
    modifier: Modifier = Modifier
) {
    var editingCommand by remember { mutableStateOf<CustomCommandEntity?>(null) }
    var showEditor by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(VoidObsidian, DeepSpace, VoidObsidian)))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Custom Routines",
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary
                )
                Text(
                    text = "VOICE TRIGGERS & MULTI-STEP ACTIONS",
                    style = MaterialTheme.typography.labelSmall,
                    color = ArcCyan
                )
            }
            Button(
                onClick = {
                    onRefreshApps()
                    editingCommand = null
                    showEditor = true
                },
                colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidObsidian),
                modifier = Modifier.testTag("add_custom_command_button")
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("New")
            }
        }

        if (commands.isEmpty()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.AutoAwesome,
                    contentDescription = null,
                    tint = ArcCyan.copy(alpha = 0.65f),
                    modifier = Modifier.size(54.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text("No Custom Commands Yet", style = MaterialTheme.typography.titleLarge, color = TextPrimary)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Create voice commands like \"Study mode\" to turn on Do Not Disturb, launch a study app, and start a timer automatically.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(commands, key = { it.id }) { cmd ->
                    CustomCommandCard(
                        command = cmd,
                        onToggleEnabled = { onSaveCommand(cmd.copy(enabled = it)) },
                        onRun = { onRunCommand(cmd.triggerPhrase) },
                        onEdit = {
                            onRefreshApps()
                            editingCommand = cmd
                            showEditor = true
                        },
                        onDelete = { onDeleteCommand(cmd.id) }
                    )
                }
            }
        }
    }

    if (showEditor) {
        CustomCommandEditorDialog(
            initial = editingCommand,
            installedApps = installedApps,
            onDismiss = { showEditor = false },
            onSave = { saved ->
                onSaveCommand(saved)
                showEditor = false
            }
        )
    }
}

@Composable
private fun CustomCommandCard(
    command: CustomCommandEntity,
    onToggleEnabled: (Boolean) -> Unit,
    onRun: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val actionSummary = buildList {
        if (command.dndAction == RoutineToggle.ON) add("DND On")
        if (command.dndAction == RoutineToggle.OFF) add("DND Off")
        if (command.flashlightAction == RoutineToggle.ON) add("Torch On")
        if (command.flashlightAction == RoutineToggle.OFF) add("Torch Off")
        if (command.appDisplayName.isNotBlank()) add("Open ${command.appDisplayName}")
        if (command.timerMinutes > 0) add("${command.timerMinutes}m Timer")
        if (command.mediaVolumePercent in 0..100) add("Vol ${command.mediaVolumePercent}%")
    }.ifEmpty { listOf("Custom spoken reply") }

    Card(
        colors = CardDefaults.cardColors(containerColor = PanelSurface),
        border = BorderStroke(
            1.dp,
            if (command.enabled) ArcCyan.copy(alpha = 0.45f) else HairlineBorder
        ),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "\"${command.triggerPhrase}\"",
                        style = MaterialTheme.typography.titleLarge,
                        color = if (command.enabled) TextPrimary else TextMuted
                    )
                    if (command.aliasesCsv.isNotBlank()) {
                        Text(
                            text = "Aliases: ${command.aliasesCsv}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Switch(
                    checked = command.enabled,
                    onCheckedChange = onToggleEnabled,
                    colors = SwitchDefaults.colors(checkedThumbColor = VoidObsidian, checkedTrackColor = ArcCyan)
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = actionSummary.joinToString("  •  "),
                style = MaterialTheme.typography.labelMedium,
                color = PulseEmerald
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onRun,
                    border = BorderStroke(1.dp, ArcCyan.copy(alpha = 0.5f)),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = ArcCyan, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Test", color = ArcCyan)
                }
                Spacer(modifier = Modifier.width(6.dp))
                IconButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, contentDescription = "Edit routine", tint = TextSecondary)
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete routine", tint = TextMuted)
                }
            }
        }
    }
}

@Composable
private fun CustomCommandEditorDialog(
    initial: CustomCommandEntity?,
    installedApps: List<InstalledApp>,
    onDismiss: () -> Unit,
    onSave: (CustomCommandEntity) -> Unit
) {
    var triggerPhrase by remember { mutableStateOf(initial?.triggerPhrase ?: "") }
    var aliasesCsv by remember { mutableStateOf(initial?.aliasesCsv ?: "") }
    var dndAction by remember { mutableIntStateOf(initial?.dndAction ?: RoutineToggle.UNCHANGED) }
    var flashlightAction by remember { mutableIntStateOf(initial?.flashlightAction ?: RoutineToggle.UNCHANGED) }
    var selectedPkg by remember { mutableStateOf(initial?.appPackageName ?: "") }
    var selectedAppName by remember { mutableStateOf(initial?.appDisplayName ?: "") }
    var timerText by remember { mutableStateOf(if ((initial?.timerMinutes ?: 0) > 0) initial!!.timerMinutes.toString() else "") }
    var volumeText by remember { mutableStateOf(if ((initial?.mediaVolumePercent ?: -1) >= 0) initial!!.mediaVolumePercent.toString() else "") }
    var customReply by remember { mutableStateOf(initial?.customReply ?: "") }
    var showAppPicker by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PanelSurface,
        title = {
            Text(
                text = if (initial == null) "New Custom Command" else "Edit Custom Command",
                color = TextPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = triggerPhrase,
                    onValueChange = { triggerPhrase = it },
                    label = { Text("Voice Trigger (e.g. Study mode)") },
                    singleLine = true,
                    colors = editorFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("routine_trigger_input")
                )

                OutlinedTextField(
                    value = aliasesCsv,
                    onValueChange = { aliasesCsv = it },
                    label = { Text("Voice Aliases (comma separated)") },
                    placeholder = { Text("padhai mode, focus time") },
                    singleLine = true,
                    colors = editorFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Do Not Disturb", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                TriStateRow(selected = dndAction, onSelect = { dndAction = it })

                Text("Flashlight", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                TriStateRow(selected = flashlightAction, onSelect = { flashlightAction = it })

                OutlinedButton(
                    onClick = { showAppPicker = true },
                    border = BorderStroke(1.dp, HairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (selectedAppName.isNotBlank()) "Launch App: $selectedAppName" else "Choose App to Launch (Optional)",
                        color = ArcCyan
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = timerText,
                        onValueChange = { timerText = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text("Timer (min)") },
                        singleLine = true,
                        colors = editorFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = volumeText,
                        onValueChange = { volumeText = it.filter { ch -> ch.isDigit() }.take(3) },
                        label = { Text("Volume %") },
                        singleLine = true,
                        colors = editorFieldColors(),
                        modifier = Modifier.weight(1f)
                    )
                }

                OutlinedTextField(
                    value = customReply,
                    onValueChange = { customReply = it },
                    label = { Text("Spoken Confirmation (Optional)") },
                    singleLine = true,
                    colors = editorFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (triggerPhrase.isNotBlank()) {
                        onSave(
                            CustomCommandEntity(
                                id = initial?.id ?: 0L,
                                triggerPhrase = triggerPhrase.trim(),
                                aliasesCsv = aliasesCsv.trim(),
                                dndAction = dndAction,
                                flashlightAction = flashlightAction,
                                appPackageName = selectedPkg,
                                appDisplayName = selectedAppName,
                                timerMinutes = timerText.toIntOrNull()?.coerceIn(0, 720) ?: 0,
                                mediaVolumePercent = volumeText.toIntOrNull()?.coerceIn(0, 100) ?: -1,
                                customReply = customReply.trim(),
                                enabled = initial?.enabled ?: true
                            )
                        )
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidObsidian),
                modifier = Modifier.testTag("save_routine_button")
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = TextSecondary)
            }
        }
    )

    if (showAppPicker) {
        var filter by remember { mutableStateOf("") }
        val filteredApps = remember(installedApps, filter) {
            if (filter.isBlank()) installedApps
            else installedApps.filter { it.label.contains(filter, ignoreCase = true) }
        }
        AlertDialog(
            onDismissRequest = { showAppPicker = false },
            containerColor = PanelSurface,
            title = { Text("Select Installed App", color = TextPrimary) },
            text = {
                Column(modifier = Modifier.height(320.dp)) {
                    OutlinedTextField(
                        value = filter,
                        onValueChange = { filter = it },
                        placeholder = { Text("Search apps...") },
                        singleLine = true,
                        colors = editorFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            Text(
                                text = "None (Don't open an app)",
                                color = TextSecondary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedPkg = ""
                                        selectedAppName = ""
                                        showAppPicker = false
                                    }
                                    .padding(10.dp)
                            )
                        }
                        items(filteredApps, key = { it.packageName }) { app ->
                            Card(
                                colors = CardDefaults.cardColors(containerColor = PanelElevated),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedPkg = app.packageName
                                        selectedAppName = app.label
                                        showAppPicker = false
                                    }
                            ) {
                                Text(
                                    text = app.label,
                                    color = TextPrimary,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAppPicker = false }) {
                    Text("Close", color = ArcCyan)
                }
            }
        )
    }
}

@Composable
private fun TriStateRow(selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            RoutineToggle.UNCHANGED to "Skip",
            RoutineToggle.ON to "On",
            RoutineToggle.OFF to "Off"
        ).forEach { (value, label) ->
            FilterChip(
                selected = selected == value,
                onClick = { onSelect(value) },
                label = { Text(label) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = ArcCyan.copy(alpha = 0.22f),
                    selectedLabelColor = ArcCyan,
                    labelColor = TextSecondary
                )
            )
        }
    }
}

@Composable
private fun editorFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = ArcCyan,
    unfocusedBorderColor = HairlineBorder,
    focusedTextColor = TextPrimary,
    unfocusedTextColor = TextPrimary
)
