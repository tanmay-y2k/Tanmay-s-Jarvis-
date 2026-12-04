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
import com.example.nlp.RecognitionCandidate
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
    val candidates: List<RecognitionCandidate> = emptyList(),
    val usedSingleStream: Boolean = false
)

/**
 * 100% offline-first, low-latency audio & voice recognition pipeline for THIA.
 *
 * Preserves the ultra-fast wake-to-command path while adding low-RAM accuracy upgrades:
 * - Pre-warms ONE shared Vosk [Model] plus reusable [warmWakeRecognizer] and [warmCommandRecognizer]
 *   (with `setMaxAlternatives(3)` for N-best command hypotheses) and [AndroidOfflineSpeechRecognizer].
 * - Keeps ONE continuous [AudioRecord] stream across wake detection -> command capture with 0 ms mic gap.
 * - Zero per-frame heap allocations in the wake-word loop (reuses buffers, skips `JSONObject` parsing
 *   whenever Vosk's partial JSON string is unchanged, uses integer RMS math).
 * - Keeps a compact ~4-second command PCM ring buffer (128 KB) in memory ONLY for fallback
 *   second-pass grammar recognition when first-pass parsing produces LOW confidence.
 */
class OfflineVoicePipeline(
    private val context: Context,
    private val modelManager: VoskModelManager,
    private val wakeWordModelManager: WakeWordModelManager,
    private val isMusicPlaying: () -> Boolean = { false },
    private val onCommandCaptureActive: (Boolean) -> Unit = {}
) {
    private val micMutex = Mutex()
    private val androidOfflineStt = AndroidOfflineSpeechRecognizer(context)
    private val wakeIsolationFilter = WakeIsolationFilter()

    @Volatile
    private var voskModel: Model? = null

    @Volatile
    private var loadedModelPath: String? = null

    @Volatile
    private var warmWakeRecognizer: Recognizer? = null

    @Volatile
    private var warmCommandRecognizer: Recognizer? = null

    @Volatile
    private var activePorcupine: PorcupineManager? = null

    @Volatile
    private var lastWakeTimestampMs: Long = 0L

    private var smoothedGain: Float = 1.0f

    // Reusable 4-second PCM ring buffer (~128 KB) for fallback second-pass grammar recognition
    private val ringLock = Any()
    private var commandRingBuffer: ShortArray? = null
    private var ringWritePos: Int = 0
    private var ringSampleCount: Int = 0

    fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isAndroidOfflineSttAvailable(): Boolean = androidOfflineStt.isAvailable()

    /**
     * Records a false or empty wake-up ("nothing", 3s silence timeout, or 8+ word ignored chatter)
     * to trigger 30-min adaptive strictness after 3 dismissals within 10 minutes.
     */
    fun recordFalseOrEmptyWake() {
        wakeIsolationFilter.recordFalseOrEmptyWake()
        val adaptive = wakeIsolationFilter.isAdaptiveStrictnessActive()
        JarvisStateHolder.update {
            if (it.isAdaptiveStrictnessActive == adaptive) it
            else it.copy(isAdaptiveStrictnessActive = adaptive)
        }
    }

    fun refreshAdaptiveStrictnessUi() {
        val adaptive = wakeIsolationFilter.isAdaptiveStrictnessActive()
        JarvisStateHolder.update {
            if (it.isAdaptiveStrictnessActive == adaptive) it
            else it.copy(isAdaptiveStrictnessActive = adaptive)
        }
    }

    suspend fun warmUpEngines() {
        runCatching { androidOfflineStt.warmUp() }
    }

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
            warmCommandRecognizer = Recognizer(loaded, SAMPLE_RATE.toFloat()).apply {
                // Enable N-best alternatives (max 3) for multi-candidate scoring at negligible cost
                runCatching { setMaxAlternatives(3) }
            }
            Log.i(TAG, "Loaded & pre-warmed Vosk model + recognizers from ${modelDir.absolutePath}")
            true
        }.getOrElse { err ->
            Log.e(TAG, "Failed to load Vosk model", err)
            releaseModel()
            false
        }
    }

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

        if (canUsePorcupineCustom && ppnFile != null) {
            onWakeEngineResolved("Porcupine Custom \"Thia\" (.ppn)")
            val effectivePorcupineSens = wakeIsolationFilter.effectiveSensitivity(
                baseSensitivity = liveSensitivityOverride ?: settings.wakeSensitivity,
                quietHomeMode = settings.quietHomeMode,
                musicPlaying = runCatching { isMusicPlaying() }.getOrDefault(false)
            )
            val porcupineResult = runCatching {
                awaitPorcupineCustomWakeWord(
                    accessKey = settings.porcupineAccessKey,
                    ppnPath = ppnFile.absolutePath,
                    sensitivity = effectivePorcupineSens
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

        val willUseVoskForCommand = when (settings.speechEngine) {
            SpeechEngineType.VOSK_OFFLINE -> voskModel != null
            SpeechEngineType.AUTO_OFFLINE -> voskModel != null
            SpeechEngineType.ANDROID_OFFLINE -> false
        }

        val modeSuffix = when {
            settings.quietHomeMode -> " • Quiet Home"
            wakeIsolationFilter.isAdaptiveStrictnessActive() -> " • Adaptive Strict"
            else -> ""
        }
        onWakeEngineResolved("Vosk Instant Grammar (\"Thia\"$modeSuffix)")

        if (willUseVoskForCommand && !settings.speakWakeReply && warmWakeRecognizer != null && warmCommandRecognizer != null) {
            onSpeechEngineResolved("Vosk Offline (${settings.speechLanguage.bcp47})")
            return awaitVoskContinuousWakeAndCommand(
                defaultSensitivity = settings.wakeSensitivity,
                quietHomeMode = settings.quietHomeMode,
                batterySaverMode = settings.batterySaverMode,
                onWakeDetected = onWakeDetected,
                onAmplitude = onAmplitude,
                onPartialTranscript = onPartialTranscript
            )
        }

        val woke = awaitVoskThiaGrammarWakeWord(
            defaultSensitivity = settings.wakeSensitivity,
            quietHomeMode = settings.quietHomeMode,
            batterySaverMode = settings.batterySaverMode,
            onAmplitude = onAmplitude
        )
        if (!woke) return WakeAndCommandResult(wakeDetected = false)
        onWakeDetected()
        return WakeAndCommandResult(wakeDetected = true, usedSingleStream = false)
    }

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
     * Single continuous AudioRecord stream: listens for an isolated "Thia" utterance via [WakeIsolationFilter]
     * (zero per-frame JSON allocations while idle), then hands the open mic stream directly to
     * [captureCommandFromLiveStream].
     */
    private suspend fun awaitVoskContinuousWakeAndCommand(
        defaultSensitivity: Float,
        quietHomeMode: Boolean,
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

            runCatching { wakeRec.reset() }
            runCatching { cmdRec.reset() }
            wakeIsolationFilter.resetAudioWindow()
            smoothedGain = 1.0f

            var lastPartialJson = ""
            var lastPartialText = ""

            try {
                JarvisStateHolder.update { it.copy(isMicActive = true, isWakeWordArmed = true) }
                audioRecord.startRecording()

                var woke = false
                while (coroutineContext.isActive) {
                    val read = audioRecord.read(rawBuffer, 0, rawBuffer.size)
                    if (read <= 0) continue

                    val sensitivity = (liveSensitivityOverride ?: defaultSensitivity).coerceIn(0.15f, 0.95f)
                    val musicPlaying = runCatching { isMusicPlaying() }.getOrDefault(false)
                    val rawRms = computeRawRms(rawBuffer, read)
                    onAmplitude(rawRmsToUiAmplitude(rawRms) * 0.45f)

                    wakeIsolationFilter.onAudioEnergyFrame(rawRms, quietHomeMode, musicPlaying = musicPlaying)

                    val noiseFloor = noiseFloorForSensitivity(sensitivity, quietHomeMode, musicPlaying)
                    if (rawRms < noiseFloor) continue

                    applyAutoGainNormalization(rawBuffer, gainBuffer, read, rawRms, sensitivity)

                    val isFinal = wakeRec.acceptWaveForm(gainBuffer, read)
                    val text = if (isFinal) {
                        lastPartialJson = ""
                        lastPartialText = ""
                        extractJsonField(wakeRec.result, "text")
                    } else {
                        val partialJson = wakeRec.partialResult
                        if (partialJson == lastPartialJson) {
                            lastPartialText
                        } else {
                            lastPartialJson = partialJson
                            lastPartialText = extractJsonField(partialJson, "partial")
                            lastPartialText
                        }
                    }

                    if (text.isNotEmpty() && wakeIsolationFilter.evaluateTranscript(
                            text = text,
                            isFinal = isFinal,
                            baseSensitivity = sensitivity,
                            quietHomeMode = quietHomeMode,
                            musicPlaying = musicPlaying
                        )
                    ) {
                        val now = System.currentTimeMillis()
                        if (now - lastWakeTimestampMs > WAKE_COOLDOWN_MS) {
                            lastWakeTimestampMs = now
                            Log.i(TAG, "Isolated wake word \"Thia\" triggered (text=\"$text\", final=$isFinal, rawRms=${rawRms.toInt()})")
                            runCatching { wakeRec.reset() }
                            woke = true
                            break
                        }
                    }
                }

                if (!woke || !coroutineContext.isActive) {
                    return@withContext WakeAndCommandResult(wakeDetected = false)
                }

                onWakeDetected()

                val candidates = captureCommandFromLiveStream(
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
                    commandText = candidates.firstOrNull()?.text.orEmpty(),
                    candidates = candidates,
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

    private suspend fun awaitVoskThiaGrammarWakeWord(
        defaultSensitivity: Float,
        quietHomeMode: Boolean,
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
            wakeIsolationFilter.resetAudioWindow()
            smoothedGain = 1.0f

            var lastPartialJson = ""
            var lastPartialText = ""

            try {
                JarvisStateHolder.update { it.copy(isMicActive = true, isWakeWordArmed = true) }
                audioRecord.startRecording()
                while (coroutineContext.isActive) {
                    val read = audioRecord.read(rawBuffer, 0, rawBuffer.size)
                    if (read <= 0) continue

                    val sensitivity = (liveSensitivityOverride ?: defaultSensitivity).coerceIn(0.15f, 0.95f)
                    val musicPlaying = runCatching { isMusicPlaying() }.getOrDefault(false)
                    val rawRms = computeRawRms(rawBuffer, read)
                    onAmplitude(rawRmsToUiAmplitude(rawRms) * 0.45f)

                    wakeIsolationFilter.onAudioEnergyFrame(rawRms, quietHomeMode, musicPlaying = musicPlaying)

                    val noiseFloor = noiseFloorForSensitivity(sensitivity, quietHomeMode, musicPlaying)
                    if (rawRms < noiseFloor) continue

                    applyAutoGainNormalization(rawBuffer, gainBuffer, read, rawRms, sensitivity)

                    val isFinal = wakeRec.acceptWaveForm(gainBuffer, read)
                    val text = if (isFinal) {
                        lastPartialJson = ""
                        lastPartialText = ""
                        extractJsonField(wakeRec.result, "text")
                    } else {
                        val partialJson = wakeRec.partialResult
                        if (partialJson == lastPartialJson) {
                            lastPartialText
                        } else {
                            lastPartialJson = partialJson
                            lastPartialText = extractJsonField(partialJson, "partial")
                            lastPartialText
                        }
                    }

                    if (text.isNotEmpty() && wakeIsolationFilter.evaluateTranscript(
                            text = text,
                            isFinal = isFinal,
                            baseSensitivity = sensitivity,
                            quietHomeMode = quietHomeMode,
                            musicPlaying = musicPlaying
                        )
                    ) {
                        val now = System.currentTimeMillis()
                        if (now - lastWakeTimestampMs > WAKE_COOLDOWN_MS) {
                            lastWakeTimestampMs = now
                            Log.i(TAG, "Offline Vosk isolated wake \"Thia\" triggered: \"$text\"")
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

    suspend fun listenForCommand(
        settings: JarvisSettings,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onEngineResolved: (String) -> Unit
    ): String {
        return listenForCommandCandidates(
            settings = settings,
            onAmplitude = onAmplitude,
            onPartialTranscript = onPartialTranscript,
            onEngineResolved = onEngineResolved
        ).firstOrNull()?.text.orEmpty()
    }

    /**
     * Captures one command utterance and returns N-best recognition candidates with confidence scores.
     */
    suspend fun listenForCommandCandidates(
        settings: JarvisSettings,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit,
        onEngineResolved: (String) -> Unit
    ): List<RecognitionCandidate> {
        if (!hasRecordAudioPermission()) return emptyList()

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
            clearCommandRingBuffer()
            micMutex.withLock {
                JarvisStateHolder.update { it.copy(isMicActive = true) }
                runCatching { onCommandCaptureActive(true) }
                try {
                    androidOfflineStt.listenOnceCandidates(
                        language = settings.speechLanguage,
                        onAmplitude = onAmplitude,
                        onPartialTranscript = onPartialTranscript
                    )
                } finally {
                    runCatching { onCommandCaptureActive(false) }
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
            emptyList()
        }
    }

    private suspend fun listenWithWarmVosk(
        defaultSensitivity: Float,
        batterySaverMode: Boolean,
        onAmplitude: (Float) -> Unit,
        onPartialTranscript: (String) -> Unit
    ): List<RecognitionCandidate> = micMutex.withLock {
        withContext(Dispatchers.IO) {
            val cmdRec = warmCommandRecognizer ?: return@withContext emptyList()
            val frameSamples = if (batterySaverMode) BATTERY_SAVER_FRAME_SAMPLES else LOW_LATENCY_FRAME_SAMPLES
            val audioRecord = createAudioRecord(frameSamples) ?: return@withContext emptyList()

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
    ): List<RecognitionCandidate> {
        resetCommandRingBuffer()
        runCatching { onCommandCaptureActive(true) }

        val startTime = System.currentTimeMillis()
        var lastSpeechActivityTime = startTime
        var sawAnySpeech = false
        var lastPartial = ""
        var lastPartialJson = ""
        var capturedCandidates: List<RecognitionCandidate> = emptyList()

        try {
            while (coroutineContext.isActive) {
                val now = System.currentTimeMillis()
                if (now - startTime >= maxDurationMs) break
                if (!sawAnySpeech && (now - startTime) >= noSpeechTimeoutMs) break

                val read = audioRecord.read(rawBuffer, 0, rawBuffer.size)
                if (read <= 0) continue

                val sensitivity = (liveSensitivityOverride ?: defaultSensitivity).coerceIn(0.15f, 0.95f)
                val rawRms = computeRawRms(rawBuffer, read)
                onAmplitude(rawRmsToUiAmplitude(rawRms))

                applyAutoGainNormalization(rawBuffer, gainBuffer, read, rawRms, sensitivity)
                appendToCommandRingBuffer(gainBuffer, read)

                if (rawRms > VOICE_ACTIVITY_RMS_THRESHOLD) {
                    lastSpeechActivityTime = now
                }

                if (cmdRec.acceptWaveForm(gainBuffer, read)) {
                    val finalized = extractVoskCandidates(cmdRec.result)
                    if (finalized.isNotEmpty()) {
                        capturedCandidates = finalized
                        sawAnySpeech = true
                        lastSpeechActivityTime = now
                        onPartialTranscript(finalized.first().text)
                        break
                    }
                } else {
                    val partialJson = cmdRec.partialResult
                    if (partialJson != lastPartialJson) {
                        lastPartialJson = partialJson
                        val partial = extractJsonField(partialJson, "partial")
                        if (partial.isNotBlank() && partial != lastPartial) {
                            lastPartial = partial
                            sawAnySpeech = true
                            lastSpeechActivityTime = now
                            onPartialTranscript(partial)

                            val trimmedLower = partial.trim().lowercase()
                            if (trimmedLower == "nothing" ||
                                trimmedLower == "kuch nahi" ||
                                trimmedLower == "never mind" ||
                                trimmedLower == "nevermind"
                            ) {
                                capturedCandidates = listOf(RecognitionCandidate(partial.trim(), 0.95f))
                                break
                            }
                        }
                    }
                }

                if (sawAnySpeech && (now - lastSpeechActivityTime) >= silenceEndMs) {
                    break
                }
            }

            if (capturedCandidates.isEmpty()) {
                val tailCandidates = extractVoskCandidates(cmdRec.finalResult)
                if (tailCandidates.isNotEmpty()) {
                    capturedCandidates = tailCandidates
                } else if (lastPartial.isNotBlank()) {
                    capturedCandidates = listOf(RecognitionCandidate(lastPartial.trim(), 0.65f))
                }
            }
            runCatching { cmdRec.reset() }
            return capturedCandidates
        } finally {
            runCatching { onCommandCaptureActive(false) }
        }
    }

    /**
     * Fallback second-pass grammar recognition over the last captured command audio (~4s ring buffer).
     * Shares the ALREADY-LOADED [voskModel] (never loads a second model), creates a temporary
     * grammar-constrained [Recognizer], runs once, and immediately closes it.
     */
    suspend fun runSecondPassGrammarOnLastAudio(grammarJson: String): List<RecognitionCandidate> =
        withContext(Dispatchers.IO) {
            val model = voskModel ?: return@withContext emptyList()
            val pcm = snapshotLastCommandAudio()
            if (pcm.size < MIN_SECOND_PASS_SAMPLES || grammarJson.isBlank()) {
                return@withContext emptyList()
            }

            var grammarRec: Recognizer? = null
            try {
                grammarRec = Recognizer(model, SAMPLE_RATE.toFloat(), grammarJson).apply {
                    runCatching { setMaxAlternatives(3) }
                }
                val chunk = ShortArray(SECOND_PASS_CHUNK_SAMPLES)
                var offset = 0
                while (offset < pcm.size) {
                    val len = minOf(chunk.size, pcm.size - offset)
                    System.arraycopy(pcm, offset, chunk, 0, len)
                    grammarRec.acceptWaveForm(chunk, len)
                    offset += len
                }
                val rawCandidates = extractVoskCandidates(grammarRec.finalResult)
                rawCandidates.mapNotNull { cand ->
                    val cleaned = cand.text
                        .replace("[unk]", "")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                    if (cleaned.length >= 2) cand.copy(text = cleaned) else null
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Second-pass grammar recognition failed safely", t)
                emptyList()
            } finally {
                runCatching { grammarRec?.close() }
            }
        }

    private fun resetCommandRingBuffer() {
        synchronized(ringLock) {
            if (commandRingBuffer == null) {
                commandRingBuffer = ShortArray(COMMAND_RING_CAPACITY_SAMPLES)
            }
            ringWritePos = 0
            ringSampleCount = 0
        }
    }

    private fun clearCommandRingBuffer() {
        synchronized(ringLock) {
            ringWritePos = 0
            ringSampleCount = 0
        }
    }

    private fun appendToCommandRingBuffer(samples: ShortArray, count: Int) {
        if (count <= 0) return
        synchronized(ringLock) {
            val buf = commandRingBuffer ?: return
            val cap = buf.size
            if (count >= cap) {
                System.arraycopy(samples, count - cap, buf, 0, cap)
                ringWritePos = 0
                ringSampleCount = cap
                return
            }
            val firstPart = minOf(count, cap - ringWritePos)
            System.arraycopy(samples, 0, buf, ringWritePos, firstPart)
            val remaining = count - firstPart
            if (remaining > 0) {
                System.arraycopy(samples, firstPart, buf, 0, remaining)
            }
            ringWritePos = (ringWritePos + count) % cap
            ringSampleCount = minOf(cap, ringSampleCount + count)
        }
    }

    private fun snapshotLastCommandAudio(): ShortArray {
        synchronized(ringLock) {
            val buf = commandRingBuffer ?: return ShortArray(0)
            val count = ringSampleCount
            if (count <= 0) return ShortArray(0)
            val out = ShortArray(count)
            val cap = buf.size
            val start = if (count < cap) 0 else ringWritePos
            val firstPart = minOf(count, cap - start)
            System.arraycopy(buf, start, out, 0, firstPart)
            val remaining = count - firstPart
            if (remaining > 0) {
                System.arraycopy(buf, 0, out, firstPart, remaining)
            }
            return out
        }
    }

    /**
     * Frees non-essential memory buffers (such as the 128 KB ring buffer) on low-memory callbacks
     * without disturbing the warm Vosk wake/command recognizers.
     */
    fun trimMemory() {
        synchronized(ringLock) {
            commandRingBuffer = null
            ringWritePos = 0
            ringSampleCount = 0
        }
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
        trimMemory()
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

    private fun computeRawRms(samples: ShortArray, count: Int): Float {
        if (count <= 0) return 0f
        var sumSq = 0L
        for (i in 0 until count) {
            val s = samples[i].toLong()
            sumSq += s * s
        }
        return sqrt(sumSq.toDouble() / count).toFloat()
    }

    private fun rawRmsToUiAmplitude(rawRms: Float): Float {
        return ((rawRms - 45f) / 3800f).coerceIn(0f, 1f)
    }

    private fun noiseFloorForSensitivity(
        sensitivity: Float,
        quietHomeMode: Boolean,
        musicPlaying: Boolean = false
    ): Float {
        if (musicPlaying) {
            return when {
                sensitivity >= 0.80f -> 85f
                sensitivity >= 0.55f -> 130f
                else -> 185f
            }
        }
        if (quietHomeMode) {
            return when {
                sensitivity >= 0.80f -> 35f
                sensitivity >= 0.55f -> 75f
                else -> 130f
            }
        }
        return when {
            sensitivity >= 0.80f -> 0f
            sensitivity >= 0.55f -> 18f
            sensitivity >= 0.35f -> 45f
            else -> 95f
        }
    }

    private fun applyAutoGainNormalization(
        input: ShortArray,
        output: ShortArray,
        count: Int,
        rawRms: Float,
        sensitivity: Float
    ) {
        val maxGain = 3.5f + (sensitivity * 6.8f)
        val targetGain = if (rawRms in 15f..AGC_TARGET_RMS) {
            (AGC_TARGET_RMS / rawRms).coerceIn(1.0f, maxGain)
        } else {
            1.0f
        }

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

    private fun extractVoskCandidates(jsonString: String?): List<RecognitionCandidate> {
        if (jsonString.isNullOrBlank()) return emptyList()
        return runCatching {
            val obj = JSONObject(jsonString)
            val alts = obj.optJSONArray("alternatives")
            if (alts != null && alts.length() > 0) {
                val rawItems = ArrayList<Pair<String, Double>>(alts.length())
                val seen = HashSet<String>(alts.length())
                for (i in 0 until alts.length()) {
                    val item = alts.optJSONObject(i) ?: continue
                    val text = item.optString("text", "").trim()
                    if (text.isNotEmpty() && seen.add(text.lowercase())) {
                        val conf = item.optDouble("confidence", Double.NaN)
                        rawItems.add(text to conf)
                    }
                }
                if (rawItems.isEmpty()) return@runCatching emptyList()

                val allUnitRange = rawItems.all { !it.second.isNaN() && it.second in 0.0..1.0 }
                val topScore = rawItems.first().second

                rawItems.mapIndexed { idx, (text, rawConf) ->
                    val normalizedConf = when {
                        allUnitRange -> rawConf.toFloat().coerceIn(0.05f, 1.0f)
                        !rawConf.isNaN() && !topScore.isNaN() && topScore != 0.0 -> {
                            val ratio = (rawConf / topScore).coerceIn(0.45, 1.0)
                            (0.90 * ratio - idx * 0.04).toFloat().coerceIn(0.35f, 0.92f)
                        }
                        else -> (0.88f - idx * 0.12f).coerceAtLeast(0.40f)
                    }
                    RecognitionCandidate(text = text, confidence = normalizedConf)
                }
            } else {
                val text = obj.optString("text", "").trim()
                if (text.isNotEmpty()) listOf(RecognitionCandidate(text = text, confidence = 0.85f))
                else emptyList()
            }
        }.getOrElse {
            val fallback = extractJsonField(jsonString, "text")
            if (fallback.isNotEmpty()) listOf(RecognitionCandidate(fallback, 0.80f)) else emptyList()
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
        private const val LOW_LATENCY_FRAME_SAMPLES = 1024 // 64 ms frames
        private const val BATTERY_SAVER_FRAME_SAMPLES = 2048 // 128 ms frames
        private const val COMMAND_RING_CAPACITY_SAMPLES = SAMPLE_RATE * 4 // 4 seconds = 64,000 shorts (~128 KB)
        private const val MIN_SECOND_PASS_SAMPLES = SAMPLE_RATE / 4 // >= 250 ms audio
        private const val SECOND_PASS_CHUNK_SAMPLES = 2048
        private const val WAKE_COOLDOWN_MS = 600L
        private const val COMMAND_MAX_DURATION_MS = 7_500L
        private const val COMMAND_NO_SPEECH_TIMEOUT_MS = 3_000L // 3 seconds -> silent return to standby
        private const val COMMAND_SILENCE_END_MS = 800L // ~800 ms end-of-speech cutoff
        private const val VOICE_ACTIVITY_RMS_THRESHOLD = 140f
        private const val AGC_TARGET_RMS = 4200f

        @Volatile
        private var liveSensitivityOverride: Float? = null

        fun setLiveSensitivity(value: Float) {
            liveSensitivityOverride = value.coerceIn(0.15f, 0.95f)
        }
    }
}
