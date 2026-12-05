package com.example.nlp

import kotlin.math.max

/**
 * Offline-first hybrid intent parser for English, Indian English, Hinglish, and Hindi.
 *
 * Evaluation order (zero network delay on commands):
 * 1. Immediate accidental wake dismissal ("nothing", "kuch nahi", "never mind", "chhodo").
 * 2. Fast exact/regex rules for all built-in device, app, calling, alarm, and music intents.
 * 3. Order-independent token-scoring engine using comprehensive English/Hindi/Hinglish synonym maps
 *    plus filler stripping and fuzzy token tolerance (producing HIGH or MEDIUM confidence).
 * 4. High-threshold phrase fuzzy fallback for minor speech-to-text typos.
 *
 * Returns [IntentConfidence.LOW] with [ThiaIntent.Unknown] ONLY when no offline intent matches,
 * allowing callers to check question heuristics (`AskAi`), learned phrases, or Gemini JSON fallback.
 */
object IntentParser {

    // Strip optional leading wake phrases ("Thia", "Hey Thia", "Ok Thia")
    private val wakePrefixRegex = Regex(
        "^(hey\\s+thia|ok\\s+thia|okay\\s+thia|hi\\s+thia|hello\\s+thia|thia|thea|tia)[,\\s]*"
    )

    // 0. Accidental wake-up dismiss ("nothing", "kuch nahi", "never mind", "chhodo", "rehnedo")
    private val dismissRegex = Regex(
        "^(nothing|nothing much|nothing at all|nothing thanks|nothing thank you|never mind|nevermind|forget it|leave it|no thanks|nope|dismiss|kuch nahi|kuch nahin|kuch bhi nahi|rehnedo|rehne do|chhodo|chodo|jaane do|jane do|bas kuch nahi)$"
    )

    // Greeting / Wake check
    private val greetingRegex = Regex("^(hi|hello|hey|namaste|namaskar|good morning|good afternoon|good evening|are you there|sun rahi ho)$")

    // Follow-up repeat ("a bit more", "thoda aur", "again", "more")
    private val repeatFollowUpRegex = Regex("^(more|a bit more|little more|again|one more time|thoda aur|aur|phir se|fir se)$")

    // 1. Flashlight (English + Hinglish)
    private val flashlightOnRegex = Regex(
        ".*\\b(turn on|switch on|enable|start|open|jala|jalao|on karo)\\s+(the\\s+)?(flashlight|torch|light|batti|flash)\\b.*|.*\\b(flashlight|torch|batti|flash)\\s+(on|on karo|jala|jalao)\\b.*"
    )
    private val flashlightOffRegex = Regex(
        ".*\\b(turn off|switch off|disable|stop|close|shut off|bujha|off karo)\\s+(the\\s+)?(flashlight|torch|light|batti|flash)\\b.*|.*\\b(flashlight|torch|batti|flash)\\s+(off|off karo|bujha|band)\\b.*"
    )

    // 2. Time / Date / Battery (English + Hinglish)
    private val timeRegex = Regex(
        ".*\\b(what time|current time|tell me the time|time is it|what s the time|time kya hai|aaj ka time|kitna baja|kitne baje|samay kya)\\b.*|^time$"
    )
    private val dateRegex = Regex(
        ".*\\b(what date|what s the date|today s date|what day is|current date|tell me the date|aaj ki tarikh|tarikh kya|konsa din|kaun sa din)\\b.*|^date$"
    )
    private val batteryRegex = Regex(
        ".*\\b(battery|charge level|how much power|power level|battery percentage|battery kitni|battery kitna)\\b.*"
    )

    // 3. System Settings (Wi-Fi, Bluetooth, Location, Display, Apps, Notifications)
    private val wifiSettingsRegex = Regex(".*\\b(wifi|wi fi)\\b.*\\b(on|off|on karo|off karo|open|kholo|settings|setting|connect|turn)\\b.*|^(open\\s+)?wifi(\\s+settings)?$")
    private val bluetoothSettingsRegex = Regex(".*\\b(bluetooth)\\b.*\\b(on|off|on karo|off karo|open|kholo|settings|setting|connect|turn)\\b.*|^(open\\s+)?bluetooth(\\s+settings)?$")
    private val locationSettingsRegex = Regex(".*\\b(location|gps)\\b.*\\b(on|off|on karo|off karo|open|kholo|settings|setting|turn)\\b.*|^(open\\s+)?location(\\s+settings)?$")
    private val displaySettingsRegex = Regex(".*\\b(display|screen)\\s+(settings|setting)\\b.*")
    private val appSettingsRegex = Regex(".*\\b(app|apps|application)\\s+(settings|setting)\\b.*")
    private val notificationSettingsRegex = Regex(".*\\b(notification|notifications)\\s+(settings|setting)\\b.*")
    private val mainSettingsRegex = Regex("^(?:please\\s+)?(?:open|launch|start)?\\s*(?:phone\\s+|system\\s+)?settings?(?:\\s+kholo|\\s+open kar)?$")

    // 4. Brightness
    private val brightnessPercentRegex = Regex(".*\\bbrightness\\b.*?(\\d{1,3})\\s*(?:percent|%)?.*")
    private val brightnessUpRegex = Regex(".*\\bbrightness\\b.*\\b(up|increase|high|higher|more|max|full|badhao)\\b.*|.*\\b(increase|raise|turn up)\\s+(the\\s+)?brightness\\b.*")
    private val brightnessDownRegex = Regex(".*\\bbrightness\\b.*\\b(down|decrease|low|lower|less|dim|min|kam karo)\\b.*|.*\\b(decrease|lower|turn down|dim)\\s+(the\\s+)?brightness\\b.*")

