package com.example.voice

import ai.picovoice.porcupine.Porcupine
import ai.picovoice.porcupine.PorcupineManager
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.prefs.JarvisSettings
import com.example.data.prefs.WakeWordEngineType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.sqrt

/**
 * 100% offline audio & speech pipeline powering Jarvis:
 *
 * Stage 1 — Wake Word ("Hey Jarvis"):
 *   - Uses Picovoice Porcupine (`Porcupine.BuiltInKeyword.JARVIS`) when configured with a free AccessKey, OR
 *   - Uses Vosk constrained grammar (`["hey jarvis", "jarvis", "[unk]"]`) with zero API key needed!
 *
 * Stage 2 — Offline Command Transcription (Vosk):
 *   - Captures 16kHz mono PCM from [AudioRecord], feeds chunks to `org.vosk.Recognizer`,
 *     computes real-time normalized RMS amplitude for the pulsing glowing orb, emits partial
 *     transcripts live, and finalizes automatically after ~1.6s of post-speech silence.
 */
class OfflineVoicePipeline(
    private val context: Context,
    private val modelManager: VoskModelManager
) {
    @Volatile
    private var voskModel: Model? = null

    @Volatile
    private var loadedModelPath: String? = null

    private var activePorcupine: PorcupineManager? = null

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Loads the offline Vosk model into native memory (only once per model path).
     */
    suspend fun ensureVoskLoaded(): Boolean = withContext(Dispatchers.IO) {
        val modelDir: File = modelManager.ensureModelReady() ?: return@withContext false
        if (voskModel != null && loadedModelPath == modelDir.absolutePath) {
            return@withContext true
        }
        releaseModel()
        return@withContext runCatching {
            voskModel = Model(modelDir.absolutePath)
            loadedModelPath = modelDir.absolutePath
            Log.i(TAG, "Loaded offline Vosk model from ${modelDir.absolutePath}")
            true
        }.getOrElse { err ->
            Log.e(TAG, "Failed to load Vosk model", err)
            false
        }
    }

    /**
     * Blocks (suspends) in low-power standby until the wake phrase "Hey Jarvis" is heard.
     * Returns true when wake word fired, or false if cancelled / unavailable.
     */
    suspend fun awaitWakeWord(
        settings: JarvisSettings,
        onAmplitude: (Float) -> Unit
    ): Boolean {
        if (!hasRecordAudioPermission()) return false

        val usePorcupine = settings.wakeWordEngine == WakeWordEngineType.PORCUPINE &&
            settings.porcupineAccessKey.isNotBlank()

        if (usePorcupine) {
            val porcupineResult = runCatching {
                awaitPorcupineWakeWord(
                    accessKey = settings.porcupineAccessKey,
                    sensitivity = settings.wakeSensitivity
                )
            }
            if (porcupineResult.isSuccess) {
                return porcupineResult.getOrDefault(false)
            } else {
                Log.w(TAG, "Porcupine unavailable, falling back to Vosk Grammar wake word", porcupineResult.exceptionOrNull())
            }
        }

        // Fallback / Default: Zero-key offline Vosk constrained grammar wake word
        return awaitVoskGrammarWakeWord(onAmplitude = onAmplitude)
    }

    /**
     * Picovoice Porcupine offline neural wake word detection using the built-in JARVIS keyword.
     */
    private suspend fun awaitPorcupineWakeWord(
        accessKey: String,
        sensitivity: Float
    ): Boolean {
        val detected = CompletableDeferred<Boolean>()
        var manager: PorcupineManager? = null
        try {
            manager = PorcupineManager.Builder()
                .setAccessKey(accessKey)
                .setKeyword(Porcupine.BuiltInKeyword.JARVIS)
                .setSensitivity(sensitivity.coerceIn(0.1f, 1.0f))
                .build(context.applicationContext) { keywordIndex ->
                    if (keywordIndex >= 0 && !detected.isCompleted) {
                        detected.complete(true)
                    }
                }
            activePorcupine = manager
            manager.start()
            return detected.await()
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            runCatching { manager?.stop() }
            runCatching { manager?.delete() }
            if (activePorcupine === manager) activePorcupine = null
        }
    }

    /**
     * Zero-key offline wake word detection powered by Vosk constrained grammar JSON.
     * Restricting the decoder grammar to `["hey jarvis", "jarvis", "[unk]"]` keeps CPU usage low
     * and dramatically improves wake-word accuracy without needing any cloud account or AccessKey.
     */
    private suspend fun awaitVoskGrammarWakeWord(
        onAmplitude: (Float) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val model = voskModel ?: return@withContext false
        val grammar = """["hey jarvis", "jarvis", "[unk]"]"""
        val recognizer = Recognizer(model, SAMPLE_RATE.toFloat(), grammar)
        val audioRecord = createAudioRecord() ?: run {
            recognizer.close()
            return@withContext false
        }

        val buffer = ShortArray(FRAME_SAMPLES)
        try {
            audioRecord.startRecording()
            while (coroutineContext.isActive) {
                val read = audioRecord.read(buffer, 0, buffer.size)
                if (read <= 0) continue

                onAmplitude(computeNormalizedRms(buffer, read))

                val isFinal = recognizer.acceptWaveForm(buffer, read)
                val text = if (isFinal) {
                    extractJsonField(recognizer.result, "text")
                } else {
                    extractJsonField(recognizer.partialResult, "partial")
                }

                if (text.contains("jarvis")) {
                    Log.i(TAG, "Offline Vosk wake word triggered: \"$text\"")
                    return@withContext true
                }
            }
            false
        } finally {
            runCatching { audioRecord.stop() }
            runCatching { audioRecord.release() }
            runCatching { recognizer.close() }
            onAmplitude(0f)
        }
    }

    /**
     * Captures a single spoken command completely offline via Vosk after wake-word detection
     * (or manual tap-to-speak). Ends automatically once the user pauses for ~1.6s or hits timeout.
     */
    suspend fun listenForCommand(
        maxDurationMs: Long = 8_500L,
        silenceEndMs: Long = 1_600L,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        if (!hasRecordAudioPermission()) return@withContext ""
        val model = voskModel ?: return@withContext ""

        val recognizer = Recognizer(model, SAMPLE_RATE.toFloat())
        val audioRecord = createAudioRecord() ?: run {
            recognizer.close()
            return@withContext ""
        }

        val buffer = ShortArray(FRAME_SAMPLES)
        val startTime = System.currentTimeMillis()
        var lastSpeechChangeTime = startTime
        var sawAnySpeech = false
        var lastPartial = ""
        val accumulatedFinals = StringBuilder()

        try {
            audioRecord.startRecording()
            while (coroutineContext.isActive) {
                val now = System.currentTimeMillis()
                if (now - startTime >= maxDurationMs) break

                val read = audioRecord.read(buffer, 0, buffer.size)
                if (read <= 0) continue

                val rms = computeNormalizedRms(buffer, read)
                onAmplitude(rms)
                if (rms > 0.08f) {
                    lastSpeechChangeTime = now
                }

                if (recognizer.acceptWaveForm(buffer, read)) {
                    val finalized = extractJsonField(recognizer.result, "text")
                    if (finalized.isNotBlank()) {
                        if (accumulatedFinals.isNotEmpty()) accumulatedFinals.append(' ')
                        accumulatedFinals.append(finalized)
                        sawAnySpeech = true
                        lastSpeechChangeTime = now
                        onPartialTranscript(accumulatedFinals.toString())
                        // Once a full utterance block is finalized and user pauses briefly, finish promptly
                        break
                    }
                } else {
                    val partial = extractJsonField(recognizer.partialResult, "partial")
                    if (partial.isNotBlank() && partial != lastPartial) {
                        lastPartial = partial
                        sawAnySpeech = true
                        lastSpeechChangeTime = now
                        val combined = if (accumulatedFinals.isEmpty()) partial else "$accumulatedFinals $partial"
                        onPartialTranscript(combined)
                    }
                }

                if (sawAnySpeech && (now - lastSpeechChangeTime) >= silenceEndMs) {
                    break
                }
            }

            val tail = extractJsonField(recognizer.finalResult, "text")
            if (tail.isNotBlank()) {
                if (accumulatedFinals.isNotEmpty()) accumulatedFinals.append(' ')
                accumulatedFinals.append(tail)
            }
            val finalText = accumulatedFinals.toString().ifBlank { lastPartial }.trim()
            finalText
        } finally {
            runCatching { audioRecord.stop() }
            runCatching { audioRecord.release() }
            runCatching { recognizer.close() }
            onAmplitude(0f)
        }
    }

    fun stopActiveCapture() {
        runCatching { activePorcupine?.stop() }
        runCatching { activePorcupine?.delete() }
        activePorcupine = null
    }

    fun releaseModel() {
        stopActiveCapture()
        runCatching { voskModel?.close() }
        voskModel = null
        loadedModelPath = null
    }

    private fun createAudioRecord(): AudioRecord? {
        if (!hasRecordAudioPermission()) return null
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBytes <= 0) return null
        val bufferBytes = maxOf(minBytes * 2, FRAME_SAMPLES * 4)

        return try {
            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferBytes
            )
            if (record.state == AudioRecord.STATE_INITIALIZED) record
            else {
                record.release()
                null
            }
        } catch (se: SecurityException) {
            Log.e(TAG, "RECORD_AUDIO permission missing", se)
            null
        }
    }

    private fun computeNormalizedRms(samples: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / count)
        // Map typical voice RMS (~200..9000) smoothly into 0.0f..1.0f for the glowing orb
        return ((rms - 120.0) / 5500.0).toFloat().coerceIn(0f, 1f)
    }

    private fun extractJsonField(jsonString: String?, key: String): String {
        if (jsonString.isNullOrBlank()) return ""
        return runCatching {
            JSONObject(jsonString).optString(key, "").trim()
        }.getOrDefault("")
    }

    companion object {
        private const val TAG = "OfflineVoicePipeline"
        private const val SAMPLE_RATE = 16_000
        private const val FRAME_SAMPLES = 2048
    }
}
