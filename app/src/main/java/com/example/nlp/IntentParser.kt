package com.example.nlp

/**
 * Rule-based offline intent parser upgraded for Indian English, Hinglish, and Hindi.
 * Uses [IndianTextNormalizer] + contextual regex rules + [FuzzyMatcher] fallbacks.
 * Runs 100% locally with zero internet dependency.
 */
object IntentParser {

    // Strip optional leading wake phrases ("Thia", "Hey Thia", "Ok Thia", plus legacy "Jarvis")
    private val wakePrefixRegex = Regex(
        "^(hey\\s+thia|ok\\s+thia|hi\\s+thia|hello\\s+thia|thia|thea|tia|hey\\s+jarvis|jarvis)[,\\s]*"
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
        ".*\\b(turn on|switch on|enable|start|open)\\s+(the\\s+)?(flashlight|torch|light)\\b.*|.*\\b(flashlight|torch)\\s+(on|on karo)\\b.*"
    )
    private val flashlightOffRegex = Regex(
        ".*\\b(turn off|switch off|disable|stop|close|shut off)\\s+(the\\s+)?(flashlight|torch|light)\\b.*|.*\\b(flashlight|torch)\\s+(off|off karo)\\b.*"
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
    private val lockScreenRegex = Regex(".*\\b(lock screen|lock the screen|lock phone|lock my phone|turn off screen|turn off the screen|screen off|sleep screen|go to sleep|phone lock karo)\\b.*")
    private val wakeScreenRegex = Regex(".*\\b(wake up|turn on screen|turn on the screen|screen on|wake screen|wake the screen)\\b.*")
    private val powerMenuRegex = Regex(".*\\b(power menu|open power menu|show power menu|shutdown menu|restart menu|turn off phone|shut down phone)\\b.*")

    // 9. Phone Call (English + Hinglish: "call mom", "mom ko call karo")
    private val callPrefixRegex = Regex("^(?:please\\s+)?(?:call|dial|phone|ring)\\s+(.+)$")
    private val callHinglishRegex = Regex("^(.+?)\\s+(?:ko\\s+)?(?:call|phone|ring)(?:\\s+karo|\\s+kar do|\\s+kar|\\s+lagao)?$")

    // 10. Smart App Launcher (English + Hinglish: "open whatsapp", "youtube kholo", "chrome open kar")
    private val launchPrefixRegex = Regex("^(?:please\\s+)?(?:open|launch|start|run)\\s+(?:the\\s+)?(.+?)(?:\\s+app)?$")
    private val launchSuffixRegex = Regex("^(?:please\\s+)?(?:mera\\s+|meri\\s+)?(.+?)\\s+(?:kholo|open kar|open karo|open kar do|launch kar|launch karo|start karo)$")

    // 11. Music Controls (English + Hinglish)
    private val playLikedRegex = Regex(".*\\b(play|start)\\s+(my\\s+)?(liked|like|favorite|favourite|hearted)\\s*(songs|song|music|tracks)?\\b.*")
    private val playPlaylistRegex = Regex("^(?:please\\s+)?(?:play|start)\\s+(?:the\\s+|my\\s+)?playlist\\s+(.+)$")
    private val playSongRegex = Regex("^(?:please\\s+)?play\\s+(.+)$")
    private val pauseMusicRegex = Regex(".*\\b(pause|pause music|pause song|stop music|stop playing|stop song|song pause|music pause)\\b.*")
    private val resumeMusicRegex = Regex("^(?:please\\s+)?(resume|resume music|resume song|continue|continue playing|play music|play song|unpause|play)$")
    private val nextTrackRegex = Regex(".*\\b(next|next song|next track|skip|skip song|skip track)\\b.*")
    private val prevTrackRegex = Regex(".*\\b(previous|previous song|previous track|last song|go back|back track)\\b.*")
    private val volumeUpRegex = Regex(".*\\b(volume up|volume badhao|turn up|increase volume|louder|raise volume|more volume|volume full)\\b.*")
    private val volumeDownRegex = Regex(".*\\b(volume down|volume kam karo|turn down|decrease volume|quieter|lower volume|softer|less volume)\\b.*")
    private val muteRegex = Regex(".*\\b(mute|mute volume|silence volume|volume zero|volume 0)\\b.*")
    private val likeSongRegex = Regex(".*\\b(like this|like this song|like song|favorite this|favourite this|add to liked|heart this)\\b.*")
    private val unlikeSongRegex = Regex(".*\\b(unlike this|unlike song|remove from liked|unfavorite)\\b.*")

    private val helpRegex = Regex(".*\\b(what can you do|help|commands|capabilities|kya kar sakti ho)\\b.*")
    private val cancelRegex = Regex("^(cancel|never mind|nevermind|stop|abort|no|nothing|kuch nahi|chhodo|rehnedo)$")

    /**
     * Parses raw spoken text into a strongly-typed [JarvisIntent].
     * Always checks accidental wake dismissal ("nothing" / "kuch nahi") first!
     */
    fun parse(rawInput: String, expectingConfirmation: Boolean = false): JarvisIntent {
        val normalized = IndianTextNormalizer.normalize(rawInput)
        val cleaned = normalized.replace(wakePrefixRegex, "").trim()
        if (cleaned.isEmpty()) return JarvisIntent.DismissWake

        // 0. Pending confirmation follow-ups ("one", "two", "cancel")
        if (expectingConfirmation) {
            parseConfirmationChoice(cleaned)?.let { return it }
            if (cancelRegex.matches(cleaned)) return JarvisIntent.CancelPendingAction
        }

        // 1. Accidental wake-up dismissal ("nothing", "kuch nahi", "never mind")
        if (dismissRegex.matches(cleaned)) return JarvisIntent.DismissWake

        // 2. Context-aware repeat follow-up ("a bit more", "thoda aur")
        if (repeatFollowUpRegex.matches(cleaned)) return JarvisIntent.RepeatLastAction

        // 3. Flashlight
        if (flashlightOnRegex.matches(cleaned)) return JarvisIntent.SetFlashlight(true)
        if (flashlightOffRegex.matches(cleaned)) return JarvisIntent.SetFlashlight(false)

        // 4. Time / Date / Battery
        if (timeRegex.matches(cleaned)) return JarvisIntent.TellTime
        if (dateRegex.matches(cleaned)) return JarvisIntent.TellDate
        if (batteryRegex.matches(cleaned)) return JarvisIntent.TellBattery

        // 5. Power Menu, Navigation & Screen Control
        if (powerMenuRegex.matches(cleaned)) return JarvisIntent.OpenPowerMenu
        if (goHomeRegex.matches(cleaned)) return JarvisIntent.GoHome
        if (recentsRegex.matches(cleaned)) return JarvisIntent.OpenRecents
        if (closeAppRegex.matches(cleaned)) return JarvisIntent.CloseCurrentApp
        if (lockScreenRegex.matches(cleaned)) return JarvisIntent.LockScreen
        if (wakeScreenRegex.matches(cleaned)) return JarvisIntent.WakeScreen

        // 6. Brightness & Do Not Disturb
        brightnessPercentRegex.matchEntire(cleaned)?.let { m ->
            val pct = m.groupValues[1].toIntOrNull()?.coerceIn(5, 100)
            if (pct != null) return JarvisIntent.AdjustBrightness(BrightnessAction.SET, pct)
        }
        if (brightnessUpRegex.matches(cleaned)) return JarvisIntent.AdjustBrightness(BrightnessAction.UP)
        if (brightnessDownRegex.matches(cleaned)) return JarvisIntent.AdjustBrightness(BrightnessAction.DOWN)

        if (dndOnRegex.matches(cleaned)) return JarvisIntent.SetDoNotDisturb(true)
        if (dndOffRegex.matches(cleaned)) return JarvisIntent.SetDoNotDisturb(false)

        // 7. System Settings Shortcuts (before generic LaunchApp so "open wifi settings" / "bluetooth on karo" hits official settings!)
        if (wifiSettingsRegex.matches(cleaned)) return JarvisIntent.OpenSystemSettings(SettingsTarget.WIFI)
        if (bluetoothSettingsRegex.matches(cleaned)) return JarvisIntent.OpenSystemSettings(SettingsTarget.BLUETOOTH)
        if (locationSettingsRegex.matches(cleaned)) return JarvisIntent.OpenSystemSettings(SettingsTarget.LOCATION)
        if (displaySettingsRegex.matches(cleaned)) return JarvisIntent.OpenSystemSettings(SettingsTarget.DISPLAY)
        if (appSettingsRegex.matches(cleaned)) return JarvisIntent.OpenSystemSettings(SettingsTarget.APPS)
        if (notificationSettingsRegex.matches(cleaned)) return JarvisIntent.OpenSystemSettings(SettingsTarget.NOTIFICATIONS)
        if (mainSettingsRegex.matches(cleaned)) return JarvisIntent.OpenSystemSettings(SettingsTarget.MAIN)

        // 8. Timers & Alarms
        parseTimerIntent(cleaned)?.let { return it }
        parseAlarmIntent(cleaned)?.let { return it }

        // 9. Phone Call (English & Hinglish)
        callPrefixRegex.matchEntire(cleaned)?.let { match ->
            val target = match.groupValues[1].trim()
            if (target.isNotEmpty()) return JarvisIntent.CallContact(target)
        }
        callHinglishRegex.matchEntire(cleaned)?.let { match ->
            val target = match.groupValues[1].trim()
            if (target.isNotEmpty() && !target.contains("alarm") && !target.contains("timer")) {
                return JarvisIntent.CallContact(target)
            }
        }

        // 10. Music Controls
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

        // 11. Smart Application Launcher ("open whatsapp", "youtube kholo", "chrome open kar")
        launchPrefixRegex.matchEntire(cleaned)?.let { match ->
            val appQuery = match.groupValues[1].trim()
            if (appQuery.isNotEmpty()) return JarvisIntent.LaunchApp(appQuery)
        }
        launchSuffixRegex.matchEntire(cleaned)?.let { match ->
            val appQuery = match.groupValues[1].trim()
            if (appQuery.isNotEmpty()) return JarvisIntent.LaunchApp(appQuery)
        }

        if (greetingRegex.matches(cleaned)) return JarvisIntent.Greeting
        if (helpRegex.matches(cleaned)) return JarvisIntent.Help

        // 12. Fuzzy fallback for short commands with minor ASR quirks
        return fuzzyCommandFallback(cleaned) ?: JarvisIntent.Unknown(rawInput)
    }

    private fun parseTimerIntent(cleaned: String): JarvisIntent.SetTimer? {
        if (!cleaned.contains("timer")) return null
        val match = timerRegex.matchEntire(cleaned) ?: return null
        val amount = (match.groupValues[1].ifEmpty { match.groupValues[3] }).toIntOrNull() ?: return null
        val unit = match.groupValues[2].ifEmpty { match.groupValues[4] }
        val seconds = when {
            unit.startsWith("hour") || unit == "hr" -> amount * 3600
            unit.startsWith("sec") -> amount
            else -> amount * 60 // default minutes
        }.coerceAtLeast(1)
        return JarvisIntent.SetTimer(durationSeconds = seconds)
    }

    private fun parseAlarmIntent(cleaned: String): JarvisIntent.SetAlarm? {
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
        return JarvisIntent.SetAlarm(hour24 = hour24, minute = rawMin.coerceIn(0, 59))
    }

    private fun parseConfirmationChoice(text: String): JarvisIntent? {
        return when {
            text.contains("first") || text == "1" || text == "ek" || text.contains("number 1") || text == "yes" || text == "haan" ->
                JarvisIntent.ConfirmSelection(0)
            text.contains("second") || text == "2" || text == "do" || text.contains("number 2") ->
                JarvisIntent.ConfirmSelection(1)
            text.contains("third") || text == "3" || text == "teen" || text.contains("number 3") ->
                JarvisIntent.ConfirmSelection(2)
            else -> null
        }
    }

    private fun fuzzyCommandFallback(cleaned: String): JarvisIntent? {
        val phrases: List<Pair<String, JarvisIntent>> = listOf(
            "nothing" to JarvisIntent.DismissWake,
            "turn on flashlight" to JarvisIntent.SetFlashlight(true),
            "turn off flashlight" to JarvisIntent.SetFlashlight(false),
            "what time is it" to JarvisIntent.TellTime,
            "what is the date" to JarvisIntent.TellDate,
            "battery level" to JarvisIntent.TellBattery,
            "lock screen" to JarvisIntent.LockScreen,
            "wake up screen" to JarvisIntent.WakeScreen,
            "open power menu" to JarvisIntent.OpenPowerMenu,
            "go to home screen" to JarvisIntent.GoHome,
            "open recent apps" to JarvisIntent.OpenRecents,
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
            threshold = 0.76
        ).firstOrNull()

        return best?.item?.second
    }
}
