package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.prefs.ThiaPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Watchdog BroadcastReceiver triggered after task removal or OS termination to bring
 * [ThiaForegroundService] back online if the user left Thia enabled.
 */
class ServiceRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = ThiaPreferences(context.applicationContext).getSettingsOnce()
                if (settings.assistantEnabled) {
                    val started = ThiaForegroundService.startService(context.applicationContext)
                    if (!started) {
                        ThiaForegroundService.postResumeNeededAlert(context.applicationContext)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
