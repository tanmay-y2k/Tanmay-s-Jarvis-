package com.example.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.JarvisApplication
import com.example.data.db.CommandLogEntity
import com.example.data.prefs.JarvisSettings
import com.example.data.prefs.WakeWordEngineType
import com.example.music.PlaybackUiState
import com.example.music.PlaylistModel
import com.example.music.Song
import com.example.service.JarvisForegroundService
import com.example.voice.AssistantMode
import com.example.voice.AssistantRuntimeState
import com.example.voice.JarvisStateHolder
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Shared ViewModel bridging Compose UI screens with:
 * - [JarvisStateHolder] / [JarvisForegroundService] (offline voice assistant state)
 * - [com.example.music.MusicRepository] & [com.example.music.MusicController] (MP3 player & Room DB)
 * - [com.example.data.prefs.JarvisPreferences] & [com.example.voice.VoskModelManager]
 */
class JarvisViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as JarvisApplication

    val assistantState: StateFlow<AssistantRuntimeState> = JarvisStateHolder.state

    val settings: StateFlow<JarvisSettings> = app.preferences.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = JarvisSettings()
    )

    val allSongs: StateFlow<List<Song>> = app.musicRepository.allSongs

    val likedSongIds: StateFlow<Set<Long>> = app.musicRepository.likedSongIds.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptySet()
    )

    val likedSongs: StateFlow<List<Song>> = app.musicRepository.likedSongs.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val playlists: StateFlow<List<PlaylistModel>> = app.musicRepository.playlists.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val playbackState: StateFlow<PlaybackUiState> = app.musicController.playbackState

    val commandLogs: StateFlow<List<CommandLogEntity>> = app.musicRepository.recentCommandLogs.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    init {
        checkVoskModelStatus()
        refreshMusicLibrary()
    }

    // ==================== ASSISTANT CONTROLS ====================

    fun checkVoskModelStatus() {
        viewModelScope.launch {
            val dir = app.voskModelManager.ensureModelReady()
            val installed = dir != null
            JarvisStateHolder.update {
                it.copy(
                    isModelInstalled = installed,
                    modelInfoLabel = if (dir != null) {
                        "Ready (${dir.name})"
                    } else {
                        "Not installed — place in assets/model-en-us or import ZIP"
                    }
                )
            }
        }
    }

    fun startAssistant() {
        JarvisForegroundService.startService(app)
    }

    fun stopAssistant() {
        JarvisForegroundService.stopService(app)
    }

    fun toggleAssistant() {
        if (assistantState.value.isServiceRunning) {
            stopAssistant()
        } else {
            startAssistant()
        }
    }

    fun triggerManualListen() {
        JarvisForegroundService.triggerManualListen(app)
    }

    /**
     * Executes a text command directly through the same offline rule-based IntentParser,
     * DeviceCommandExecutor, and offline TextToSpeech engine — ideal for testing commands
     * immediately even before placing the Vosk model.
     */
    fun executeManualCommand(commandText: String) {
        val trimmed = commandText.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            JarvisStateHolder.update {
                it.copy(
                    lastFinalTranscript = trimmed,
                    partialTranscript = "",
                    mode = if (it.isServiceRunning) AssistantMode.PROCESSING else it.mode,
                    statusDetail = "Executing: \"$trimmed\""
                )
            }
            val result = app.commandExecutor.handleSpokenText(trimmed)
            JarvisStateHolder.update {
                it.copy(
                    lastAssistantReply = result.spokenResponse,
                    statusDetail = result.spokenResponse
                )
            }
            app.ttsEngine.speakAndAwait(result.spokenResponse)
            if (assistantState.value.isServiceRunning) {
                JarvisStateHolder.update {
                    it.copy(mode = AssistantMode.STANDBY_WAKE_WORD)
                }
            }
        }
    }

    fun importVoskModelZip(uri: Uri) {
        viewModelScope.launch {
            JarvisStateHolder.update {
                it.copy(
                    isImportingModel = true,
                    modelInfoLabel = "Extracting offline Vosk model..."
                )
            }
            val result = app.voskModelManager.importModelFromZip(uri)
            result.onSuccess { dir ->
                JarvisStateHolder.update {
                    it.copy(
                        isImportingModel = false,
                        isModelInstalled = true,
                        modelInfoLabel = "Imported (${dir.name})",
                        statusDetail = "Offline Vosk model installed! Ready to listen."
                    )
                }
                if (assistantState.value.isServiceRunning) {
                    JarvisForegroundService.startService(app)
                }
            }.onFailure { err ->
                JarvisStateHolder.update {
                    it.copy(
                        isImportingModel = false,
                        isModelInstalled = false,
                        modelInfoLabel = "Import failed: ${err.message ?: "Invalid ZIP"}"
                    )
                }
            }
        }
    }

    // ==================== MP3 PLAYER & ROOM ACTIONS ====================

    fun refreshMusicLibrary() {
        viewModelScope.launch {
            app.musicRepository.refreshSongs()
        }
    }

    fun playSongFromList(songs: List<Song>, index: Int) {
        viewModelScope.launch {
            app.musicController.playQueue(songs, index)
        }
    }

    fun playLikedSongs() {
        viewModelScope.launch {
            val liked = likedSongs.value.ifEmpty { app.musicRepository.getLikedSongsOnce() }
            if (liked.isNotEmpty()) {
                app.musicController.playQueue(liked, 0)
            }
        }
    }

    fun playPlaylist(playlist: PlaylistModel) {
        viewModelScope.launch {
            if (playlist.songs.isNotEmpty()) {
                app.musicController.playQueue(playlist.songs, 0)
            }
        }
    }

    fun togglePlayPause() {
        viewModelScope.launch { app.musicController.togglePlayPause() }
    }

    fun skipNext() {
        viewModelScope.launch { app.musicController.next() }
    }

    fun skipPrevious() {
        viewModelScope.launch { app.musicController.previous() }
    }

    fun seekTo(positionMs: Long) {
        app.musicController.seekTo(positionMs)
    }

    fun setMediaVolumePercent(fraction: Float) {
        app.musicController.setVolumePercent(fraction)
    }

    fun getMediaVolumePercent(): Float {
        return app.musicController.getVolumePercent() / 100f
    }

    fun toggleLikeSong(songId: Long) {
        viewModelScope.launch { app.musicRepository.toggleLike(songId) }
    }

    fun createPlaylist(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { app.musicRepository.createPlaylist(name) }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch { app.musicRepository.deletePlaylist(playlistId) }
    }

    fun addSongToPlaylist(playlistId: Long, songId: Long) {
        viewModelScope.launch { app.musicRepository.addSongToPlaylist(playlistId, songId) }
    }

    fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        viewModelScope.launch { app.musicRepository.removeSongFromPlaylist(playlistId, songId) }
    }

    fun clearCommandLogs() {
        viewModelScope.launch { app.musicRepository.clearLogs() }
    }

    // ==================== SETTINGS ====================

    fun completeOnboarding() {
        viewModelScope.launch { app.preferences.setOnboardingCompleted(true) }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        viewModelScope.launch { app.preferences.setAutoStartOnBoot(enabled) }
    }

    fun setWakeWordEngine(engine: WakeWordEngineType) {
        viewModelScope.launch { app.preferences.setWakeWordEngine(engine) }
    }

    fun setPorcupineAccessKey(key: String) {
        viewModelScope.launch { app.preferences.setPorcupineAccessKey(key) }
    }

    fun setWakeSensitivity(value: Float) {
        viewModelScope.launch { app.preferences.setWakeSensitivity(value) }
    }
}
