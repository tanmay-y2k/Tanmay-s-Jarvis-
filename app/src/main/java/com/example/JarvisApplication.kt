package com.example

import android.app.Application
import com.example.data.CustomCommandRepository
import com.example.data.LearnedPhraseRepository
import com.example.data.db.JarvisDatabase
import com.example.data.prefs.JarvisPreferences
import com.example.music.MediaStoreAudioScanner
import com.example.music.MusicController
import com.example.music.MusicRepository
import com.example.nlp.ConversationEngine
import com.example.service.JarvisForegroundService
import com.example.system.AppLauncherManager
import com.example.system.DeviceCommandExecutor
import com.example.voice.JarvisTtsEngine
import com.example.voice.VoskModelManager
import com.example.voice.WakeWordModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Custom Application container providing lightweight constructor-injected singletons
 * shared across Activities, ViewModels, Services, and BroadcastReceivers.
 */
class JarvisApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: JarvisDatabase
        private set
    lateinit var preferences: JarvisPreferences
        private set
    lateinit var audioScanner: MediaStoreAudioScanner
        private set
    lateinit var musicRepository: MusicRepository
        private set
    lateinit var customCommandRepository: CustomCommandRepository
        private set
    lateinit var learnedPhraseRepository: LearnedPhraseRepository
        private set
    lateinit var musicController: MusicController
        private set
    lateinit var appLauncherManager: AppLauncherManager
        private set
    lateinit var voskModelManager: VoskModelManager
        private set
    lateinit var wakeWordModelManager: WakeWordModelManager
        private set
    lateinit var ttsEngine: JarvisTtsEngine
        private set
    lateinit var conversationEngine: ConversationEngine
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
        customCommandRepository = CustomCommandRepository(database.customCommandDao())
        learnedPhraseRepository = LearnedPhraseRepository(database.learnedPhraseDao())
        musicController = MusicController(this)
        appLauncherManager = AppLauncherManager(this)
        voskModelManager = VoskModelManager(this)
        wakeWordModelManager = WakeWordModelManager(this)
        ttsEngine = JarvisTtsEngine(this)
        conversationEngine = ConversationEngine()
        commandExecutor = DeviceCommandExecutor(
            context = this,
            musicRepository = musicRepository,
            musicController = musicController,
            appLauncher = appLauncherManager,
            customCommandRepository = customCommandRepository,
            learnedPhraseRepository = learnedPhraseRepository,
            preferences = preferences,
            conversationEngine = conversationEngine
        )

        // Seed starter "Study mode" custom routine once on first install
        appScope.launch {
            runCatching { customCommandRepository.seedStarterRoutineIfEmpty() }
        }
    }

    override fun onTerminate() {
        ttsEngine.shutdown()
        super.onTerminate()
    }
}
