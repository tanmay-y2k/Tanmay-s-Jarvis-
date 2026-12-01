package com.example.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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
 * Shared real-time telemetry state observed by the Thia HUD UI and Foreground Notification.
 */
data class AssistantRuntimeState(
    val isServiceRunning: Boolean = false,
    val isMicActive: Boolean = false,
    val isWakeWordArmed: Boolean = false,
    val mode: AssistantMode = AssistantMode.OFFLINE,
    val activeWakeEngineLabel: String = "Vosk Offline Grammar",
    val activeSpeechEngineLabel: String = "Auto Offline (en-IN)",
    val audioAmplitude: Float = 0f,
    val partialTranscript: String = "",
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
    private val _state = MutableStateFlow(AssistantRuntimeState())
    val state: StateFlow<AssistantRuntimeState> = _state.asStateFlow()

    fun update(transform: (AssistantRuntimeState) -> AssistantRuntimeState) {
        _state.update(transform)
    }
}
