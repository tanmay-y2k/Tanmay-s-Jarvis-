package com.example.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.system.ThiaAccessibilityService
import com.example.system.ThiaDeviceAdminReceiver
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

private data class PermissionStep(
    val id: String,
    val title: String,
    val description: String,
    val icon: ImageVector,
    val isRequired: Boolean,
    val isGranted: (Context) -> Boolean
)

/**
 * First-run sequential permission setup wizard.
 * Walks through Microphone, Notifications, Contacts, Phone, Audio/Music, Device Admin,
 * Battery Optimization Exemption, and optional Accessibility Service one by one with plain explanations.
 */
@SuppressLint("BatteryLife")
@Composable
fun OnboardingPermissionsScreen(
    onFinished: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Incrementing refreshTick re-checks system settings (Device Admin, Battery, Accessibility) on resume
    var refreshTick by remember { mutableIntStateOf(0) }
    var currentStepIndex by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val steps = remember {
        buildList {
            add(
                PermissionStep(
                    id = "microphone",
                    title = "Microphone Access",
                    description = "Required so Thia can listen offline for \"Thia\" and understand your English, Hindi, or Hinglish voice commands.",
                    icon = Icons.Filled.Mic,
                    isRequired = true,
                    isGranted = { ctx ->
                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                    }
                )
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(
                    PermissionStep(
                        id = "notifications",
                        title = "Foreground Notifications",
                        description = "Shows the persistent Thia status bar notification so Android keeps the offline voice listener alive when the screen is off.",
                        icon = Icons.Filled.NotificationsActive,
                        isRequired = true,
                        isGranted = { ctx ->
                            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                                PackageManager.PERMISSION_GRANTED
                        }
                    )
                )
            }
            add(
                PermissionStep(
                    id = "contacts",
                    title = "Read Contacts",
                    description = "Lets Thia match spoken contact names locally (e.g., \"Call Mom\") with fuzzy matching and zero internet.",
                    icon = Icons.Filled.Contacts,
                    isRequired = false,
                    isGranted = { ctx ->
                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) ==
                            PackageManager.PERMISSION_GRANTED
                    }
                )
            )
            add(
                PermissionStep(
                    id = "phone",
                    title = "Place Phone Calls",
                    description = "Allows Thia to directly dial the matched contact hands-free without requiring you to tap the screen.",
                    icon = Icons.Filled.Call,
                    isRequired = false,
                    isGranted = { ctx ->
                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.CALL_PHONE) ==
                            PackageManager.PERMISSION_GRANTED
                    }
                )
            )
            add(
                PermissionStep(
                    id = "audio",
                    title = "Local Music & Audio",
                    description = "Scans your device's MP3 and audio files via MediaStore so Thia can play songs, liked tracks, and playlists offline.",
                    icon = Icons.Filled.LibraryMusic,
                    isRequired = false,
                    isGranted = { ctx ->
                        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            Manifest.permission.READ_MEDIA_AUDIO
                        } else {
                            Manifest.permission.READ_EXTERNAL_STORAGE
                        }
                        ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED
                    }
                )
            )
            add(
                PermissionStep(
                    id = "device_admin",
                    title = "Device Admin (Screen Lock)",
                    description = "Grants Android's force-lock permission so saying \"lock screen\" or \"screen off\" turns off your display immediately.",
                    icon = Icons.Filled.AdminPanelSettings,
                    isRequired = false,
                    isGranted = { ctx -> ThiaDeviceAdminReceiver.isAdminActive(ctx) }
                )
            )
            add(
                PermissionStep(
                    id = "battery",
                    title = "Disable Battery Optimization",
                    description = "Prevents Android Doze from freezing the offline microphone service while your screen is locked.",
                    icon = Icons.Filled.BatteryChargingFull,
                    isRequired = false,
                    isGranted = { ctx ->
                        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
                        pm.isIgnoringBatteryOptimizations(ctx.packageName)
                    }
                )
            )
            add(
                PermissionStep(
                    id = "accessibility",
                    title = "Navigation & Power Helper (Optional)",
                    description = "Optional Accessibility Service to open Android's power menu, recent apps, or home screen by voice. Thia never reads or uploads your screen.",
                    icon = Icons.Filled.AccessibilityNew,
                    isRequired = false,
                    isGranted = { ThiaAccessibilityService.isConnected() }
                )
            )
        }
    }

    val safeIndex = currentStepIndex.coerceIn(0, steps.lastIndex)
    val step = steps[safeIndex]
    // Read refreshTick so recomposition updates granted status after returning from system settings
    val isCurrentGranted = remember(safeIndex, refreshTick) { step.isGranted(context) }
    val grantedCount = remember(refreshTick) { steps.count { it.isGranted(context) } }

    val runtimePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        refreshTick++
        if (granted && currentStepIndex < steps.lastIndex) {
            currentStepIndex++
        }
    }

    val activityResultLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        refreshTick++
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(VoidObsidian, DeepSpace, VoidObsidian))
            )
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "THIA INITIALIZATION",
                        style = MaterialTheme.typography.labelLarge,
                        color = ArcCyan
                    )
                    Text(
                        text = "Tanmay's Hands-free Intelligent Assistant",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                    )
                }
                TextButton(
                    onClick = onFinished,
                    modifier = Modifier.testTag("onboarding_skip_all_button")
                ) {
                    Text("Skip Setup", color = TextSecondary)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = "Configure Offline Core",
                style = MaterialTheme.typography.headlineLarge,
                color = TextPrimary
            )
            Text(
                text = "Step ${safeIndex + 1} of ${steps.size} • $grantedCount enabled",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary
            )

            Spacer(modifier = Modifier.height(14.dp))

            LinearProgressIndicator(
                progress = { (safeIndex + 1).toFloat() / steps.size.toFloat() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
                color = ArcCyan,
                trackColor = PanelElevated
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Active Permission Step Card
            Card(
                colors = CardDefaults.cardColors(containerColor = PanelSurface),
                border = BorderStroke(1.dp, if (isCurrentGranted) PulseEmerald.copy(alpha = 0.6f) else HairlineBorder),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(24.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isCurrentGranted) PulseEmerald.copy(alpha = 0.16f)
                                    else ArcCyan.copy(alpha = 0.14f)
                                )
                        ) {
                            Icon(
                                imageVector = if (isCurrentGranted) Icons.Filled.CheckCircle else step.icon,
                                contentDescription = step.title,
                                tint = if (isCurrentGranted) PulseEmerald else ArcCyan,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(16.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (step.isRequired) "REQUIRED" else "OPTIONAL FEATURE",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (step.isRequired) ArcCyan else TextMuted
                            )
                            Text(
                                text = step.title,
                                style = MaterialTheme.typography.titleLarge,
                                color = TextPrimary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = step.description,
                        style = MaterialTheme.typography.bodyLarge,
                        color = TextSecondary
                    )

                    Spacer(modifier = Modifier.height(22.dp))

                    Button(
                        onClick = {
                            when (step.id) {
                                "microphone" -> runtimePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                "notifications" -> {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        runtimePermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                }
                                "contacts" -> runtimePermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                                "phone" -> runtimePermissionLauncher.launch(Manifest.permission.CALL_PHONE)
                                "audio" -> {
                                    val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        Manifest.permission.READ_MEDIA_AUDIO
                                    } else {
                                        Manifest.permission.READ_EXTERNAL_STORAGE
                                    }
                                    runtimePermissionLauncher.launch(perm)
                                }
                                "device_admin" -> {
                                    activityResultLauncher.launch(
                                        ThiaDeviceAdminReceiver.buildActivationIntent(context)
                                    )
                                }
                                "battery" -> {
                                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                        data = Uri.parse("package:${context.packageName}")
                                    }
                                    runCatching { activityResultLauncher.launch(intent) }.onFailure {
                                        activityResultLauncher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                                    }
                                }
                                "accessibility" -> {
                                    activityResultLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                }
                            }
                        },
                        enabled = !isCurrentGranted,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ArcCyan,
                            contentColor = VoidObsidian,
                            disabledContainerColor = PulseEmerald.copy(alpha = 0.20f),
                            disabledContentColor = PulseEmerald
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("grant_permission_${step.id}")
                    ) {
                        Text(
                            text = if (isCurrentGranted) "Granted" else "Grant ${step.title}",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Compact overview checklist of all steps so user can jump directly to any permission
            steps.forEachIndexed { idx, item ->
                val itemGranted = remember(idx, refreshTick) { item.isGranted(context) }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp)
                ) {
                    Icon(
                        imageVector = if (itemGranted) Icons.Filled.CheckCircle else item.icon,
                        contentDescription = null,
                        tint = when {
                            itemGranted -> PulseEmerald
                            idx == safeIndex -> ArcCyan
                            else -> TextMuted
                        },
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (idx == safeIndex) TextPrimary else TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = if (itemGranted) "READY" else if (idx == safeIndex) "ACTIVE" else "PENDING",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (itemGranted) PulseEmerald else if (idx == safeIndex) ArcCyan else TextMuted
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Bottom Back / Next / Finish navigation
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (safeIndex > 0) {
                OutlinedButton(
                    onClick = { currentStepIndex-- },
                    border = BorderStroke(1.dp, HairlineBorder),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                        .testTag("onboarding_back_button")
                ) {
                    Text("Previous", color = TextPrimary)
                }
            }

            Button(
                onClick = {
                    if (safeIndex < steps.lastIndex) {
                        currentStepIndex++
                    } else {
                        onFinished()
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (safeIndex == steps.lastIndex) PulseEmerald else PanelHighlightColor(),
                    contentColor = if (safeIndex == steps.lastIndex) VoidObsidian else TextPrimary
                ),
                modifier = Modifier
                    .weight(1.4f)
                    .height(50.dp)
                    .testTag("onboarding_next_button")
            ) {
                Text(
                    text = if (safeIndex == steps.lastIndex) "Launch Thia" else if (isCurrentGranted) "Next Step" else "Skip for Now",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }
    }
}

@Composable
private fun PanelHighlightColor() = PanelElevated
