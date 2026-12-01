package com.example.nlp

/**
 * Rule-based offline intent parser combining regex patterns with fuzzy command fallbacks.
 * Runs locally in microseconds with zero internet dependency.
 */
object IntentParser {

    // Strip optional leading wake phrases if the user spoke continuously ("Hey Jarvis turn on flashlight")
    private val wakePrefixRegex = Regex("^(hey\\s+jarvis|ok\\s+jarvis|hi\\s+jarvis|jarvis)[,\\s]*")

    // Core regex rules ordered from most specific to most general
    private val flashlightOnRegex = Regex(".*\\b(turn on|switch on|enable|start|open)\\s+(the\\s+)?(flashlight|flash light|torch|light)\\b.*|.*\\b(flashlight|flash light|torch)\\s+on\\b.*")
    private val flashlightOffRegex = Regex(".*\\b(turn off|switch off|disable|stop|close|shut off)\\s+(the\\s+)?(flashlight|flash light|torch|light)\\b.*|.*\\b(flashlight|flash light|torch)\\s+off\\b.*")

    private val timeRegex = Regex(".*\\b(what time|current time|tell me the time|time is it|what s the time)\\b.*|^time$")
    private val dateRegex = Regex(".*\\b(what date|what s the date|today s date|what day is|current date|tell me the date)\\b.*|^date$")
    private val batteryRegex = Regex(".*\\b(battery|charge level|how much power|power level|battery percentage)\\b.*")

    private val callRegex = Regex("^(?:please\\s+)?(?:call|dial|phone|ring)\\s+(.+)$")

    private val lockScreenRegex = Regex(".*\\b(lock screen|lock the screen|lock phone|lock my phone|turn off screen|turn off the screen|screen off|sleep screen|go to sleep)\\b.*")
    private val wakeScreenRegex = Regex(".*\\b(wake up|turn on screen|turn on the screen|screen on|wake screen|wake the screen)\\b.*")

    private val powerMenuRegex = Regex(".*\\b(power menu|open power menu|show power menu|shutdown menu|restart menu|turn off phone|shut down phone)\\b.*")

    private val playLikedRegex = Regex(".*\\b(play|start)\\s+(my\\s+)?(liked|like|favorite|favourite|hearted)\\s*(songs|music|tracks)?\\b.*")
    private val playPlaylistRegex = Regex("^(?:please\\s+)?(?:play|start)\\s+(?:the\\s+|my\\s+)?playlist\\s+(.+)$")
    private val playSongRegex = Regex("^(?:please\\s+)?play\\s+(.+)$")

    private val pauseMusicRegex = Regex(".*\\b(pause|pause music|pause song|stop music|stop playing|stop song)\\b.*")
    private val resumeMusicRegex = Regex("^(?:please\\s+)?(resume|resume music|resume song|continue|continue playing|play music|unpause|play)$")
    private val nextTrackRegex = Regex(".*\\b(next|next song|next track|skip|skip song|skip track)\\b.*")
    private val prevTrackRegex = Regex(".*\\b(previous|previous song|previous track|last song|go back|back track)\\b.*")

    private val volumeUpRegex = Regex(".*\\b(volume up|turn up|increase volume|louder|raise volume|more volume)\\b.*")
    private val volumeDownRegex = Regex(".*\\b(volume down|turn down|decrease volume|quieter|lower volume|softer|less volume)\\b.*")
    private val muteRegex = Regex(".*\\b(mute|mute volume|silence volume)\\b.*")

    private val likeSongRegex = Regex(".*\\b(like this|like this song|like song|favorite this|favourite this|add to liked|heart this)\\b.*")
    private val unlikeSongRegex = Regex(".*\\b(unlike this|unlike song|remove from liked|unfavorite)\\b.*")

    private val helpRegex = Regex(".*\\b(what can you do|help|commands|capabilities)\\b.*")
    private val cancelRegex = Regex("^(cancel|never mind|nevermind|stop|abort|no)$")

