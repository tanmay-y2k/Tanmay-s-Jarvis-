package com.example.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume

/**
 * Offline Android Text-to-Speech engine configured strictly for on-device synthesis
 * (no network TTS voices). Automatically requests transient ducking audio focus so music
 * dips smoothly while Jarvis replies, then resumes full volume.
 */
class JarvisTtsEngine(private val context: Context) {

    private var tts: TextToSpeech? = null
    private val readyDeferred = CompletableDeferred<Boolean>()
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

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
    private var pitch: Float = 0.92f

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts
                if (engine != null) {
                    val result = engine.setLanguage(Locale.US)
                    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                        engine.setLanguage(Locale.getDefault())
                    }
                    // Prefer an offline voice if the device exposes multiple voices
                    runCatching {
                        val offlineVoice = engine.voices?.firstOrNull { voice ->
                            !voice.isNetworkConnectionRequired &&
                                voice.locale.language == Locale.ENGLISH.language
                        }
                        if (offlineVoice != null) {
                            engine.voice = offlineVoice
                        }
                    }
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

    fun updateVoiceParams(rate: Float, pitchValue: Float) {
        speechRate = rate.coerceIn(0.6f, 1.6f)
        pitch = pitchValue.coerceIn(0.6f, 1.4f)
        tts?.setSpeechRate(speechRate)
        tts?.setPitch(pitch)
    }

    /**
     * Speaks [text] completely offline and suspends until speech finishes (or times out safely).
     */
    suspend fun speakAndAwait(text: String) {
        if (text.isBlank()) return
        val isReady = withTimeoutOrNull(4_000L) { readyDeferred.await() } ?: false
        val engine = tts
        if (!isReady || engine == null) return

        audioManager.requestAudioFocus(focusRequest)
        try {
            val utteranceId = "jarvis-${UUID.randomUUID()}"
            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            }

            withTimeoutOrNull(18_000L) {
                suspendCancellableCoroutine<Unit> { cont ->
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) = Unit

                        override fun onDone(id: String?) {
                            if (id == utteranceId && cont.isActive) {
                                cont.resume(Unit)
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) {
                            if (id == utteranceId && cont.isActive) {
                                cont.resume(Unit)
                            }
                        }

                        override fun onError(id: String?, errorCode: Int) {
                            if (id == utteranceId && cont.isActive) {
                                cont.resume(Unit)
                            }
                        }
                    })

                    val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
                    if (queued != TextToSpeech.SUCCESS && cont.isActive) {
                        cont.resume(Unit)
                    }

                    cont.invokeOnCancellation {
                        engine.stop()
                    }
                }
            }
        } finally {
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }

    fun stopSpeaking() {
        tts?.stop()
        audioManager.abandonAudioFocusRequest(focusRequest)
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
    }

    companion object {
        private const val TAG = "JarvisTtsEngine"
    }
}
