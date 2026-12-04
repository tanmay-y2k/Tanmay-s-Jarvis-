package com.example.music

import android.app.ActivityManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.example.MainActivity
import com.example.diagnostics.CrashLogger
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Crash-resistant Media3 music controller designed for universal reliability across Android 8–16,
 * stock & custom ROMs, and low-RAM to flagship devices.
 *
 * Key guarantees:
 * 1. **Safe music mode (ON by default)**: plays via ONE in-process [ExoPlayer] owned by the app
 *    without depending on [JarvisMusicService] FGS binding, keeping lock-screen / Bluetooth controls
 *    via a best-effort in-process [MediaSession] wrapped in `try/catch`.
 * 2. **RAM-adaptive queue windowing**: never builds MediaItems for an entire multi-thousand-song
 *    library at once (~100 songs on <=3.5 GB devices, dynamically appending chunks as playback nears
 *    the end of the window).
 * 3. **Corrupt / unsupported file guard**: skips broken tracks safely up to 3 consecutive errors,
 *    then stops cleanly and invokes [onFatalPlaybackError] instead of looping forever.
 * 4. **Mic & TTS harmony**: supports smooth ~30% audio ducking during voice capture via
 *    [setVoiceCaptureDucked] without pausing music, and [ensurePlayingAfterAssistantSpeech] so a
 *    "play music" command never ends paused after Thia speaks.
 */
