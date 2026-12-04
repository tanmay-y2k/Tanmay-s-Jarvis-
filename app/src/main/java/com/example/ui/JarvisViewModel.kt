package com.example.ui

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.JarvisApplication
import com.example.data.db.CommandLogEntity
import com.example.data.db.CustomCommandEntity
import com.example.data.db.LearnedPhraseEntity
import com.example.data.prefs.JarvisSettings
import com.example.data.prefs.ResponseLanguage
import com.example.data.prefs.SpeechEngineType
import com.example.data.prefs.SpeechLanguage
import com.example.data.prefs.WakeWordEngineType
import com.example.music.PlaybackUiState
import com.example.music.PlaylistModel
import com.example.music.Song
import com.example.service.JarvisForegroundService
import com.example.system.InstalledApp
import com.example.voice.AssistantMode
import com.example.voice.AssistantRuntimeState
import com.example.voice.JarvisStateHolder
import com.example.voice.LiveAudioTelemetry
import com.example.voice.OfflineVoiceOption
import com.example.voice.OfflineVoicePipeline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Shared ViewModel bridging Compose UI screens with Thia's offline-first voice pipeline,
 * custom routines, learned phrases, hybrid online answers, Room database, Media3 MP3 player,
 * and hardware telemetry.
 */
class JarvisViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as JarvisApplication

    val assistantState: StateFlow<AssistantRuntimeState> = JarvisStateHolder.state

    val liveAudio: StateFlow<LiveAudioTelemetry> = JarvisStateHolder.liveAudio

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

    val customCommands: StateFlow<List<CustomCommandEntity>> = app.customCommandRepository.allCommands.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val learnedPhrases: StateFlow<List<LearnedPhraseEntity>> = app.learnedPhraseRepository.allLearnedPhrases.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = emptyList()
    )

    val installedApps: StateFlow<List<InstalledApp>> = app.appLauncherManager.installedApps

    val availableVoices: StateFlow<List<OfflineVoiceOption>> = app.ttsEngine.availableOfflineVoices

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            updateBatteryFromIntent(intent)
        }
    }

    init {
        checkOfflineModelsStatus()
        refreshMusicLibrary()
        refreshConnectivityStatus()
        registerBatteryObserver()
    }

    private fun registerBatteryObserver() {
        runCatching {
            val sticky = app.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            updateBatteryFromIntent(sticky)
        }
    }

    private fun updateBatteryFromIntent(intent: Intent?) {
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val pct = if (level >= 0) (level * 100) / scale.coerceAtLeast(1) else -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        JarvisStateHolder.update {
            if (it.batteryPercent == pct && it.isCharging == charging) it
            else it.copy(batteryPercent = pct, isCharging = charging)
        }
    }

    fun refreshConnectivityStatus() {
        val online = runCatching {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork
            val caps = cm.getNetworkCapabilities(network)
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }.getOrDefault(false)
        JarvisStateHolder.update {
            if (it.isDeviceOnline == online) it else it.copy(isDeviceOnline = online)
        }
    }

    override fun onCleared() {
        runCatching { app.unregisterReceiver(batteryReceiver) }
        super.onCleared()
    }

    // ==================== ASSISTANT & MODEL CONTROLS ====================

    fun checkOfflineModelsStatus() {
        viewModelScope.launch(Dispatchers.IO) {
            val currentSettings = app.preferences.getSettingsOnce()
            OfflineVoicePipeline.setLiveSensitivity(currentSettings.wakeSensitivity)
            JarvisStateHolder.setLiteMode(currentSettings.liteMode)
            app.musicController.setSafeMusicMode(currentSettings.safeMusicMode)
            val dir = app.voskModelManager.ensureModelReady(currentSettings.speechLanguage)
            val ppn = app.wakeWordModelManager.ensureCustomPpnReady()
            JarvisStateHolder.update {
                it.copy(
                    isModelInstalled = dir != null,
                    modelInfoLabel = if (dir != null) {
                        "Ready (${dir.name})"
                    } else {
                        "Optional: Import vosk-model-small-en-in-0.4.zip (or uses Android Offline STT)"
                    },
                    hasCustomPpnModel = ppn != null,
                    ppnInfoLabel = if (ppn != null) {
                        "Custom Thia model ready (${ppn.name})"
                    } else {
                        "Not imported — place in assets/wakeword/thia_en_android.ppn or import below"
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
        if (assistantState.value.isServiceRunning) stopAssistant() else startAssistant()
    }

    fun toggleMicPrivacyPause() {
        if (!assistantState.value.isServiceRunning) return
        if (assistantState.value.mode == AssistantMode.PAUSED) {
            JarvisForegroundService.resumeMic(app)
        } else {
            JarvisForegroundService.pauseMic(app)
        }
    }

    fun triggerManualListen() {
        JarvisForegroundService.triggerManualListen(app)
    }

    fun executeManualCommand(commandText: String) {
        val trimmed = commandText.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            try {
                JarvisStateHolder.resetLiveAudio()
                JarvisStateHolder.update {
                    it.copy(
                        lastFinalTranscript = trimmed,
                        mode = if (it.isServiceRunning) AssistantMode.PROCESSING else it.mode,
                        statusDetail = "Processing: \"$trimmed\""
                    )
                }
                val result = app.commandExecutor.handleSpokenText(trimmed)
                refreshConnectivityStatus()
                if (result.silentDismiss) {
                    JarvisStateHolder.update {
                        it.copy(
                            statusDetail = "Offline standby • Say \"Thia\"",
                            mode = if (it.isServiceRunning) AssistantMode.STANDBY_WAKE_WORD else AssistantMode.OFFLINE
                        )
                    }
                    return@launch
                }

                JarvisStateHolder.update {
                    it.copy(
                        lastAssistantReply = result.spokenResponse,
                        statusDetail = result.spokenResponse,
                        mode = if (it.isServiceRunning) AssistantMode.STANDBY_WAKE_WORD else it.mode
                    )
                }
                app.ttsEngine.speakAsync(result.spokenResponse) {
                    if (result.keepMusicPlayingAfterReply) {
                        app.musicController.ensurePlayingAfterAssistantSpeech()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Manual command execution failed safely", t)
                JarvisStateHolder.update {
                    it.copy(
                        lastAssistantReply = "Sorry, something went wrong running that command.",
                        statusDetail = "Recovered from command error",
                        mode = if (it.isServiceRunning) AssistantMode.STANDBY_WAKE_WORD else AssistantMode.OFFLINE
                    )
                }
            }
        }
    }

    fun importVoskModelZip(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            JarvisStateHolder.update {
                it.copy(isImportingModel = true, modelInfoLabel = "Extracting offline Vosk model...")
            }
            val result = app.voskModelManager.importModelFromZip(uri)
            result.onSuccess { dir ->
                JarvisStateHolder.update {
                    it.copy(
                        isImportingModel = false,
                        isModelInstalled = true,
                        modelInfoLabel = "Imported (${dir.name})",
                        statusDetail = "Offline Vosk speech model ready!"
                    )
                }
                if (assistantState.value.isServiceRunning) {
                    JarvisForegroundService.reloadSettings(app)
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

    fun importCustomThiaPpn(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            JarvisStateHolder.update {
                it.copy(isImportingModel = true, ppnInfoLabel = "Importing custom Thia .ppn model...")
            }
            val result = app.wakeWordModelManager.importPpnFile(uri)
            result.onSuccess { file ->
                JarvisStateHolder.update {
                    it.copy(
                        isImportingModel = false,
                        hasCustomPpnModel = true,
                        ppnInfoLabel = "Custom Thia model ready (${file.name})",
                        statusDetail = "Custom Thia wake-word model installed!"
                    )
                }
                app.preferences.setWakeWordEngine(WakeWordEngineType.PORCUPINE_CUSTOM_THIA)
                if (assistantState.value.isServiceRunning) {
                    JarvisForegroundService.reloadSettings(app)
                }
            }.onFailure { err ->
                JarvisStateHolder.update {
                    it.copy(
                        isImportingModel = false,
                        ppnInfoLabel = "Import failed: ${err.message ?: "Invalid .ppn file"}"
                    )
                }
            }
        }
    }

    // ==================== CUSTOM COMMANDS & LEARNED PHRASES ====================

    fun saveCustomCommand(command: CustomCommandEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            app.customCommandRepository.save(command)
        }
    }

    fun deleteCustomCommand(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            app.customCommandRepository.delete(id)
        }
    }

    fun deleteLearnedPhrase(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            app.learnedPhraseRepository.delete(id)
        }
    }

    fun clearLearnedPhrases() {
        viewModelScope.launch(Dispatchers.IO) {
            app.learnedPhraseRepository.clearAll()
        }
    }

    fun refreshInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            app.appLauncherManager.refreshInstalledApps()
        }
    }

    // ==================== MP3 PLAYER & ROOM ACTIONS ====================

    fun refreshMusicLibrary() {
        viewModelScope.launch(Dispatchers.IO) { app.musicRepository.refreshSongs() }
    }

    fun playSongFromList(songs: List<Song>, index: Int) {
        viewModelScope.launch { app.musicController.playQueue(songs, index) }
    }

    fun playLikedSongs() {
        viewModelScope.launch {
            val liked = likedSongs.value.ifEmpty { app.musicRepository.getLikedSongsOnce() }
            if (liked.isNotEmpty()) app.musicController.playQueue(liked, 0)
        }
    }

    fun playPlaylist(playlist: PlaylistModel) {
        viewModelScope.launch {
            if (playlist.songs.isNotEmpty()) app.musicController.playQueue(playlist.songs, 0)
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

    fun getMediaVolumePercent(): Float = app.musicController.getVolumePercent() / 100f

    fun toggleLikeSong(songId: Long) {
        viewModelScope.launch(Dispatchers.IO) { app.musicRepository.toggleLike(songId) }
    }

    fun createPlaylist(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) { app.musicRepository.createPlaylist(name) }
    }

    fun deletePlaylist(playlistId: Long) {
        viewModelScope.launch(Dispatchers.IO) { app.musicRepository.deletePlaylist(playlistId) }
    }

    fun addSongToPlaylist(playlistId: Long, songId: Long) {
        viewModelScope.launch(Dispatchers.IO) { app.musicRepository.addSongToPlaylist(playlistId, songId) }
    }

    fun removeSongFromPlaylist(playlistId: Long, songId: Long) {
        viewModelScope.launch(Dispatchers.IO) { app.musicRepository.removeSongFromPlaylist(playlistId, songId) }
    }

    fun clearCommandLogs() {
        viewModelScope.launch(Dispatchers.IO) { app.musicRepository.clearLogs() }
    }

    // ==================== SETTINGS ====================

    fun completeOnboarding() {
        viewModelScope.launch { app.preferences.setOnboardingCompleted(true) }
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        viewModelScope.launch { app.preferences.setAutoStartOnBoot(enabled) }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        viewModelScope.launch {
            app.preferences.setWakeWordEnabled(enabled)
            JarvisForegroundService.reloadSettings(app)
        }
    }

    fun setSpeakWakeReply(enabled: Boolean) {
        viewModelScope.launch {
            app.preferences.setSpeakWakeReply(enabled)
            JarvisForegroundService.reloadSettings(app)
        }
    }

    fun setQuietHomeMode(enabled: Boolean) {
        viewModelScope.launch {
            app.preferences.setQuietHomeMode(enabled)
            JarvisForegroundService.reloadSettings(app)
        }
    }

    fun setWakeWordEngine(engine: WakeWordEngineType) {
        viewModelScope.launch {
            app.preferences.setWakeWordEngine(engine)
            JarvisForegroundService.reloadSettings(app)
        }
    }

    fun setSpeechEngine(engine: SpeechEngineType) {
        viewModelScope.launch {
            app.preferences.setSpeechEngine(engine)
            JarvisForegroundService.reloadSettings(app)
        }
    }

    fun setSpeechLanguage(language: SpeechLanguage) {
        viewModelScope.launch {
            app.preferences.setSpeechLanguage(language)
            JarvisForegroundService.reloadSettings(app)
        }
    }

    fun setResponseLanguage(language: ResponseLanguage) {
        viewModelScope.launch { app.preferences.setResponseLanguage(language) }
    }

    fun setPorcupineAccessKey(key: String) {
        viewModelScope.launch {
            app.preferences.setPorcupineAccessKey(key)
            JarvisForegroundService.reloadSettings(app)
        }
    }

    fun setWakeSensitivity(value: Float) {
        OfflineVoicePipeline.setLiveSensitivity(value)
        viewModelScope.launch {
            app.preferences.setWakeSensitivity(value)
            if (settings.value.wakeWordEngine == WakeWordEngineType.PORCUPINE_CUSTOM_THIA &&
                assistantState.value.isServiceRunning
            ) {
                JarvisForegroundService.reloadSettings(app)
            }
        }
    }

    fun setTtsVoice(voiceName: String) {
        viewModelScope.launch {
            app.preferences.setSelectedTtsVoiceName(voiceName)
            val s = settings.value
            app.ttsEngine.updateVoiceParams(s.speechRate, s.ttsPitch, voiceName)
        }
    }

    fun testOfflineVoice(voiceOption: OfflineVoiceOption? = null) {
        val s = settings.value
        app.ttsEngine.updateVoiceParams(s.speechRate, s.ttsPitch, voiceOption?.name ?: s.selectedTtsVoiceName)
        app.ttsEngine.testVoice(voiceOption)
    }

    fun setSpeechRate(rate: Float) {
        viewModelScope.launch {
            app.preferences.setSpeechRate(rate)
            val s = settings.value
            app.ttsEngine.updateVoiceParams(rate, s.ttsPitch, s.selectedTtsVoiceName)
        }
    }

    fun setTtsPitch(pitch: Float) {
        viewModelScope.launch {
            app.preferences.setTtsPitch(pitch)
            val s = settings.value
            app.ttsEngine.updateVoiceParams(s.speechRate, pitch, s.selectedTtsVoiceName)
        }
    }

    fun setLiteMode(enabled: Boolean) {
        JarvisStateHolder.setLiteMode(enabled)
        viewModelScope.launch {
            app.preferences.setLiteMode(enabled)
        }
    }

    fun setSafeMusicMode(enabled: Boolean) {
        app.musicController.setSafeMusicMode(enabled)
        viewModelScope.launch {
            app.preferences.setSafeMusicMode(enabled)
        }
    }

    fun setBatterySaverMode(enabled: Boolean) {
        viewModelScope.launch {
            app.preferences.setBatterySaverMode(enabled)
            JarvisForegroundService.reloadSettings(app)
        }
    }

    fun setAllowOnlineAnswers(enabled: Boolean) {
        viewModelScope.launch { app.preferences.setAllowOnlineAnswers(enabled) }
    }

    fun setAskBeforeUsingInternet(enabled: Boolean) {
        viewModelScope.launch { app.preferences.setAskBeforeUsingInternet(enabled) }
    }

    fun setGeminiApiKey(key: String) {
        viewModelScope.launch { app.preferences.setGeminiApiKey(key) }
    }

    companion object {
        private const val TAG = "JarvisViewModel"
    }
}