    // 5. Do Not Disturb
    private val dndOnRegex = Regex(".*\\b(do not disturb|dnd)\\b.*\\b(on|enable|on karo|start)\\b.*|.*\\b(enable|turn on)\\s+(do not disturb|dnd)\\b.*")
    private val dndOffRegex = Regex(".*\\b(do not disturb|dnd)\\b.*\\b(off|disable|off karo|stop)\\b.*|.*\\b(disable|turn off)\\s+(do not disturb|dnd)\\b.*")

    // 6. Alarms & Timers (English + Hinglish)
    private val timerRegex = Regex(".*\\btimer\\b.*?(\\d+)\\s*(second|seconds|sec|minute|minutes|min|hour|hours|hr)?.*|.*(\\d+)\\s*(second|seconds|sec|minute|minutes|min|hour|hours|hr)\\s*(?:ka\\s+)?timer.*")
    private val alarmRegex = Regex(".*\\balarm\\b.*?(\\d{1,2})(?::(\\d{2})|\\s+(\\d{2}))?\\s*(am|pm|baje|o clock)?.*|.*(am|pm)?\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|baje|o clock)?\\s*(?:ka\\s+)?alarm.*")

    // 7. Navigation & App Close
    private val goHomeRegex = Regex(".*\\b(go to home|go home|home screen|home screen jao|home jao)\\b.*")
    private val recentsRegex = Regex(".*\\b(recent apps|open recents|show recents|recent apps kholo)\\b.*")
    private val closeAppRegex = Regex(".*\\b(close this app|close app|exit app|app band karo|ye app band karo)\\b.*")

    // 8. Screen Lock / Wake / Power Menu
    private val lockScreenRegex = Regex(".*\\b(lock screen|lock the screen|lock phone|lock my phone|turn off screen|turn off the screen|screen off|sleep screen|go to sleep|phone lock karo|phone band karo|phone off karo|phone off|mobile band karo|mobile off karo|mobile off|display band|display off|display off karo|screen off karo)\\b.*")
    private val wakeScreenRegex = Regex(".*\\b(wake up|turn on screen|turn on the screen|screen on|wake screen|wake the screen)\\b.*")
    private val powerMenuRegex = Regex(".*\\b(power menu|open power menu|show power menu|shutdown menu|restart menu|turn off phone|shut down phone)\\b.*")

    // 9. Phone Call (English + Hinglish: "call mom", "mom ko call karo", "mom ko phone lagao")
    private val callPrefixRegex = Regex("^(?:please\\s+)?(?:call|dial|phone|ring|baat karao)\\s+(.+)$")
    private val callHinglishRegex = Regex("^(.+?)\\s+(?:ko\\s+)?(?:call|phone|ring|baat karao)(?:\\s+karo|\\s+kar do|\\s+kar|\\s+lagao)?$")

    // 10. Smart App Launcher (English + Hinglish: "open whatsapp", "youtube kholo", "chrome open kar")
    private val launchPrefixRegex = Regex("^(?:please\\s+)?(?:open|launch|start|run)\\s+(?:the\\s+)?(.+?)(?:\\s+app)?$")
    private val launchSuffixRegex = Regex("^(?:please\\s+)?(?:mera\\s+|meri\\s+)?(.+?)\\s+(?:kholo|open kar|open karo|open kar do|launch kar|launch karo|start karo|on karo)$")

    // 11. Music Controls (English + Hinglish)
    private val playLikedRegex = Regex(".*\\b(play|start|chalao|lagao|bajao|sunao)\\s+(my\\s+)?(liked|like|favorite|favourite|hearted|pasandida)\\s*(songs|song|music|tracks)?\\b.*")
    private val playPlaylistRegex = Regex("^(?:please\\s+)?(?:play|start|chalao|lagao)\\s+(?:the\\s+|my\\s+)?playlist\\s+(.+)$")
    private val playSongRegex = Regex("^(?:please\\s+)?(?:play|bajao|sunao)\\s+(.+)$")
    private val pauseMusicRegex = Regex(".*\\b(pause|pause music|pause song|stop music|stop playing|stop song|song pause|music pause|gaana roko|music roko)\\b.*")
    private val resumeMusicRegex = Regex("^(?:please\\s+)?(resume|resume music|resume song|continue|continue playing|play music|play song|unpause|play|song chalao|music baja)$")
    private val nextTrackRegex = Regex(".*\\b(next|next song|next track|skip|skip song|skip track|agla song|agla track)\\b.*")
    private val prevTrackRegex = Regex(".*\\b(previous|previous song|previous track|last song|go back|back track|pichla song|pichla track)\\b.*")
    private val volumeUpRegex = Regex(".*\\b(volume up|volume badhao|turn up|increase volume|louder|raise volume|more volume|volume full|sound increase|thoda tez)\\b.*")
    private val volumeDownRegex = Regex(".*\\b(volume down|volume kam karo|turn down|decrease volume|quieter|lower volume|softer|less volume|sound decrease)\\b.*")
    private val muteRegex = Regex(".*\\b(mute|mute volume|silence volume|volume zero|volume 0)\\b.*")
    private val likeSongRegex = Regex(".*\\b(like this|like this song|like song|favorite this|favourite this|add to liked|heart this)\\b.*")
    private val unlikeSongRegex = Regex(".*\\b(unlike this|unlike song|remove from liked|unfavorite)\\b.*")

