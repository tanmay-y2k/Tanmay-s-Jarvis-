package com.example.data.prefs

import android.content.Context
import androidx.compose.runtime.Immutable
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
 * Offline wake-word detection backend choice for "Thia".
 * - PORCUPINE_CUSTOM_THIA: Uses a genuinely trained custom Porcupine `.ppn` file for "Thia"
 *   (bundled in `assets/wakeword/thia_en_android.ppn` or imported on-device in Settings).
 * - VOSK_GRAMMAR_THIA: Zero-key offline fallback using a Vosk constrained phonetic grammar
 *   tuned for "Thia" with automatic gain normalization for soft/whispered voices.
 */
enum class WakeWordEngineType(val label: String) {
    PORCUPINE_CUSTOM_THIA("Porcupine Custom \"Thia\" (.ppn Model)"),
    VOSK_GRAMMAR_THIA("Vosk Offline Grammar (No Key Needed)")
}

/**
 * Speech-to-Text engine preference (always offline-first).
 */
enum class SpeechEngineType(val label: String) {
    AUTO_OFFLINE("Auto Offline (Vosk -> Android On-Device)"),
    VOSK_OFFLINE("Vosk Embedded Model Only"),
    ANDROID_OFFLINE("Android Offline SpeechRecognizer")
}

/**
 * Recognition language profile tuned for Indian users.
 */
enum class SpeechLanguage(val bcp47: String, val label: String) {
    ENGLISH_IN("en-IN", "English (India) + Hinglish"),
    HINDI_IN("hi-IN", "Hindi (India) + Hinglish"),
    HINGLISH_AUTO("en-IN", "Hinglish Hybrid (en-IN / hi-IN)")
}

/**
 * Spoken response language style.
 */
enum class ResponseLanguage(val label: String) {
    AUTO_MATCH("Auto-match (English / Hinglish)"),
    ENGLISH("English"),
    HINDI_HINGLISH("Hinglish / Hindi")
}

@Immutable
data class JarvisSettings(
    val onboardingCompleted: Boolean = false,
    val autoStartOnBoot: Boolean = true,
    val wakeWordEnabled: Boolean = true,
    val speakWakeReply: Boolean = false,
    val quietHomeMode: Boolean = false,
    val wakeWordEngine: WakeWordEngineType = WakeWordEngineType.VOSK_GRAMMAR_THIA,
    val speechEngine: SpeechEngineType = SpeechEngineType.AUTO_OFFLINE,
    val speechLanguage: SpeechLanguage = SpeechLanguage.ENGLISH_IN,
    val responseLanguage: ResponseLanguage = ResponseLanguage.AUTO_MATCH,
    val porcupineAccessKey: String = "",
    val wakeSensitivity: Float = 0.78f,
    val speechRate: Float = 0.95f,
    val ttsPitch: Float = 1.0f,
    val selectedTtsVoiceName: String = "",
    val batterySaverMode: Boolean = false,
    val liteMode: Boolean = true,
    val safeMusicMode: Boolean = true,
    val assistantEnabled: Boolean = false,
    // Hybrid system settings (offline always first; online only on unmatched questions/fallback)
    val allowOnlineAnswers: Boolean = true,
    val askBeforeUsingInternet: Boolean = true,
    val geminiApiKey: String = ""
)

/**
 * Reactive DataStore wrapper storing Thia assistant settings locally on device.
 */
class JarvisPreferences(private val context: Context) {

    private object Keys {
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val SPEAK_WAKE_REPLY = booleanPreferencesKey("speak_wake_reply")
        val QUIET_HOME_MODE = booleanPreferencesKey("quiet_home_mode")
        val WAKE_WORD_ENGINE = stringPreferencesKey("wake_word_engine")
        val SPEECH_ENGINE = stringPreferencesKey("speech_engine")
        val SPEECH_LANGUAGE = stringPreferencesKey("speech_language")
        val RESPONSE_LANGUAGE = stringPreferencesKey("response_language")
        val PORCUPINE_ACCESS_KEY = stringPreferencesKey("porcupine_access_key")
        val WAKE_SENSITIVITY = floatPreferencesKey("wake_sensitivity")
        val SPEECH_RATE = floatPreferencesKey("speech_rate")
        val TTS_PITCH = floatPreferencesKey("tts_pitch")
        val SELECTED_TTS_VOICE = stringPreferencesKey("selected_tts_voice")
        val BATTERY_SAVER_MODE = booleanPreferencesKey("battery_saver_mode")
        val LITE_MODE = booleanPreferencesKey("lite_mode")
        val SAFE_MUSIC_MODE = booleanPreferencesKey("safe_music_mode")
        val ASSISTANT_ENABLED = booleanPreferencesKey("assistant_enabled")
        val ALLOW_ONLINE_ANSWERS = booleanPreferencesKey("allow_online_answers")
        val ASK_BEFORE_USING_INTERNET = booleanPreferencesKey("ask_before_using_internet")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
    }

