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
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Result of a combined single-stream wake-word + command capture pass.
 */
data class WakeAndCommandResult(
    val wakeDetected: Boolean,
    val commandText: String = "",
    val usedSingleStream: Boolean = false
)

/**
 * 100% offline-first, low-latency audio & voice recognition pipeline for THIA.
 *
 * Low-Latency & Whisper-Friendly Upgrades:
 * - Pre-creates and keeps warm BOTH Vosk recognizers ([warmWakeRecognizer] and [warmCommandRecognizer])
 *   plus the pre-warmed [AndroidOfflineSpeechRecognizer], reusing them via `.reset()` between commands.
 * - Keeps ONE continuous [AudioRecord] stream across wake detection -> command capture when Vosk is active
 *   and spoken wake reply is disabled, eliminating the mic release/recreate gap so the first words after
 *   "Thia" are never lost.
 * - Uses Vosk partial results + [WakeWordMatcher] for instant reaction on "Thia" (including Indian English
 *   variants & whispers) with a short 600 ms anti-double-trigger cooldown.
 * - Applies fast, allocation-free Automatic Gain Normalization (AGC) before Vosk decoding and removes the
 *   aggressive RMS energy gate so whispered and soft speech are detected reliably.
 * - Ends command capture quickly after ~800 ms of post-speech silence.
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

    // Pre-warmed Vosk recognizers reused via reset() to eliminate wake-to-command setup latency
    @Volatile
    private var warmWakeRecognizer: Recognizer? = null

    @Volatile
    private var warmCommandRecognizer: Recognizer? = null

    @Volatile
    private var activePorcupine: PorcupineManager? = null

    @Volatile
    private var lastWakeTimestampMs: Long = 0L

    // Smooth AGC gain envelope preserved across consecutive frames
    private var smoothedGain: Float = 1.0f

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isAndroidOfflineSttAvailable(): Boolean = androidOfflineStt.isAvailable()

    /**
     * Pre-warms Android's offline SpeechRecognizer so fallback capture has zero cold-start delay.
     */
    suspend fun warmUpEngines() {
        runCatching { androidOfflineStt.warmUp() }
    }

    /**
     * Loads the offline Vosk model into native memory and pre-creates both warm Recognizer instances
     * (only once per model path).
     */
    suspend fun ensureVoskLoaded(preferredLanguage: SpeechLanguage): Boolean = withContext(Dispatchers.IO) {
        val modelDir: File = modelManager.ensureModelReady(preferredLanguage) ?: return@withContext false
        if (voskModel != null && loadedModelPath == modelDir.absolutePath &&
            warmWakeRecognizer != null && warmCommandRecognizer != null
        ) {
            return@withContext true
        }
        releaseModel()
        return@withContext runCatching {
            val loaded = Model(modelDir.absolutePath)
            voskModel = loaded
            loadedModelPath = modelDir.absolutePath
            warmWakeRecognizer = Recognizer(loaded, SAMPLE_RATE.toFloat(), WakeWordMatcher.VOSK_WAKE_GRAMMAR)
            warmCommandRecognizer = Recognizer(loaded, SAMPLE_RATE.toFloat())
            Log.i(TAG, "Loaded & pre-warmed Vosk model + recognizers from ${modelDir.absolutePath}")
            true
        }.getOrElse { err ->
            Log.e(TAG, "Failed to load Vosk model", err)
            releaseModel()
            false
        }
    }

    /**
     * Fast path: waits for "Thia" and — when Vosk is handling both wake and command with no spoken
     * wake reply — keeps the SAME [AudioRecord] running without releasing or recreating it, handing
     * buffered audio straight into the pre-warmed command recognizer with zero gap.
     */
    suspend fun awaitWakeAndCaptureCommand(
        settings: JarvisSettings,
        onWakeDetected: () -> Unit,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onWakeEngineResolved: (String) -> Unit,
        onSpeechEngineResolved: (String) -> Unit
    ): WakeAndCommandResult {
        if (!hasRecordAudioPermission()) return WakeAndCommandResult(wakeDetected = false)

        val ppnFile = wakeWordModelManager.ensureCustomPpnReady()
        val canUsePorcupineCustom = settings.wakeWordEngine == WakeWordEngineType.PORCUPINE_CUSTOM_THIA &&
            settings.porcupineAccessKey.isNotBlank() &&
            ppnFile != null

        // If Porcupine custom .ppn is active, run Porcupine for wake word, then hand over immediately
        if (canUsePorcupineCustom && ppnFile != null) {
            onWakeEngineResolved("Porcupine Custom \"Thia\" (.ppn)")
            val porcupineResult = runCatching {
                awaitPorcupineCustomWakeWord(
                    accessKey = settings.porcupineAccessKey,
                    ppnPath = ppnFile.absolutePath,
                    sensitivity = liveSensitivityOverride ?: settings.wakeSensitivity
                )
            }
            if (porcupineResult.isSuccess) {
                val triggered = porcupineResult.getOrDefault(false)
                if (!triggered) return WakeAndCommandResult(wakeDetected = false)
                onWakeDetected()
                return WakeAndCommandResult(wakeDetected = true, usedSingleStream = false)
            } else {
                Log.w(TAG, "Custom Porcupine .ppn failed, falling back to Vosk Thia grammar", porcupineResult.exceptionOrNull())
            }
        }

        // Check whether Vosk can handle BOTH wake word AND command capture on ONE continuous AudioRecord
        val willUseVoskForCommand = when (settings.speechEngine) {
            SpeechEngineType.VOSK_OFFLINE -> voskModel != null
            SpeechEngineType.AUTO_OFFLINE -> voskModel != null
            SpeechEngineType.ANDROID_OFFLINE -> false
        }

        onWakeEngineResolved("Vosk Instant Grammar (\"Thia\")")
        if (willUseVoskForCommand && !settings.speakWakeReply && warmWakeRecognizer != null && warmCommandRecognizer != null) {
            onSpeechEngineResolved("Vosk Offline (${settings.speechLanguage.bcp47})")
            return awaitVoskContinuousWakeAndCommand(
                defaultSensitivity = settings.wakeSensitivity,
                batterySaverMode = settings.batterySaverMode,
                onWakeDetected = onWakeDetected,
                onAmplitude = onAmplitude,
                onPartialTranscript = onPartialTranscript
            )
        }

        // Standard wake-only path (e.g., user chose Android Offline STT or enabled spoken wake reply)
        val woke = awaitVoskThiaGrammarWakeWord(
            defaultSensitivity = settings.wakeSensitivity,
            batterySaverMode = settings.batterySaverMode,
            onAmplitude = onAmplitude
        )
        if (!woke) return WakeAndCommandResult(wakeDetected = false)
        onWakeDetected()
        return WakeAndCommandResult(wakeDetected = true, usedSingleStream = false)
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
     * Single continuous AudioRecord stream: listens for "Thia" with whisper-ready AGC on partial results,
     * then transitions IMMEDIATELY (0 ms mic gap) into command capture using the pre-warmed command recognizer.
     */
    private suspend fun awaitVoskContinuousWakeAndCommand(
        defaultSensitivity: Float,
        batterySaverMode: Boolean,
        onWakeDetected: () -> Unit,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit
    ): WakeAndCommandResult = micMutex.withLock {
        withContext(Dispatchers.IO) {
            val wakeRec = warmWakeRecognizer ?: return@withContext WakeAndCommandResult(false)
            val cmdRec = warmCommandRecognizer ?: return@withContext WakeAndCommandResult(false)
            val frameSamples = if (batterySaverMode) BATTERY_SAVER_FRAME_SAMPLES else LOW_LATENCY_FRAME_SAMPLES
            val audioRecord = createAudioRecord(frameSamples) ?: return@withContext WakeAndCommandResult(false)

            val rawBuffer = ShortArray(frameSamples)
            val gainBuffer = ShortArray(frameSamples)

            // Reset warm recognizers in-place (instant, zero native reallocation)
            runCatching { wakeRec.reset() }
            runCatching { cmdRec.reset() }
            smoothedGain = 1.0f

            try {
                JarvisStateHolder.update { it.copy(isMicActive = true, isWakeWordArmed = true) }
                audioRecord.startRecording()

                // ==================== PHASE 1: INSTANT WAKE WORD ("THIA") ====================
                var woke = false
                while (coroutineContext.isActive) {
                    val read = audioRecord.read(rawBuffer, 0, rawBuffer.size)
                    if (read <= 0) continue

                    val sensitivity = (liveSensitivityOverride ?: defaultSensitivity).coerceIn(0.15f, 0.95f)
                    val rawRms = computeRawRms(rawBuffer, read)
                    val uiAmp = rawRmsToUiAmplitude(rawRms)
                    onAmplitude(uiAmp * 0.45f)

                    // Only skip near-digital-zero silence at low sensitivity; whispers always pass through!
                    val noiseFloor = noiseFloorForSensitivity(sensitivity)
                    if (rawRms < noiseFloor) continue

                    // Amplify soft/whispered audio cleanly before feeding Vosk
                    applyAutoGainNormalization(rawBuffer, gainBuffer, read, rawRms, sensitivity)

                    val isFinal = wakeRec.acceptWaveForm(gainBuffer, read)
                    val text = if (isFinal) {
                        extractJsonField(wakeRec.result, "text")
                    } else {
                        extractJsonField(wakeRec.partialResult, "partial")
                    }

                    if (WakeWordMatcher.matches(text, sensitivity)) {
                        val now = System.currentTimeMillis()
                        if (now - lastWakeTimestampMs > WAKE_COOLDOWN_MS) {
                            lastWakeTimestampMs = now
                            Log.i(TAG, "Instant wake word \"Thia\" triggered (partial/final=\"$text\", rawRms=${rawRms.toInt()})")
                            runCatching { wakeRec.reset() }
                            woke = true
                            break
                        }
                    }
                }

                if (!woke || !coroutineContext.isActive) {
                    return@withContext WakeAndCommandResult(wakeDetected = false)
                }

                // Fire non-blocking chime & switch HUD to LISTENING immediately while AudioRecord stays hot!
                onWakeDetected()

                // ==================== PHASE 2: ZERO-GAP COMMAND CAPTURE ====================
                val spoken = captureCommandFromLiveStream(
                    audioRecord = audioRecord,
                    cmdRec = cmdRec,
                    rawBuffer = rawBuffer,
                    gainBuffer = gainBuffer,
                    defaultSensitivity = defaultSensitivity,
                    onAmplitude = onAmplitude,
                    onPartialTranscript = onPartialTranscript
                )

                WakeAndCommandResult(
                    wakeDetected = true,
                    commandText = spoken,
                    usedSingleStream = true
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                runCatching { audioRecord.stop() }
                runCatching { audioRecord.release() }
                onAmplitude(0f)
                JarvisStateHolder.update { it.copy(isMicActive = false) }
            }
        }
    }

    /**
     * Wake-only Vosk grammar loop (used when user enabled spoken wake reply or selected Android Offline STT).
     */
    private suspend fun awaitVoskThiaGrammarWakeWord(
        defaultSensitivity: Float,
        batterySaverMode: Boolean,
        onAmplitude: (Float) -> Unit
    ): Boolean = micMutex.withLock {
        withContext(Dispatchers.IO) {
            val wakeRec = warmWakeRecognizer ?: return@withContext false
            val frameSamples = if (batterySaverMode) BATTERY_SAVER_FRAME_SAMPLES else LOW_LATENCY_FRAME_SAMPLES
            val audioRecord = createAudioRecord(frameSamples) ?: return@withContext false

            val rawBuffer = ShortArray(frameSamples)
            val gainBuffer = ShortArray(frameSamples)
            runCatching { wakeRec.reset() }
            smoothedGain = 1.0f

            try {
                JarvisStateHolder.update { it.copy(isMicActive = true, isWakeWordArmed = true) }
                audioRecord.startRecording()
                while (coroutineContext.isActive) {
                    val read = audioRecord.read(rawBuffer, 0, rawBuffer.size)
                    if (read <= 0) continue

                    val sensitivity = (liveSensitivityOverride ?: defaultSensitivity).coerceIn(0.15f, 0.95f)
                    val rawRms = computeRawRms(rawBuffer, read)
                    onAmplitude(rawRmsToUiAmplitude(rawRms) * 0.45f)

                    val noiseFloor = noiseFloorForSensitivity(sensitivity)
                    if (rawRms < noiseFloor) continue

                    applyAutoGainNormalization(rawBuffer, gainBuffer, read, rawRms, sensitivity)

                    val isFinal = wakeRec.acceptWaveForm(gainBuffer, read)
                    val text = if (isFinal) {
                        extractJsonField(wakeRec.result, "text")
                    } else {
                        extractJsonField(wakeRec.partialResult, "partial")
                    }

                    if (WakeWordMatcher.matches(text, sensitivity)) {
                        val now = System.currentTimeMillis()
                        if (now - lastWakeTimestampMs > WAKE_COOLDOWN_MS) {
                            lastWakeTimestampMs = now
                            Log.i(TAG, "Offline Vosk wake word \"Thia\" triggered: \"$text\"")
                            runCatching { wakeRec.reset() }
                            return@withContext true
                        }
                    }
                }
                false
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                runCatching { audioRecord.stop() }
                runCatching { audioRecord.release() }
                onAmplitude(0f)
                JarvisStateHolder.update { it.copy(isMicActive = false) }
            }
        }
    }

    /**
     * Captures a spoken command offline using the user's preferred speech engine & Indian language profile,
     * with automatic fallback between pre-warmed Vosk and pre-warmed Android On-Device SpeechRecognizer.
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
            SpeechEngineType.AUTO_OFFLINE -> warmCommandRecognizer != null
        }

        return if (useVoskFirst && warmCommandRecognizer != null) {
            onEngineResolved("Vosk Offline (${settings.speechLanguage.bcp47})")
            listenWithWarmVosk(
                defaultSensitivity = settings.wakeSensitivity,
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
        } else if (warmCommandRecognizer != null) {
            onEngineResolved("Vosk Offline Fallback")
            listenWithWarmVosk(
                defaultSensitivity = settings.wakeSensitivity,
                batterySaverMode = settings.batterySaverMode,
                onAmplitude = onAmplitude,
                onPartialTranscript = onPartialTranscript
            )
        } else {
            ""
        }
    }

    private suspend fun listenWithWarmVosk(
        defaultSensitivity: Float,
        batterySaverMode: Boolean,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit
    ): String = micMutex.withLock {
        withContext(Dispatchers.IO) {
            val cmdRec = warmCommandRecognizer ?: return@withContext ""
            val frameSamples = if (batterySaverMode) BATTERY_SAVER_FRAME_SAMPLES else LOW_LATENCY_FRAME_SAMPLES
            val audioRecord = createAudioRecord(frameSamples) ?: return@withContext ""

            val rawBuffer = ShortArray(frameSamples)
            val gainBuffer = ShortArray(frameSamples)
            runCatching { cmdRec.reset() }
            smoothedGain = 1.0f

            try {
                JarvisStateHolder.update { it.copy(isMicActive = true) }
                audioRecord.startRecording()
                captureCommandFromLiveStream(
                    audioRecord = audioRecord,
                    cmdRec = cmdRec,
                    rawBuffer = rawBuffer,
                    gainBuffer = gainBuffer,
                    defaultSensitivity = defaultSensitivity,
                    onAmplitude = onAmplitude,
                    onPartialTranscript = onPartialTranscript
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                runCatching { audioRecord.stop() }
                runCatching { audioRecord.release() }
                onAmplitude(0f)
                JarvisStateHolder.update { it.copy(isMicActive = false) }
            }
        }
    }

    /**
     * Shared low-latency command capture loop that reads from an already-active [AudioRecord],
     * applies whisper-friendly AGC, and terminates rapidly after ~800 ms of silence.
     */
    private suspend fun captureCommandFromLiveStream(
        audioRecord: AudioRecord,
        cmdRec: Recognizer,
        rawBuffer: ShortArray,
        gainBuffer: ShortArray,
        defaultSensitivity: Float,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit,
        maxDurationMs: Long = COMMAND_MAX_DURATION_MS,
        noSpeechTimeoutMs: Long = COMMAND_NO_SPEECH_TIMEOUT_MS,
        silenceEndMs: Long = COMMAND_SILENCE_END_MS
    ): String {
        val startTime = System.currentTimeMillis()
        var lastSpeechActivityTime = startTime
        var sawAnySpeech = false
        var lastPartial = ""
        val accumulatedFinals = StringBuilder()

        while (coroutineContext.isActive) {
            val now = System.currentTimeMillis()
            if (now - startTime >= maxDurationMs) break
            if (!sawAnySpeech && (now - startTime) >= noSpeechTimeoutMs) break

            val read = audioRecord.read(rawBuffer, 0, rawBuffer.size)
            if (read <= 0) continue

            val sensitivity = (liveSensitivityOverride ?: defaultSensitivity).coerceIn(0.15f, 0.95f)
            val rawRms = computeRawRms(rawBuffer, read)
            val uiAmp = rawRmsToUiAmplitude(rawRms)
            onAmplitude(uiAmp)

            // Apply AGC so whispered commands are transcribed accurately too
            applyAutoGainNormalization(rawBuffer, gainBuffer, read, rawRms, sensitivity)

            if (rawRms > VOICE_ACTIVITY_RMS_THRESHOLD) {
                lastSpeechActivityTime = now
            }

            if (cmdRec.acceptWaveForm(gainBuffer, read)) {
                val finalized = extractJsonField(cmdRec.result, "text")
                if (finalized.isNotBlank()) {
                    if (accumulatedFinals.isNotEmpty()) accumulatedFinals.append(' ')
                    accumulatedFinals.append(finalized)
                    sawAnySpeech = true
                    lastSpeechActivityTime = now
                    onPartialTranscript(accumulatedFinals.toString())
                    break
                }
            } else {
                val partial = extractJsonField(cmdRec.partialResult, "partial")
                if (partial.isNotBlank() && partial != lastPartial) {
                    lastPartial = partial
                    sawAnySpeech = true
                    lastSpeechActivityTime = now
                    val combined = if (accumulatedFinals.isEmpty()) partial else "$accumulatedFinals $partial"
                    onPartialTranscript(combined)

                    // Instant accidental wake dismissal ("nothing" / "kuch nahi" / "never mind")
                    val trimmedLower = partial.trim().lowercase()
                    if (trimmedLower == "nothing" ||
                        trimmedLower == "kuch nahi" ||
                        trimmedLower == "never mind" ||
                        trimmedLower == "nevermind"
                    ) {
                        break
                    }
                }
            }

            if (sawAnySpeech && (now - lastSpeechActivityTime) >= silenceEndMs) {
                break
            }
        }

        val tail = extractJsonField(cmdRec.finalResult, "text")
        if (tail.isNotBlank()) {
            if (accumulatedFinals.isNotEmpty()) accumulatedFinals.append(' ')
            accumulatedFinals.append(tail)
        }
        runCatching { cmdRec.reset() }
        return accumulatedFinals.toString().ifBlank { lastPartial }.trim()
    }

    fun stopActiveCapture() {
        runCatching { activePorcupine?.stop() }
        runCatching { activePorcupine?.delete() }
        activePorcupine = null
        JarvisStateHolder.update { it.copy(isMicActive = false, isWakeWordArmed = false) }
        JarvisStateHolder.updateAmplitude(0f)
    }

    suspend fun releaseAll() {
        releaseModel()
        runCatching { androidOfflineStt.release() }
    }

    fun releaseModel() {
        stopActiveCapture()
        runCatching { warmWakeRecognizer?.close() }
        runCatching { warmCommandRecognizer?.close() }
        runCatching { voskModel?.close() }
        warmWakeRecognizer = null
        warmCommandRecognizer = null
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

    /**
     * Computes raw PCM16 RMS in 0..32768 range (zero allocations).
     */
    private fun computeRawRms(samples: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until count) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / count).toFloat()
    }

    /**
     * Maps raw PCM16 RMS into a responsive 0f..1f UI amplitude (sensitive to whispers too).
     */
    private fun rawRmsToUiAmplitude(rawRms: Float): Float {
        return ((rawRms - 45f) / 3800f).coerceIn(0f, 1f)
    }

    /**
     * Ultra-low silence floor so whispered audio is NEVER discarded before reaching Vosk.
     * At high sensitivity (>= 0.80), noise floor drops to 0f (every frame decoded).
     */
    private fun noiseFloorForSensitivity(sensitivity: Float): Float {
        return when {
            sensitivity >= 0.80f -> 0f
            sensitivity >= 0.55f -> 18f
            sensitivity >= 0.35f -> 45f
            else -> 95f
        }
    }

    /**
     * Fast, allocation-free Automatic Gain Normalization (AGC) that smoothly boosts whispered
     * and soft-spoken PCM frames toward a clean speech RMS target (~4200) while preventing clipping.
     */
    private fun applyAutoGainNormalization(
        input: ShortArray,
        output: ShortArray,
        count: Int,
        rawRms: Float,
        sensitivity: Float
    ) {
        // Max whisper gain scales smoothly with the Wake Sensitivity slider (3.5x .. 10.0x)
        val maxGain = 3.5f + (sensitivity * 6.8f)
        val targetGain = if (rawRms in 15f..AGC_TARGET_RMS) {
            (AGC_TARGET_RMS / rawRms).coerceIn(1.0f, maxGain)
        } else {
            1.0f
        }

        // Fast attack on whispers, smooth release so ambient floor doesn't pump
        val alpha = if (targetGain > smoothedGain) 0.35f else 0.15f
        smoothedGain += (targetGain - smoothedGain) * alpha
        val gain = smoothedGain.coerceIn(1.0f, maxGain)

        if (gain <= 1.05f) {
            System.arraycopy(input, 0, output, 0, count)
            return
        }

        for (i in 0 until count) {
            val boosted = (input[i] * gain).roundToInt()
            output[i] = boosted.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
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
        private const val LOW_LATENCY_FRAME_SAMPLES = 1024 // 64 ms frames for instant partial wake reaction
        private const val BATTERY_SAVER_FRAME_SAMPLES = 2048 // 128 ms frames in battery-saver mode
        private const val WAKE_COOLDOWN_MS = 600L // Short anti-double-trigger guard
        private const val COMMAND_MAX_DURATION_MS = 7_500L
        private const val COMMAND_NO_SPEECH_TIMEOUT_MS = 3_600L
        private const val COMMAND_SILENCE_END_MS = 800L // Snappy 700-900 ms end-of-speech cutoff
        private const val VOICE_ACTIVITY_RMS_THRESHOLD = 140f // Sensitive enough for quiet speech
        private const val AGC_TARGET_RMS = 4200f

        @Volatile
        private var liveSensitivityOverride: Float? = null

        /**
         * Updates wake sensitivity immediately without restarting the foreground service.
         */
        fun setLiveSensitivity(value: Float) {
            liveSensitivityOverride = value.coerceIn(0.15f, 0.95f)
        }
    }
}
