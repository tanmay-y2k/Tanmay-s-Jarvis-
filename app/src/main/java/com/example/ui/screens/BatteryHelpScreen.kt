package com.example.ui.screens

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhoneAndroid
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.theme.AlertAmber
import com.example.ui.theme.ArcCyan
import com.example.ui.theme.DeepSpace
import com.example.ui.theme.HairlineBorder
import com.example.ui.theme.PanelElevated
import com.example.ui.theme.PanelSurface
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VoidObsidian

private data class OemGuide(
    val brand: String,
    val osName: String,
    val steps: List<String>
)

/**
 * Dedicated OEM Battery & Background Killing Help Screen with actionable steps
 * for Xiaomi (MIUI/HyperOS), Oppo (ColorOS), Vivo (Funtouch/OriginOS), and Samsung (One UI),
 * plus a transparent explanation of Android hardware power limits.
 */
@SuppressLint("BatteryLife")
@Composable
fun BatteryHelpScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    val guides = listOf(
        OemGuide(
            brand = "Xiaomi / Redmi / POCO",
            osName = "MIUI & HyperOS",
            steps = listOf(
                "1. Open Settings -> Apps -> Manage apps -> Jarvis.",
                "2. Turn ON \"Autostart\" (or Background autostart).",
                "3. Tap \"Battery saver\" -> select \"No restrictions\".",
                "4. Open Recent Apps, long-press the Jarvis card, and tap the Lock icon so MIUI never clears it."
            )
        ),
        OemGuide(
            brand = "Oppo / Realme / OnePlus",
            osName = "ColorOS / OxygenOS",
            steps = listOf(
                "1. Open Settings -> Apps -> App management -> Jarvis.",
                "2. Tap \"Battery usage\" -> enable \"Allow foreground activity\", \"Allow background activity\", and \"Allow auto-launch\".",
                "3. Go to Settings -> Battery -> More settings -> turn OFF \"Sleep standby optimization\" if Jarvis stops overnight.",
                "4. Lock Jarvis in the Recent Apps switcher (tap three dots -> Lock)."
            )
        ),
        OemGuide(
            brand = "Vivo / iQOO",
            osName = "Funtouch OS & OriginOS",
            steps = listOf(
                "1. Open Settings -> Apps -> See all apps -> Jarvis -> Battery -> select \"Unrestricted\".",
                "2. Open iManager -> App manager -> Autostart manager -> enable Jarvis.",
                "3. Go to Settings -> Battery -> Background power consumption management -> allow high background power for Jarvis.",
                "4. Lock Jarvis in Recent Apps by pulling down or tapping the card menu -> Lock."
            )
        ),
        OemGuide(
            brand = "Samsung Galaxy",
            osName = "One UI",
            steps = listOf(
                "1. Open Settings -> Apps -> Jarvis -> Battery -> select \"Unrestricted\".",
                "2. Go to Settings -> Battery -> Background usage limits -> \"Never auto sleeping apps\" -> tap '+' and add Jarvis.",
                "3. Turn OFF \"Put unused apps to sleep\" or keep Jarvis in the Never Sleeping list.",
                "4. On Android 14+, remember to tap the Jarvis reboot alert once after restarting your phone."
            )
        )
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(VoidObsidian, DeepSpace, VoidObsidian)))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("battery_help_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back to Settings",
                    tint = ArcCyan
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Column {
                Text(
                    text = "Background Reliability",
                    style = MaterialTheme.typography.headlineMedium,
                    color = TextPrimary
                )
                Text(
                    text = "PREVENT OEM BATTERY KILLING",
                    style = MaterialTheme.typography.labelSmall,
                    color = ArcCyan
                )
            }
        }

        // Quick Action Buttons to jump directly into Android Battery & App Info screens
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    runCatching { context.startActivity(intent) }.onFailure {
                        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = ArcCyan, contentColor = VoidObsidian),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("battery_unrestricted_button")
            ) {
                Icon(Icons.Filled.BatteryChargingFull, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Unrestricted")
            }

            OutlinedButton(
                onClick = {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${context.packageName}")
                    }
                    runCatching { context.startActivity(intent) }
                },
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .testTag("app_info_settings_button")
            ) {
                Text("App Info", color = TextPrimary)
            }
        }

        // Honest Android Platform Limitations Card
        Card(
            colors = CardDefaults.cardColors(containerColor = AlertAmber.copy(alpha = 0.10f)),
            border = BorderStroke(1.dp, AlertAmber.copy(alpha = 0.45f)),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.Top) {
                Icon(
                    imageVector = Icons.Filled.Info,
                    contentDescription = null,
                    tint = AlertAmber,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Android Hardware Power Limits",
                        style = MaterialTheme.typography.titleMedium,
                        color = AlertAmber
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Jarvis listens when your screen is OFF or LOCKED via a foreground microphone service. However, no Android app can run when the phone is completely powered off, and normal apps cannot power the device on or off (saying \"open power menu\" opens Android's shutdown dialog via the optional Accessibility Helper).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            }
        }

        // OEM Brand Step-by-Step Cards
        guides.forEach { guide ->
            Card(
                colors = CardDefaults.cardColors(containerColor = PanelSurface),
                border = BorderStroke(1.dp, HairlineBorder),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Filled.PhoneAndroid,
                            contentDescription = null,
                            tint = ArcCyan,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = guide.brand,
                            style = MaterialTheme.typography.titleLarge,
                            color = TextPrimary
                        )
                    }
                    Text(
                        text = guide.osName,
                        style = MaterialTheme.typography.labelSmall,
                        color = ArcCyan,
                        modifier = Modifier.padding(top = 2.dp, bottom = 10.dp)
                    )
                    guide.steps.forEach { step ->
                        Text(
                            text = step,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary,
                            modifier = Modifier.padding(vertical = 3.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}
