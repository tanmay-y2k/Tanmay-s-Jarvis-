package com.example.music

import android.Manifest
import android.app.ActivityManager
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.diagnostics.CrashLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Scans local on-device MP3 and audio files via Android MediaStore completely offline.
 * Uses RAM-adaptive scan limits and per-row error guards so huge libraries or corrupted MediaStore
 * entries never cause OOMs or crashes on low-end devices.
 */
class MediaStoreAudioScanner(private val context: Context) {

    fun hasAudioPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun getMemoryLimits(): MusicMemoryLimits {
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
     * Queries MediaStore for music files longer than 5 seconds and returns them sorted by title,
     * bounded by device RAM class.
     */
    suspend fun scanSongs(): List<Song> = withContext(Dispatchers.IO) {
        if (!hasAudioPermission()) {
            CrashLogger.logMusicStep("scanSongs: skipped (audio permission not granted)")
            return@withContext emptyList()
        }

        val maxSongs = getMemoryLimits().maxScanSongs
        val songs = ArrayList<Song>(minOf(maxSongs, 256))
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION
        )

        // Filter out short system notifications/ringtones (< 5 seconds)
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 5000"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} ASC"
        val albumArtBaseUri = Uri.parse("content://media/external/audio/albumart")

        runCatching {
            context.contentResolver.query(
                collection,
                projection,
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                val durationCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                if (idCol < 0) return@use

                while (cursor.moveToNext() && songs.size < maxSongs) {
                    runCatching {
                        val id = cursor.getLong(idCol)
                        val title = (if (titleCol >= 0) cursor.getString(titleCol) else null)
                            ?.takeIf { it.isNotBlank() } ?: "Unknown Track"
                        val artist = (if (artistCol >= 0) cursor.getString(artistCol) else null)
                            ?.takeIf { it.isNotBlank() && it != "<unknown>" }
                            ?: "Unknown Artist"
                        val album = (if (albumCol >= 0) cursor.getString(albumCol) else null)
                            ?.takeIf { it.isNotBlank() } ?: "Unknown Album"
                        val albumId = if (albumIdCol >= 0) cursor.getLong(albumIdCol) else 0L
                        val duration = if (durationCol >= 0) cursor.getLong(durationCol).coerceAtLeast(0L) else 0L

                        val contentUri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                            id
                        )
                        val albumArtUri = ContentUris.withAppendedId(albumArtBaseUri, albumId)

                        songs.add(
                            Song(
                                id = id,
                                title = title,
                                artist = artist,
                                album = album,
                                durationMs = duration,
                                contentUri = contentUri,
                                albumArtUri = albumArtUri
                            )
                        )
                    }
                }
            }
        }.onFailure { err ->
            Log.e(TAG, "MediaStore scan failed safely", err)
            CrashLogger.logMusicStep("scanSongs ERROR: ${err.javaClass.simpleName}: ${err.message}")
        }

        songs
    }

    companion object {
        private const val TAG = "MediaStoreAudioScanner"
    }
}
