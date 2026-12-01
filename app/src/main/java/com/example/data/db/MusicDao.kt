package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for offline music favorites, playlists, and voice command history.
 */
@Dao
interface MusicDao {

    // ==================== LIKED SONGS ====================

    @Query("SELECT songId FROM liked_songs ORDER BY likedAt DESC")
    fun observeLikedSongIds(): Flow<List<Long>>

    @Query("SELECT songId FROM liked_songs ORDER BY likedAt DESC")
    suspend fun getLikedSongIdsOnce(): List<Long>

    @Query("SELECT EXISTS(SELECT 1 FROM liked_songs WHERE songId = :songId)")
    suspend fun isSongLiked(songId: Long): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLikedSong(entity: LikedSongEntity)

    @Query("DELETE FROM liked_songs WHERE songId = :songId")
    suspend fun removeLikedSong(songId: Long)

    // ==================== PLAYLISTS ====================

    @Transaction
    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    fun observePlaylistsWithSongs(): Flow<List<PlaylistWithSongs>>

    @Transaction
    @Query("SELECT * FROM playlists ORDER BY createdAt DESC")
    suspend fun getPlaylistsWithSongsOnce(): List<PlaylistWithSongs>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("DELETE FROM playlists WHERE id = :playlistId")
    suspend fun deletePlaylist(playlistId: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addSongToPlaylist(crossRef: PlaylistSongCrossRef)

    @Query("DELETE FROM playlist_songs WHERE playlistId = :playlistId AND songId = :songId")
    suspend fun removeSongFromPlaylist(playlistId: Long, songId: Long)

    // ==================== VOICE COMMAND HISTORY ====================

    @Query("SELECT * FROM command_logs ORDER BY timestamp DESC LIMIT 40")
    fun observeRecentCommandLogs(): Flow<List<CommandLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCommandLog(log: CommandLogEntity)

    @Query("DELETE FROM command_logs")
    suspend fun clearCommandLogs()
}