    private val helpRegex = Regex(".*\\b(what can you do|help|commands|capabilities|kya kar sakti ho)\\b.*")
    private val cancelRegex = Regex("^(cancel|never mind|nevermind|stop|abort|no|nothing|nahi|nahin|kuch nahi|chhodo|rehnedo)$")

    // Filler words ignored during token-based meaning scoring
    private val fillerWords = setOf(
        "please", "plz", "kindly", "zara", "jara", "na", "yaar", "yar", "bhai", "bro",
        "thoda", "thodi", "mujhe", "mere", "meri", "mera", "ko", "ka", "ki", "ke", "se",
        "mein", "me", "par", "pe", "kar", "karo", "kardo", "de", "do", "dijiye", "kijiye",
        "the", "a", "an", "my", "this", "that", "for", "to", "just", "can", "you", "could",
        "would", "will", "please", "ek", "abhi", "jaldi"
    )

    // Synonym sets for token-based semantic scoring (any word order + fuzzy tolerance)
    private val synFlashlightObj = setOf("flashlight", "torch", "light", "batti", "flash", "led")
    private val synOnAction = setOf("on", "enable", "start", "open", "jala", "jalao", "chalu", "shuru", "activate", "onkaro")
    private val synOffAction = setOf("off", "disable", "stop", "close", "band", "bujha", "offkaro", "shutdown")

    private val synLockVerb = setOf("lock", "sleep", "taala", "band", "off", "offkaro")
    private val synScreenObj = setOf("screen", "phone", "display", "mobile", "device")

    private val synVolumeObj = setOf("volume", "sound", "audio", "speaker", "awaaz", "awaz", "voice")
    private val synUpAction = setOf("up", "badhao", "badha", "increase", "louder", "tez", "zyada", "jyada", "high", "higher", "raise", "more", "upar", "full", "boost")
    private val synDownAction = setOf("down", "kam", "ghatao", "decrease", "quieter", "lower", "softer", "slow", "dheema", "halka", "less", "neeche")

    private val synCallAction = setOf("call", "dial", "ring", "phone", "lagao", "milao", "karao", "baat")
    private val synOpenAction = setOf("open", "kholo", "khol", "launch", "start", "run", "chalu", "chalao", "dikhao")
    private val synMusicObj = setOf("song", "songs", "music", "track", "gaana", "gana", "geet", "audio")
    private val synPlayAction = setOf("play", "lagao", "chalao", "chala", "baja", "bajao", "sunao", "suna", "start")
    private val synPauseAction = setOf("pause", "roko", "rok", "stop", "hold")
    private val synNextAction = setOf("next", "agla", "aage", "skip", "badlo")
    private val synPrevAction = setOf("previous", "pichla", "peeche", "back", "last")

    // Question detection triggers for optional online fallback ONLY after offline rules fail
    private val questionStarters = setOf(
        "who", "what", "when", "where", "why", "how", "which", "whose", "whom",
        "define", "explain", "translate", "meaning", "calculate", "solve",
        "kya", "kaun", "kab", "kahan", "kyu", "kyun", "kaise", "kitna", "kitne",
        "kitni", "konsa", "kaunsi", "batao", "bataiye", "samjhao", "matlab"
    )
    private val questionTopics = setOf(
        "weather", "news", "population", "capital", "president", "prime minister",
        "history", "recipe", "meaning", "translate", "mausam", "khabar", "taza"
    )

    /**
     * Backward-compatible parse method returning the best matched [ThiaIntent].
     * High & direct matches execute directly; LOW confidence maps to [ThiaIntent.Unknown].
     */
    fun parse(rawInput: String, expectingConfirmation: Boolean = false): ThiaIntent {
        return parseWithConfidence(rawInput, expectingConfirmation).intent
    }

