package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import androidx.compose.runtime.Immutable
import com.example.nlp.IndianTextNormalizer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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
 * Natural offline Android Text-to-Speech engine for Thia supporting Indian English (`en-IN`)
 * and Hindi (`hi-IN`) voices. Pre-warmed on app launch and reused across commands.
 *
 * Enhancements:
 * - Prefers installed offline `en-IN` and `hi-IN` voices automatically.
 * - Uses a Hindi voice for Hindi/Devanagari/Hinglish sentences and an English voice for English sentences.
 * - Defaults to rate `0.95f` and pitch `1.0f`.
 * - Splits longer replies into short sentences with small natural pauses (`130 ms`) between them.
 */
class ThiaTtsEngine(private val context: Context) {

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
    private var speechRate: Float = 0.95f

    @Volatile
    private var pitch: Float = 1.0f

    @Volatile
    private var preferredVoiceName: String = ""

    @Volatile
    private var cachedOfflineVoices: List<Voice> = emptyList()

    @Volatile
    private var bestEnglishVoice: Voice? = null

    @Volatile
    private var bestHindiVoice: Voice? = null

    @Volatile
    private var initStarted: Boolean = false

    private val initLock = Any()

    /**
     * Lazily binds the offline Android TextToSpeech engine so Application.onCreate() never blocks
     * the Main thread on low-end hardware. Safe to call from any thread.
     */
    private fun ensureInitialized() {
        if (initStarted) return
        synchronized(initLock) {
            if (initStarted) return
            initStarted = true
            runCatching {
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
                            applyPreferredVoiceForSentence(engine, isHindi = false)
                            engine.setSpeechRate(speechRate)
                            engine.setPitch(pitch)
                        }
                        if (!readyDeferred.isCompleted) readyDeferred.complete(true)
                    } else {
                        Log.e(TAG, "Offline TextToSpeech initialization failed with status=$status")
                        if (!readyDeferred.isCompleted) readyDeferred.complete(false)
                    }
                }
            }.onFailure { err ->
                Log.e(TAG, "Failed to construct TextToSpeech safely", err)
                if (!readyDeferred.isCompleted) readyDeferred.complete(false)
            }
        }
    }

    /**
     * Ensures the TTS binder is warm before the first spoken reply.
     */
    suspend fun warmUp(): Boolean {
        ensureInitialized()
        return withTimeoutOrNull(3_000L) { readyDeferred.await() } ?: false
    }

    private fun loadOfflineVoiceList(engine: TextToSpeech) {
        runCatching {
            val allOffline = engine.voices
                ?.filter { !it.isNetworkConnectionRequired }
                ?.filter { it.locale.language == "en" || it.locale.language == "hi" }
                ?.sortedWith(
                    compareByDescending<Voice> { it.locale.country == "IN" }
                        .thenBy { it.locale.language }
                        .thenByDescending { it.quality }
                        .thenBy { it.name }
                )
                .orEmpty()

            cachedOfflineVoices = allOffline
            bestEnglishVoice = allOffline.firstOrNull { it.locale.language == "en" && it.locale.country == "IN" }
                ?: allOffline.firstOrNull { it.locale.language == "en" }
            bestHindiVoice = allOffline.firstOrNull { it.locale.language == "hi" && it.locale.country == "IN" }
                ?: allOffline.firstOrNull { it.locale.language == "hi" }

            val options = allOffline
                .take(16)
                .mapIndexed { idx, voice ->
                    val tag = voice.locale.toLanguageTag()
                    val friendly = "${voice.locale.displayLanguage} (${voice.locale.country.ifBlank { "Global" }}) • Voice ${idx + 1}"
                    OfflineVoiceOption(
                        name = voice.name,
                        displayLabel = friendly,
                        localeTag = tag
                    )
                }
            _availableOfflineVoices.value = options
        }
    }

    private fun applyPreferredVoiceForSentence(engine: TextToSpeech, isHindi: Boolean) {
        runCatching {
            val voices = cachedOfflineVoices.ifEmpty {
                engine.voices?.filter { !it.isNetworkConnectionRequired }.orEmpty()
            }
            val selected = if (preferredVoiceName.isNotBlank()) {
                voices.firstOrNull { it.name == preferredVoiceName }
            } else {
                null
            }

            val chosen: Voice? = if (isHindi) {
                if (selected != null && selected.locale.language == "hi") selected
                else bestHindiVoice ?: selected ?: bestEnglishVoice
            } else {
                if (selected != null && selected.locale.language == "en") selected
                else bestEnglishVoice ?: selected
            }

            if (chosen != null && engine.voice?.name != chosen.name) {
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
            applyPreferredVoiceForSentence(engine, isHindi = false)
        }
    }

    /**
     * Tests a specific offline voice (or the currently selected voice) with a natural sample sentence.
     */
    fun testVoice(voiceOption: OfflineVoiceOption? = null) {
        ttsScope.launch {
            val isReady = warmUp()
            val engine = tts
            if (!isReady || engine == null) return@launch

            val isHindiSample = voiceOption?.localeTag?.startsWith("hi", ignoreCase = true) == true ||
                (voiceOption == null && cachedOfflineVoices.firstOrNull { it.name == preferredVoiceName }?.locale?.language == "hi")

            val sampleText = if (isHindiSample) {
                "Namaste! Main Thia hoon, Tanmay's Hands-free Intelligent Assistant."
            } else {
                "Hello! I am Thia, Tanmay's Hands-free Intelligent Assistant, ready to help offline."
            }

            runCatching { audioManager.requestAudioFocus(focusRequest) }
            try {
                if (voiceOption != null) {
                    cachedOfflineVoices.firstOrNull { it.name == voiceOption.name }?.let { v ->
                        runCatching { engine.voice = v }
                    }
                } else {
                    applyPreferredVoiceForSentence(engine, isHindi = isHindiSample)
                }
                speakSingleUtterance(engine, sampleText)
            } finally {
                runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
            }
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
     * Speaks [text] completely offline, splitting multi-sentence replies into short sentences with
     * subtle pauses and picking Hindi/English offline voices per sentence automatically.
     */
    suspend fun speakAndAwait(text: String) {
        if (text.isBlank()) return
        ensureInitialized()
        val isReady = withTimeoutOrNull(4_000L) { readyDeferred.await() } ?: false
        val engine = tts
        if (!isReady || engine == null) return

        val sentences = splitIntoNaturalSentences(text)
        if (sentences.isEmpty()) return

        runCatching { audioManager.requestAudioFocus(focusRequest) }
        try {
            sentences.forEachIndexed { idx, sentence ->
                val isHindiSentence = IndianTextNormalizer.containsDevanagari(sentence) ||
                    IndianTextNormalizer.isHindiOrHinglish(sentence)
                applyPreferredVoiceForSentence(engine, isHindi = isHindiSentence)
                speakSingleUtterance(engine, sentence)
                if (idx < sentences.lastIndex) {
                    delay(INTER_SENTENCE_PAUSE_MS)
                }
            }
        } finally {
            runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
        }
    }

    private suspend fun speakSingleUtterance(engine: TextToSpeech, sentence: String) {
        val utteranceId = "thia-${UUID.randomUUID()}"
        @Suppress("DEPRECATION")
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }

        withTimeoutOrNull(14_000L) {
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

                val queued = engine.speak(sentence, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
                if (queued != TextToSpeech.SUCCESS && cont.isActive) cont.resume(Unit)

                cont.invokeOnCancellation { engine.stop() }
            }
        }
    }

    private fun splitIntoNaturalSentences(raw: String): List<String> {
        return raw.trim()
            .split(Regex("(?<=[.!?।])\\s+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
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
        private const val TAG = "ThiaTtsEngine"
        private const val INTER_SENTENCE_PAUSE_MS = 130L
    }
}
