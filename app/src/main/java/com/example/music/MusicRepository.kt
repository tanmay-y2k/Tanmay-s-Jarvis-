package com.example.music

import com.example.data.db.CommandLogEntity
import com.example.data.db.LikedSongEntity
import com.example.data.db.MusicDao
import com.example.data.db.PlaylistEntity
import com.example.data.db.PlaylistSongCrossRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Single source of truth for local device audio, Room-persisted liked songs, playlists,
 * and offline voice command logs. All scanning, flow mapping, and DB writes run on [Dispatchers.IO].
 */
class MusicRepository(
    private val scanner: MediaStoreAudioScanner,
    private val dao: MusicDao
) {
    private val _allSongs = MutableStateFlow<List<Song>>(emptyList())
    val allSongs: StateFlow<List<Song>> = _allSongs.asStateFlow()

    val likedSongIds: Flow<Set<Long>> = dao.observeLikedSongIds()
        .map { it.toSet() }
        .flowOn(Dispatchers.IO)

    val likedSongs: Flow<List<Song>> = combine(_allSongs, dao.observeLikedSongIds()) { songs, likedIds ->
        val byId = songs.associateBy { it.id }
        likedIds.mapNotNull { byId[it] }
    }.flowOn(Dispatchers.IO)

    val playlists: Flow<List<PlaylistModel>> = combine(_allSongs, dao.observePlaylistsWithSongs()) { songs, rawLists ->
        val byId = songs.associateBy { it.id }
        rawLists.map { item ->
            PlaylistModel(
                id = item.playlist.id,
                name = item.playlist.name,
                songs = item.songIds.mapNotNull { byId[it] }
            )
        }
    }.flowOn(Dispatchers.IO)

    val recentCommandLogs: Flow<List<CommandLogEntity>> = dao.observeRecentCommandLogs()
        .flowOn(Dispatchers.IO)

    /**
     * Rescans device MediaStore on Dispatchers.IO and updates the in-memory song catalog.
     */
    suspend fun refreshSongs(): List<Song> = withContext(Dispatchers.IO) {
        val scanned = runCatching { scanner.scanSongs() }.getOrDefault(emptyList())
        _allSongs.value = scanned
        scanned
    }

    suspend fun getAllSongsOrScan(): List<Song> = withContext(Dispatchers.IO) {
        val current = _allSongs.value
        if (current.isNotEmpty()) current else refreshSongs()
    }

    /**
     * Releases the in-memory song catalog under severe RAM pressure; the next music command or UI
     * visit rescans lazily via [getAllSongsOrScan].
     */
    fun trimCache() {
        runCatching {
            if (_allSongs.value.size > 500) {
                _allSongs.value = emptyList()
            }
        }
    }

    suspend fun getLikedSongsOnce(): List<Song> = withContext(Dispatchers.IO) {
        val songsById = getAllSongsOrScan().associateBy { it.id }
        dao.getLikedSongIdsOnce().mapNotNull { songsById[it] }
    }

    suspend fun getPlaylistsOnce(): List<PlaylistModel> = withContext(Dispatchers.IO) {
        val songsById = getAllSongsOrScan().associateBy { it.id }
        dao.getPlaylistsWithSongsOnce().map { item ->
            PlaylistModel(
                id = item.playlist.id,
                name = item.playlist.name,
                songs = item.songIds.mapNotNull { songsById[it] }
            )
        }
    }

    suspend fun toggleLike(songId: Long): Boolean = withContext(Dispatchers.IO) {
        val currentlyLiked = dao.isSongLiked(songId)
        if (currentlyLiked) {
            dao.removeLikedSong(songId)
            false
        } else {
            dao.insertLikedSong(LikedSongEntity(songId = songId))
            true
        }
    }

    suspend fun setLiked(songId: Long, liked: Boolean) = withContext(Dispatchers.IO) {
        if (liked) {
            dao.insertLikedSong(LikedSongEntity(songId = songId))
        } else {
            dao.removeLikedSong(songId)
        }
    }

    suspend fun createPlaylist(name: String): Long = withContext(Dispatchers.IO) {
        dao.insertPlaylist(PlaylistEntity(name = name.trim()))
    }

    suspend fun deletePlaylist(playlistId: Long) = withContext(Dispatchers.IO) {
        dao.deletePlaylist(playlistId)
    }

    suspend fun addSongToPlaylist(playlistId: Long, songId: Long) = withContext(Dispatchers.IO) {
        dao.addSongToPlaylist(PlaylistSongCrossRef(playlistId = playlistId, songId = songId))
    }

    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long) = withContext(Dispatchers.IO) {
        dao.removeSongFromPlaylist(playlistId = playlistId, songId = songId)
    }

    suspend fun logCommand(spoken: String, response: String) = withContext(Dispatchers.IO) {
        dao.insertCommandLog(CommandLogEntity(spokenText = spoken, responseText = response))
    }

    suspend fun clearLogs() = withContext(Dispatchers.IO) {
        dao.clearCommandLogs()
    }
}