    /**
     * Parses [rawInput] with explicit confidence level so [DeviceCommandExecutor] can:
     * - Execute HIGH confidence offline commands instantaneously,
     * - Ask a short yes/no confirmation on MEDIUM confidence matches,
     * - Route LOW confidence questions/unknowns cleanly without touching fast commands.
     */
    fun parseWithConfidence(
        rawInput: String,
        expectingConfirmation: Boolean = false
    ): ParsedIntentResult {
        val normalized = IndianTextNormalizer.normalize(rawInput)
        val cleaned = normalized.replace(wakePrefixRegex, "").trim()
        if (cleaned.isEmpty()) {
            return ParsedIntentResult(ThiaIntent.DismissWake, IntentConfidence.HIGH)
        }

        // 0. Pending confirmation follow-ups ("one", "two", "yes", "haan", "cancel")
        if (expectingConfirmation) {
            parseConfirmationChoice(cleaned)?.let {
                return ParsedIntentResult(it, IntentConfidence.HIGH)
            }
            if (cancelRegex.matches(cleaned)) {
                return ParsedIntentResult(ThiaIntent.CancelPendingAction, IntentConfidence.HIGH)
            }
        }

        // 1. Accidental wake-up dismissal ("nothing", "kuch nahi", "never mind")
        if (dismissRegex.matches(cleaned)) {
            return ParsedIntentResult(ThiaIntent.DismissWake, IntentConfidence.HIGH)
        }

        // 2. Context-aware repeat follow-up ("a bit more", "thoda aur")
        if (repeatFollowUpRegex.matches(cleaned)) {
            return ParsedIntentResult(ThiaIntent.RepeatLastAction, IntentConfidence.HIGH)
        }

        // 3. Fast exact / regex matching (HIGH confidence, instant execution)
        matchExactRegex(cleaned, rawInput)?.let { exactIntent ->
            return ParsedIntentResult(
                intent = exactIntent,
                confidence = IntentConfidence.HIGH,
                actionSummaryEn = describeAction(exactIntent, hindi = false),
                actionSummaryHi = describeAction(exactIntent, hindi = true),
                canonicalCommand = canonicalCommandFor(exactIntent)
            )
        }

        // 4. Order-independent token & synonym scoring with filler stripping + fuzzy tolerance
        scoreTokenMeaning(cleaned)?.let { scored ->
            return scored
        }

        // 5. High-threshold phrase fuzzy fallback for short ASR slips
        fuzzyCommandFallback(cleaned)?.let { fuzzyIntent ->
            return ParsedIntentResult(
                intent = fuzzyIntent,
                confidence = IntentConfidence.MEDIUM,
                actionSummaryEn = describeAction(fuzzyIntent, hindi = false),
                actionSummaryHi = describeAction(fuzzyIntent, hindi = true),
                canonicalCommand = canonicalCommandFor(fuzzyIntent)
            )
        }

        return ParsedIntentResult(ThiaIntent.Unknown(rawInput), IntentConfidence.LOW)
    }

    /**
     * Checks whether [rawInput] looks like an informational question suitable for [ThiaIntent.AskAi]
     * (only evaluated AFTER all offline commands fail to match!).
     */
    fun looksLikeQuestion(rawInput: String): Boolean {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.endsWith("?") || trimmed.contains("?")) return true

        val normalized = IndianTextNormalizer.normalize(trimmed)
        if (normalized.isBlank()) return false
        val tokens = normalized.split(" ").filter { it.isNotBlank() }
        if (tokens.isEmpty()) return false

