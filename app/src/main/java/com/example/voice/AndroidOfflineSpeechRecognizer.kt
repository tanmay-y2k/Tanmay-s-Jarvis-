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
 * Pre-warmed, reusable offline-first wrapper around Android's built-in SpeechRecognizer
 * tailored for Indian English (en-IN) and Hindi (hi-IN).
 *
 * Performance optimizations:
 * - Pre-creates and keeps a warm [SpeechRecognizer] instance on the Main thread via [warmUp]
 *   so there is no cold binder startup delay after the wake word fires.
 * - Uses shorter end-of-speech silence windows (700–850 ms) for snappy command execution.
 * - Fast-paths "nothing" / "kuch nahi" dismissal immediately on partial results.
 */
class AndroidOfflineSpeechRecognizer(private val context: Context) {

    private var warmRecognizer: SpeechRecognizer? = null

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
     * Pre-creates the Android SpeechRecognizer on the Main thread so it is warm and ready.
     */
    suspend fun warmUp() {
        if (!isAvailable()) return
        withContext(Dispatchers.Main.immediate) {
            ensureRecognizerOnMain()
        }
    }

    private fun ensureRecognizerOnMain(): SpeechRecognizer? {
        warmRecognizer?.let { return it }
        return runCatching {
            val created = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            ) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context.applicationContext)
            } else {
                SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
            }
            warmRecognizer = created
            created
        }.onFailure { err ->
            Log.w(TAG, "Failed to pre-create Android SpeechRecognizer", err)
        }.getOrNull()
    }

    private fun destroyRecognizerOnMain() {
        runCatching { warmRecognizer?.cancel() }
        runCatching { warmRecognizer?.destroy() }
        warmRecognizer = null
    }

    /**
     * Releases the warm recognizer when the service stops.
     */
    suspend fun release() {
        withContext(Dispatchers.Main.immediate) {
            destroyRecognizerOnMain()
        }
    }

    /**
     * Captures one utterance on Android's Main thread using the pre-warmed SpeechRecognizer,
     * streaming live RMS amplitude and partial transcripts back to the HUD.
     */
    suspend fun listenOnce(
        language: SpeechLanguage,
        timeoutMs: Long = 7_500L,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit
    ): String {
        if (!isAvailable()) return ""

        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine<String> { cont ->
                    var lastPartial = ""
                    var finished = false

                    fun finish(result: String, recreateOnNext: Boolean = false) {
                        if (finished) return
                        finished = true
                        onAmplitude(0f)
                        if (recreateOnNext) {
                            destroyRecognizerOnMain()
                        } else {
                            runCatching { warmRecognizer?.stopListening() }
                        }
                        if (cont.isActive) cont.resume(result)
                    }

                    try {
                        val recognizer = ensureRecognizerOnMain()
                        if (recognizer == null) {
                            finish("", recreateOnNext = true)
                            return@suspendCancellableCoroutine
                        }

                        recognizer.setRecognitionListener(object : RecognitionListener {
                            override fun onReadyForSpeech(params: Bundle?) = Unit
                            override fun onBeginningOfSpeech() = Unit

                            override fun onRmsChanged(rmsdB: Float) {
                                val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                                onAmplitude(normalized)
                            }

                            override fun onBufferReceived(buffer: ByteArray?) = Unit

                            override fun onEndOfSpeech() {
                                onAmplitude(0f)
                            }

                            override fun onError(error: Int) {
                                Log.w(TAG, "Android SpeechRecognizer error code=$error")
                                val shouldReset = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                                    error == SpeechRecognizer.ERROR_CLIENT ||
                                    error == SpeechRecognizer.ERROR_AUDIO
                                finish(lastPartial.trim(), recreateOnNext = shouldReset)
                            }

                            override fun onResults(results: Bundle?) {
                                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                val best = matches?.firstOrNull()?.trim().orEmpty().ifBlank { lastPartial }
                                finish(best, recreateOnNext = false)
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
                                    val lower = partial.lowercase()
                                    if (lower == "nothing" || lower == "kuch nahi" || lower == "never mind") {
                                        runCatching { recognizer.cancel() }
                                        finish(partial, recreateOnNext = false)
                                    }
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
                            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 850L)
                            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
                        }

                        recognizer.startListening(intent)

                        cont.invokeOnCancellation {
                            runCatching { warmRecognizer?.cancel() }
                            onAmplitude(0f)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Failed to start Android offline SpeechRecognizer", e)
                        finish("", recreateOnNext = true)
                    }
                }
            }
        }.orEmpty()
    }

    companion object {
        private const val TAG = "AndroidOfflineSTT"
    }
}
