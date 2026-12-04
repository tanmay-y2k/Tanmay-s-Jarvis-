package com.example.music

/**
 * Adaptive RAM-aware limits so Thia runs smoothly from 2–3 GB low-RAM phones up to flagship devices.
 */
data class MusicMemoryLimits(
    val queueWindowSize: Int,
    val appendChunkSize: Int,
    val maxScanSongs: Int
)

/**
 * Bounds of a queued slice inside a full song list.
 */
data class QueueWindowRange(
    val startInclusive: Int,
    val endExclusive: Int,
    val localStartIndex: Int
)

enum class PlaybackErrorAction {
    SKIP_TO_NEXT,
    STOP_AND_NOTIFY
}

/**
 * Pure-Kotlin helper computing RAM-adaptive queue windows and guarding against infinite skip loops
 * on corrupted/unsupported audio files.
 */
object MusicQueueWindowHelper {

    private const val LOOKBEHIND_SONGS = 20

    fun computeAdaptiveLimits(isLowRamDevice: Boolean, totalRamMb: Long): MusicMemoryLimits {
        return when {
            isLowRamDevice || totalRamMb in 1L..3_584L -> MusicMemoryLimits(
                queueWindowSize = 100,
                appendChunkSize = 40,
                maxScanSongs = 2_000
            )
            totalRamMb in 3_585L..6_656L -> MusicMemoryLimits(
                queueWindowSize = 180,
                appendChunkSize = 60,
                maxScanSongs = 5_000
            )
            else -> MusicMemoryLimits(
                queueWindowSize = 300,
                appendChunkSize = 80,
                maxScanSongs = 12_000
            )
        }
    }

    /**
     * Computes a bounded window around [startIndex] (roughly [LOOKBEHIND_SONGS] songs before and the
     * rest ahead) so Media3 never allocates thousands of MediaItems at once or overflows Binder IPC.
     */
    fun computeWindowSlice(
        totalSongs: Int,
        startIndex: Int,
        windowSize: Int
    ): QueueWindowRange {
        if (totalSongs <= 0) {
            return QueueWindowRange(0, 0, 0)
        }
        val safeWindow = windowSize.coerceAtLeast(1)
        val clampedStart = startIndex.coerceIn(0, totalSongs - 1)
        if (totalSongs <= safeWindow) {
            return QueueWindowRange(
                startInclusive = 0,
                endExclusive = totalSongs,
                localStartIndex = clampedStart
            )
        }

        val desiredStart = (clampedStart - LOOKBEHIND_SONGS).coerceAtLeast(0)
        val maxStart = (totalSongs - safeWindow).coerceAtLeast(0)
        val actualStart = desiredStart.coerceAtMost(maxStart)
        val actualEnd = (actualStart + safeWindow).coerceAtMost(totalSongs)
        return QueueWindowRange(
            startInclusive = actualStart,
            endExclusive = actualEnd,
            localStartIndex = (clampedStart - actualStart).coerceIn(0, actualEnd - actualStart - 1)
        )
    }

    /**
     * Returns the next global index range to append into the player when playback gets within
     * [prefetchMargin] tracks of the current window's end, or null if no append is needed yet.
     */
    fun computeNextAppendRange(
        totalSongs: Int,
        currentWindowEndExclusive: Int,
        currentGlobalIndex: Int,
        chunkSize: Int,
        prefetchMargin: Int = 15
    ): IntRange? {
        if (totalSongs <= 0 || currentWindowEndExclusive >= totalSongs) return null
        val remainingAhead = (currentWindowEndExclusive - 1) - currentGlobalIndex
        if (remainingAhead > prefetchMargin) return null
        val nextEnd = (currentWindowEndExclusive + chunkSize.coerceAtLeast(1)).coerceAtMost(totalSongs)
        if (nextEnd <= currentWindowEndExclusive) return null
        return currentWindowEndExclusive until nextEnd
    }
}

/**
 * Counts consecutive player errors so broken/unsupported tracks skip safely without looping forever.
 * Stops playback after [maxConsecutiveErrors] (default 3) consecutive failures.
 */
class ConsecutiveErrorGuard(
    private val maxConsecutiveErrors: Int = 3
) {
    private var consecutiveErrors: Int = 0

    @Synchronized
    fun recordSuccess() {
        consecutiveErrors = 0
    }

    @Synchronized
    fun currentErrorCount(): Int = consecutiveErrors

    @Synchronized
    fun recordError(hasNextItem: Boolean): PlaybackErrorAction {
        consecutiveErrors++
        return if (consecutiveErrors < maxConsecutiveErrors && hasNextItem) {
            PlaybackErrorAction.SKIP_TO_NEXT
        } else {
            PlaybackErrorAction.STOP_AND_NOTIFY
        }
    }
}