        if (tokens.first() in questionStarters) return true
        if (tokens.any { it in questionStarters } && tokens.size >= 2) return true
        if (questionTopics.any { normalized.contains(it) }) return true
        return false
    }

    /**
     * Checks if [rawInput] is a long casual sentence (8+ words) that matched no command and is not a question.
     */
    fun isLongCasualChatter(rawInput: String): Boolean {
        val normalized = IndianTextNormalizer.normalize(rawInput)
        val tokens = normalized.split(" ").filter { it.isNotBlank() }
        return tokens.size >= 8 && !looksLikeQuestion(rawInput)
    }

    fun isYesConfirmation(rawInput: String): Boolean {
        val cleaned = IndianTextNormalizer.normalize(rawInput)
            .replace(wakePrefixRegex, "")
            .trim()
        val tokens = cleaned.split(" ").filter { it.isNotBlank() }
        val yesWords = setOf("yes", "yeah", "yep", "sure", "ok", "okay", "haan", "ha", "han", "ji", "karo", "kar", "kardo", "please", "1", "ek")
        return tokens.isNotEmpty() && tokens.any { it in yesWords } && !isNoRejection(rawInput)
    }

    fun isNoRejection(rawInput: String): Boolean {
        val cleaned = IndianTextNormalizer.normalize(rawInput)
            .replace(wakePrefixRegex, "")
            .trim()
        val tokens = cleaned.split(" ").filter { it.isNotBlank() }
        val noWords = setOf("no", "nope", "nahi", "nahin", "mat", "cancel", "stop", "chhodo", "rehnedo", "nothing", "abort")
        return tokens.any { it in noWords }
    }

    private fun matchExactRegex(cleaned: String, rawInput: String): ThiaIntent? {
        if (flashlightOnRegex.matches(cleaned)) return ThiaIntent.SetFlashlight(true)
        if (flashlightOffRegex.matches(cleaned)) return ThiaIntent.SetFlashlight(false)

        if (timeRegex.matches(cleaned)) return ThiaIntent.TellTime
        if (dateRegex.matches(cleaned)) return ThiaIntent.TellDate
        if (batteryRegex.matches(cleaned)) return ThiaIntent.TellBattery

        if (powerMenuRegex.matches(cleaned)) return ThiaIntent.OpenPowerMenu
        if (goHomeRegex.matches(cleaned)) return ThiaIntent.GoHome
        if (recentsRegex.matches(cleaned)) return ThiaIntent.OpenRecents
        if (closeAppRegex.matches(cleaned)) return ThiaIntent.CloseCurrentApp
        if (lockScreenRegex.matches(cleaned)) return ThiaIntent.LockScreen
        if (wakeScreenRegex.matches(cleaned)) return ThiaIntent.WakeScreen

        brightnessPercentRegex.matchEntire(cleaned)?.let { m ->
            val pct = m.groupValues[1].toIntOrNull()?.coerceIn(5, 100)
            if (pct != null) return ThiaIntent.AdjustBrightness(BrightnessAction.SET, pct)
        }
        if (brightnessUpRegex.matches(cleaned)) return ThiaIntent.AdjustBrightness(BrightnessAction.UP)
        if (brightnessDownRegex.matches(cleaned)) return ThiaIntent.AdjustBrightness(BrightnessAction.DOWN)

        if (dndOnRegex.matches(cleaned)) return ThiaIntent.SetDoNotDisturb(true)
        if (dndOffRegex.matches(cleaned)) return ThiaIntent.SetDoNotDisturb(false)

        if (wifiSettingsRegex.matches(cleaned)) return ThiaIntent.OpenSystemSettings(SettingsTarget.WIFI)
        if (bluetoothSettingsRegex.matches(cleaned)) return ThiaIntent.OpenSystemSettings(SettingsTarget.BLUETOOTH)
        if (locationSettingsRegex.matches(cleaned)) return ThiaIntent.OpenSystemSettings(SettingsTarget.LOCATION)
        if (displaySettingsRegex.matches(cleaned)) return ThiaIntent.OpenSystemSettings(SettingsTarget.DISPLAY)
        if (appSettingsRegex.matches(cleaned)) return ThiaIntent.OpenSystemSettings(SettingsTarget.APPS)
        if (notificationSettingsRegex.matches(cleaned)) return ThiaIntent.OpenSystemSettings(SettingsTarget.NOTIFICATIONS)
        if (mainSettingsRegex.matches(cleaned)) return ThiaIntent.OpenSystemSettings(SettingsTarget.MAIN)

        parseTimerIntent(cleaned)?.let { return it }
        parseAlarmIntent(cleaned)?.let { return it }

        callPrefixRegex.matchEntire(cleaned)?.let { match ->
            val target = cleanExtractedEntity(match.groupValues[1])
            if (target.isNotEmpty() && target !in setOf("off", "off karo", "band", "lock", "settings")) {
                return ThiaIntent.CallContact(target)
            }
        }
        callHinglishRegex.matchEntire(cleaned)?.let { match ->
            val target = cleanExtractedEntity(match.groupValues[1])
            if (target.isNotEmpty() && !target.contains("alarm") && !target.contains("timer")) {
                return ThiaIntent.CallContact(target)
            }
        }

        if (unlikeSongRegex.matches(cleaned)) return ThiaIntent.UnlikeCurrentSong
        if (likeSongRegex.matches(cleaned)) return ThiaIntent.LikeCurrentSong
        if (playLikedRegex.matches(cleaned)) return ThiaIntent.PlayLikedSongs

        playPlaylistRegex.matchEntire(cleaned)?.let { match ->
            val playlistName = match.groupValues[1].trim()
            if (playlistName.isNotEmpty()) return ThiaIntent.PlayPlaylist(playlistName)
        }

        if (pauseMusicRegex.matches(cleaned)) return ThiaIntent.PauseMusic
        if (resumeMusicRegex.matches(cleaned)) return ThiaIntent.ResumeMusic
        if (nextTrackRegex.matches(cleaned)) return ThiaIntent.NextTrack
        if (prevTrackRegex.matches(cleaned)) return ThiaIntent.PreviousTrack
        if (volumeUpRegex.matches(cleaned)) return ThiaIntent.VolumeUp
        if (volumeDownRegex.matches(cleaned)) return ThiaIntent.VolumeDown
        if (muteRegex.matches(cleaned)) return ThiaIntent.MuteVolume

        playSongRegex.matchEntire(cleaned)?.let { match ->
            val songQuery = match.groupValues[1]
                .removePrefix("song ")
                .removePrefix("the song ")
                .removePrefix("track ")
                .trim()
            if (songQuery.isNotEmpty()) return ThiaIntent.PlaySong(songQuery)
        }

        launchPrefixRegex.matchEntire(cleaned)?.let { match ->
            val appQuery = cleanExtractedEntity(match.groupValues[1])
            if (appQuery.isNotEmpty()) return ThiaIntent.LaunchApp(appQuery)
        }
        launchSuffixRegex.matchEntire(cleaned)?.let { match ->
            val appQuery = cleanExtractedEntity(match.groupValues[1])
            if (appQuery.isNotEmpty()) return ThiaIntent.LaunchApp(appQuery)
        }

        if (greetingRegex.matches(cleaned)) return ThiaIntent.Greeting
        if (helpRegex.matches(cleaned)) return ThiaIntent.Help

        return null
    }

    /**
     * Token-based semantic scoring: strips filler words, checks action + object synonyms in ANY word
     * order, and handles mispronunciations via fuzzy token similarity.
     */
    private fun scoreTokenMeaning(cleaned: String): ParsedIntentResult? {
        val allTokens = cleaned.split(" ").filter { it.isNotBlank() }
        if (allTokens.isEmpty()) return null

        val coreTokens = allTokens.filter { it !in fillerWords }
        if (coreTokens.isEmpty()) return null

        val flashScore = tokenMatchScore(coreTokens, synFlashlightObj)
        val onScore = tokenMatchScore(coreTokens, synOnAction)
        val offScore = tokenMatchScore(coreTokens, synOffAction)
        val lockScore = tokenMatchScore(coreTokens, synLockVerb)
        val screenScore = tokenMatchScore(coreTokens, synScreenObj)
        val volumeScore = tokenMatchScore(coreTokens, synVolumeObj)
        val upScore = tokenMatchScore(coreTokens, synUpAction)
        val downScore = tokenMatchScore(coreTokens, synDownAction)
        val callScore = tokenMatchScore(coreTokens, synCallAction)
        val openScore = tokenMatchScore(coreTokens, synOpenAction)
        val musicScore = tokenMatchScore(coreTokens, synMusicObj)
        val playScore = tokenMatchScore(coreTokens, synPlayAction)
        val pauseScore = tokenMatchScore(coreTokens, synPauseAction)
        val nextScore = tokenMatchScore(coreTokens, synNextAction)
        val prevScore = tokenMatchScore(coreTokens, synPrevAction)

        data class CandidateScore(val intent: ThiaIntent, val score: Double)
        val scored = mutableListOf<CandidateScore>()

        // Flashlight ON / OFF (any word order: "batti jala do", "light zara on please")
        if (flashScore >= 0.72) {
            if (offScore >= 0.72) {
                scored += CandidateScore(ThiaIntent.SetFlashlight(false), (flashScore + offScore) / 2.0)
            } else if (onScore >= 0.72) {
                scored += CandidateScore(ThiaIntent.SetFlashlight(true), (flashScore + onScore) / 2.0)
            } else if (coreTokens.size <= 2) {
                // Mentioned "torch" / "batti" alone or with fuzzy noise -> medium confirmation
                scored += CandidateScore(ThiaIntent.SetFlashlight(true), flashScore * 0.68)
            }
        }

        // Lock Screen / Wake Screen ("phone band karo", "display band", "taala lagao screen ko")
        if (screenScore >= 0.72 && lockScore >= 0.72) {
            val score = if (coreTokens.contains("phone") && coreTokens.contains("band")) 0.90 else (screenScore + lockScore) / 2.0
            scored += CandidateScore(ThiaIntent.LockScreen, score)
        } else if (screenScore >= 0.75 && onScore >= 0.75) {
            scored += CandidateScore(ThiaIntent.WakeScreen, (screenScore + onScore) / 2.0)
        }

        // Volume Up / Down ("awaaz badhao", "sound increase", "thoda tez", "awaaz kam")
        if (volumeScore >= 0.72 && upScore >= 0.72) {
            scored += CandidateScore(ThiaIntent.VolumeUp, (volumeScore + upScore) / 2.0)
        } else if (volumeScore >= 0.72 && downScore >= 0.72) {
            scored += CandidateScore(ThiaIntent.VolumeDown, (volumeScore + downScore) / 2.0)
        } else if (coreTokens.size <= 2 && upScore >= 0.85 && (coreTokens.contains("louder") || coreTokens.contains("tez"))) {
            scored += CandidateScore(ThiaIntent.VolumeUp, 0.86)
        } else if (coreTokens.size <= 2 && downScore >= 0.85 && (coreTokens.contains("quieter") || coreTokens.contains("softer"))) {
            scored += CandidateScore(ThiaIntent.VolumeDown, 0.86)
        }

        // Music Controls in any order ("gaana lagao", "song chalao", "music baja", "roko gaana", "agla gaana")
        if (musicScore >= 0.74 && pauseScore >= 0.74) {
            scored += CandidateScore(ThiaIntent.PauseMusic, (musicScore + pauseScore) / 2.0)
        } else if (musicScore >= 0.74 && nextScore >= 0.74) {
            scored += CandidateScore(ThiaIntent.NextTrack, (musicScore + nextScore) / 2.0)
        } else if (musicScore >= 0.74 && prevScore >= 0.74) {
            scored += CandidateScore(ThiaIntent.PreviousTrack, (musicScore + prevScore) / 2.0)
        } else if (musicScore >= 0.74 && playScore >= 0.74) {
            val extraWords = coreTokens.filter {
                tokenSimilarity(it, synMusicObj) < 0.72 && tokenSimilarity(it, synPlayAction) < 0.72
            }
            if (extraWords.isEmpty()) {
                scored += CandidateScore(ThiaIntent.ResumeMusic, (musicScore + playScore) / 2.0)
            } else {
                val query = extraWords.joinToString(" ")
                scored += CandidateScore(ThiaIntent.PlaySong(query), 0.84)
            }
        } else if (playScore >= 0.85 && coreTokens.size >= 2) {
            // e.g. "sunao believer", "bajao kesariya", "chalao arijit singh"
            val songWords = coreTokens.filter { tokenSimilarity(it, synPlayAction) < 0.75 }
            if (songWords.isNotEmpty() && !coreTokens.any { it in synCallAction || it in synOpenAction }) {
                scored += CandidateScore(ThiaIntent.PlaySong(songWords.joinToString(" ")), 0.80)
            }
        }

        // Call Contact in any word order ("mom ko phone lagao", "baat karao rahul", "ring mom")
        if (callScore >= 0.76 && coreTokens.size >= 2 && !(screenScore >= 0.72 && (lockScore >= 0.72 || offScore >= 0.72))) {
            val nonCallWords = coreTokens.filter { tokenSimilarity(it, synCallAction) < 0.74 }
            if (nonCallWords.isNotEmpty() && !coreTokens.any { it in synMusicObj || it in synFlashlightObj }) {
                val contactQuery = nonCallWords.joinToString(" ")
                scored += CandidateScore(ThiaIntent.CallContact(contactQuery), 0.82)
            }
        }

        // Open App in any word order ("chalu karo whatsapp", "youtube chalao", "launch kar instagram")
        val hasDeviceKeyword = flashScore >= 0.70 || volumeScore >= 0.70 || musicScore >= 0.70 ||
            screenScore >= 0.70 || coreTokens.any { it in setOf("wifi", "bluetooth", "location", "gps", "dnd", "brightness") }
        if (!hasDeviceKeyword && coreTokens.size >= 2 && (openScore >= 0.76 || (onScore >= 0.90 && "on" in coreTokens))) {
            val appWords = coreTokens.filter {
                tokenSimilarity(it, synOpenAction) < 0.74 && it != "app" && it != "on"
            }
            if (appWords.isNotEmpty()) {
                val appQuery = appWords.joinToString(" ")
                scored += CandidateScore(ThiaIntent.LaunchApp(appQuery), 0.82)
            }
        }

        val best = scored.maxByOrNull { it.score } ?: return null
        val confidence = when {
            best.score >= 0.78 -> IntentConfidence.HIGH
            best.score >= 0.54 -> IntentConfidence.MEDIUM
            else -> return null
        }

        return ParsedIntentResult(
            intent = best.intent,
            confidence = confidence,
            actionSummaryEn = describeAction(best.intent, hindi = false),
            actionSummaryHi = describeAction(best.intent, hindi = true),
            canonicalCommand = canonicalCommandFor(best.intent)
        )
    }

    private fun cleanExtractedEntity(raw: String): String {
        val leadingFillers = setOf("please", "plz", "kindly", "zara", "jara", "abhi", "jaldi", "mera", "meri", "mere")
        val trailingFillers = setOf("please", "plz", "kindly", "na", "yaar", "yar")
        val parts = raw.trim().split(" ").filter { it.isNotBlank() }.toMutableList()
        while (parts.size > 1 && parts.first() in leadingFillers) parts.removeAt(0)
        while (parts.size > 1 && parts.last() in trailingFillers) parts.removeAt(parts.lastIndex)
        return parts.joinToString(" ")
    }

    private fun tokenMatchScore(tokens: List<String>, synonyms: Set<String>): Double {
        var best = 0.0
        for (token in tokens) {
            val s = tokenSimilarity(token, synonyms)
            if (s > best) best = s
        }
        return best
    }

    private fun tokenSimilarity(token: String, synonyms: Set<String>): Double {
        if (token in synonyms) return 1.0
        var best = 0.0
        for (syn in synonyms) {
            val len = max(token.length, syn.length)
            if (len < 3) continue
            val dist = FuzzyMatcher.levenshteinDistance(token, syn)
            val sim = 1.0 - (dist.toDouble() / len)
            if (sim > best) best = sim
        }
        return best
    }

    private fun parseTimerIntent(cleaned: String): ThiaIntent.SetTimer? {
        if (!cleaned.contains("timer")) return null
        val match = timerRegex.matchEntire(cleaned) ?: return null
        val amount = (match.groupValues[1].ifEmpty { match.groupValues[3] }).toIntOrNull() ?: return null
        val unit = match.groupValues[2].ifEmpty { match.groupValues[4] }
        val seconds = when {
            unit.startsWith("hour") || unit == "hr" -> amount * 3600
            unit.startsWith("sec") -> amount
            else -> amount * 60
        }.coerceAtLeast(1)
        return ThiaIntent.SetTimer(durationSeconds = seconds)
    }

    private fun parseAlarmIntent(cleaned: String): ThiaIntent.SetAlarm? {
        if (!cleaned.contains("alarm")) return null
        val match = alarmRegex.matchEntire(cleaned) ?: return null
        val rawHour = (match.groupValues[1].ifEmpty { match.groupValues[6] }).toIntOrNull() ?: return null
        val rawMin = (match.groupValues[2].ifEmpty { match.groupValues[3] }.ifEmpty { match.groupValues[7] })
            .toIntOrNull() ?: 0
        val meridiem = listOf(match.groupValues[4], match.groupValues[5], match.groupValues[8])
            .firstOrNull { it == "am" || it == "pm" }

        val hour24 = when {
            meridiem == "pm" && rawHour in 1..11 -> rawHour + 12
            meridiem == "am" && rawHour == 12 -> 0
            else -> rawHour.coerceIn(0, 23)
        }
        return ThiaIntent.SetAlarm(hour24 = hour24, minute = rawMin.coerceIn(0, 59))
    }

    private fun parseConfirmationChoice(text: String): ThiaIntent? {
        return when {
            text.contains("first") || text == "1" || text == "ek" || text.contains("number 1") || text == "yes" || text == "haan" ->
                ThiaIntent.ConfirmSelection(0)
            text.contains("second") || text == "2" || text == "do" || text.contains("number 2") ->
                ThiaIntent.ConfirmSelection(1)
            text.contains("third") || text == "3" || text == "teen" || text.contains("number 3") ->
                ThiaIntent.ConfirmSelection(2)
            else -> null
        }
    }

    private fun fuzzyCommandFallback(cleaned: String): ThiaIntent? {
        val phrases: List<Pair<String, ThiaIntent>> = listOf(
            "nothing" to ThiaIntent.DismissWake,
            "turn on flashlight" to ThiaIntent.SetFlashlight(true),
            "turn off flashlight" to ThiaIntent.SetFlashlight(false),
            "torch on" to ThiaIntent.SetFlashlight(true),
            "torch off" to ThiaIntent.SetFlashlight(false),
            "what time is it" to ThiaIntent.TellTime,
            "what is the date" to ThiaIntent.TellDate,
            "battery level" to ThiaIntent.TellBattery,
            "lock screen" to ThiaIntent.LockScreen,
            "wake up screen" to ThiaIntent.WakeScreen,
            "open power menu" to ThiaIntent.OpenPowerMenu,
            "go to home screen" to ThiaIntent.GoHome,
            "open recent apps" to ThiaIntent.OpenRecents,
            "play my liked songs" to ThiaIntent.PlayLikedSongs,
            "like this song" to ThiaIntent.LikeCurrentSong,
            "pause music" to ThiaIntent.PauseMusic,
            "resume music" to ThiaIntent.ResumeMusic,
            "next song" to ThiaIntent.NextTrack,
            "previous song" to ThiaIntent.PreviousTrack,
            "volume up" to ThiaIntent.VolumeUp,
            "volume down" to ThiaIntent.VolumeDown
        )

        val best = FuzzyMatcher.findMatches(
            query = cleaned,
            candidates = phrases,
            labelSelector = { it.first },
            threshold = 0.72
        ).firstOrNull()

        return best?.item?.second
    }

    fun describeAction(intent: ThiaIntent, hindi: Boolean): String {
        return when (intent) {
            is ThiaIntent.SetFlashlight -> if (intent.enabled) {
                if (hindi) "flashlight on" else "turn on the flashlight"
            } else {
                if (hindi) "flashlight off" else "turn off the flashlight"
            }
            ThiaIntent.LockScreen -> if (hindi) "screen lock" else "lock the screen"
            ThiaIntent.WakeScreen -> if (hindi) "screen on" else "wake the screen"
            ThiaIntent.VolumeUp -> if (hindi) "volume badhana" else "turn the volume up"
            ThiaIntent.VolumeDown -> if (hindi) "volume kam karna" else "turn the volume down"
            ThiaIntent.MuteVolume -> if (hindi) "volume mute" else "mute volume"
            ThiaIntent.PauseMusic -> if (hindi) "music pause" else "pause the music"
            ThiaIntent.ResumeMusic -> if (hindi) "music chalana" else "play music"
            ThiaIntent.NextTrack -> if (hindi) "agla gaana" else "skip to the next song"
            ThiaIntent.PreviousTrack -> if (hindi) "pichla gaana" else "play the previous song"
            ThiaIntent.TellTime -> if (hindi) "time batana" else "check the time"
            ThiaIntent.TellDate -> if (hindi) "date batana" else "check today's date"
            ThiaIntent.TellBattery -> if (hindi) "battery check" else "check battery level"
            is ThiaIntent.LaunchApp -> if (hindi) "${intent.appQuery} kholna" else "open ${intent.appQuery}"
            is ThiaIntent.CallContact -> if (hindi) "${intent.contactQuery} ko call" else "call ${intent.contactQuery}"
            is ThiaIntent.PlaySong -> if (hindi) "${intent.songQuery} bajana" else "play ${intent.songQuery}"
            else -> if (hindi) "yeh command" else "run that command"
        }
    }

    fun canonicalCommandFor(intent: ThiaIntent): String {
        return when (intent) {
            ThiaIntent.TellTime -> "what time is it"
            ThiaIntent.TellDate -> "what is the date"
            ThiaIntent.TellBattery -> "battery percentage"
            is ThiaIntent.SetFlashlight -> if (intent.enabled) "turn on flashlight" else "turn off flashlight"
            is ThiaIntent.CallContact -> "call ${intent.contactQuery}"
            ThiaIntent.LockScreen -> "lock screen"
            ThiaIntent.WakeScreen -> "wake screen"
            ThiaIntent.GoHome -> "go to home screen"
            ThiaIntent.OpenRecents -> "open recent apps"
            ThiaIntent.CloseCurrentApp -> "close this app"
            is ThiaIntent.LaunchApp -> "open ${intent.appQuery}"
            is ThiaIntent.OpenSystemSettings -> "open ${intent.target.label.lowercase()} settings"
            is ThiaIntent.AdjustBrightness -> when (intent.action) {
                BrightnessAction.UP -> "increase brightness"
                BrightnessAction.DOWN -> "decrease brightness"
                BrightnessAction.SET -> "set brightness to ${intent.targetPercent ?: 50} percent"
            }
            is ThiaIntent.SetAlarm -> "set alarm for ${intent.hour24}:${"%02d".format(intent.minute)}"
            is ThiaIntent.SetTimer -> "set timer for ${intent.durationSeconds} seconds"
            is ThiaIntent.SetDoNotDisturb -> if (intent.enabled) "turn on do not disturb" else "turn off do not disturb"
            is ThiaIntent.PlaySong -> "play ${intent.songQuery}"
            ThiaIntent.PlayLikedSongs -> "play my liked songs"
            is ThiaIntent.PlayPlaylist -> "play playlist ${intent.playlistQuery}"
            ThiaIntent.PauseMusic -> "pause music"
            ThiaIntent.ResumeMusic -> "resume music"
            ThiaIntent.NextTrack -> "next song"
            ThiaIntent.PreviousTrack -> "previous song"
            ThiaIntent.VolumeUp -> "volume up"
            ThiaIntent.VolumeDown -> "volume down"
            ThiaIntent.MuteVolume -> "mute volume"
            ThiaIntent.LikeCurrentSong -> "like this song"
            ThiaIntent.UnlikeCurrentSong -> "unlike this song"
            ThiaIntent.OpenPowerMenu -> "open power menu"
            ThiaIntent.Help -> "help"
            else -> ""
        }
    }
}
