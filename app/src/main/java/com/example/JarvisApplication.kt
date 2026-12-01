package com.example

import android.app.Application
import com.example.data.db.JarvisDatabase
import com.example.data.prefs.JarvisPreferences
import com.example.music.MediaStoreAudioScanner
import com.example.music.MusicController
import com.example.music.MusicRepository
import com.example.service.JarvisForegroundService
import com.example.system.DeviceCommandExecutor
import com.example.voice.JarvisTtsEngine
import com.example.voice.VoskModelManager

/**
 * Custom Application class providing lightweight constructor-injected singletons
 * shared across Activities, ViewModels, Services, and BroadcastReceivers.
 */
class JarvisApplication : Application() {

    lateinit var database: JarvisDatabase
        private set
    lateinit var preferences: JarvisPreferences
        private set
    lateinit var audioScanner: MediaStoreAudioScanner
        private set
    lateinit var musicRepository: MusicRepository
        private set
    lateinit var musicController: MusicController
        private set
    lateinit var voskModelManager: VoskModelManager
        private set
    lateinit var ttsEngine: JarvisTtsEngine
        private set
    lateinit var commandExecutor: DeviceCommandExecutor
        private set

    override fun onCreate() {
        super.onCreate()
        JarvisForegroundService.ensureNotificationChannels(this)

        database = JarvisDatabase.getInstance(this)
        preferences = JarvisPreferences(this)
        audioScanner = MediaStoreAudioScanner(this)
        musicRepository = MusicRepository(audioScanner, database.musicDao())
        musicController = MusicController(this)
        voskModelManager = VoskModelManager(this)
        ttsEngine = JarvisTtsEngine(this)
        commandExecutor = DeviceCommandExecutor(this, musicRepository, musicController)
    }

    override fun onTerminate() {
        ttsEngine.shutdown()
        super.onTerminate()
    }
}
