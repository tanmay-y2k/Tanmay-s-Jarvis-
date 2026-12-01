package com.example.music

import com.example.data.db.CommandLogEntity
import com.example.data.db.LikedSongEntity
import com.example.data.db.MusicDao
import com.example.data.db.PlaylistEntity
import com.example.data.db.PlaylistSongCrossRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine

/**
 * Single source of truth for local device audio, Room-persisted liked songs, playlists,
 * and offline voice command logs.
 */
class MusicRepository(
    private val scanner: MediaStoreAudioScanner,
    private val dao: MusicDao
) {
    private val _allSongs = MutableStateFlow<List<Song>>(emptyList())
    val allSongs: StateFlow<List<Song>> = _allSongs.asStateFlow()

    val likedSongIds: Flow<Set<Long>> = dao.observeLikedSongIds().combine(MutableStateFlow(Unit)) { ids, _ ->
        ids.toSet()
    }

    val likedSongs: Flow<List<Song>> = combine(_allSongs, dao.observeLikedSongIds()) { songs, likedIds ->
        val byId = songs.associateBy { it.id }
        likedIds.mapNotNull { byId[it] }
    }

    val playlists: Flow<List<PlaylistModel>> = combine(_allSongs, dao.observePlaylistsWithSongs()) { songs, rawLists ->
        val byId = songs.associateBy { it.id }
        rawLists.map { item ->
            PlaylistModel(
                id = item.playlist.id,
                name = item.playlist.name,
                songs = item.songIds.mapNotNull { byId[it] }
            )
        }
    }

    val recentCommandLogs: Flow<List<CommandLogEntity>> = dao.observeRecentCommandLogs()

    /**
     * Rescans device MediaStore and updates the in-memory song catalog.
     */
    suspend fun refreshSongs(): List<Song> {
        val scanned = scanner.scanSongs()
        _allSongs.value = scanned
        return scanned
    }

    suspend fun getAllSongsOrScan(): List<Song> {
        val current = _allSongs.value
        return if (current.isNotEmpty()) current else refreshSongs()
    }

    suspend fun getLikedSongsOnce(): List<Song> {
        val songsById = getAllSongsOrScan().associateBy { it.id }
        return dao.getLikedSongIdsOnce().mapNotNull { songsById[it] }
    }

    suspend fun getPlaylistsOnce(): List<PlaylistModel> {
        val songsById = getAllSongsOrScan().associateBy { it.id }
        return dao.getPlaylistsWithSongsOnce().map { item ->
            PlaylistModel(
                id = item.playlist.id,
                name = item.playlist.name,
                songs = item.songIds.mapNotNull { songsById[it] }
            )
        }
    }

    suspend fun toggleLike(songId: Long): Boolean {
        val currentlyLiked = dao.isSongLiked(songId)
        return if (currentlyLiked) {
            dao.removeLikedSong(songId)
            false
        } else {
            dao.insertLikedSong(LikedSongEntity(songId = songId))
            true
        }
    }

    suspend fun setLiked(songId: Long, liked: Boolean) {
        if (liked) {
            dao.insertLikedSong(LikedSongEntity(songId = songId))
        } else {
            dao.removeLikedSong(songId)
        }
    }

    suspend fun createPlaylist(name: String): Long {
        return dao.insertPlaylist(PlaylistEntity(name = name.trim()))
    }

    suspend fun deletePlaylist(playlistId: Long) {
        dao.deletePlaylist(playlistId)
    }

    suspend fun addSongToPlaylist(playlistId: Long, songId: Long) {
        dao.addSongToPlaylist(PlaylistSongCrossRef(playlistId = playlistId, songId = songId))
    }

    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        dao.removeSongFromPlaylist(playlistId = playlistId, songId = songId)
    }

    suspend fun logCommand(spoken: String, response: String) {
        dao.insertCommandLog(CommandLogEntity(spokenText = spoken, responseText = response))
    }

    suspend fun clearLogs() {
        dao.clearCommandLogs()
    }
}
