package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.data.prefs.JarvisPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Restarts [JarvisForegroundService] automatically after phone reboot or app update,
 * if the user has enabled "Auto-Start on Boot" and previously had Jarvis active.
 *
 * Android 14+ (API 34+) note:
 * Starting a `microphone` foreground service directly from BOOT_COMPLETED is restricted by the OS.
 * We attempt start on Android 8–13, and on Android 14+ (or if OS throws a restriction exception),
 * we post a high-priority one-tap notification that opens Jarvis and immediately resumes listening.
 */
class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val prefs = JarvisPreferences(context.applicationContext)
                val settings = prefs.getSettingsOnce()
                if (!settings.autoStartOnBoot || !settings.assistantEnabled) {
                    return@launch
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    // Android 14+ prohibits starting microphone FGS directly from BOOT_COMPLETED
                    Log.i(TAG, "Android 14+ boot detected: posting one-tap resume alert.")
                    JarvisForegroundService.postResumeNeededAlert(context.applicationContext)
                } else {
                    val started = JarvisForegroundService.startService(context.applicationContext)
                    if (!started) {
                        JarvisForegroundService.postResumeNeededAlert(context.applicationContext)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error handling boot event", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "BootCompletedReceiver"
    }
}
