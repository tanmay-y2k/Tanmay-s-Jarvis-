package com.example.music

import com.example.diagnostics.CrashLogger
import com.example.voice.WakeIsolationFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicSafetyTest {

    @Test
    fun adaptiveLimitsScaleByDeviceRam() {
        val lowRam = MusicQueueWindowHelper.computeAdaptiveLimits(isLowRamDevice = true, totalRamMb = 3072L)
        assertEquals(100, lowRam.queueWindowSize)
        assertEquals(2_000, lowRam.maxScanSongs)

        val midRam = MusicQueueWindowHelper.computeAdaptiveLimits(isLowRamDevice = false, totalRamMb = 6144L)
        assertEquals(180, midRam.queueWindowSize)

        val highRam = MusicQueueWindowHelper.computeAdaptiveLimits(isLowRamDevice = false, totalRamMb = 12288L)
        assertEquals(300, highRam.queueWindowSize)
    }

    @Test
    fun windowSliceCentersAroundStartIndexAndNeverExceedsWindow() {
        val slice = MusicQueueWindowHelper.computeWindowSlice(
            totalSongs = 1_500,
            startIndex = 500,
            windowSize = 100
        )
        assertEquals(480, slice.startInclusive)
        assertEquals(580, slice.endExclusive)
        assertEquals(20, slice.localStartIndex)
        assertEquals(100, slice.endExclusive - slice.startInclusive)

        // Small library fits entirely
        val small = MusicQueueWindowHelper.computeWindowSlice(totalSongs = 12, startIndex = 5, windowSize = 100)
        assertEquals(0, small.startInclusive)
        assertEquals(12, small.endExclusive)
        assertEquals(5, small.localStartIndex)
    }

    @Test
    fun dynamicWindowAppendTriggersNearEndOfWindow() {
        val notYet = MusicQueueWindowHelper.computeNextAppendRange(
            totalSongs = 500,
            currentWindowEndExclusive = 100,
            currentGlobalIndex = 50,
            chunkSize = 40
        )
        assertNull(notYet)

        val nearEnd = MusicQueueWindowHelper.computeNextAppendRange(
            totalSongs = 500,
            currentWindowEndExclusive = 100,
            currentGlobalIndex = 90,
            chunkSize = 40
        )
        assertNotNull(nearEnd)
        assertEquals(100..139, nearEnd)
    }

    @Test
    fun consecutiveErrorGuardStopsAtThreeErrorsAndResetsOnSuccess() {
        val guard = ConsecutiveErrorGuard(maxConsecutiveErrors = 3)
        assertEquals(PlaybackErrorAction.SKIP_TO_NEXT, guard.recordError(hasNextItem = true))
        assertEquals(PlaybackErrorAction.SKIP_TO_NEXT, guard.recordError(hasNextItem = true))
        // Third consecutive error stops playback cleanly instead of looping forever
        assertEquals(PlaybackErrorAction.STOP_AND_NOTIFY, guard.recordError(hasNextItem = true))

        // After a healthy track plays, counter resets
        guard.recordSuccess()
        assertEquals(0, guard.currentErrorCount())
        assertEquals(PlaybackErrorAction.SKIP_TO_NEXT, guard.recordError(hasNextItem = true))
    }

    @Test
    fun crashLoggerCapsLastFiveCrashesAndRingLines() {
        var content = ""
        for (i in 1..7) {
            content = CrashLogger.appendCappedCrashEntry(content, "Crash #$i", maxEntries = 5)
        }
        assertTrue(content.contains("Crash #7"))
        assertTrue(content.contains("Crash #3"))
        assertFalse(content.contains("Crash #2"))
        assertFalse(content.contains("Crash #1"))

        val trimmed = CrashLogger.trimRingLines((1..100).map { "line $it" }, maxLines = 80)
        assertEquals(80, trimmed.size)
        assertEquals("line 21", trimmed.first())
        assertEquals("line 100", trimmed.last())
    }

    @Test
    fun wakeIsolationFilterTightensWhileMusicIsPlaying() {
        var now = 10_000L
        val filter = WakeIsolationFilter(clockMs = { now })

        val normalSens = filter.effectiveSensitivity(baseSensitivity = 0.78f, quietHomeMode = false, musicPlaying = false, nowMs = now)
        val musicSens = filter.effectiveSensitivity(baseSensitivity = 0.78f, quietHomeMode = false, musicPlaying = true, nowMs = now)
        assertTrue("Music playback must reduce effective wake sensitivity", musicSens < normalSens)

        // While music is playing, 2 partials should NOT be enough (needs 3 consecutive partials)
        assertFalse(filter.evaluateTranscript("thia", isFinal = false, baseSensitivity = 0.78f, quietHomeMode = false, musicPlaying = true, nowMs = now))
        assertFalse(filter.evaluateTranscript("thia", isFinal = false, baseSensitivity = 0.78f, quietHomeMode = false, musicPlaying = true, nowMs = now))
        assertTrue(filter.evaluateTranscript("thia", isFinal = false, baseSensitivity = 0.78f, quietHomeMode = false, musicPlaying = true, nowMs = now))
    }
}