    /**
     * Parses spoken text into a [JarvisIntent].
     * If [expectingConfirmation] is true (e.g., disambiguating a contact call), spoken ordinals
     * like "one", "first", "two", "second", or "cancel" are prioritized.
     */
    fun parse(rawInput: String, expectingConfirmation: Boolean = false): JarvisIntent {
        val cleaned = FuzzyMatcher.normalize(rawInput).replace(wakePrefixRegex, "").trim()
        if (cleaned.isEmpty()) return JarvisIntent.Unknown(rawInput)

        // Handle pending confirmation follow-ups first
        if (expectingConfirmation) {
            parseConfirmationChoice(cleaned)?.let { return it }
            if (cancelRegex.matches(cleaned)) return JarvisIntent.CancelPendingAction
        }

        // 1. Flashlight (check before generic "turn on/off" screen commands)
        if (flashlightOnRegex.matches(cleaned)) return JarvisIntent.SetFlashlight(true)
        if (flashlightOffRegex.matches(cleaned)) return JarvisIntent.SetFlashlight(false)

        // 2. Time / Date / Battery
        if (timeRegex.matches(cleaned)) return JarvisIntent.TellTime
        if (dateRegex.matches(cleaned)) return JarvisIntent.TellDate
        if (batteryRegex.matches(cleaned)) return JarvisIntent.TellBattery

        // 3. Power menu (Accessibility Service)
        if (powerMenuRegex.matches(cleaned)) return JarvisIntent.OpenPowerMenu

        // 4. Screen lock / wake
        if (lockScreenRegex.matches(cleaned)) return JarvisIntent.LockScreen
        if (wakeScreenRegex.matches(cleaned)) return JarvisIntent.WakeScreen

        // 5. Phone call
        callRegex.matchEntire(cleaned)?.let { match ->
            val target = match.groupValues[1].trim()
            if (target.isNotEmpty()) return JarvisIntent.CallContact(target)
        }

        // 6. Music controls (order matters: liked & playlist before generic "play [song]")
        if (unlikeSongRegex.matches(cleaned)) return JarvisIntent.UnlikeCurrentSong
        if (likeSongRegex.matches(cleaned)) return JarvisIntent.LikeCurrentSong
        if (playLikedRegex.matches(cleaned)) return JarvisIntent.PlayLikedSongs

        playPlaylistRegex.matchEntire(cleaned)?.let { match ->
            val playlistName = match.groupValues[1].trim()
            if (playlistName.isNotEmpty()) return JarvisIntent.PlayPlaylist(playlistName)
        }

        if (pauseMusicRegex.matches(cleaned)) return JarvisIntent.PauseMusic
        if (resumeMusicRegex.matches(cleaned)) return JarvisIntent.ResumeMusic
        if (nextTrackRegex.matches(cleaned)) return JarvisIntent.NextTrack
        if (prevTrackRegex.matches(cleaned)) return JarvisIntent.PreviousTrack
        if (volumeUpRegex.matches(cleaned)) return JarvisIntent.VolumeUp
        if (volumeDownRegex.matches(cleaned)) return JarvisIntent.VolumeDown
        if (muteRegex.matches(cleaned)) return JarvisIntent.MuteVolume

        playSongRegex.matchEntire(cleaned)?.let { match ->
            val songQuery = match.groupValues[1]
                .removePrefix("song ")
                .removePrefix("the song ")
                .removePrefix("track ")
                .trim()
            if (songQuery.isNotEmpty()) return JarvisIntent.PlaySong(songQuery)
        }

        if (helpRegex.matches(cleaned)) return JarvisIntent.Help

        // 7. Fuzzy fallback for short commands with minor Vosk transcription typos
        return fuzzyCommandFallback(cleaned) ?: JarvisIntent.Unknown(rawInput)
    }

    private fun parseConfirmationChoice(text: String): JarvisIntent? {
        return when {
            text.contains("first") || text == "one" || text == "1" || text.contains("number one") || text == "yes" ->
                JarvisIntent.ConfirmSelection(0)
            text.contains("second") || text == "two" || text == "2" || text.contains("number two") ->
                JarvisIntent.ConfirmSelection(1)
            text.contains("third") || text == "three" || text == "3" || text.contains("number three") ->
                JarvisIntent.ConfirmSelection(2)
            else -> null
        }
    }

    private fun fuzzyCommandFallback(cleaned: String): JarvisIntent? {
        val phrases: List<Pair<String, JarvisIntent>> = listOf(
            "turn on flashlight" to JarvisIntent.SetFlashlight(true),
            "turn off flashlight" to JarvisIntent.SetFlashlight(false),
            "what time is it" to JarvisIntent.TellTime,
            "what is the date" to JarvisIntent.TellDate,
            "battery level" to JarvisIntent.TellBattery,
            "lock screen" to JarvisIntent.LockScreen,
            "wake up screen" to JarvisIntent.WakeScreen,
            "open power menu" to JarvisIntent.OpenPowerMenu,
            "play my liked songs" to JarvisIntent.PlayLikedSongs,
            "like this song" to JarvisIntent.LikeCurrentSong,
            "pause music" to JarvisIntent.PauseMusic,
            "resume music" to JarvisIntent.ResumeMusic,
            "next song" to JarvisIntent.NextTrack,
            "previous song" to JarvisIntent.PreviousTrack,
            "volume up" to JarvisIntent.VolumeUp,
            "volume down" to JarvisIntent.VolumeDown
        )

        val best = FuzzyMatcher.findMatches(
            query = cleaned,
            candidates = phrases,
            labelSelector = { it.first },
            threshold = 0.74
        ).firstOrNull()

        return best?.item?.second
    }
}
