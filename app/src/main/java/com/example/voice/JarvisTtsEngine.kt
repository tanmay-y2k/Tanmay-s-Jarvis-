package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

@Immutable
data class OfflineVoiceOption(
    val name: String,
    val displayLabel: String,
    val localeTag: String
)

/**
 * Offline Android Text-to-Speech engine supporting Indian English (`en-IN`), Hindi (`hi-IN`),
 * and configurable local voices. Pre-warmed on app launch and reused across commands.
 * Never uses cloud TTS synthesis.
 */
class JarvisTtsEngine(private val context: Context) {

    private var tts: TextToSpeech? = null
    private val readyDeferred = CompletableDeferred<Boolean>()
    private val ttsScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _availableOfflineVoices = MutableStateFlow<List<OfflineVoiceOption>>(emptyList())
    val availableOfflineVoices: StateFlow<List<OfflineVoiceOption>> = _availableOfflineVoices.asStateFlow()

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(
        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
    )
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .build()

    @Volatile
    private var speechRate: Float = 1.0f

    @Volatile
    private var pitch: Float = 0.96f

    @Volatile
    private var preferredVoiceName: String = ""

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts
                if (engine != null) {
                    val indianEnglish = Locale("en", "IN")
                    val res = engine.setLanguage(indianEnglish)
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale.US)
                    }
                    loadOfflineVoiceList(engine)
                    applyPreferredVoice(engine)
                    engine.setSpeechRate(speechRate)
                    engine.setPitch(pitch)
                }
                readyDeferred.complete(true)
            } else {
                Log.e(TAG, "Offline TextToSpeech initialization failed with status=$status")
                readyDeferred.complete(false)
            }
        }
    }

    /**
     * Ensures the TTS binder is warm before the first spoken reply.
     */
    suspend fun warmUp(): Boolean {
        return withTimeoutOrNull(3_000L) { readyDeferred.await() } ?: false
    }

    private fun loadOfflineVoiceList(engine: TextToSpeech) {
        runCatching {
            val offline = engine.voices
                ?.filter { !it.isNetworkConnectionRequired }
                ?.filter { it.locale.language == "en" || it.locale.language == "hi" }
                ?.sortedWith(
                    compareByDescending<android.speech.tts.Voice> { it.locale.country == "IN" }
                        .thenBy { it.locale.language }
                        .thenBy { it.name }
                )
                ?.take(16)
                ?.mapIndexed { idx, voice ->
                    val tag = voice.locale.toLanguageTag()
                    val friendly = "${voice.locale.displayLanguage} (${voice.locale.country.ifBlank { "Global" }}) • Voice ${idx + 1}"
                    OfflineVoiceOption(
                        name = voice.name,
                        displayLabel = friendly,
                        localeTag = tag
                    )
                }
                .orEmpty()
            _availableOfflineVoices.value = offline
        }
    }

    private fun applyPreferredVoice(engine: TextToSpeech) {
        runCatching {
            val voices = engine.voices?.filter { !it.isNetworkConnectionRequired }.orEmpty()
            val chosen = if (preferredVoiceName.isNotBlank()) {
                voices.firstOrNull { it.name == preferredVoiceName }
            } else {
                voices.firstOrNull { it.locale.language == "en" && it.locale.country == "IN" }
                    ?: voices.firstOrNull { it.locale.language == "en" }
            }
            if (chosen != null) {
                engine.voice = chosen
            }
        }
    }

    fun updateVoiceParams(rate: Float, pitchValue: Float, voiceName: String = preferredVoiceName) {
        speechRate = rate.coerceIn(0.6f, 1.6f)
        pitch = pitchValue.coerceIn(0.65f, 1.35f)
        preferredVoiceName = voiceName
        tts?.let { engine ->
            engine.setSpeechRate(speechRate)
            engine.setPitch(pitch)
            applyPreferredVoice(engine)
        }
    }

    /**
     * Fire-and-forget offline speech so command execution and wake listening never block on TTS.
     */
    fun speakAsync(text: String, onFinished: (() -> Unit)? = null) {
        if (text.isBlank()) {
            onFinished?.invoke()
            return
        }
        ttsScope.launch {
            runCatching { speakAndAwait(text) }
            onFinished?.invoke()
        }
    }

    /**
     * Speaks [text] completely offline and suspends until speech completes.
     */
    suspend fun speakAndAwait(text: String) {
        if (text.isBlank()) return
        val isReady = withTimeoutOrNull(4_000L) { readyDeferred.await() } ?: false
        val engine = tts
        if (!isReady || engine == null) return

        audioManager.requestAudioFocus(focusRequest)
        try {
            val utteranceId = "thia-${UUID.randomUUID()}"
            @Suppress("DEPRECATION")
            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }

            withTimeoutOrNull(18_000L) {
                suspendCancellableCoroutine<Unit> { cont ->
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) = Unit

                        override fun onDone(id: String?) {
                            if (id == utteranceId && cont.isActive) cont.resume(Unit)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) {
                            if (id == utteranceId && cont.isActive) cont.resume(Unit)
                        }

                        override fun onError(id: String?, errorCode: Int) {
                            if (id == utteranceId && cont.isActive) cont.resume(Unit)
                        }
                    })

                    val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
                    if (queued != TextToSpeech.SUCCESS && cont.isActive) cont.resume(Unit)

                    cont.invokeOnCancellation { engine.stop() }
                }
            }
        } finally {
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }

    fun stopSpeaking() {
        runCatching { tts?.stop() }
        runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
    }

    fun shutdown() {
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
    }

    companion object {
        private const val TAG = "JarvisTtsEngine"
    }
}
