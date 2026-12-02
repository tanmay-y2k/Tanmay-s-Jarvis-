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
import com.example.data.prefs.JarvisSettings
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
 * Compliant always-on offline microphone Foreground Service (`foregroundServiceType="microphone"`) for THIA.
 *
 * Low-Latency & Safety Architecture:
 * - Pre-warms Vosk wake + command recognizers, Android offline SpeechRecognizer, TTS, and activation chime
 *   on startup so there is zero cold-start lag after saying "Thia".
 * - Plays ONLY a non-blocking fire-and-forget activation chime after wake detection by default (no spoken
 *   wake greeting unless the user enables "Speak a reply after wake word" in Settings).
 * - Uses a single continuous AudioRecord handover when Vosk is active so the first words after "Thia"
 *   are captured immediately with zero mic gap.
 * - Executes intents immediately on final text without waiting for reply TTS to finish.
 * - Immediately stops hearing and returns quietly to STANDBY when the user says "nothing" / "kuch nahi".
 * - Wraps every command & loop step in safe try/catch guards so no single failure ever crashes the app.
 */
class JarvisForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var pipeline: OfflineVoicePipeline
    private var wakeLock: PowerManager.WakeLock? = null
    private var listeningLoopJob: Job? = null

    // Pre-allocated ToneGenerator for zero-latency non-blocking activation chime
    private var chimeToneGenerator: ToneGenerator? = null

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
        pipeline = OfflineVoicePipeline(this, app.voskModelManager, app.wakeWordModelManager)
        chimeToneGenerator = runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55) }.getOrNull()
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
                JarvisStateHolder.resetLiveAudio()
                releaseCpuWakeLock()
                updateStateAndNotification(
                    mode = AssistantMode.PAUSED,
                    detail = "Microphone released. Tap Resume Mic when ready."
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
                listeningLoopJob?.cancel()
                pipeline.stopActiveCapture()
                startListeningLoop()
                return START_STICKY
            }
            ACTION_RELOAD_SETTINGS -> {
                if (JarvisStateHolder.state.value.isServiceRunning && !isPaused) {
                    listeningLoopJob?.cancel()
                    pipeline.stopActiveCapture()
                    startListeningLoop()
                }
                return START_STICKY
            }
            ACTION_EXECUTE_TEXT -> {
                val commandText = intent.getStringExtra(EXTRA_COMMAND_TEXT).orEmpty()
                if (commandText.isNotBlank()) {
                    serviceScope.launch {
                        runCatching { executeTypedOrVoiceText(commandText, speakReply = true) }
                            .onFailure { Log.e(TAG, "Text command failed safely", it) }
                    }
                }
                return START_STICKY
            }
            else -> {
                stoppedExplicitly = false
                isPaused = false
                if (!promoteToForeground()) return START_NOT_STICKY
                serviceScope.launch { app.preferences.setAssistantEnabled(true) }
                startListeningLoop()
                return START_STICKY
            }
        }
    }

    private fun promoteToForeground(): Boolean {
        val hasMic = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMic) {
            JarvisStateHolder.update {
                it.copy(
                    isServiceRunning = false,
                    isMicActive = false,
                    isWakeWordArmed = false,
                    mode = AssistantMode.ERROR,
                    statusDetail = "Microphone permission is required to start Thia."
                )
            }
            stopSelf()
            return false
        }

        val notification = buildNotification(
            mode = JarvisStateHolder.state.value.mode,
            subtitle = "Starting Thia offline voice core..."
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
            Log.e(TAG, "Cannot promote microphone foreground service from current state", e)
            JarvisStateHolder.update {
                it.copy(
                    isServiceRunning = false,
                    isMicActive = false,
                    isWakeWordArmed = false,
                    mode = AssistantMode.ERROR,
                    statusDetail = "Android blocked background mic start. Open Thia to resume."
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
                detail = "Warming up offline voice engines..."
            )

            val settings = app.preferences.getSettingsOnce()
            OfflineVoicePipeline.setLiveSensitivity(settings.wakeSensitivity)
            app.ttsEngine.updateVoiceParams(
                rate = settings.speechRate,
                pitchValue = settings.ttsPitch,
                voiceName = settings.selectedTtsVoiceName
            )

            // Pre-warm TTS and Android SpeechRecognizer concurrently while Vosk loads
            launch { app.ttsEngine.warmUp() }
            launch { pipeline.warmUpEngines() }

            // Only hold a CPU wake lock when battery-saver mode is OFF
            if (settings.batterySaverMode) {
                releaseCpuWakeLock()
            } else {
                acquireCpuWakeLock()
            }

            val voskLoaded = pipeline.ensureVoskLoaded(settings.speechLanguage)
            val customPpn = app.wakeWordModelManager.ensureCustomPpnReady()
            val androidSttReady = pipeline.isAndroidOfflineSttAvailable()

            JarvisStateHolder.update {
                it.copy(
                    isModelInstalled = voskLoaded,
                    hasCustomPpnModel = customPpn != null,
                    ppnInfoLabel = if (customPpn != null) "Custom Thia model ready (${customPpn.name})" else "No custom thia_en_android.ppn imported yet",
                    modelInfoLabel = when {
                        voskLoaded -> "Vosk offline model warm & ready"
                        androidSttReady -> "Using Android Offline STT fallback (Vosk ZIP optional)"
                        else -> "Install Vosk en-IN/hi-IN ZIP in Settings"
                    }
                )
            }

            val canWakeWord = (customPpn != null && settings.porcupineAccessKey.isNotBlank()) || voskLoaded

            while (isActive && !isPaused) {
                try {
                    val currentSettings = app.preferences.getSettingsOnce()
                    val shouldSkipWake = manualTriggerRequested
                    manualTriggerRequested = false

                    var capturedInSingleStream: String? = null

                    if (!shouldSkipWake) {
                        if (!currentSettings.wakeWordEnabled) {
                            JarvisStateHolder.update { it.copy(isWakeWordArmed = false, isMicActive = false) }
                            JarvisStateHolder.resetLiveAudio()
                            updateStateAndNotification(
                                mode = AssistantMode.STANDBY_WAKE_WORD,
                                detail = "Wake word disabled • Tap orb or Listen Now to speak"
                            )
                            delay(30_000L)
                            continue
                        }

                        if (!canWakeWord) {
                            JarvisStateHolder.update { it.copy(isWakeWordArmed = false, isMicActive = false) }
                            JarvisStateHolder.resetLiveAudio()
                            updateStateAndNotification(
                                mode = if (androidSttReady) AssistantMode.STANDBY_WAKE_WORD else AssistantMode.MODEL_MISSING,
                                detail = if (androidSttReady) {
                                    "Tap orb to speak (import Thia .ppn or Vosk ZIP for hands-free wake word)"
                                } else {
                                    "Import Vosk en-IN ZIP or Thia .ppn in Settings"
                                }
                            )
                            delay(30_000L)
                            continue
                        }

                        updateStateAndNotification(
                            mode = AssistantMode.STANDBY_WAKE_WORD,
                            detail = "Offline standby • Say \"Thia\""
                        )

                        val wakeOutcome = pipeline.awaitWakeAndCaptureCommand(
                            settings = currentSettings,
                            onWakeDetected = {
                                // Fire-and-forget non-blocking chime + immediate HUD switch to LISTENING
                                playActivationChime()
                                JarvisStateHolder.updatePartialTranscript("")
                                updateStateAndNotification(
                                    mode = AssistantMode.LISTENING_COMMAND,
                                    detail = "Listening (${currentSettings.speechLanguage.bcp47}) • Say \"nothing\" to cancel"
                                )
                            },
                            onAmplitude = { amp -> JarvisStateHolder.updateAmplitude(amp) },
                            onPartialTranscript = { partial -> JarvisStateHolder.updatePartialTranscript(partial) },
                            onWakeEngineResolved = { label ->
                                JarvisStateHolder.update { it.copy(activeWakeEngineLabel = label) }
                            },
                            onSpeechEngineResolved = { label ->
                                JarvisStateHolder.update { it.copy(activeSpeechEngineLabel = label) }
                            }
                        )

                        if (!isActive || isPaused) break
                        if (!wakeOutcome.wakeDetected) {
                            delay(100L)
                            continue
                        }

                        if (wakeOutcome.usedSingleStream) {
                            capturedInSingleStream = wakeOutcome.commandText
                        } else if (currentSettings.speakWakeReply) {
                            // Optional user-enabled spoken wake reply (OFF by default)
                            val ack = app.conversationEngine.wakeAck(currentSettings.responseLanguage)
                            JarvisStateHolder.update { it.copy(lastAssistantReply = ack) }
                            app.ttsEngine.speakAndAwait(ack)
                        }
                    } else {
                        // Manual tap on orb / notification: fire non-blocking chime and listen immediately
                        playActivationChime()
                    }

                    if (!isActive || isPaused) break

                    // Execute immediately if single-stream already captured the command, otherwise capture now
                    var continueConversation = if (capturedInSingleStream != null) {
                        handleCapturedText(capturedInSingleStream)
                    } else {
                        captureAndExecuteOnce(currentSettings)
                    }

                    while (continueConversation && isActive && !isPaused) {
                        continueConversation = captureAndExecuteOnce(currentSettings)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.e(TAG, "Recovered from unexpected voice loop error", t)
                    JarvisStateHolder.resetLiveAudio()
                    updateStateAndNotification(
                        mode = AssistantMode.STANDBY_WAKE_WORD,
                        detail = "Recovered from audio hiccup • Say \"Thia\""
                    )
                    delay(250L)
                }
            }
        }
    }

    private suspend fun captureAndExecuteOnce(settings: JarvisSettings): Boolean {
        JarvisStateHolder.updatePartialTranscript("")
        updateStateAndNotification(
            mode = AssistantMode.LISTENING_COMMAND,
            detail = "Listening (${settings.speechLanguage.bcp47}) • Say \"nothing\" to cancel"
        )

        val spokenText = pipeline.listenForCommand(
            settings = settings,
            onAmplitude = { amp -> JarvisStateHolder.updateAmplitude(amp) },
            onPartialTranscript = { partial -> JarvisStateHolder.updatePartialTranscript(partial) },
            onEngineResolved = { label ->
                JarvisStateHolder.update { it.copy(activeSpeechEngineLabel = label) }
            }
        )

        return handleCapturedText(spokenText)
    }

    private suspend fun handleCapturedText(spokenText: String): Boolean {
        if (spokenText.isBlank()) {
            JarvisStateHolder.resetLiveAudio()
            JarvisStateHolder.update {
                it.copy(statusDetail = "No speech detected. Returning to standby.")
            }
            return false
        }
        return executeTypedOrVoiceText(spokenText, speakReply = true)
    }

    private suspend fun executeTypedOrVoiceText(text: String, speakReply: Boolean): Boolean {
        JarvisStateHolder.resetLiveAudio()
        JarvisStateHolder.update {
            it.copy(lastFinalTranscript = text)
        }
        updateStateAndNotification(
            mode = AssistantMode.PROCESSING,
            detail = "Processing: \"$text\""
        )

        val result = try {
            app.commandExecutor.handleSpokenText(text)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Command execution failed safely for \"$text\"", t)
            com.example.system.ExecutionResult(
                spokenResponse = "Sorry, something went wrong running that command."
            )
        }

        // Accidental wake-up dismissal ("nothing" / "kuch nahi"): immediately stop listening & return quietly to STANDBY
        if (result.silentDismiss) {
            JarvisStateHolder.resetLiveAudio()
            JarvisStateHolder.update {
                it.copy(lastAssistantReply = result.spokenResponse)
            }
            updateStateAndNotification(
                mode = AssistantMode.STANDBY_WAKE_WORD,
                detail = "Dismissed (\"$text\") • Back to standby"
            )
            return false
        }

        JarvisStateHolder.update {
            it.copy(lastAssistantReply = result.spokenResponse)
        }

        if (speakReply) {
            if (result.expectFollowUp) {
                // Only wait for TTS when asking a disambiguation question ("Say one or two...")
                updateStateAndNotification(
                    mode = AssistantMode.SPEAKING,
                    detail = result.spokenResponse
                )
                app.ttsEngine.speakAndAwait(result.spokenResponse)
            } else {
                // Non-blocking TTS: fire reply speech immediately without stalling the loop!
                updateStateAndNotification(
                    mode = AssistantMode.SPEAKING,
                    detail = result.spokenResponse
                )
                app.ttsEngine.speakAsync(result.spokenResponse) {
                    if (JarvisStateHolder.state.value.mode == AssistantMode.SPEAKING && !isPaused) {
                        updateStateAndNotification(
                            mode = AssistantMode.STANDBY_WAKE_WORD,
                            detail = "Offline standby • Say \"Thia\""
                        )
                    }
                }
            }
        }
        return result.expectFollowUp
    }

    /**
     * Zero-blocking fire-and-forget activation chime using the pre-warmed [ToneGenerator].
     */
    private fun playActivationChime() {
        runCatching {
            val tone = chimeToneGenerator ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 55).also {
                chimeToneGenerator = it
            }
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 85)
        }
    }

    private fun updateStateAndNotification(mode: AssistantMode, detail: String) {
        JarvisStateHolder.update {
            it.copy(
                isServiceRunning = true,
                mode = mode,
                statusDetail = detail
            )
        }
        if (mode != AssistantMode.STANDBY_WAKE_WORD && mode != AssistantMode.LISTENING_COMMAND) {
            JarvisStateHolder.updateAmplitude(0f)
        }
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildNotification(mode, detail))
        }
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
            .setContentTitle("Thia • ${mode.corePhase}")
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
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Thia:AlwaysListeningCpuLock").apply {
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
        JarvisStateHolder.resetLiveAudio()
        releaseCpuWakeLock()
        JarvisStateHolder.update {
            it.copy(
                isServiceRunning = false,
                isMicActive = false,
                isWakeWordArmed = false,
                mode = AssistantMode.OFFLINE,
                statusDetail = "Microphone released. Thia is offline."
            )
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!stoppedExplicitly) {
            scheduleWatchdogRestart(this)
        }
    }

    override fun onDestroy() {
        listeningLoopJob?.cancel()
        runCatching { chimeToneGenerator?.release() }
        chimeToneGenerator = null
        serviceScope.launch { pipeline.releaseAll() }
        pipeline.releaseModel()
        releaseCpuWakeLock()
        serviceScope.cancel()
        JarvisStateHolder.resetLiveAudio()
        JarvisStateHolder.update {
            it.copy(
                isServiceRunning = false,
                isMicActive = false,
                isWakeWordArmed = false,
                mode = AssistantMode.OFFLINE
            )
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
        const val ACTION_RELOAD_SETTINGS = "com.example.jarvis.ACTION_RELOAD_SETTINGS"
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

        fun pauseMic(context: Context) {
            val intent = Intent(context, JarvisForegroundService::class.java).setAction(ACTION_PAUSE)
            runCatching { context.startService(intent) }
        }

        fun resumeMic(context: Context) {
            val intent = Intent(context, JarvisForegroundService::class.java).setAction(ACTION_RESUME)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun reloadSettings(context: Context) {
            val intent = Intent(context, JarvisForegroundService::class.java).setAction(ACTION_RELOAD_SETTINGS)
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
                .setContentTitle("Tap to Resume Thia Listening")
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