class MusicController(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var serviceMediaController: MediaController? = null
    private var localExoPlayer: ExoPlayer? = null
    private var safeInProcessSession: MediaSession? = null

    private var activePlayer: Player? = null
    private var activePlayerIsLocal: Boolean = true
    private var attachedListenerPlayer: Player? = null
    private var playerListener: Player.Listener? = null

    private val errorGuard = ConsecutiveErrorGuard(maxConsecutiveErrors = 3)

    // Full catalog queue + currently materialized ExoPlayer window [windowStartGlobalIndex, windowEndGlobalExclusive)
    private var fullQueue: List<Song> = emptyList()
    private var windowStartGlobalIndex: Int = 0
    private var windowEndGlobalExclusive: Int = 0

    @Volatile
    private var safeMusicMode: Boolean = true

    @Volatile
    private var isPlayingNow: Boolean = false

    @Volatile
    private var expectedPlaying: Boolean = false

    @Volatile
    private var isDuckedForCapture: Boolean = false

    /**
     * Invoked when 3 consecutive tracks fail (corrupt/unsupported files) so Thia can speak a short alert.
     */
    @Volatile
    var onFatalPlaybackError: (() -> Unit)? = null

    private val _playbackState = MutableStateFlow(PlaybackUiState())
    val playbackState: StateFlow<PlaybackUiState> = _playbackState.asStateFlow()

    private val audioManager: AudioManager by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    init {
        startProgressTicker()
    }

    fun isCurrentlyPlaying(): Boolean = isPlayingNow

    fun isSafeMusicModeEnabled(): Boolean = safeMusicMode

    /**
     * Updates Safe music mode. If toggled while idle, switches cleanly on the next playback.
     */
    fun setSafeMusicMode(enabled: Boolean) {
        if (safeMusicMode == enabled) return
        safeMusicMode = enabled
        CrashLogger.logMusicStep("Safe music mode changed -> ${if (enabled) "ON (in-process ExoPlayer)" else "OFF (MediaSessionService)"}")
        scope.launch {
            runCatching {
                val currentlyPlaying = activePlayer?.isPlaying == true
                if (!currentlyPlaying) {
                    // Release old backend cleanly so next play uses the chosen mode immediately
                    if (enabled && !activePlayerIsLocal) {
                        releaseServiceControllerOnly()
                        activePlayer = null
                        attachedListenerPlayer = null
                    } else if (!enabled && activePlayerIsLocal) {
                        releaseLocalPlayerOnly()
                        activePlayer = null
                        attachedListenerPlayer = null
                    }
                }
            }
        }
    }

    private fun computeDeviceMemoryLimits(): MusicMemoryLimits {
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(mi)
            val totalRamMb = if (mi.totalMem > 0L) mi.totalMem / (1024L * 1024L) else 3_072L
            MusicQueueWindowHelper.computeAdaptiveLimits(
                isLowRamDevice = am?.isLowRamDevice ?: false,
                totalRamMb = totalRamMb
            )
        }.getOrElse {
            MusicQueueWindowHelper.computeAdaptiveLimits(isLowRamDevice = true, totalRamMb = 3_072L)
        }
    }

    /**
     * Returns an initialized [Player] on Main thread:
     * - Safe mode ON (default): single in-process [ExoPlayer] + best-effort [MediaSession].
     * - Safe mode OFF: tries [JarvisMusicService] via [MediaController] (3s timeout), falling back
     *   to the in-process [ExoPlayer] on any failure or timeout.
     */
    private suspend fun awaitPlayer(): Player? = withContext(Dispatchers.Main.immediate) {
        activePlayer?.let { return@withContext it }

        if (safeMusicMode) {
            val local = getOrCreateLocalExoPlayer(reason = "safe_mode")
            if (local != null) {
                activePlayer = local
                activePlayerIsLocal = true
                attachPlayerListenerIfNeeded(local)
                applyCurrentVolume(local)
                syncStateFromPlayer(local)
            }
            return@withContext local
        }

        CrashLogger.logMusicStep("Connecting to JarvisMusicService (Safe mode OFF)...")
        val connectedController = withTimeoutOrNull(3_000L) {
            tryConnectMediaController()
        }
        if (connectedController != null) {
            CrashLogger.logMusicStep("Service bound successfully (MediaController)")
            serviceMediaController = connectedController
            activePlayer = connectedController
            activePlayerIsLocal = false
            attachPlayerListenerIfNeeded(connectedController)
            applyCurrentVolume(connectedController)
            syncStateFromPlayer(connectedController)
            return@withContext connectedController
        }

        // Safe fallback: local ExoPlayer so music still plays even if service binding was blocked
        Log.w(TAG, "MediaController connection timed out; using in-process ExoPlayer fallback")
        CrashLogger.logMusicStep("Service bind failed/timed out -> using in-process ExoPlayer fallback")
        val fallback = getOrCreateLocalExoPlayer(reason = "fallback")
        if (fallback != null) {
            activePlayer = fallback
            activePlayerIsLocal = true
            attachPlayerListenerIfNeeded(fallback)
            applyCurrentVolume(fallback)
            syncStateFromPlayer(fallback)
        }
        fallback
    }

    private fun getOrCreateLocalExoPlayer(reason: String): ExoPlayer? {
        localExoPlayer?.let { return it }
        return runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build()
            val exo = ExoPlayer.Builder(context.applicationContext)
                .setAudioAttributes(attrs, true)
                .setHandleAudioBecomingNoisy(true)
                .build()
            localExoPlayer = exo
            CrashLogger.logMusicStep("Created in-process ExoPlayer ($reason)")

            // Best-effort in-process MediaSession for lock-screen & Bluetooth controls (never required)
            attachBestEffortSafeMediaSession(exo)
            exo
        }.onFailure { err ->
            Log.e(TAG, "Unable to create in-process ExoPlayer", err)
            CrashLogger.logMusicStep("In-process ExoPlayer creation ERROR: ${err.javaClass.simpleName}: ${err.message}")
        }.getOrNull()
    }

    private fun attachBestEffortSafeMediaSession(player: ExoPlayer) {
        if (safeInProcessSession != null) return
        runCatching {
            val sessionActivityIntent = PendingIntent.getActivity(
                context.applicationContext,
                0,
                Intent(context.applicationContext, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            safeInProcessSession = MediaSession.Builder(context.applicationContext, player)
                .setId("thia_safe_inprocess_music")
                .setSessionActivity(sessionActivityIntent)
                .build()
            CrashLogger.logMusicStep("Attached best-effort in-process MediaSession (lockscreen/BT)")
        }.onFailure { err ->
            // Lock-screen/BT controls are strictly best-effort in Safe mode; ignore and play anyway
            Log.w(TAG, "Best-effort in-process MediaSession unavailable on this ROM; continuing audio", err)
            CrashLogger.logMusicStep("Best-effort MediaSession skipped: ${err.javaClass.simpleName}")
        }
    }

    private suspend fun tryConnectMediaController(): MediaController? {
        return try {
            val future = controllerFuture ?: run {
                val sessionToken = SessionToken(context, ComponentName(context, JarvisMusicService::class.java))
                MediaController.Builder(context.applicationContext, sessionToken).buildAsync().also {
                    controllerFuture = it
                }
            }
            suspendCancellableCoroutine { cont ->
                future.addListener({
                    val ctrl = runCatching { future.get() }.onFailure { err ->
                        Log.e(TAG, "MediaController future failed", err)
                        CrashLogger.logMusicStep("MediaController future error: ${err.javaClass.simpleName}: ${err.message}")
                        controllerFuture = null
                    }.getOrNull()
                    if (cont.isActive) cont.resume(ctrl)
                }, ContextCompat.getMainExecutor(context))
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initiate MediaController", t)
            CrashLogger.logMusicStep("MediaController init error: ${t.javaClass.simpleName}: ${t.message}")
            controllerFuture = null
            null
        }
    }

    private fun attachPlayerListenerIfNeeded(player: Player) {
        if (attachedListenerPlayer === player) return
        playerListener?.let { old ->
            runCatching { attachedListenerPlayer?.removeListener(old) }
        }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                isPlayingNow = isPlaying
                if (isPlaying) {
                    errorGuard.recordSuccess()
                }
                syncStateFromPlayer(player)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                maybeAppendNextWindowChunk(player)
                syncStateFromPlayer(player)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    errorGuard.recordSuccess()
                }
                if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                    isPlayingNow = false
                }
                syncStateFromPlayer(player)
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "Player error caught safely: ${error.errorCodeName}", error)
                CrashLogger.logMusicStep(
                    "Player error (${error.errorCodeName}, consecutive=${errorGuard.currentErrorCount() + 1}): ${error.message}"
                )
                handlePlayerErrorSafely(player)
                syncStateFromPlayer(player)
            }
        }
        player.addListener(listener)
        playerListener = listener
        attachedListenerPlayer = player
    }

    private fun handlePlayerErrorSafely(player: Player) {
        runCatching {
            val action = errorGuard.recordError(hasNextItem = player.hasNextMediaItem())
            if (activePlayerIsLocal) {
                if (action == PlaybackErrorAction.SKIP_TO_NEXT) {
                    CrashLogger.logMusicStep("Skipping corrupt/unsupported track -> next item")
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                } else {
                    expectedPlaying = false
                    isPlayingNow = false
                    CrashLogger.logMusicStep("Stopped playback after 3 consecutive errors (or end of queue)")
                    player.stop()
                    onFatalPlaybackError?.invoke()
                }
            } else {
                // Service handles skipping itself; notify user if consecutive threshold reached
                if (action == PlaybackErrorAction.STOP_AND_NOTIFY) {
                    expectedPlaying = false
                    isPlayingNow = false
                    onFatalPlaybackError?.invoke()
                }
            }
        }.onFailure { err ->
            Log.e(TAG, "Error handling playback failure safely", err)
            expectedPlaying = false
            isPlayingNow = false
        }
    }

    private fun maybeAppendNextWindowChunk(player: Player) {
        runCatching {
            if (fullQueue.isEmpty() || windowEndGlobalExclusive >= fullQueue.size) return
            val localIndex = player.currentMediaItemIndex.coerceAtLeast(0)
            val globalIndex = windowStartGlobalIndex + localIndex
            val limits = computeDeviceMemoryLimits()
            val nextRange = MusicQueueWindowHelper.computeNextAppendRange(
                totalSongs = fullQueue.size,
                currentWindowEndExclusive = windowEndGlobalExclusive,
                currentGlobalIndex = globalIndex,
                chunkSize = limits.appendChunkSize
            ) ?: return

            val nextItems = ArrayList<MediaItem>(nextRange.last - nextRange.first + 1)
            for (idx in nextRange) {
                nextItems.add(buildMediaItem(fullQueue[idx]))
            }
            if (nextItems.isNotEmpty()) {
                player.addMediaItems(nextItems)
                windowEndGlobalExclusive = nextRange.last + 1
                CrashLogger.logMusicStep("Appended ${nextItems.size} songs to queue window (end=$windowEndGlobalExclusive/${fullQueue.size})")
            }
        }.onFailure { err ->
            Log.w(TAG, "Dynamic queue append skipped safely", err)
        }
    }

    private fun buildMediaItem(song: Song): MediaItem {
        // Omit deprecated external/audio/albumart URI from MediaMetadata so Media3's
        // notification BitmapLoader never throws SecurityException/IOException on Android 10–16
        return MediaItem.Builder()
            .setMediaId(song.id.toString())
            .setUri(song.contentUri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.artist)
                    .setAlbumTitle(song.album)
                    .build()
            )
            .build()
    }

    private fun syncStateFromPlayer(player: Player) {
        runCatching {
            val localIndex = player.currentMediaItemIndex
            val globalIndex = if (localIndex >= 0) windowStartGlobalIndex + localIndex else -1
            val currentSong = fullQueue.getOrNull(globalIndex) ?: player.currentMediaItem?.let { item ->
                val id = item.mediaId.toLongOrNull() ?: -1L
                val safeDuration = if (player.duration == C.TIME_UNSET) 0L else player.duration.coerceAtLeast(0L)
                Song(
                    id = id,
                    title = item.mediaMetadata.title?.toString() ?: "Unknown Track",
                    artist = item.mediaMetadata.artist?.toString() ?: "Unknown Artist",
                    album = item.mediaMetadata.albumTitle?.toString() ?: "",
                    durationMs = safeDuration,
                    contentUri = item.localConfiguration?.uri ?: Uri.EMPTY,
                    albumArtUri = Uri.EMPTY
                )
            }

            val rawDuration = player.duration
            val safeDuration = when {
                rawDuration != C.TIME_UNSET && rawDuration > 0L -> rawDuration
                currentSong != null && currentSong.durationMs > 0L -> currentSong.durationMs
                else -> 0L
            }
            val safePosition = player.currentPosition.coerceIn(0L, safeDuration.coerceAtLeast(0L))
            val playing = player.isPlaying
            isPlayingNow = playing

            _playbackState.update {
                it.copy(
                    currentSong = currentSong,
                    queue = fullQueue,
                    currentIndex = globalIndex,
                    isPlaying = playing,
                    positionMs = safePosition,
                    durationMs = safeDuration,
                    isConnected = true
                )
            }
        }.onFailure { err ->
            Log.e(TAG, "Error syncing player state", err)
        }
    }

    private fun startProgressTicker() {
        scope.launch {
            while (isActive) {
                val player = activePlayer
                if (player != null && runCatching { player.isPlaying }.getOrDefault(false)) {
                    runCatching {
                        val rawDur = player.duration
                        val dur = if (rawDur != C.TIME_UNSET && rawDur > 0L) rawDur else _playbackState.value.durationMs
                        val pos = player.currentPosition.coerceIn(0L, dur.coerceAtLeast(0L))
                        _playbackState.update {
                            it.copy(positionMs = pos, durationMs = dur)
                        }
                    }
                }
                delay(750L) // Low-overhead 750ms ticker friendly to low-end phones
            }
        }
    }

    private fun applyCurrentVolume(player: Player) {
        runCatching {
            player.volume = if (isDuckedForCapture) VOICE_CAPTURE_DUCK_VOLUME else 1.0f
        }
    }

    /**
     * Smoothly ducks music playback volume to ~30% while Thia listens for a voice command,
     * and restores 100% afterwards — NEVER pausing or stopping the user's music.
     */
    fun setVoiceCaptureDucked(ducked: Boolean) {
        if (isDuckedForCapture == ducked) return
        isDuckedForCapture = ducked
        scope.launch {
            runCatching {
                activePlayer?.let { player ->
                    player.volume = if (ducked) VOICE_CAPTURE_DUCK_VOLUME else 1.0f
                }
            }
        }
    }

    /**
     * Ensures music is NOT left paused after Thia speaks a confirmation (e.g. "Playing <song>"),
     * protecting against OEM/custom ROM audio focus quirks when TTS overlaps [playQueue].
     */
    fun ensurePlayingAfterAssistantSpeech() {
        if (!expectedPlaying) return
        scope.launch {
            runCatching {
                val player = activePlayer ?: return@launch
                applyCurrentVolume(player)
                if (!player.isPlaying && player.mediaItemCount > 0 && player.playbackState != Player.STATE_ENDED) {
                    if (player.playbackState == Player.STATE_IDLE) {
                        player.prepare()
                    }
                    player.play()
                    syncStateFromPlayer(player)
                    CrashLogger.logMusicStep("Restored active playback after Thia TTS reply")
                }
            }
        }
    }

    /**
     * Loads a RAM-bounded window around [startIndex] into ExoPlayer and starts playing immediately.
     */
    suspend fun playQueue(songs: List<Song>, startIndex: Int = 0): Boolean {
        if (songs.isEmpty()) {
            CrashLogger.logMusicStep("playQueue aborted: songs list is empty")
            return false
        }
        val limits = computeDeviceMemoryLimits()
        val window = MusicQueueWindowHelper.computeWindowSlice(
            totalSongs = songs.size,
            startIndex = startIndex,
            windowSize = limits.queueWindowSize
        )
        CrashLogger.logMusicStep(
            "playQueue called: total=${songs.size}, startIndex=$startIndex, window=[${window.startInclusive}..${window.endExclusive}), safeMode=$safeMusicMode"
        )

        val player = awaitPlayer()
        if (player == null) {
            CrashLogger.logMusicStep("playQueue FAILED: no Player instance available")
            return false
        }

        return withContext(Dispatchers.Main.immediate) {
            runCatching {
                errorGuard.recordSuccess()
                fullQueue = songs
                windowStartGlobalIndex = window.startInclusive
                windowEndGlobalExclusive = window.endExclusive

                val mediaItems = ArrayList<MediaItem>(window.endExclusive - window.startInclusive)
                for (i in window.startInclusive until window.endExclusive) {
                    mediaItems.add(buildMediaItem(songs[i]))
                }
                if (mediaItems.isEmpty()) return@runCatching false

                val safeLocalIndex = window.localStartIndex.coerceIn(0, mediaItems.lastIndex)
                expectedPlaying = true
                applyCurrentVolume(player)
                player.setMediaItems(mediaItems, safeLocalIndex, 0L)
                player.prepare()
                player.play()
                isPlayingNow = true
                syncStateFromPlayer(player)
                CrashLogger.logMusicStep(
                    "playQueue started (${if (activePlayerIsLocal) "in-process ExoPlayer" else "JarvisMusicService"}): \"${songs[startIndex.coerceIn(0, songs.lastIndex)].title}\""
                )
                true
            }.onFailure { err ->
                expectedPlaying = false
                isPlayingNow = false
                Log.e(TAG, "Failed to play queue", err)
                CrashLogger.logMusicStep("playQueue ERROR: ${err.javaClass.simpleName}: ${err.message}")
            }.getOrDefault(false)
        }
    }

    suspend fun pause(): Boolean {
        expectedPlaying = false
        val player = activePlayer ?: return false
        return withContext(Dispatchers.Main.immediate) {
            runCatching {
                player.pause()
                isPlayingNow = false
                syncStateFromPlayer(player)
                true
            }.getOrDefault(false)
        }
    }

    suspend fun resume(): Boolean {
        val player = awaitPlayer() ?: return false
        return withContext(Dispatchers.Main.immediate) {
            runCatching {
                if (player.mediaItemCount == 0) return@runCatching false
                expectedPlaying = true
                applyCurrentVolume(player)
                if (player.playbackState == Player.STATE_IDLE) {
                    player.prepare()
                }
                player.play()
                isPlayingNow = true
                syncStateFromPlayer(player)
                true
            }.onFailure { err ->
                CrashLogger.logMusicStep("resume ERROR: ${err.javaClass.simpleName}: ${err.message}")
            }.getOrDefault(false)
        }
    }

    suspend fun togglePlayPause() {
        val player = awaitPlayer() ?: return
        withContext(Dispatchers.Main.immediate) {
            runCatching {
                if (player.isPlaying) {
                    expectedPlaying = false
                    player.pause()
                    isPlayingNow = false
                } else if (player.mediaItemCount > 0) {
                    expectedPlaying = true
                    applyCurrentVolume(player)
                    if (player.playbackState == Player.STATE_IDLE) {
                        player.prepare()
                    }
                    player.play()
                    isPlayingNow = true
                }
                syncStateFromPlayer(player)
            }
        }
    }

    suspend fun next(): Boolean {
        val player = activePlayer ?: return false
        return withContext(Dispatchers.Main.immediate) {
            runCatching {
                maybeAppendNextWindowChunk(player)
                if (player.hasNextMediaItem()) {
                    expectedPlaying = true
                    applyCurrentVolume(player)
                    player.seekToNextMediaItem()
                    player.play()
                    syncStateFromPlayer(player)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
        }
    }

    suspend fun previous(): Boolean {
        val player = activePlayer ?: return false
        return withContext(Dispatchers.Main.immediate) {
            runCatching {
                expectedPlaying = true
                applyCurrentVolume(player)
                if (player.hasPreviousMediaItem()) {
                    player.seekToPreviousMediaItem()
                    player.play()
                } else {
                    player.seekTo(0L)
                }
                syncStateFromPlayer(player)
                true
            }.getOrDefault(false)
        }
    }

    fun seekTo(positionMs: Long) {
        scope.launch {
            runCatching {
                activePlayer?.let { player ->
                    val maxDur = _playbackState.value.durationMs.coerceAtLeast(0L)
                    player.seekTo(positionMs.coerceIn(0L, maxDur.coerceAtLeast(positionMs)))
                    syncStateFromPlayer(player)
                }
            }
        }
    }

    /**
     * Releases idle queue metadata on low-memory callbacks without interrupting active playback.
     */
    fun trimMemory() {
        scope.launch {
            runCatching {
                if (!isPlayingNow && !expectedPlaying) {
                    fullQueue = emptyList()
                    windowStartGlobalIndex = 0
                    windowEndGlobalExclusive = 0
                    _playbackState.update { it.copy(queue = emptyList()) }
                }
            }
        }
    }

    fun release() {
        expectedPlaying = false
        isPlayingNow = false
        scope.launch {
            releaseLocalPlayerOnly()
            releaseServiceControllerOnly()
            activePlayer = null
            attachedListenerPlayer = null
        }
    }

    private fun releaseLocalPlayerOnly() {
        runCatching { safeInProcessSession?.release() }
        safeInProcessSession = null
        runCatching { localExoPlayer?.release() }
        localExoPlayer = null
    }

    private fun releaseServiceControllerOnly() {
        runCatching {
            controllerFuture?.let { MediaController.releaseFuture(it) }
        }
        controllerFuture = null
        serviceMediaController = null
    }

    // ==================== SYSTEM MEDIA VOLUME ====================

    fun volumeUp(): Int {
        runCatching {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_RAISE,
                AudioManager.FLAG_SHOW_UI
            )
        }
        return getVolumePercent()
    }

    fun volumeDown(): Int {
        runCatching {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_LOWER,
                AudioManager.FLAG_SHOW_UI
            )
        }
        return getVolumePercent()
    }

    fun muteVolume() {
        runCatching {
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_MUTE,
                AudioManager.FLAG_SHOW_UI
            )
        }
    }

    fun setVolumePercent(percent: Float) {
        runCatching {
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val target = (percent.coerceIn(0f, 1f) * maxVol).toInt()
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }
    }

    fun getVolumePercent(): Int {
        return runCatching {
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            ((curVol.toFloat() / maxVol) * 100f).toInt()
        }.getOrDefault(50)
    }

    companion object {
        private const val TAG = "MusicController"
        private const val VOICE_CAPTURE_DUCK_VOLUME = 0.30f
    }
}
