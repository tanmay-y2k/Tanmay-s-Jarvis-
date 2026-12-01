package com.example.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Operational state of the offline Jarvis voice pipeline.
 */
enum class AssistantMode(val hudLabel: String) {
    OFFLINE("STANDBY OFF"),
    INITIALIZING("BOOTING CORE"),
    STANDBY_WAKE_WORD("LISTENING FOR \"HEY JARVIS\""),
    LISTENING_COMMAND("LISTENING..."),
    PROCESSING("PROCESSING"),
    SPEAKING("SPEAKING"),
    PAUSED("PAUSED"),
    MODEL_MISSING("VOSK MODEL NEEDED"),
    ERROR("ATTENTION REQUIRED")
}

/**
 * Shared real-time telemetry state observed by the Jarvis HUD UI and Foreground Notification.
 */
data class AssistantRuntimeState(
    val isServiceRunning: Boolean = false,
    val mode: AssistantMode = AssistantMode.OFFLINE,
    val activeWakeEngineLabel: String = "Vosk Grammar",
    val audioAmplitude: Float = 0f,          // 0f..1f real-time mic RMS driving the orb
    val partialTranscript: String = "",      // Live words as Vosk recognizes them
    val lastFinalTranscript: String = "",    // Most recent finalized user utterance
    val lastAssistantReply: String = "Say \"Hey Jarvis\" or tap the core to speak.",
    val statusDetail: String = "Offline core ready.",
    val isModelInstalled: Boolean = false,
    val modelInfoLabel: String = "Checking offline model...",
    val isImportingModel: Boolean = false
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
