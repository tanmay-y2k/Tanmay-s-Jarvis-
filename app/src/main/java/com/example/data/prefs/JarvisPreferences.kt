package com.example.data.prefs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.jarvisDataStore: DataStore<Preferences> by preferencesDataStore(name = "jarvis_settings")

/**
 * Offline wake-word detection backend choice.
 * - VOSK_GRAMMAR: 100% offline with zero API keys using Vosk constrained grammar ("hey jarvis").
 * - PORCUPINE: Picovoice Porcupine neural wake-word engine with built-in "JARVIS" keyword (requires free AccessKey).
 */
enum class WakeWordEngineType(val label: String) {
    VOSK_GRAMMAR("Vosk Grammar (No Key Needed)"),
    PORCUPINE("Picovoice Porcupine (Built-in Jarvis)")
}

data class JarvisSettings(
    val onboardingCompleted: Boolean = false,
    val autoStartOnBoot: Boolean = true,
    val wakeWordEngine: WakeWordEngineType = WakeWordEngineType.VOSK_GRAMMAR,
    val porcupineAccessKey: String = "",
    val wakeSensitivity: Float = 0.65f,
    val speechRate: Float = 1.0f,
    val ttsPitch: Float = 0.92f,
    val assistantEnabled: Boolean = false
)

/**
 * Reactive DataStore wrapper storing Jarvis assistant settings locally on device.
 */
class JarvisPreferences(private val context: Context) {

    private object Keys {
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val WAKE_WORD_ENGINE = stringPreferencesKey("wake_word_engine")
        val PORCUPINE_ACCESS_KEY = stringPreferencesKey("porcupine_access_key")
        val WAKE_SENSITIVITY = floatPreferencesKey("wake_sensitivity")
        val SPEECH_RATE = floatPreferencesKey("speech_rate")
        val TTS_PITCH = floatPreferencesKey("tts_pitch")
        val ASSISTANT_ENABLED = booleanPreferencesKey("assistant_enabled")
    }

    val settingsFlow: Flow<JarvisSettings> = context.jarvisDataStore.data.map { prefs ->
        val savedKey = prefs[Keys.PORCUPINE_ACCESS_KEY].orEmpty()
        val envKey = runCatching { BuildConfig.PICOVOICE_ACCESS_KEY }
            .getOrDefault("")
            .takeUnless { it.equals("NONE", ignoreCase = true) }
            .orEmpty()
        val effectiveKey = savedKey.ifBlank { envKey }
        val engineName = prefs[Keys.WAKE_WORD_ENGINE]
        val engine = WakeWordEngineType.entries.find { it.name == engineName }
            ?: if (effectiveKey.isNotBlank()) WakeWordEngineType.PORCUPINE else WakeWordEngineType.VOSK_GRAMMAR

        JarvisSettings(
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: true,
            wakeWordEngine = engine,
            porcupineAccessKey = effectiveKey,
            wakeSensitivity = prefs[Keys.WAKE_SENSITIVITY] ?: 0.65f,
            speechRate = prefs[Keys.SPEECH_RATE] ?: 1.0f,
            ttsPitch = prefs[Keys.TTS_PITCH] ?: 0.92f,
            assistantEnabled = prefs[Keys.ASSISTANT_ENABLED] ?: false
        )
    }

    suspend fun getSettingsOnce(): JarvisSettings = settingsFlow.first()

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.jarvisDataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setAutoStartOnBoot(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.AUTO_START_ON_BOOT] = enabled }
    }

    suspend fun setWakeWordEngine(engine: WakeWordEngineType) {
        context.jarvisDataStore.edit { it[Keys.WAKE_WORD_ENGINE] = engine.name }
    }

    suspend fun setPorcupineAccessKey(key: String) {
        context.jarvisDataStore.edit { it[Keys.PORCUPINE_ACCESS_KEY] = key.trim() }
    }

    suspend fun setWakeSensitivity(value: Float) {
        context.jarvisDataStore.edit { it[Keys.WAKE_SENSITIVITY] = value.coerceIn(0.1f, 1.0f) }
    }

    suspend fun setSpeechRate(rate: Float) {
        context.jarvisDataStore.edit { it[Keys.SPEECH_RATE] = rate.coerceIn(0.6f, 1.6f) }
    }

    suspend fun setAssistantEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.ASSISTANT_ENABLED] = enabled }
    }
}
