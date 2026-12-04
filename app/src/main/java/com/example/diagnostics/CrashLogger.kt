package com.example.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CrashLogSnapshot(
    val crashesText: String,
    val exitInfoText: String,
    val musicStepsText: String,
    val wasKilledInBackground: Boolean,
    val backgroundKillReason: String
)

/**
 * Lightweight, universal crash & music-playback diagnostic logger for Thia.
 *
 * Works across Android 8 (API 26) through Android 16+ (API 36), low-RAM to flagship phones:
 * 1. Installs a default uncaught exception handler that writes timestamp, thread, Android version,
 *    manufacturer/model, available RAM, and full stack trace to `filesDir/last_crash.txt`,
 *    retaining the last 5 crashes before delegating to the previous handler.
 * 2. Maintains a compact timestamped ring log of "play music" voice command steps
 *    (heard text, scanned count, playQueue call, safe mode / service binding, errors).
 * 3. On Android 11+ (API 30+), reads [ActivityManager.getHistoricalProcessExitReasons] at app start
 *    to capture system kills (low memory, ANR, OEM battery killer, crash) and flag background kills.
 */
object CrashLogger {

    private const val TAG = "ThiaCrashLogger"
    private const val CRASH_FILE_NAME = "last_crash.txt"
    private const val EXIT_INFO_FILE_NAME = "last_exit_info.txt"
    private const val MUSIC_LOG_FILE_NAME = "music_diag_log.txt"
    private const val CRASH_ENTRY_DELIMITER = "\n===== THIA CRASH ENTRY =====\n"
    private const val MAX_CRASH_ENTRIES = 5
    private const val MAX_MUSIC_RING_ENTRIES = 80

    private val fileLock = Any()
    private val ringLock = Any()
    private val musicStepRing = ArrayDeque<String>(MAX_MUSIC_RING_ENTRIES + 4)

    @Volatile
    private var installed = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedBackgroundKillDetected = false

    @Volatile
    private var cachedBackgroundKillReason = ""

    /**
     * Installs the global uncaught exception handler. Call as early as possible in
     * [android.app.Application.onCreate]. Never throws.
     */
    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            installed = true
            val ctx = context.applicationContext
            appContext = ctx
            loadPersistedMusicLogSafe(ctx)

