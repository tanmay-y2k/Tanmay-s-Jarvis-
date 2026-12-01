package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.prefs.JarvisPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Watchdog BroadcastReceiver triggered after task removal or OS termination to bring
 * [JarvisForegroundService] back online if the user left Jarvis enabled.
 */
class ServiceRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val settings = JarvisPreferences(context.applicationContext).getSettingsOnce()
                if (settings.assistantEnabled) {
                    val started = JarvisForegroundService.startService(context.applicationContext)
                    if (!started) {
                        JarvisForegroundService.postResumeNeededAlert(context.applicationContext)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
