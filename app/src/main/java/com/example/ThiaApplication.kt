package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import com.example.data.CustomCommandRepository
import com.example.data.LearnedPhraseRepository
import com.example.data.db.ThiaDatabase
import com.example.data.prefs.ResponseLanguage
import com.example.data.prefs.SpeechLanguage
import com.example.data.prefs.ThiaPreferences
import com.example.diagnostics.CrashLogger
import com.example.music.MediaStoreAudioScanner
import com.example.music.MusicController
import com.example.music.MusicRepository
import com.example.nlp.ConversationEngine
import com.example.nlp.VocabularyManager
import com.example.service.ThiaForegroundService
import com.example.system.AppLauncherManager
import com.example.system.DeviceCommandExecutor
import com.example.voice.ThiaStateHolder
import com.example.voice.ThiaTtsEngine
import com.example.voice.VoskModelManager
import com.example.voice.WakeWordModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Custom Application container for Thia (Tanmay's Hands-free Intelligent Assistant)
 * providing lightweight constructor-injected singletons shared across Activities, ViewModels,
 * Services, and BroadcastReceivers.
 *
 * Low-end (3 GB RAM) optimizations:
 * - Zero heavy IO/PackageManager/TTS/vocabulary work on the Main thread inside [onCreate].
 * - Installs [CrashLogger] first to capture uncaught crashes and Android 11+ exit reasons.
 * - Implements [onTrimMemory] to release non-essential caches gracefully under RAM pressure.
 */
class ThiaApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var database: ThiaDatabase
        private set
    lateinit var preferences: ThiaPreferences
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
    lateinit var ttsEngine: ThiaTtsEngine
        private set
    lateinit var conversationEngine: ConversationEngine
        private set
    lateinit var vocabularyManager: VocabularyManager
        private set
    lateinit var commandExecutor: DeviceCommandExecutor
        private set

    override fun onCreate() {
        super.onCreate()
        CrashLogger.install(this)
        ThiaForegroundService.ensureNotificationChannels(this)

        database = ThiaDatabase.getInstance(this)
        preferences = ThiaPreferences(this)
        audioScanner = MediaStoreAudioScanner(this)
        musicRepository = MusicRepository(audioScanner, database.musicDao())
        customCommandRepository = CustomCommandRepository(database.customCommandDao())
        learnedPhraseRepository = LearnedPhraseRepository(database.learnedPhraseDao())
        musicController = MusicController(this)
        appLauncherManager = AppLauncherManager(this)
        voskModelManager = VoskModelManager(this)
        wakeWordModelManager = WakeWordModelManager(this)
        ttsEngine = ThiaTtsEngine(this)
        conversationEngine = ConversationEngine()
        vocabularyManager = VocabularyManager(
            context = this,
            appLauncher = appLauncherManager,
            musicRepository = musicRepository,
            customCommandRepository = customCommandRepository,
            learnedPhraseRepository = learnedPhraseRepository
        )
        commandExecutor = DeviceCommandExecutor(
            context = this,
            musicRepository = musicRepository,
            musicController = musicController,
            appLauncher = appLauncherManager,
            customCommandRepository = customCommandRepository,
            learnedPhraseRepository = learnedPhraseRepository,
            preferences = preferences,
            conversationEngine = conversationEngine,
            vocabularyManager = vocabularyManager
        )

        // Wire fatal music playback error callback (after 3 consecutive corrupt tracks) to speak safely
        musicController.onFatalPlaybackError = {
            appScope.launch {
                runCatching {
                    val settings = preferences.getSettingsOnce()
                    val hindi = settings.responseLanguage == ResponseLanguage.HINDI_HINGLISH ||
                        settings.speechLanguage == SpeechLanguage.HINDI_IN
                    val msg = if (hindi) {
                        "Music nahi baj paya. Audio files kharab ya unsupported lag rahi hain."
                    } else {
                        "Couldn't play music. These audio files seem corrupted or unsupported."
                    }
                    ThiaStateHolder.update { it.copy(lastAssistantReply = msg) }
                    ttsEngine.speakAsync(msg)
                }
            }
        }

        // Defer all non-critical setup (exit info, starter routine, Lite/Safe mode sync, TTS warm-up, vocab) off Main thread
        appScope.launch {
            runCatching { CrashLogger.recordHistoricalExitInfo(this@ThiaApplication) }
            runCatching {
                val settings = preferences.getSettingsOnce()
                ThiaStateHolder.setLiteMode(settings.liteMode)
                musicController.setSafeMusicMode(settings.safeMusicMode)
            }
            runCatching { customCommandRepository.seedStarterRoutineIfEmpty() }
            runCatching { vocabularyManager.ensureWatchersStarted() }
            runCatching { ttsEngine.warmUp() }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            runCatching {
                if (::vocabularyManager.isInitialized) vocabularyManager.trimCaches()
                if (::appLauncherManager.isInitialized) appLauncherManager.trimCache()
                if (::musicController.isInitialized) musicController.trimMemory()
                if (::musicRepository.isInitialized) musicRepository.trimCache()
            }
        }
    }

    override fun onTerminate() {
        runCatching { if (::musicController.isInitialized) musicController.release() }
        ttsEngine.shutdown()
        super.onTerminate()
    }
}
