package com.example.nlp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.CustomCommandRepository
import com.example.data.LearnedPhraseRepository
import com.example.music.MusicRepository
import com.example.system.AppLauncherManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Lazy, background-thread vocabulary & second-pass grammar builder for [SpeechAutoCorrector]
 * and [com.example.voice.OfflineVoicePipeline].
 *
 * Low-end (3 GB RAM) optimizations:
 * - Never blocks the Main thread; builds vocabulary and grammar JSON lazily on [Dispatchers.IO].
 * - Observes installed app and music catalog updates to refresh automatically in the background.
 * - Caps dynamic word/phrase counts tightly and releases caches cleanly in [trimCaches] (`onTrimMemory`).
 */
class VocabularyManager(
    private val context: Context,
    private val appLauncher: AppLauncherManager,
    private val musicRepository: MusicRepository,
    private val customCommandRepository: CustomCommandRepository,
    private val learnedPhraseRepository: LearnedPhraseRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var cachedVocabulary: CorrectionVocabulary = SpeechAutoCorrector.DEFAULT_VOCABULARY

    @Volatile
    private var cachedSecondPassGrammarJson: String? = null

    @Volatile
    private var contactsWordsCache: Set<String> = emptySet()

    @Volatile
    private var contactsLastLoadedMs: Long = 0L

    @Volatile
    private var watchersStarted: Boolean = false

    /**
     * Returns the current in-memory vocabulary instantaneously (never blocks the caller).
     * Triggers lazy background loading on first access.
     */
    fun getVocabularyFast(): CorrectionVocabulary {
        ensureWatchersStarted()
        return cachedVocabulary
    }

    /**
     * Ensures background watchers for apps & music changes are active without touching the Main thread.
     */
    fun ensureWatchersStarted() {
        if (watchersStarted) return
        synchronized(this) {
            if (watchersStarted) return
            watchersStarted = true
        }
        scope.launch {
            runCatching { rebuildVocabularyNow() }
        }
        scope.launch {
            appLauncher.installedApps.collectLatest {
                runCatching { rebuildVocabularyNow() }
            }
        }
        scope.launch {
            musicRepository.allSongs.collectLatest {
                runCatching { rebuildVocabularyNow() }
            }
        }
    }

    /**
     * Rebuilds the combined command + apps + contacts + songs vocabulary on [Dispatchers.IO].
     */
    suspend fun rebuildVocabularyNow() = withContext(Dispatchers.IO) {
        runCatching {
            val words = HashSet<String>(512)
            val phrases = HashSet<String>(128)
            val appWords = HashSet<String>(128)
            val songWords = HashSet<String>(128)

            words.addAll(SpeechAutoCorrector.BASE_COMMAND_WORDS)
            phrases.addAll(SpeechAutoCorrector.BASE_MULTIWORD_PHRASES)

            // 1. Installed app names & aliases
            val apps = appLauncher.installedApps.value
            for (app in apps.take(120)) {
                addWordsAndPhrase(app.label, words, phrases, appWords)
                for (alias in app.aliases.take(4)) {
                    addWordsAndPhrase(alias, words, phrases, appWords)
                }
            }

            // 2. Device contact display names (refreshed lazily every 10 minutes if permitted)
            val now = System.currentTimeMillis()
            if (now - contactsLastLoadedMs > CONTACTS_REFRESH_INTERVAL_MS || contactsWordsCache.isEmpty()) {
                contactsWordsCache = loadContactWordsSafe()
                contactsLastLoadedMs = now
            }
            words.addAll(contactsWordsCache)

            // 3. Local song titles & artists (capped for low RAM)
            val songs = musicRepository.allSongs.value
            for (song in songs.take(150)) {
                addWordsFromText(song.title, words, songWords)
                addWordsFromText(song.artist, words, songWords)
            }

            // 4. Custom command trigger phrases
            val customTriggers = runCatching { customCommandRepository.getAllTriggersOnce() }.getOrDefault(emptyList())
            for (trigger in customTriggers.take(60)) {
                addWordsAndPhrase(trigger, words, phrases, null)
            }

            cachedVocabulary = CorrectionVocabulary(
                knownSingleWords = words,
                multiWordPhrases = phrases,
                appNames = appWords,
                contactWords = contactsWordsCache,
                songWords = songWords
            )
            // Invalidate grammar cache so it refreshes lazily only if second-pass fallback is ever needed
            cachedSecondPassGrammarJson = null
        }.onFailure { err ->
            Log.w(TAG, "Vocabulary rebuild failed safely; keeping previous snapshot", err)
        }
    }

    /**
     * Lazily builds a compact Vosk grammar JSON string containing known command phrases,
     * top apps, custom routines, learned aliases, and `"[unk]"` for second-pass fallback recognition.
     */
    suspend fun getSecondPassGrammarJson(): String = withContext(Dispatchers.Default) {
        cachedSecondPassGrammarJson?.let { return@withContext it }

        val phrases = LinkedHashSet<String>(160)
        phrases.addAll(CORE_GRAMMAR_PHRASES)

        // Add installed app open commands ("open whatsapp", "whatsapp kholo", etc.)
        for (app in appLauncher.installedApps.value.take(40)) {
            val clean = FuzzyMatcher.normalize(app.label)
            if (clean.isNotBlank() && clean.length <= 24) {
                phrases.add("open $clean")
                phrases.add("$clean kholo")
            }
        }

        // Add custom command triggers
        runCatching { customCommandRepository.getAllTriggersOnce() }
            .getOrDefault(emptyList())
            .take(30)
            .forEach { trigger ->
                val clean = FuzzyMatcher.normalize(trigger)
                if (clean.isNotBlank()) phrases.add(clean)
            }

        // Add learned aliases
        runCatching { learnedPhraseRepository.getAllPhrasesOnce() }
            .getOrDefault(emptyList())
            .take(40)
            .forEach { learned ->
                if (learned.spokenPhrase.isNotBlank()) phrases.add(learned.spokenPhrase)
            }

        // Add top contact call phrases
        for (contactWord in contactsWordsCache.take(25)) {
            phrases.add("call $contactWord")
            phrases.add("$contactWord ko call karo")
        }

        // Always include "[unk]" so Vosk doesn't hallucinate commands on random noise
        phrases.add("[unk]")

        val json = JSONArray(phrases.toList()).toString()
        cachedSecondPassGrammarJson = json
        json
    }

    /**
     * Releases non-essential cached grammar & contact tables under Android memory pressure (`onTrimMemory`).
     */
    fun trimCaches() {
        cachedSecondPassGrammarJson = null
        contactsWordsCache = emptySet()
        contactsLastLoadedMs = 0L
        cachedVocabulary = SpeechAutoCorrector.DEFAULT_VOCABULARY
    }

    private fun addWordsAndPhrase(
        raw: String,
        allWords: MutableSet<String>,
        phrases: MutableSet<String>,
        bucket: MutableSet<String>?
    ) {
        val norm = FuzzyMatcher.normalize(raw)
        if (norm.isBlank()) return
        if (norm.contains(' ')) phrases.add(norm)
        addWordsFromText(norm, allWords, bucket)
    }

    private fun addWordsFromText(
        raw: String,
        allWords: MutableSet<String>,
        bucket: MutableSet<String>?
    ) {
        val norm = FuzzyMatcher.normalize(raw)
        if (norm.isBlank()) return
        for (token in norm.split(" ")) {
            if (token.length >= 3 && token.all { it in 'a'..'z' }) {
                allWords.add(token)
                bucket?.add(token)
            }
        }
    }

    private fun loadContactWordsSafe(): Set<String> {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return emptySet()

        val result = HashSet<String>(128)
        runCatching {
            val projection = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                null
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                if (nameCol >= 0) {
                    while (cursor.moveToNext() && result.size < 250) {
                        val name = cursor.getString(nameCol)?.trim().orEmpty()
                        addWordsFromText(name, result, null)
                    }
                }
            }
        }
        return result
    }

    companion object {
        private const val TAG = "VocabularyManager"
        private const val CONTACTS_REFRESH_INTERVAL_MS = 10 * 60 * 1000L

        private val CORE_GRAMMAR_PHRASES: List<String> = listOf(
            "nothing", "kuch nahi", "never mind", "cancel", "yes", "haan", "no", "nahi",
            "turn on flashlight", "turn off flashlight", "torch on", "torch off",
            "torch on karo", "torch off karo", "batti jala do", "light off karo",
            "what time is it", "time kya hai", "what is the date", "battery percentage",
            "lock screen", "phone lock karo", "phone band karo", "wake up screen",
            "go to home screen", "open recent apps", "close this app", "open power menu",
            "volume up", "volume down", "volume badhao", "volume kam karo", "mute volume",
            "awaaz badhao", "awaaz kam karo", "increase brightness", "decrease brightness",
            "open wifi settings", "wifi on karo", "open bluetooth settings", "bluetooth on karo",
            "open location settings", "open settings", "turn on do not disturb", "turn off do not disturb",
            "play music", "pause music", "resume music", "next song", "previous song",
            "play my liked songs", "like this song", "gaana lagao", "gaana roko",
            "open whatsapp", "whatsapp kholo", "open youtube", "youtube kholo",
            "open chrome", "chrome kholo", "open camera", "open calculator", "open instagram",
            "set alarm", "set timer", "thoda aur", "help"
        )
    }
}