            runCatching {
                val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
                Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                    try {
                        recordCrash(ctx, thread, throwable)
                    } catch (_: Throwable) {
                        // Never block or swallow crash delivery if disk write fails
                    } finally {
                        if (previousHandler != null) {
                            previousHandler.uncaughtException(thread, throwable)
                        } else {
                            android.os.Process.killProcess(android.os.Process.myPid())
                        }
                    }
                }
            }.onFailure { err ->
                Log.e(TAG, "Failed to install uncaught exception handler", err)
            }
        }
    }

    /**
     * Records a crash block synchronously into `filesDir/last_crash.txt`, keeping at most 5 crashes.
     */
    private fun recordCrash(context: Context, thread: Thread, throwable: Throwable) {
        val timestamp = formatNow()
        val stackTrace = StringWriter().also { sw ->
            throwable.printStackTrace(PrintWriter(sw))
        }.toString()
        val memorySummary = readMemorySummary(context)
        val entry = buildString {
            appendLine("Time: $timestamp")
            appendLine("Thread: ${thread.name} (id=${thread.id})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Memory: $memorySummary")
            appendLine("Exception: ${throwable.javaClass.name}: ${throwable.message ?: "(no message)"}")
            appendLine("--- Stack Trace ---")
            append(stackTrace.trim())
        }

        synchronized(fileLock) {
            val file = File(context.filesDir, CRASH_FILE_NAME)
            val existing = runCatching { if (file.exists()) file.readText() else "" }.getOrDefault("")
            val updated = appendCappedCrashEntry(existing, entry, MAX_CRASH_ENTRIES)
            file.writeText(updated)
        }
    }

    /**
     * Pure helper (unit-testable) that keeps only the most recent [maxEntries] crash blocks.
     */
    internal fun appendCappedCrashEntry(
        existingContent: String,
        newEntry: String,
        maxEntries: Int = MAX_CRASH_ENTRIES
    ): String {
        val existingEntries = existingContent
            .split(CRASH_ENTRY_DELIMITER)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val combined = (listOf(newEntry.trim()) + existingEntries).take(maxEntries.coerceAtLeast(1))
        return combined.joinToString(CRASH_ENTRY_DELIMITER)
    }

    /**
     * Appends a timestamped diagnostic step for music playback / voice commands.
     * Kept in a bounded ring buffer and persisted safely for Crash log inspection.
     */
    fun logMusicStep(step: String) {
        val clean = step.trim()
        if (clean.isEmpty()) return
        val line = "[${formatShortTime()}] $clean"
        val snapshot: List<String>
        synchronized(ringLock) {
            if (musicStepRing.size >= MAX_MUSIC_RING_ENTRIES) {
                musicStepRing.removeFirst()
            }
            musicStepRing.addLast(line)
            snapshot = musicStepRing.toList()
        }
        Log.d(TAG, "MUSIC_STEP: $clean")
        val ctx = appContext ?: return
        runCatching {
            synchronized(fileLock) {
                File(ctx.filesDir, MUSIC_LOG_FILE_NAME).writeText(snapshot.joinToString("\n"))
            }
        }
    }

    /**
     * Pure helper (unit-testable) for bounded ring buffer trimming.
     */
    internal fun trimRingLines(lines: List<String>, maxLines: Int = MAX_MUSIC_RING_ENTRIES): List<String> {
        val cap = maxLines.coerceAtLeast(1)
        return if (lines.size <= cap) lines else lines.takeLast(cap)
    }

    /**
     * On Android 11+ (API 30+), reads [ActivityManager.getHistoricalProcessExitReasons] at startup,
     * saves the latest exit reasons to `filesDir/last_exit_info.txt`, and flags background/OEM kills.
     */
    fun recordHistoricalExitInfo(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val info = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}): ApplicationExitInfo requires Android 11+."
            runCatching {
                synchronized(fileLock) {
                    File(ctx.filesDir, EXIT_INFO_FILE_NAME).writeText(info)
                }
            }
            return
        }

        runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val reasons = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
            if (reasons.isEmpty()) {
                val emptyInfo = "No previous process exits recorded yet."
                synchronized(fileLock) {
                    File(ctx.filesDir, EXIT_INFO_FILE_NAME).writeText(emptyInfo)
                }
                return
            }

            val latest = reasons.first()
            val bgKill = isLikelyOemBackgroundKill(latest.reason, latest.importance)
            cachedBackgroundKillDetected = bgKill
            cachedBackgroundKillReason = if (bgKill) {
                "${exitReasonLabel(latest.reason)} (${latest.description ?: "killed while in background"})"
            } else {
                ""
            }

            val formatted = buildString {
                appendLine("Checked: ${formatNow()}")
                appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                appendLine("Memory: ${readMemorySummary(ctx)}")
                if (bgKill) {
                    appendLine("WARNING: Android or OEM battery management killed Thia in the background.")
                }
                appendLine()
                reasons.forEachIndexed { idx, info ->
                    val ts = formatEpoch(info.timestamp)
                    val reasonName = exitReasonLabel(info.reason)
                    val pssMb = info.pss / 1024L
                    val rssMb = info.rss / 1024L
                    val desc = info.description?.takeIf { it.isNotBlank() } ?: "none"
                    appendLine("#${idx + 1} [$ts] $reasonName (status=${info.status}, importance=${info.importance})")
                    appendLine("    RAM: PSS=${pssMb}MB, RSS=${rssMb}MB • Detail: $desc")
                }
            }.trim()

            synchronized(fileLock) {
                File(ctx.filesDir, EXIT_INFO_FILE_NAME).writeText(formatted)
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed reading ApplicationExitInfo safely", err)
        }
    }

    /**
     * Returns true when [ApplicationExitInfo] indicates the OS or an aggressive OEM battery killer
     * terminated the process in the background (low memory, freezer, excessive resource usage, etc.).
     */
    internal fun isLikelyOemBackgroundKill(reason: Int, importance: Int): Boolean {
        val isBackgroundImportance = importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED ||
            importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE
        return when (reason) {
            ApplicationExitInfo.REASON_LOW_MEMORY,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            ApplicationExitInfo.REASON_FREEZER -> true
            ApplicationExitInfo.REASON_OTHER,
            ApplicationExitInfo.REASON_SIGNALED -> isBackgroundImportance
            else -> false
        }
    }

    private fun exitReasonLabel(reason: Int): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return "UNKNOWN($reason)"
        return when (reason) {
            ApplicationExitInfo.REASON_ANR -> "ANR (App Not Responding)"
            ApplicationExitInfo.REASON_CRASH -> "CRASH (Java/Kotlin Exception)"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "KILLED_BY_SYSTEM (Excessive Resource / OEM Battery)"
            ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INIT_FAILURE"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY (LMK killed app)"
            ApplicationExitInfo.REASON_OTHER -> "KILLED_BY_SYSTEM (Other / OEM Background Kill)"
            ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED (Killed by OS signal)"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED (Swiped/Stopped by user)"
            ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
            ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
            else -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                    reason == ApplicationExitInfo.REASON_FREEZER
                ) {
                    "FROZEN_BY_SYSTEM (App Freezer / Battery Saver)"
                } else {
                    "EXIT_REASON_$reason"
                }
            }
        }
    }

    fun readSnapshot(context: Context): CrashLogSnapshot {
        val ctx = context.applicationContext
        return runCatching {
            val crashes = synchronized(fileLock) {
                val f = File(ctx.filesDir, CRASH_FILE_NAME)
                if (f.exists()) f.readText().trim() else ""
            }
            val exitInfo = synchronized(fileLock) {
                val f = File(ctx.filesDir, EXIT_INFO_FILE_NAME)
                if (f.exists()) f.readText().trim() else ""
            }
            val musicSteps = synchronized(ringLock) {
                if (musicStepRing.isNotEmpty()) {
                    musicStepRing.joinToString("\n")
                } else {
                    synchronized(fileLock) {
                        val f = File(ctx.filesDir, MUSIC_LOG_FILE_NAME)
                        if (f.exists()) f.readText().trim() else ""
                    }
                }
            }
            CrashLogSnapshot(
                crashesText = crashes,
                exitInfoText = exitInfo,
                musicStepsText = musicSteps,
                wasKilledInBackground = cachedBackgroundKillDetected ||
                    exitInfo.contains("WARNING: Android or OEM battery management killed", ignoreCase = true),
                backgroundKillReason = cachedBackgroundKillReason
            )
        }.getOrElse { err ->
            CrashLogSnapshot(
                crashesText = "Unable to read crash log: ${err.message}",
                exitInfoText = "",
                musicStepsText = "",
                wasKilledInBackground = false,
                backgroundKillReason = ""
            )
        }
    }

    fun buildShareableReport(context: Context): String {
        val snap = readSnapshot(context)
        return buildString {
            appendLine("=== THIA DIAGNOSTIC & CRASH LOG ===")
            appendLine("Generated: ${formatNow()}")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} • Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Memory: ${readMemorySummary(context)}")
            appendLine()
            appendLine("--- LATEST PROCESS EXIT INFO ---")
            appendLine(snap.exitInfoText.ifBlank { "None recorded." })
            appendLine()
            appendLine("--- PLAY MUSIC DIAGNOSTIC LOG ---")
            appendLine(snap.musicStepsText.ifBlank { "No music commands logged yet." })
            appendLine()
            appendLine("--- LAST 5 CRASHES (last_crash.txt) ---")
            appendLine(snap.crashesText.ifBlank { "No crashes recorded." })
        }
    }

    fun clearAllLogs(context: Context) {
        val ctx = context.applicationContext
        cachedBackgroundKillDetected = false
        cachedBackgroundKillReason = ""
        synchronized(ringLock) {
            musicStepRing.clear()
        }
        runCatching {
            synchronized(fileLock) {
                File(ctx.filesDir, CRASH_FILE_NAME).delete()
                File(ctx.filesDir, EXIT_INFO_FILE_NAME).delete()
                File(ctx.filesDir, MUSIC_LOG_FILE_NAME).delete()
            }
        }
    }

    private fun loadPersistedMusicLogSafe(context: Context) {
        runCatching {
            val file = File(context.filesDir, MUSIC_LOG_FILE_NAME)
            if (!file.exists()) return
            val lines = trimRingLines(file.readLines().filter { it.isNotBlank() }, MAX_MUSIC_RING_ENTRIES)
            synchronized(ringLock) {
                musicStepRing.clear()
                lines.forEach { musicStepRing.addLast(it) }
            }
        }
    }

    private fun readMemorySummary(context: Context): String {
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return "unavailable"
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)
            val availMb = mi.availMem / (1024L * 1024L)
            val totalMb = mi.totalMem / (1024L * 1024L)
            "avail=${availMb}MB / total=${totalMb}MB, lowMem=${mi.lowMemory}, lowRamDevice=${am.isLowRamDevice}"
        }.getOrDefault("unavailable")
    }

    private fun formatNow(): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
    }

    private fun formatShortTime(): String {
        return SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
    }

    private fun formatEpoch(ms: Long): String {
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))
    }
}
