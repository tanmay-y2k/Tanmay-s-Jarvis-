package com.example.music

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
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
import kotlin.coroutines.resume

/**
 * Shared Media3 MediaController wrapper used by both the Compose UI and JarvisForegroundService.
 * Keeps playback queue, current track metadata, and seek progress synchronized in real time.
 */
class MusicController(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    private var activeQueue: List<Song> = emptyList()

    private val _playbackState = MutableStateFlow(PlaybackUiState())
    val playbackState: StateFlow<PlaybackUiState> = _playbackState.asStateFlow()

    private val audioManager: AudioManager by lazy {
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    init {
        connectIfNeeded()
        startProgressTicker()
    }

    /**
     * Connects asynchronously to [JarvisMusicService]. Safe to call repeatedly.
     */
    fun connectIfNeeded() {
        if (mediaController != null || controllerFuture != null) return
        val sessionToken = SessionToken(context, ComponentName(context, JarvisMusicService::class.java))
        val future = MediaController.Builder(context, sessionToken).buildAsync()
        controllerFuture = future

        future.addListener({
            runCatching {
                val controller = future.get()
                mediaController = controller
                attachPlayerListener(controller)
                syncStateFromPlayer(controller)
            }.onFailure { err ->
                Log.e(TAG, "Failed to connect MediaController", err)
                controllerFuture = null
            }
        }, ContextCompat.getMainExecutor(context))
    }

    /**
     * Suspends until [MediaController] is connected, so voice commands work even from cold start.
     */
    private suspend fun awaitController(): MediaController? = withContext(Dispatchers.Main.immediate) {
        mediaController?.let { return@withContext it }
        connectIfNeeded()
        val future = controllerFuture ?: return@withContext null
        suspendCancellableCoroutine { cont ->
            future.addListener({
                val ctrl = runCatching { future.get() }.getOrNull()
                if (ctrl != null) {
                    mediaController = ctrl
                    attachPlayerListener(ctrl)
                    syncStateFromPlayer(ctrl)
                }
                if (cont.isActive) cont.resume(ctrl)
            }, ContextCompat.getMainExecutor(context))
        }
    }

    private fun attachPlayerListener(player: Player) {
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
        })
    }

    private fun syncStateFromPlayer(player: Player) {
        val index = player.currentMediaItemIndex
        val currentSong = activeQueue.getOrNull(index) ?: player.currentMediaItem?.let { item ->
            val id = item.mediaId.toLongOrNull() ?: -1L
            Song(
                id = id,
                title = item.mediaMetadata.title?.toString() ?: "Unknown Track",
                artist = item.mediaMetadata.artist?.toString() ?: "Unknown Artist",
                album = item.mediaMetadata.albumTitle?.toString() ?: "",
                durationMs = player.duration.coerceAtLeast(0L),
                contentUri = item.localConfiguration?.uri ?: Uri.EMPTY,
                albumArtUri = item.mediaMetadata.artworkUri ?: Uri.EMPTY
            )
        }

        _playbackState.update {
            it.copy(
                currentSong = currentSong,
                queue = activeQueue,
                currentIndex = index,
                isPlaying = player.isPlaying,
                positionMs = player.currentPosition.coerceAtLeast(0L),
                durationMs = player.duration.coerceAtLeast(currentSong?.durationMs ?: 0L),
                isConnected = true
            )
        }
    }

    private fun startProgressTicker() {
        scope.launch {
            while (isActive) {
                mediaController?.let { player ->
                    if (player.isPlaying) {
                        _playbackState.update {
                            it.copy(
                                positionMs = player.currentPosition.coerceAtLeast(0L),
                                durationMs = player.duration.coerceAtLeast(it.durationMs)
                            )
                        }
                    }
                }
                delay(500L)
            }
        }
    }

    /**
     * Loads [songs] into ExoPlayer and starts playing at [startIndex].
     */
    suspend fun playQueue(songs: List<Song>, startIndex: Int = 0): Boolean {
        if (songs.isEmpty()) return false
        val player = awaitController() ?: return false
        withContext(Dispatchers.Main.immediate) {
            activeQueue = songs
            val mediaItems = songs.map { song ->
                MediaItem.Builder()
                    .setMediaId(song.id.toString())
                    .setUri(song.contentUri)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(song.title)
                            .setArtist(song.artist)
                            .setAlbumTitle(song.album)
                            .setArtworkUri(song.albumArtUri)
                            .build()
                    )
                    .build()
            }
            val safeIndex = startIndex.coerceIn(0, mediaItems.lastIndex)
            player.setMediaItems(mediaItems, safeIndex, 0L)
            player.prepare()
            player.play()
            syncStateFromPlayer(player)
        }
        return true
    }

    suspend fun pause(): Boolean {
        val player = awaitController() ?: return false
        withContext(Dispatchers.Main.immediate) {
            player.pause()
            syncStateFromPlayer(player)
        }
        return true
    }

    suspend fun resume(): Boolean {
        val player = awaitController() ?: return false
        return withContext(Dispatchers.Main.immediate) {
            if (player.mediaItemCount == 0) return@withContext false
            player.play()
            syncStateFromPlayer(player)
            true
        }
    }

    suspend fun togglePlayPause() {
        val player = awaitController() ?: return
        withContext(Dispatchers.Main.immediate) {
            if (player.isPlaying) player.pause() else if (player.mediaItemCount > 0) player.play()
            syncStateFromPlayer(player)
        }
    }

    suspend fun next(): Boolean {
        val player = awaitController() ?: return false
        return withContext(Dispatchers.Main.immediate) {
            if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                player.play()
                syncStateFromPlayer(player)
                true
            } else {
                false
            }
        }
    }

    suspend fun previous(): Boolean {
        val player = awaitController() ?: return false
        return withContext(Dispatchers.Main.immediate) {
            if (player.hasPreviousMediaItem()) {
                player.seekToPreviousMediaItem()
                player.play()
                syncStateFromPlayer(player)
                true
            } else {
                player.seekTo(0L)
                syncStateFromPlayer(player)
                true
            }
        }
    }

    fun seekTo(positionMs: Long) {
        scope.launch {
            mediaController?.seekTo(positionMs.coerceAtLeast(0L))
            mediaController?.let { syncStateFromPlayer(it) }
        }
    }

    // ==================== SYSTEM MEDIA VOLUME ====================

    fun volumeUp(): Int {
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            AudioManager.ADJUST_RAISE,
            AudioManager.FLAG_SHOW_UI
        )
        return getVolumePercent()
    }

    fun volumeDown(): Int {
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI
        )
        return getVolumePercent()
    }

    fun muteVolume() {
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            AudioManager.ADJUST_MUTE,
            AudioManager.FLAG_SHOW_UI
        )
    }

    fun setVolumePercent(percent: Float) {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val target = (percent.coerceIn(0f, 1f) * maxVol).toInt()
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
    }

    fun getVolumePercent(): Int {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((curVol.toFloat() / maxVol) * 100f).toInt()
    }

    companion object {
        private const val TAG = "MusicController"
    }
}