    val settingsFlow: Flow<JarvisSettings> = context.jarvisDataStore.data.map { prefs ->
        val savedKey = prefs[Keys.PORCUPINE_ACCESS_KEY].orEmpty()
        val envKey = runCatching { BuildConfig.PICOVOICE_ACCESS_KEY }
            .getOrDefault("")
            .takeUnless { it.equals("NONE", ignoreCase = true) }
            .orEmpty()
        val effectiveKey = savedKey.ifBlank { envKey }

        // Migrate legacy enum names gracefully if upgrading from Jarvis v1
        val rawEngine = prefs[Keys.WAKE_WORD_ENGINE]
        val engine = when (rawEngine) {
            "PORCUPINE" -> WakeWordEngineType.PORCUPINE_CUSTOM_THIA
            "VOSK_GRAMMAR" -> WakeWordEngineType.VOSK_GRAMMAR_THIA
            else -> WakeWordEngineType.entries.find { it.name == rawEngine }
                ?: WakeWordEngineType.VOSK_GRAMMAR_THIA
        }

        val speechEngine = SpeechEngineType.entries.find { it.name == prefs[Keys.SPEECH_ENGINE] }
            ?: SpeechEngineType.AUTO_OFFLINE
        val speechLanguage = SpeechLanguage.entries.find { it.name == prefs[Keys.SPEECH_LANGUAGE] }
            ?: SpeechLanguage.ENGLISH_IN
        val responseLanguage = ResponseLanguage.entries.find { it.name == prefs[Keys.RESPONSE_LANGUAGE] }
            ?: ResponseLanguage.AUTO_MATCH

        JarvisSettings(
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: true,
            wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: true,
            speakWakeReply = prefs[Keys.SPEAK_WAKE_REPLY] ?: false,
            quietHomeMode = prefs[Keys.QUIET_HOME_MODE] ?: false,
            wakeWordEngine = engine,
            speechEngine = speechEngine,
            speechLanguage = speechLanguage,
            responseLanguage = responseLanguage,
            porcupineAccessKey = effectiveKey,
            wakeSensitivity = prefs[Keys.WAKE_SENSITIVITY] ?: 0.78f,
            speechRate = prefs[Keys.SPEECH_RATE] ?: 0.95f,
            ttsPitch = prefs[Keys.TTS_PITCH] ?: 1.0f,
            selectedTtsVoiceName = prefs[Keys.SELECTED_TTS_VOICE].orEmpty(),
            batterySaverMode = prefs[Keys.BATTERY_SAVER_MODE] ?: false,
            liteMode = prefs[Keys.LITE_MODE] ?: true,
            safeMusicMode = prefs[Keys.SAFE_MUSIC_MODE] ?: true,
            assistantEnabled = prefs[Keys.ASSISTANT_ENABLED] ?: false,
            allowOnlineAnswers = prefs[Keys.ALLOW_ONLINE_ANSWERS] ?: true,
            askBeforeUsingInternet = prefs[Keys.ASK_BEFORE_USING_INTERNET] ?: true,
            geminiApiKey = prefs[Keys.GEMINI_API_KEY].orEmpty()
        )
    }

    suspend fun getSettingsOnce(): JarvisSettings = settingsFlow.first()

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.jarvisDataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setAutoStartOnBoot(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.AUTO_START_ON_BOOT] = enabled }
    }

    suspend fun setWakeWordEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.WAKE_WORD_ENABLED] = enabled }
    }

    suspend fun setSpeakWakeReply(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.SPEAK_WAKE_REPLY] = enabled }
    }

    suspend fun setQuietHomeMode(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.QUIET_HOME_MODE] = enabled }
    }

    suspend fun setWakeWordEngine(engine: WakeWordEngineType) {
        context.jarvisDataStore.edit { it[Keys.WAKE_WORD_ENGINE] = engine.name }
    }

    suspend fun setSpeechEngine(engine: SpeechEngineType) {
        context.jarvisDataStore.edit { it[Keys.SPEECH_ENGINE] = engine.name }
    }

    suspend fun setSpeechLanguage(language: SpeechLanguage) {
        context.jarvisDataStore.edit { it[Keys.SPEECH_LANGUAGE] = language.name }
    }

    suspend fun setResponseLanguage(language: ResponseLanguage) {
        context.jarvisDataStore.edit { it[Keys.RESPONSE_LANGUAGE] = language.name }
    }

    suspend fun setPorcupineAccessKey(key: String) {
        context.jarvisDataStore.edit { it[Keys.PORCUPINE_ACCESS_KEY] = key.trim() }
    }

    suspend fun setWakeSensitivity(value: Float) {
        context.jarvisDataStore.edit { it[Keys.WAKE_SENSITIVITY] = value.coerceIn(0.15f, 0.95f) }
    }

    suspend fun setSpeechRate(rate: Float) {
        context.jarvisDataStore.edit { it[Keys.SPEECH_RATE] = rate.coerceIn(0.6f, 1.6f) }
    }

    suspend fun setTtsPitch(pitch: Float) {
        context.jarvisDataStore.edit { it[Keys.TTS_PITCH] = pitch.coerceIn(0.65f, 1.35f) }
    }

    suspend fun setSelectedTtsVoiceName(voiceName: String) {
        context.jarvisDataStore.edit { it[Keys.SELECTED_TTS_VOICE] = voiceName }
    }

    suspend fun setBatterySaverMode(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.BATTERY_SAVER_MODE] = enabled }
    }

    suspend fun setLiteMode(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.LITE_MODE] = enabled }
    }

    suspend fun setSafeMusicMode(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.SAFE_MUSIC_MODE] = enabled }
    }

    suspend fun setAssistantEnabled(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.ASSISTANT_ENABLED] = enabled }
    }

    suspend fun setAllowOnlineAnswers(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.ALLOW_ONLINE_ANSWERS] = enabled }
    }

    suspend fun setAskBeforeUsingInternet(enabled: Boolean) {
        context.jarvisDataStore.edit { it[Keys.ASK_BEFORE_USING_INTERNET] = enabled }
    }

    suspend fun setGeminiApiKey(key: String) {
        context.jarvisDataStore.edit { it[Keys.GEMINI_API_KEY] = key.trim() }
    }
}
