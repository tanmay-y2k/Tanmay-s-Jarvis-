package com.example.music

import android.net.Uri

/**
 * Represents a local MP3 / audio file scanned from Android's MediaStore.
 */
data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val contentUri: Uri,
    val albumArtUri: Uri
)

/**
 * UI-friendly playlist combining Room playlist metadata with resolved [Song] items.
 */
data class PlaylistModel(
    val id: Long,
    val name: String,
    val songs: List<Song>
)

/**
 * Live playback snapshot emitted by [MusicController] for both Compose UI and voice responses.
 */
data class PlaybackUiState(
    val currentSong: Song? = null,
    val queue: List<Song> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isConnected: Boolean = false
)
