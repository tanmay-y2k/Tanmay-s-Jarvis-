package com.example.music

import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.example.MainActivity
import com.example.diagnostics.CrashLogger

/**
 * Media3 MediaSessionService hosting ExoPlayer for offline MP3 playback (used when Safe music mode is OFF).
 *
 * Universal Android 8–16 reliability protections:
 * - Registers [MediaSessionService.Listener] overriding [onForegroundServiceStartNotAllowedException]
 *   so Android 12–15+ background foreground-service restrictions NEVER crash the app.
 * - Wraps startup, `onStartCommand`, notification updates (including `POST_NOTIFICATIONS` denied),
 *   and teardown in `try/catch` and logs exceptions to [CrashLogger].
 * - Uses [ConsecutiveErrorGuard] (3-error cap) so corrupt/unsupported audio files never loop forever.
 */
@OptIn(UnstableApi::class)
class JarvisMusicService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private val errorGuard = ConsecutiveErrorGuard(maxConsecutiveErrors = 3)

    override fun onCreate() {
        super.onCreate()

        runCatching {
            setListener(object : Listener {
                override fun onForegroundServiceStartNotAllowedException() {
                    Log.w(TAG, "ForegroundServiceStartNotAllowedException intercepted safely in JarvisMusicService")
                    CrashLogger.logMusicStep(
                        "JarvisMusicService: ForegroundServiceStartNotAllowedException blocked by OS — kept alive safely"
                    )
                }
            })
        }.onFailure { err ->
            Log.w(TAG, "Failed to register MediaSessionService.Listener", err)
            CrashLogger.logMusicStep("JarvisMusicService setListener warning: ${err.message}")
        }

        try {
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build()

            val player = ExoPlayer.Builder(this)
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .build()

            player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        errorGuard.recordSuccess()
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) {
                        errorGuard.recordSuccess()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.e(TAG, "ExoPlayer playback error: ${error.errorCodeName}", error)
                    CrashLogger.logMusicStep(
                        "Service player error (${error.errorCodeName}, count=${errorGuard.currentErrorCount() + 1}): ${error.message}"
                    )
                    runCatching {
                        val action = errorGuard.recordError(hasNextItem = player.hasNextMediaItem())
                        if (action == PlaybackErrorAction.SKIP_TO_NEXT) {
                            player.seekToNextMediaItem()
                            player.prepare()
                            player.play()
                        } else {
                            CrashLogger.logMusicStep("Service player stopped after consecutive corrupt/unsupported tracks")
                            player.stop()
                        }
                    }.onFailure { err ->
                        Log.e(TAG, "Failed recovering from service player error", err)
                        runCatching { player.stop() }
                    }
                }
            })

            val sessionActivityIntent = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            mediaSession = MediaSession.Builder(this, player)
                .setId("thia_service_music")
                .setSessionActivity(sessionActivityIntent)
                .build()
            CrashLogger.logMusicStep("JarvisMusicService created successfully")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to initialize MediaSessionService safely", t)
            CrashLogger.logMusicStep("JarvisMusicService onCreate ERROR: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return try {
            super.onStartCommand(intent, flags, startId)
        } catch (t: Throwable) {
            Log.e(TAG, "JarvisMusicService onStartCommand caught safely", t)
            CrashLogger.logMusicStep("JarvisMusicService onStartCommand ERROR: ${t.javaClass.simpleName}: ${t.message}")
            START_NOT_STICKY
        }
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        try {
            super.onUpdateNotification(session, startInForegroundRequired)
        } catch (t: Throwable) {
            // Protects against Android 12–15 FGS restrictions and POST_NOTIFICATIONS denial on custom ROMs
            Log.w(TAG, "JarvisMusicService notification update suppressed safely", t)
            CrashLogger.logMusicStep("JarvisMusicService notification error (continuing audio): ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        runCatching {
            val player = mediaSession?.player
            if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        runCatching {
            clearListener()
            mediaSession?.run {
                player.release()
                release()
            }
        }.onFailure { err ->
            Log.w(TAG, "Error releasing JarvisMusicService", err)
        }
        mediaSession = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "JarvisMusicService"
    }
}
