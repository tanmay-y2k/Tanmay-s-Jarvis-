package com.example.service

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.JarvisApplication
import com.example.MainActivity
import com.example.R
import com.example.data.prefs.WakeWordEngineType
import com.example.voice.AssistantMode
import com.example.voice.JarvisStateHolder
import com.example.voice.OfflineVoicePipeline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Always-on offline voice assistant Foreground Service (`foregroundServiceType="microphone"`).
 *
 * Keeps Jarvis listening for "Hey Jarvis" even when the screen is turned off or the phone is locked:
 * - Acquires a CPU PARTIAL_WAKE_LOCK while active so the microphone loop isn't frozen in Doze.
 * - Shows a persistent dark notification with quick actions (Listen Now, Pause/Resume, Stop).
 * - Uses START_STICKY + AlarmManager watchdog in onTaskRemoved() to recover if killed by OEMs.
 * - Respects Android 12+/14+ background microphone foreground service restrictions gracefully.
 */
class JarvisForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var pipeline: OfflineVoicePipeline
    private var wakeLock: PowerManager.WakeLock? = null
    private var listeningLoopJob: Job? = null

    @Volatile
    private var isPaused: Boolean = false

    @Volatile
    private var manualTriggerRequested: Boolean = false

    @Volatile
    private var stoppedExplicitly: Boolean = false

    private val app: JarvisApplication
        get() = application as JarvisApplication

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels(this)
        pipeline = OfflineVoicePipeline(this, app.voskModelManager)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stoppedExplicitly = true
                serviceScope.launch { app.preferences.setAssistantEnabled(false) }
                stopAssistantAndSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                isPaused = true
                listeningLoopJob?.cancel()
                pipeline.stopActiveCapture()
                updateStateAndNotification(
                    mode = AssistantMode.PAUSED,
                    detail = "Listening paused. Tap Resume when ready."
                )
                return START_STICKY
            }
            ACTION_RESUME -> {
                isPaused = false
                if (!promoteToForeground()) return START_NOT_STICKY
                startListeningLoop()
                return START_STICKY
            }
            ACTION_MANUAL_LISTEN -> {
                if (!promoteToForeground()) return START_NOT_STICKY
                isPaused = false
                manualTriggerRequested = true
                // Interrupt standby wake-word wait immediately so user can speak right away
                listeningLoopJob?.cancel()
                pipeline.stopActiveCapture()
                startListeningLoop()
                return START_STICKY
            }
            ACTION_EXECUTE_TEXT -> {
                val commandText = intent.getStringExtra(EXTRA_COMMAND_TEXT).orEmpty()
                if (commandText.isNotBlank()) {
                    serviceScope.launch { executeTypedOrVoiceText(commandText, speakReply = true) }
                }
                return START_STICKY
            }
            else -> {
                // Default ACTION_START
                stoppedExplicitly = false
                isPaused = false
                if (!promoteToForeground()) return START_NOT_STICKY
                serviceScope.launch { app.preferences.setAssistantEnabled(true) }
                acquireCpuWakeLock()
                startListeningLoop()
                return START_STICKY
            }
        }
    }

    /**
     * Promotes this service to a microphone-typed foreground service with Android 12+/14+ guards.
     */
    private fun promoteToForeground(): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMic) {
            JarvisStateHolder.update {
                it.copy(
                    isServiceRunning = false,
                    mode = AssistantMode.ERROR,
                    statusDetail = "Microphone permission is required to start Jarvis."
                )
            }
            stopSelf()
            return false
        }

        val notification = buildNotification(
            mode = JarvisStateHolder.state.value.mode,
            subtitle = "Starting offline voice core..."
        )

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            JarvisStateHolder.update { it.copy(isServiceRunning = true) }
            true
        } catch (e: Exception) {
            // Android 12+/14+ throws ForegroundServiceStartNotAllowedException if started from background without exemption
            Log.e(TAG, "Cannot promote microphone foreground service from current state", e)
            JarvisStateHolder.update {
                it.copy(
                    isServiceRunning = false,
                    mode = AssistantMode.ERROR,
                    statusDetail = "Android blocked background mic start. Open Jarvis to resume."
                )
            }
            postResumeNeededAlert(this)
            stopSelf()
            false
        }
    }

    private fun startListeningLoop() {
        listeningLoopJob?.cancel()
        listeningLoopJob = serviceScope.launch {
            updateStateAndNotification(
                mode = AssistantMode.INITIALIZING,
                detail = "Loading offline Vosk speech model..."
            )

            val settings = app.preferences.getSettingsOnce()
            app.ttsEngine.updateVoiceParams(settings.speechRate, settings.ttsPitch)

            val modelReady = pipeline.ensureVoskLoaded()
            val wakeLabel = if (settings.wakeWordEngine == WakeWordEngineType.PORCUPINE &&
                settings.porcupineAccessKey.isNotBlank()
            ) {
                "Porcupine (Jarvis)"
            } else {
                "Vosk Grammar (Zero-Key)"
            }

            JarvisStateHolder.update {
                it.copy(
                    isModelInstalled = modelReady,
                    activeWakeEngineLabel = wakeLabel,
                    modelInfoLabel = if (modelReady) "Offline EN-US model loaded" else "Vosk model missing"
                )
            }

            if (!modelReady) {
                updateStateAndNotification(
                    mode = AssistantMode.MODEL_MISSING,
                    detail = "Install vosk-model-small-en-us-0.15 in assets/model-en-us or import ZIP in Settings."
                )
                return@launch
            }

            while (isActive && !isPaused) {
                val currentSettings = app.preferences.getSettingsOnce()
                val shouldSkipWake = manualTriggerRequested
                manualTriggerRequested = false

                val triggered = if (shouldSkipWake) {
                    true
                } else {
                    updateStateAndNotification(
                        mode = AssistantMode.STANDBY_WAKE_WORD,
                        detail = "Offline standby • Say \"Hey Jarvis\""
                    )
                    pipeline.awaitWakeWord(
                        settings = currentSettings,
                        onAmplitude = { amp ->
                            JarvisStateHolder.update { it.copy(audioAmplitude = amp * 0.45f) }
                        }
                    )
                }

                if (!isActive || isPaused) break
                if (!triggered) {
                    delay(400L)
                    continue
                }

                // Play subtle confirmation chime and open command capture window
                playActivationChime()
                var continueConversation = true
                while (continueConversation && isActive && !isPaused) {
                    continueConversation = captureAndExecuteOnce()
                }
            }
        }
    }

    /**
     * Listens for one spoken command via Vosk, parses intent, executes action, and speaks reply offline.
     * Returns true if Jarvis expects an immediate follow-up (e.g. contact disambiguation).
     */
    private suspend fun captureAndExecuteOnce(): Boolean {
        JarvisStateHolder.update { it.copy(partialTranscript = "") }
        updateStateAndNotification(
            mode = AssistantMode.LISTENING_COMMAND,
            detail = "Listening for your command..."
        )

        val spokenText = pipeline.listenForCommand(
            onAmplitude = { amp ->
                JarvisStateHolder.update { it.copy(audioAmplitude = amp) }
            },
            onPartialTranscript = { partial ->
                JarvisStateHolder.update { it.copy(partialTranscript = partial) }
            }
        )

        if (spokenText.isBlank()) {
            JarvisStateHolder.update {
                it.copy(
                    partialTranscript = "",
                    statusDetail = "Didn't catch that. Returning to standby."
                )
            }
            return false
        }

        return executeTypedOrVoiceText(spokenText, speakReply = true)
    }

    private suspend fun executeTypedOrVoiceText(text: String, speakReply: Boolean): Boolean {
        JarvisStateHolder.update {
            it.copy(
                lastFinalTranscript = text,
                partialTranscript = ""
            )
        }
        updateStateAndNotification(
            mode = AssistantMode.PROCESSING,
            detail = "Heard: \"$text\""
        )

        val result = app.commandExecutor.handleSpokenText(text)

        JarvisStateHolder.update {
            it.copy(lastAssistantReply = result.spokenResponse)
        }

        if (speakReply) {
            updateStateAndNotification(
                mode = AssistantMode.SPEAKING,
                detail = result.spokenResponse
            )
            // Microphone is already closed here so Jarvis never triggers on its own TTS voice
            app.ttsEngine.speakAndAwait(result.spokenResponse)
        }
        return result.expectFollowUp
    }

    private fun playActivationChime() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 110)
            serviceScope.launch {
                delay(200L)
                tone.release()
            }
        }
    }

    private fun updateStateAndNotification(mode: AssistantMode, detail: String) {
        JarvisStateHolder.update {
            it.copy(
                isServiceRunning = true,
                mode = mode,
                statusDetail = detail,
                audioAmplitude = if (mode == AssistantMode.STANDBY_WAKE_WORD || mode == AssistantMode.LISTENING_COMMAND) it.audioAmplitude else 0f
            )
        }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(mode, detail))
    }

    private fun buildNotification(mode: AssistantMode, subtitle: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val listenPending = serviceActionPendingIntent(ACTION_MANUAL_LISTEN, 101)
        val pauseResumeAction = if (isPaused) ACTION_RESUME else ACTION_PAUSE
        val pauseResumeLabel = if (isPaused) getString(R.string.notification_action_resume) else getString(R.string.notification_action_pause)
        val pauseResumePending = serviceActionPendingIntent(pauseResumeAction, 102)
        val stopPending = serviceActionPendingIntent(ACTION_STOP, 103)

        return NotificationCompat.Builder(this, CHANNEL_ASSISTANT_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Jarvis • ${mode.hudLabel}")
            .setContentText(subtitle)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, getString(R.string.notification_action_listen), listenPending)
            .addAction(0, pauseResumeLabel, pauseResumePending)
            .addAction(0, getString(R.string.notification_action_stop), stopPending)
            .build()
    }

    private fun serviceActionPendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, JarvisForegroundService::class.java).setAction(action)
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun acquireCpuWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Jarvis:AlwaysListeningCpuLock").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseCpuWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun stopAssistantAndSelf() {
        listeningLoopJob?.cancel()
        pipeline.stopActiveCapture()
        app.ttsEngine.stopSpeaking()
        releaseCpuWakeLock()
        JarvisStateHolder.update {
            it.copy(
                isServiceRunning = false,
                mode = AssistantMode.OFFLINE,
                audioAmplitude = 0f,
                partialTranscript = "",
                statusDetail = "Assistant stopped."
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // If user swiped the app away while Jarvis is active, schedule a watchdog restart
        if (!stoppedExplicitly) {
            scheduleWatchdogRestart(this)
        }
    }

    override fun onDestroy() {
        listeningLoopJob?.cancel()
        pipeline.releaseModel()
        releaseCpuWakeLock()
        serviceScope.cancel()
        JarvisStateHolder.update {
            it.copy(isServiceRunning = false, mode = AssistantMode.OFFLINE, audioAmplitude = 0f)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "JarvisForegroundService"
        const val CHANNEL_ASSISTANT_ID = "jarvis_assistant_channel"
        const val CHANNEL_ALERTS_ID = "jarvis_alerts_channel"
        private const val NOTIFICATION_ID = 4201
        private const val RESUME_ALERT_NOTIFICATION_ID = 4202

        const val ACTION_START = "com.example.jarvis.ACTION_START"
        const val ACTION_STOP = "com.example.jarvis.ACTION_STOP"
        const val ACTION_PAUSE = "com.example.jarvis.ACTION_PAUSE"
        const val ACTION_RESUME = "com.example.jarvis.ACTION_RESUME"
        const val ACTION_MANUAL_LISTEN = "com.example.jarvis.ACTION_MANUAL_LISTEN"
        const val ACTION_EXECUTE_TEXT = "com.example.jarvis.ACTION_EXECUTE_TEXT"
        const val EXTRA_COMMAND_TEXT = "extra_command_text"

        fun startService(context: Context): Boolean {
            val intent = Intent(context, JarvisForegroundService::class.java).setAction(ACTION_START)
            return try {
                ContextCompat.startForegroundService(context, intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "Unable to start foreground service from background", e)
                false
            }
        }

        fun stopService(context: Context) {
            val intent = Intent(context, JarvisForegroundService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        fun triggerManualListen(context: Context) {
            val intent = Intent(context, JarvisForegroundService::class.java).setAction(ACTION_MANUAL_LISTEN)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun ensureNotificationChannels(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val assistantChannel = NotificationChannel(
                CHANNEL_ASSISTANT_ID,
                context.getString(R.string.notification_channel_assistant_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notification_channel_assistant_desc)
                setShowBadge(false)
            }

            val alertsChannel = NotificationChannel(
                CHANNEL_ALERTS_ID,
                context.getString(R.string.notification_channel_alerts_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notification_channel_alerts_desc)
            }

            nm.createNotificationChannel(assistantChannel)
            nm.createNotificationChannel(alertsChannel)
        }

        /**
         * On Android 14+ (API 34+), the OS blocks starting a `microphone` foreground service
         * directly from BOOT_COMPLETED unless an Activity is launched. This notification lets
         * the user tap once after reboot to bring Jarvis straight back online.
         */
        fun postResumeNeededAlert(context: Context) {
            ensureNotificationChannels(context)
            val openIntent = PendingIntent.getActivity(
                context,
                201,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra("auto_start_jarvis", true)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val notification = NotificationCompat.Builder(context, CHANNEL_ALERTS_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Tap to Resume Jarvis Listening")
                .setContentText("Android 14+ requires one tap after reboot to reactivate the offline microphone.")
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build()

            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(RESUME_ALERT_NOTIFICATION_ID, notification)
        }

        fun scheduleWatchdogRestart(context: Context) {
            val restartIntent = Intent(context, ServiceRestartReceiver::class.java)
            val pending = PendingIntent.getBroadcast(
                context,
                301,
                restartIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + 2_500L,
                pending
            )
        }
    }
}
