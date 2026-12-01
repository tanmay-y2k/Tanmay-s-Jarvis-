package com.example.voice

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
import com.example.data.prefs.SpeechEngineType
import com.example.data.prefs.SpeechLanguage
import com.example.data.prefs.WakeWordEngineType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.math.sqrt

/**
 * 100% offline-first audio & voice recognition pipeline for THIA.
 *
 * Performance & Hardware Safety:
 * - Guards all microphone access behind a single [micMutex] so two microphone instances
 *   can NEVER run simultaneously (preventing audio hardware lockups on entry-level phones).
 * - Immediately releases AudioRecord / PorcupineManager / SpeechRecognizer in `finally` blocks.
 * - Supports Battery-Saving Mode (larger frame buffers + throttled UI amplitude updates).
 *
 * Stage 1 — Wake Word ("THIA"):
 *   - Primary: Picovoice Porcupine using a genuinely trained custom `.ppn` model (`thia_en_android.ppn`)
 *     via `.setKeywordPath(ppnFile.absolutePath)` + configurable sensitivity.
 *   - Zero-Key Fallback: Vosk constrained phonetic grammar for "Thia" with RMS energy gate &
 *     false-activation cooldown so background noise rarely triggers accidentally.
 *
 * Stage 2 — Indian Accent & Hinglish Speech Recognition:
 *   - Supports embedded Vosk (`en-IN` / `hi-IN` / `en-US`) AND Android On-Device `SpeechRecognizer`
 *     (`EXTRA_PREFER_OFFLINE = true`, `en-IN` / `hi-IN`) with automatic seamless fallback!
 */
