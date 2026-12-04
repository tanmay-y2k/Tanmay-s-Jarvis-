package com.example.voice

import android.os.SystemClock
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

/**
 * Operational state of the Thia offline voice pipeline, mapped cleanly to the
 * 3 core futuristic HUD phases: STANDBY, LISTENING, PROCESSING.
 */
enum class AssistantMode(val hudLabel: String, val corePhase: String) {
    OFFLINE("OFFLINE", "STANDBY"),
    INITIALIZING("BOOTING CORE", "PROCESSING"),
    STANDBY_WAKE_WORD("STANDBY • SAY \"THIA\"", "STANDBY"),
    LISTENING_COMMAND("LISTENING...", "LISTENING"),
    PROCESSING("PROCESSING", "PROCESSING"),
    SPEAKING("SPEAKING", "PROCESSING"),
    PAUSED("MIC PAUSED", "STANDBY"),
    MODEL_MISSING("MODEL SETUP NEEDED", "STANDBY"),
    ERROR("ATTENTION REQUIRED", "STANDBY")
}

/**
 * High-frequency live microphone telemetry separated from [AssistantRuntimeState] so
 * amplitude & partial transcript ticks ONLY recompose the orb/waveform and transcript line
 * (and never the rest of the screen). Throttled to ~15 updates per second (~66 ms).
 */
@Immutable
data class LiveAudioTelemetry(
    val audioAmplitude: Float = 0f,
    val partialTranscript: String = ""
)

/**
 * Low-frequency operational telemetry state observed by the Thia HUD UI and Foreground Notification.
 */
@Immutable
data class AssistantRuntimeState(
    val isServiceRunning: Boolean = false,
    val isMicActive: Boolean = false,
    val isWakeWordArmed: Boolean = false,
    val isAdaptiveStrictnessActive: Boolean = false,
    val mode: AssistantMode = AssistantMode.OFFLINE,
    val activeWakeEngineLabel: String = "Vosk Offline Grammar",
    val activeSpeechEngineLabel: String = "Auto Offline (en-IN)",
    val lastFinalTranscript: String = "",
    val lastAssistantReply: String = "Say \"Thia\" or tap the core. Say \"nothing\" to cancel accidental wake-ups.",
    val statusDetail: String = "100% offline core ready.",
    val isModelInstalled: Boolean = false,
    val modelInfoLabel: String = "Checking offline speech models...",
    val hasCustomPpnModel: Boolean = false,
    val ppnInfoLabel: String = "No custom thia_en_android.ppn imported yet",
    val isImportingModel: Boolean = false,
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val isDeviceOnline: Boolean = false
)

/**
 * Thread-safe process-wide state bus bridging [com.example.service.JarvisForegroundService]
 * and the Jetpack Compose UI layer.
 */
object JarvisStateHolder {
    private const val LITE_UI_THROTTLE_MS = 100L // ~10 updates/sec in Lite mode for Snapdragon 435
    private const val NORMAL_UI_THROTTLE_MS = 66L // ~15 updates/sec max when Lite mode is off

    @Volatile
    private var uiThrottleMs: Long = LITE_UI_THROTTLE_MS

    private val _state = MutableStateFlow(AssistantRuntimeState())
    val state: StateFlow<AssistantRuntimeState> = _state.asStateFlow()

    private val _liveAudio = MutableStateFlow(LiveAudioTelemetry())
    val liveAudio: StateFlow<LiveAudioTelemetry> = _liveAudio.asStateFlow()

    private val lastAmpEmitMs = AtomicLong(0L)
    private val lastPartialEmitMs = AtomicLong(0L)

    fun setLiteMode(enabled: Boolean) {
        uiThrottleMs = if (enabled) LITE_UI_THROTTLE_MS else NORMAL_UI_THROTTLE_MS
    }

    fun update(transform: (AssistantRuntimeState) -> AssistantRuntimeState) {
        _state.update(transform)
    }

    /**
     * Emits microphone amplitude to the UI at most ~10/sec in Lite mode (~15/sec otherwise).
     * Always passes 0f immediately.
     */
    fun updateAmplitude(amplitude: Float) {
        val clamped = amplitude.coerceIn(0f, 1f)
        val now = SystemClock.elapsedRealtime()
        if (clamped == 0f) {
            lastAmpEmitMs.set(now)
            if (_liveAudio.value.audioAmplitude != 0f) {
                _liveAudio.update { it.copy(audioAmplitude = 0f) }
            }
            return
        }
        val prev = lastAmpEmitMs.get()
        if (now - prev >= uiThrottleMs && lastAmpEmitMs.compareAndSet(prev, now)) {
            _liveAudio.update { it.copy(audioAmplitude = clamped) }
        }
    }

    /**
     * Emits live partial speech transcripts at most ~10/sec in Lite mode (always passes blank clears immediately).
     */
    fun updatePartialTranscript(partial: String) {
        val now = SystemClock.elapsedRealtime()
        if (partial.isEmpty()) {
            lastPartialEmitMs.set(now)
            if (_liveAudio.value.partialTranscript.isNotEmpty()) {
                _liveAudio.update { it.copy(partialTranscript = "") }
            }
            return
        }
        val prev = lastPartialEmitMs.get()
        if (now - prev >= uiThrottleMs && lastPartialEmitMs.compareAndSet(prev, now)) {
            if (_liveAudio.value.partialTranscript != partial) {
                _liveAudio.update { it.copy(partialTranscript = partial) }
            }
        }
    }

    fun resetLiveAudio() {
        val now = SystemClock.elapsedRealtime()
        lastAmpEmitMs.set(now)
        lastPartialEmitMs.set(now)
        val cur = _liveAudio.value
        if (cur.audioAmplitude != 0f || cur.partialTranscript.isNotEmpty()) {
            _liveAudio.value = LiveAudioTelemetry()
        }
    }
}
