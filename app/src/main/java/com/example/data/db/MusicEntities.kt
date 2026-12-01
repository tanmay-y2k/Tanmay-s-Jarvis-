package com.example.data.db

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation

/**
 * Tracks songs marked as "Liked" by the user (either via voice "like this song" or UI heart icon).
 * References the MediaStore audio ID so it stays lightweight and synced with local storage.
 */
@Entity(tableName = "liked_songs")
data class LikedSongEntity(
    @PrimaryKey val songId: Long,
    val likedAt: Long = System.currentTimeMillis()
)

/**
 * User-created local music playlist stored offline in Room.
 */
@Entity(tableName = "playlists")
data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * Many-to-many join table linking playlists to MediaStore song IDs.
 */
@Entity(
    tableName = "playlist_songs",
    primaryKeys = ["playlistId", "songId"],
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class,
            parentColumns = ["id"],
            childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["playlistId"]), Index(value = ["songId"])]
)
data class PlaylistSongCrossRef(
    val playlistId: Long,
    val songId: Long,
    val addedAt: Long = System.currentTimeMillis()
)

/**
 * Relation model pairing a Playlist with all of its song IDs.
 */
data class PlaylistWithSongs(
    @Embedded val playlist: PlaylistEntity,
    @Relation(
        parentColumn = "id",
        entityColumn = "playlistId",
        entity = PlaylistSongCrossRef::class
    )
    val songRefs: List<PlaylistSongCrossRef>
) {
    val songIds: List<Long>
        get() = songRefs.sortedBy { it.addedAt }.map { it.songId }
}

/**
 * Offline transcript log of voice commands spoken to Jarvis and its spoken replies.
 */
@Entity(tableName = "command_logs")
data class CommandLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val spokenText: String,
    val responseText: String,
    val timestamp: Long = System.currentTimeMillis()
)
