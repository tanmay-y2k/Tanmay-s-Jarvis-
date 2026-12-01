package com.example.music

import android.content.ComponentName
import android.content.Context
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
import androidx.media3.session.SessionToken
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
 * Crash-resistant Media3 MediaController wrapper used by both Compose UI and voice commands.
 *
 * Reliability fixes:
 * - Connects lazily on first playback or UI interaction (never eagerly inside Application.onCreate()
 *   where background BootCompletedReceiver starts could fail on Android 12+).
 * - Falls back automatically to an in-process ExoPlayer if MediaSessionService binding times out.
 * - Handles C.TIME_UNSET and PlaybackException gracefully so broken local MP3s never crash the app.
 * - Avoids passing deprecated external albumart URIs into MediaMetadata notification BitmapLoader.
 */
class MusicController(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var activePlayer: Player? = null
    private var listenerAttached = false

    private var activeQueue: List<Song> = emptyList()

    private val _playbackState = MutableStateFlow(PlaybackUiState())
    val playbackState: StateFlow<PlaybackUiState> = _playbackState.asStateFlow()

    private val audioManager: AudioManager by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    init {
        startProgressTicker()
    }

    /**
     * Connects lazily to [JarvisMusicService]. Falls back cleanly to a local ExoPlayer if
     * MediaController binding fails or times out on restricted Android OEM builds.
     */
    private suspend fun awaitPlayer(): Player? = withContext(Dispatchers.Main.immediate) {
        activePlayer?.let { return@withContext it }

        val connectedController = withTimeoutOrNull(3_000L) {
            tryConnectMediaController()
        }
        if (connectedController != null) {
            activePlayer = connectedController
            attachPlayerListenerOnce(connectedController)
            syncStateFromPlayer(connectedController)
            return@withContext connectedController
        }

        // Safe fallback: local ExoPlayer so music still plays even if service binding was blocked
        Log.w(TAG, "MediaController connection timed out; using local ExoPlayer fallback")
        return@withContext runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build()
            ExoPlayer.Builder(context.applicationContext)
                .setAudioAttributes(attrs, true)
                .setHandleAudioBecomingNoisy(true)
                .build()
                .also { fallback ->
                    activePlayer = fallback
                    attachPlayerListenerOnce(fallback)
                    syncStateFromPlayer(fallback)
                }
        }.onFailure { err ->
            Log.e(TAG, "Unable to create fallback ExoPlayer", err)
        }.getOrNull()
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
                        controllerFuture = null
                    }.getOrNull()
                    if (cont.isActive) cont.resume(ctrl)
                }, ContextCompat.getMainExecutor(context))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initiate MediaController", e)
            controllerFuture = null
            null
        }
    }

    private fun attachPlayerListenerOnce(player: Player) {
        if (listenerAttached) return
        listenerAttached = true
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                syncStateFromPlayer(player)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                syncStateFromPlayer(player)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                syncStateFromPlayer(player)
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.e(TAG, "Player error caught safely: ${error.errorCodeName}", error)
                syncStateFromPlayer(player)
            }
        })
    }

    private fun syncStateFromPlayer(player: Player) {
        runCatching {
            val index = player.currentMediaItemIndex
            val currentSong = activeQueue.getOrNull(index) ?: player.currentMediaItem?.let { item ->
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

            _playbackState.update {
                it.copy(
                    currentSong = currentSong,
                    queue = activeQueue,
                    currentIndex = index,
                    isPlaying = player.isPlaying,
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

    /**
     * Loads [songs] into ExoPlayer and starts playing at [startIndex].
     */
    suspend fun playQueue(songs: List<Song>, startIndex: Int = 0): Boolean {
        if (songs.isEmpty()) return false
        val player = awaitPlayer() ?: return false
        return withContext(Dispatchers.Main.immediate) {
            runCatching {
                activeQueue = songs
                val mediaItems = songs.map { song ->
                    // Omit deprecated external/audio/albumart URI from MediaMetadata so Media3's
                    // notification BitmapLoader never throws SecurityException/IOException on Android 10–15
                    MediaItem.Builder()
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
                val safeIndex = startIndex.coerceIn(0, mediaItems.lastIndex)
                player.setMediaItems(mediaItems, safeIndex, 0L)
                player.prepare()
                player.play()
                syncStateFromPlayer(player)
                true
            }.onFailure { err ->
                Log.e(TAG, "Failed to play queue", err)
            }.getOrDefault(false)
        }
    }

    suspend fun pause(): Boolean {
        val player = activePlayer ?: return false
        return withContext(Dispatchers.Main.immediate) {
            runCatching {
                player.pause()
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
                player.play()
                syncStateFromPlayer(player)
                true
            }.getOrDefault(false)
        }
    }

    suspend fun togglePlayPause() {
        val player = awaitPlayer() ?: return
        withContext(Dispatchers.Main.immediate) {
            runCatching {
                if (player.isPlaying) player.pause()
                else if (player.mediaItemCount > 0) player.play()
                syncStateFromPlayer(player)
            }
        }
    }

    suspend fun next(): Boolean {
        val player = activePlayer ?: return false
        return withContext(Dispatchers.Main.immediate) {
            runCatching {
                if (player.hasNextMediaItem()) {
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
    }
}