class OfflineVoicePipeline(
    private val context: Context,
    private val modelManager: VoskModelManager,
    private val wakeWordModelManager: WakeWordModelManager
) {
    private val micMutex = Mutex()
    private val androidOfflineStt = AndroidOfflineSpeechRecognizer(context)

    @Volatile
    private var voskModel: Model? = null

    @Volatile
    private var loadedModelPath: String? = null

    @Volatile
    private var activePorcupine: PorcupineManager? = null

    @Volatile
    private var lastWakeTimestampMs: Long = 0L

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isAndroidOfflineSttAvailable(): Boolean = androidOfflineStt.isAvailable()

    /**
     * Loads the offline Vosk model into native memory (only once per model path).
     */
    suspend fun ensureVoskLoaded(preferredLanguage: SpeechLanguage): Boolean = withContext(Dispatchers.IO) {
        val modelDir: File = modelManager.ensureModelReady(preferredLanguage) ?: return@withContext false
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
     * Blocks in lightweight standby until the custom wake word "Thia" is detected locally.
     * Enforces a cooldown window to suppress accidental back-to-back triggers.
     */
    suspend fun awaitWakeWord(
        settings: JarvisSettings,
        onAmplitude: (Float) -> Unit,
        onEngineResolved: (String) -> Unit
    ): Boolean {
        if (!hasRecordAudioPermission()) return false

        val ppnFile = wakeWordModelManager.ensureCustomPpnReady()
        val canUsePorcupineCustom = settings.wakeWordEngine == WakeWordEngineType.PORCUPINE_CUSTOM_THIA &&
            settings.porcupineAccessKey.isNotBlank() &&
            ppnFile != null

        if (canUsePorcupineCustom && ppnFile != null) {
            onEngineResolved("Porcupine Custom \"Thia\" (.ppn)")
            val porcupineResult = runCatching {
                awaitPorcupineCustomWakeWord(
                    accessKey = settings.porcupineAccessKey,
                    ppnPath = ppnFile.absolutePath,
                    sensitivity = settings.wakeSensitivity
                )
            }
            if (porcupineResult.isSuccess) {
                return porcupineResult.getOrDefault(false)
            } else {
                Log.w(TAG, "Custom Porcupine .ppn failed, falling back to Vosk Thia grammar", porcupineResult.exceptionOrNull())
            }
        }

        // Zero-key offline fallback via Vosk phonetic grammar for "Thia"
        onEngineResolved("Vosk Offline Grammar (\"Thia\")")
        return awaitVoskThiaGrammarWakeWord(
            sensitivity = settings.wakeSensitivity,
            batterySaverMode = settings.batterySaverMode,
            onAmplitude = onAmplitude
        )
    }

    /**
     * Runs Picovoice Porcupine using the user's real trained custom `thia_en_android.ppn` model file.
     */
    private suspend fun awaitPorcupineCustomWakeWord(
        accessKey: String,
        ppnPath: String,
        sensitivity: Float
    ): Boolean = micMutex.withLock {
        val detected = CompletableDeferred<Boolean>()
        var manager: PorcupineManager? = null
        try {
            JarvisStateHolder.update { it.copy(isMicActive = true, isWakeWordArmed = true) }
            manager = PorcupineManager.Builder()
                .setAccessKey(accessKey)
                .setKeywordPath(ppnPath)
                .setSensitivity(sensitivity.coerceIn(0.15f, 0.95f))
                .build(context.applicationContext) { keywordIndex ->
                    val now = System.currentTimeMillis()
                    if (keywordIndex >= 0 && (now - lastWakeTimestampMs) > WAKE_COOLDOWN_MS && !detected.isCompleted) {
                        lastWakeTimestampMs = now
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
            JarvisStateHolder.update { it.copy(isMicActive = false) }
        }
    }

    /**
     * Zero-key offline wake word detection using Vosk constrained grammar tuned for "Thia"
     * with RMS energy gating (based on sensitivity) to minimize false activations in noisy rooms.
     */
    private suspend fun awaitVoskThiaGrammarWakeWord(
        sensitivity: Float,
        batterySaverMode: Boolean,
        onAmplitude: (Float) -> Unit
    ): Boolean = micMutex.withLock {
        withContext(Dispatchers.IO) {
            val model = voskModel ?: return@withContext false
            // Phonetic variants common in Indian English / English Vosk acoustic models for "Thia"
            val grammar = """["thia", "thea", "tia", "theya", "hey thia", "ok thia", "hello thia", "[unk]"]"""
            val recognizer = Recognizer(model, SAMPLE_RATE.toFloat(), grammar)
            val frameSamples = if (batterySaverMode) BATTERY_SAVER_FRAME_SAMPLES else STANDARD_FRAME_SAMPLES
            val audioRecord = createAudioRecord(frameSamples) ?: run {
                recognizer.close()
                return@withContext false
            }

            // Higher sensitivity = lower RMS energy gate; lower sensitivity = stricter gate against background noise
            val rmsGate = (0.20f - (sensitivity * 0.14f)).coerceIn(0.04f, 0.18f)
            val buffer = ShortArray(frameSamples)
            var frameTick = 0

            try {
                JarvisStateHolder.update { it.copy(isMicActive = true, isWakeWordArmed = true) }
                audioRecord.startRecording()
                while (coroutineContext.isActive) {
                    val read = audioRecord.read(buffer, 0, buffer.size)
                    if (read <= 0) continue

                    val rms = computeNormalizedRms(buffer, read)
                    frameTick++
                    // Throttle UI amplitude emissions in battery-saver mode to save GPU/Compose cycles
                    if (!batterySaverMode || frameTick % 3 == 0) {
                        onAmplitude(rms)
                    }

                    // Skip decoding silence/distant low-energy murmur to save CPU & avoid false triggers
                    if (rms < rmsGate * 0.6f) continue

                    val isFinal = recognizer.acceptWaveForm(buffer, read)
                    val text = if (isFinal) {
                        extractJsonField(recognizer.result, "text")
                    } else {
                        extractJsonField(recognizer.partialResult, "partial")
                    }

                    if (matchesThiaWakeToken(text) && rms >= rmsGate * 0.8f) {
                        val now = System.currentTimeMillis()
                        if (now - lastWakeTimestampMs > WAKE_COOLDOWN_MS) {
                            lastWakeTimestampMs = now
                            Log.i(TAG, "Offline Vosk wake word \"Thia\" triggered: \"$text\"")
                            return@withContext true
                        }
                    }
                }
                false
            } finally {
                runCatching { audioRecord.stop() }
                runCatching { audioRecord.release() }
                runCatching { recognizer.close() }
                onAmplitude(0f)
                JarvisStateHolder.update { it.copy(isMicActive = false) }
            }
        }
    }

    private fun matchesThiaWakeToken(text: String): Boolean {
        if (text.isBlank()) return false
        val tokens = text.lowercase().trim().split(Regex("\\s+"))
        return tokens.any { it in THIA_WAKE_VARIANTS }
    }

    /**
     * Captures a spoken command offline using the user's preferred speech engine & Indian language profile,
     * with automatic fallback between Vosk and Android On-Device SpeechRecognizer.
     */
    suspend fun listenForCommand(
        settings: JarvisSettings,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onEngineResolved: (String) -> Unit
    ): String {
        if (!hasRecordAudioPermission()) return ""

        val useVoskFirst = when (settings.speechEngine) {
            SpeechEngineType.VOSK_OFFLINE -> true
            SpeechEngineType.ANDROID_OFFLINE -> false
            SpeechEngineType.AUTO_OFFLINE -> voskModel != null
        }

        return if (useVoskFirst && voskModel != null) {
            onEngineResolved("Vosk Offline (${settings.speechLanguage.bcp47})")
            listenWithVosk(
                batterySaverMode = settings.batterySaverMode,
                onAmplitude = onAmplitude,
                onPartialTranscript = onPartialTranscript
            )
        } else if (androidOfflineStt.isAvailable()) {
            onEngineResolved("Android Offline STT (${settings.speechLanguage.bcp47})")
            micMutex.withLock {
                JarvisStateHolder.update { it.copy(isMicActive = true) }
                try {
                    androidOfflineStt.listenOnce(
                        language = settings.speechLanguage,
                        onAmplitude = onAmplitude,
                        onPartialTranscript = onPartialTranscript
                    )
                } finally {
                    JarvisStateHolder.update { it.copy(isMicActive = false) }
                }
            }
        } else if (voskModel != null) {
            onEngineResolved("Vosk Offline Fallback")
            listenWithVosk(
                batterySaverMode = settings.batterySaverMode,
                onAmplitude = onAmplitude,
                onPartialTranscript = onPartialTranscript
            )
        } else {
            ""
        }
    }

    private suspend fun listenWithVosk(
        batterySaverMode: Boolean,
        maxDurationMs: Long = 8_500L,
        silenceEndMs: Long = 1_550L,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit
    ): String = micMutex.withLock {
        withContext(Dispatchers.IO) {
            val model = voskModel ?: return@withContext ""
            val recognizer = Recognizer(model, SAMPLE_RATE.toFloat())
            val frameSamples = if (batterySaverMode) BATTERY_SAVER_FRAME_SAMPLES else STANDARD_FRAME_SAMPLES
            val audioRecord = createAudioRecord(frameSamples) ?: run {
                recognizer.close()
                return@withContext ""
            }

            val buffer = ShortArray(frameSamples)
            val startTime = System.currentTimeMillis()
            var lastSpeechChangeTime = startTime
            var sawAnySpeech = false
            var lastPartial = ""
            val accumulatedFinals = StringBuilder()

            try {
                JarvisStateHolder.update { it.copy(isMicActive = true) }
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

                            // Fast-path accidental wake dismissal: if user clearly says "nothing" / "kuch nahi", stop immediately!
                            if (partial.trim().equals("nothing", ignoreCase = true) ||
                                partial.trim().equals("kuch nahi", ignoreCase = true)
                            ) {
                                break
                            }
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
                accumulatedFinals.toString().ifBlank { lastPartial }.trim()
            } finally {
                runCatching { audioRecord.stop() }
                runCatching { audioRecord.release() }
                runCatching { recognizer.close() }
                onAmplitude(0f)
                JarvisStateHolder.update { it.copy(isMicActive = false) }
            }
        }
    }

    fun stopActiveCapture() {
        runCatching { activePorcupine?.stop() }
        runCatching { activePorcupine?.delete() }
        activePorcupine = null
        JarvisStateHolder.update { it.copy(isMicActive = false, isWakeWordArmed = false) }
    }

    fun releaseModel() {
        stopActiveCapture()
        runCatching { voskModel?.close() }
        voskModel = null
        loadedModelPath = null
    }

    private fun createAudioRecord(frameSamples: Int): AudioRecord? {
        if (!hasRecordAudioPermission()) return null
        val minBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBytes <= 0) return null
        val bufferBytes = maxOf(minBytes * 2, frameSamples * 4)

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
        private const val STANDARD_FRAME_SAMPLES = 2048
        private const val BATTERY_SAVER_FRAME_SAMPLES = 4096
        private const val WAKE_COOLDOWN_MS = 1_800L
        private val THIA_WAKE_VARIANTS = setOf("thia", "thea", "tia", "theya")
    }
}
