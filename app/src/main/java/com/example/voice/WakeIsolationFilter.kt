package com.example.voice

import kotlin.math.max

/**
 * Pure-Kotlin wake-word isolation & adaptive strictness filter designed to eliminate false wakes
 * during family conversations (2-3 people speaking nearby) WITHOUT hurting whispers or adding lag.
 *
 * Protections:
 * 1. **Pre-wake acoustic pause (250-400 ms)**: tracks adaptive ambient energy so "Thia" only triggers
 *    when it starts cleanly after a brief pause/silence rather than inside uninterrupted speech.
 *    (Silent whispers starting out of a quiet room pass cleanly because pre-burst quiet time is high.)
 * 2. **Surrounding transcript rejection**: rejects partials containing continuous speech (`[unk]`
 *    or multi-word non-wake fragments).
 * 3. **Partial + Final consistency**: requires "Thia" in 2 consecutive partial frames (~64 ms)
 *    OR 1 finalized result before triggering.
 * 4. **Quiet home mode**: optional stricter threshold & longer leading pause for busy living rooms.
 * 5. **Adaptive strictness**: if 3 false/empty wakes occur within 10 minutes, automatically
 *    tightens strictness for 30 minutes.
 */
class WakeIsolationFilter(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var ambientFloorRms: Float = 85f
    private var lastFrameMs: Long = clockMs()
    private var quietAccumMs: Long = 1_000L // Assume silence at initial standby startup
    private var inSpeechBurst: Boolean = false
    private var burstStartedMs: Long = 0L
    private var burstHadLeadingPause: Boolean = true

    private var consecutivePartialMatches: Int = 0
    private var lastPartialSignature: String = ""

    private val recentFalseWakeTimestamps = ArrayDeque<Long>()
    private var adaptiveBoostUntilMs: Long = 0L

    fun resetAudioWindow() {
        val now = clockMs()
        lastFrameMs = now
        quietAccumMs = 1_000L
        inSpeechBurst = false
        burstStartedMs = 0L
        burstHadLeadingPause = true
        consecutivePartialMatches = 0
        lastPartialSignature = ""
    }

    /**
     * Records an accidental or empty wake-up (e.g., 3s silence timeout, "nothing" dismiss, or
     * ignored 8+ word family chatter). 3 dismissals within 10 minutes enable 30-min adaptive strictness.
     */
    fun recordFalseOrEmptyWake(nowMs: Long = clockMs()) {
        recentFalseWakeTimestamps.addLast(nowMs)
        while (recentFalseWakeTimestamps.isNotEmpty() &&
            (nowMs - recentFalseWakeTimestamps.first()) > FALSE_WAKE_WINDOW_MS
        ) {
            recentFalseWakeTimestamps.removeFirst()
        }
        if (recentFalseWakeTimestamps.size >= FALSE_WAKE_TRIGGER_COUNT) {
            adaptiveBoostUntilMs = nowMs + ADAPTIVE_BOOST_DURATION_MS
            recentFalseWakeTimestamps.clear()
        }
    }

    fun isAdaptiveStrictnessActive(nowMs: Long = clockMs()): Boolean {
        return nowMs < adaptiveBoostUntilMs
    }

    /**
     * Computes effective wake-word strictness accounting for Quiet Home mode, active music playback,
     * and Adaptive Strictness.
     */
    fun effectiveSensitivity(
        baseSensitivity: Float,
        quietHomeMode: Boolean,
        musicPlaying: Boolean = false,
        nowMs: Long = clockMs()
    ): Float {
        var eff = baseSensitivity.coerceIn(0.15f, 0.95f)
        if (quietHomeMode) eff -= 0.22f
        if (musicPlaying) eff -= 0.18f
        if (isAdaptiveStrictnessActive(nowMs)) eff -= 0.16f
        return eff.coerceIn(0.18f, 0.95f)
    }

    /**
     * Updates frame-by-frame acoustic energy tracking (zero allocations, fast O(1)).
     */
    fun onAudioEnergyFrame(
        rawRms: Float,
        quietHomeMode: Boolean,
        musicPlaying: Boolean = false,
        nowMs: Long = clockMs()
    ) {
        val dt = (nowMs - lastFrameMs).coerceIn(1L, 500L)
        lastFrameMs = nowMs

        val adaptive = isAdaptiveStrictnessActive(nowMs)
        val strict = quietHomeMode || adaptive || musicPlaying
        val requiredPauseMs = if (strict) STRICT_PRE_PAUSE_MS else NORMAL_PRE_PAUSE_MS
        val speechThreshold = when {
            musicPlaying -> max(230f, ambientFloorRms * 2.6f)
            quietHomeMode || adaptive -> max(195f, ambientFloorRms * 2.4f)
            else -> max(115f, ambientFloorRms * 2.0f)
        }

        if (rawRms < speechThreshold) {
            // Update slow ambient noise floor while room is not actively speaking
            ambientFloorRms = (ambientFloorRms * 0.92f + rawRms * 0.08f).coerceIn(45f, 280f)
            quietAccumMs = (quietAccumMs + dt).coerceAtMost(5_000L)
            if (quietAccumMs >= requiredPauseMs) {
                inSpeechBurst = false
            }
        } else {
            if (!inSpeechBurst) {
                inSpeechBurst = true
                burstStartedMs = nowMs
                burstHadLeadingPause = quietAccumMs >= requiredPauseMs
            } else if (nowMs - burstStartedMs > MAX_ISOLATED_WAKE_BURST_MS) {
                // Continuous speech has lasted > 1.35s with no pause -> NOT an isolated wake word
                burstHadLeadingPause = false
            }
            quietAccumMs = 0L
        }
    }

    /**
     * Evaluates a Vosk partial or final result and returns true ONLY if:
     * 1. It came after a clean pause (not inside continuous family speech),
     * 2. Surrounding transcript has no continuous chatter, and
     * 3. Wake word appears consistently in 2 consecutive partials (or 3 in strict/music mode) OR 1 final result.
     */
    fun evaluateTranscript(
        text: String,
        isFinal: Boolean,
        baseSensitivity: Float,
        quietHomeMode: Boolean,
        musicPlaying: Boolean = false,
        nowMs: Long = clockMs()
    ): Boolean {
        if (text.isBlank()) {
            if (isFinal) {
                consecutivePartialMatches = 0
                lastPartialSignature = ""
            }
            return false
        }

        if (WakeWordMatcher.hasSurroundingSpeech(text)) {
            consecutivePartialMatches = 0
            lastPartialSignature = ""
            return false
        }

        val adaptive = isAdaptiveStrictnessActive(nowMs)
        val strict = quietHomeMode || adaptive || musicPlaying
        val requiredPauseMs = if (strict) STRICT_PRE_PAUSE_MS else NORMAL_PRE_PAUSE_MS
        val isolatedBurstOk = if (inSpeechBurst) burstHadLeadingPause else (quietAccumMs >= requiredPauseMs)
        if (!isolatedBurstOk) {
            consecutivePartialMatches = 0
            return false
        }

        val effectiveSens = effectiveSensitivity(
            baseSensitivity = baseSensitivity,
            quietHomeMode = quietHomeMode,
            musicPlaying = musicPlaying,
            nowMs = nowMs
        )
        val matched = WakeWordMatcher.matches(text, effectiveSens)
        if (!matched) {
            consecutivePartialMatches = 0
            lastPartialSignature = ""
            return false
        }

        if (isFinal) {
            consecutivePartialMatches = 0
            lastPartialSignature = ""
            return true
        }

        // Partial consistency check: requires >= 2 consecutive partial matches (3 in quiet/adaptive/music mode)
        val sig = text.lowercase().trim()
        if (sig == lastPartialSignature || consecutivePartialMatches > 0) {
            consecutivePartialMatches++
        } else {
            consecutivePartialMatches = 1
        }
        lastPartialSignature = sig

        val neededPartials = if (strict) 3 else 2
        if (consecutivePartialMatches >= neededPartials) {
            consecutivePartialMatches = 0
            lastPartialSignature = ""
            return true
        }
        return false
    }

    companion object {
        const val NORMAL_PRE_PAUSE_MS = 260L
        const val STRICT_PRE_PAUSE_MS = 380L
        const val MAX_ISOLATED_WAKE_BURST_MS = 1_350L
        const val FALSE_WAKE_WINDOW_MS = 10 * 60 * 1000L // 10 minutes
        const val FALSE_WAKE_TRIGGER_COUNT = 3
        const val ADAPTIVE_BOOST_DURATION_MS = 30 * 60 * 1000L // 30 minutes
    }
}
