package com.example.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import com.example.data.prefs.SpeechLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Offline-first wrapper around Android's built-in SpeechRecognizer tailored for Indian English (en-IN)
 * and Hindi (hi-IN).
 *
 * Uses `SpeechRecognizer.createOnDeviceSpeechRecognizer` on Android 12+ when available, and sets
 * `RecognizerIntent.EXTRA_PREFER_OFFLINE = true` so recognition runs locally without uploading audio.
 * Serves both as a primary selectable recognizer and as an automatic fallback when a Vosk ZIP
 * has not been installed yet.
 */
class AndroidOfflineSpeechRecognizer(private val context: Context) {

    fun isAvailable(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        ) {
            true
        } else {
            SpeechRecognizer.isRecognitionAvailable(context)
        }
    }

    /**
     * Captures one utterance on Android's Main thread (required by SpeechRecognizer),
     * streaming live RMS amplitude and partial transcripts back to the HUD.
     */
    suspend fun listenOnce(
        language: SpeechLanguage,
        timeoutMs: Long = 9_000L,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit
    ): String {
        if (!isAvailable()) return ""

        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine<String> { cont ->
                    var recognizer: SpeechRecognizer? = null
                    var lastPartial = ""

                    fun cleanup() {
                        runCatching { recognizer?.stopListening() }
                        runCatching { recognizer?.destroy() }
                        recognizer = null
                        onAmplitude(0f)
                    }

                    try {
                        recognizer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
                        ) {
                            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                        } else {
                            SpeechRecognizer.createSpeechRecognizer(context)
                        }

                        recognizer?.setRecognitionListener(object : RecognitionListener {
                            override fun onReadyForSpeech(params: Bundle?) = Unit
                            override fun onBeginningOfSpeech() = Unit

                            override fun onRmsChanged(rmsdB: Float) {
                                // Map SpeechRecognizer rmsdB (-2..10 dB) into 0f..1f for the glowing orb
                                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                                onAmplitude(normalized)
                            }

                            override fun onBufferReceived(buffer: ByteArray?) = Unit
                            override fun onEndOfSpeech() {
                                onAmplitude(0f)
                            }

                            override fun onError(error: Int) {
                                Log.w(TAG, "Android SpeechRecognizer error code=$error")
                                val fallback = lastPartial.trim()
                                cleanup()
                                if (cont.isActive) cont.resume(fallback)
                            }

                            override fun onResults(results: Bundle?) {
                                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                val best = matches?.firstOrNull()?.trim().orEmpty().ifBlank { lastPartial }
                                cleanup()
                                if (cont.isActive) cont.resume(best)
                            }

                            override fun onPartialResults(partialResults: Bundle?) {
                                val partial = partialResults
                                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                    ?.firstOrNull()
                                    ?.trim()
                                    .orEmpty()
                                if (partial.isNotBlank()) {
                                    lastPartial = partial
                                    onPartialTranscript(partial)
                                }
                            }

                            override fun onEvent(eventType: Int, params: Bundle?) = Unit
                        })

                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.bcp47)
                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language.bcp47)
                            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
                        }

                        recognizer?.startListening(intent)

                        cont.invokeOnCancellation {
                            cleanup()
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to start Android offline SpeechRecognizer", e)
                        cleanup()
                        if (cont.isActive) cont.resume("")
                    }
                }
            }
        }.orEmpty()
    }

    companion object {
        private const val TAG = "AndroidOfflineSTT"
    }
}
