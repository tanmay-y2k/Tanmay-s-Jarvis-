package com.example.nlp

enum class SettingsTarget(val label: String) {
    WIFI("Wi-Fi"),
    BLUETOOTH("Bluetooth"),
    LOCATION("Location"),
    DISPLAY("Display"),
    APPS("Apps"),
    NOTIFICATIONS("Notifications"),
    MAIN("Settings")
}

enum class BrightnessAction {
    UP,
    DOWN,
    SET
}

enum class IntentConfidence {
    HIGH,
    MEDIUM,
    LOW
}

data class ParsedIntentResult(
    val intent: ThiaIntent,
    val confidence: IntentConfidence,
    val actionSummaryEn: String = "",
    val actionSummaryHi: String = "",
    val canonicalCommand: String = ""
)

/**
 * Strongly-typed representation of every command Thia (Tanmay's Hands-free Intelligent Assistant)
 * understands in Indian English, Hinglish, and Hindi, plus the optional hybrid AskAi intent.
 */
sealed class ThiaIntent {
    // 0. Accidental Wake-Up Dismissal ("nothing", "kuch nahi", "never mind")
    data object DismissWake : ThiaIntent()

    // 1. Device Status
    data object TellTime : ThiaIntent()
    data object TellDate : ThiaIntent()
    data object TellBattery : ThiaIntent()

    // 2. Flashlight
    data class SetFlashlight(val enabled: Boolean) : ThiaIntent()

    // 3. Phone Calls
    data class CallContact(val contactQuery: String) : ThiaIntent()

    // 4. Screen & Navigation Controls
    data object LockScreen : ThiaIntent()
    data object WakeScreen : ThiaIntent()
    data object GoHome : ThiaIntent()
    data object OpenRecents : ThiaIntent()
    data object CloseCurrentApp : ThiaIntent()

    // 5. Smart Application Launcher
    data class LaunchApp(val appQuery: String) : ThiaIntent()

    // 6. Official System Settings, Brightness, Alarms, Timers & DND
    data class OpenSystemSettings(val target: SettingsTarget) : ThiaIntent()
    data class AdjustBrightness(
        val action: BrightnessAction,
        val targetPercent: Int? = null
    ) : ThiaIntent()
    data class SetAlarm(
        val hour24: Int,
        val minute: Int,
        val label: String? = null
    ) : ThiaIntent()
    data class SetTimer(
        val durationSeconds: Int,
        val label: String? = null
    ) : ThiaIntent()
    data class SetDoNotDisturb(val enabled: Boolean) : ThiaIntent()

    // 7. Built-In MP3 Player Controls
    data class PlaySong(val songQuery: String) : ThiaIntent()
    data object PlayLikedSongs : ThiaIntent()
    data class PlayPlaylist(val playlistQuery: String) : ThiaIntent()
    data object PauseMusic : ThiaIntent()
    data object ResumeMusic : ThiaIntent()
    data object NextTrack : ThiaIntent()
    data object PreviousTrack : ThiaIntent()
    data object VolumeUp : ThiaIntent()
    data object VolumeDown : ThiaIntent()
    data object MuteVolume : ThiaIntent()
    data object LikeCurrentSong : ThiaIntent()
    data object UnlikeCurrentSong : ThiaIntent()

    // 8. Optional Accessibility Power Menu
    data object OpenPowerMenu : ThiaIntent()

    // 9. Conversational Follow-Ups & Confirmation
    data class ConfirmSelection(val index: Int) : ThiaIntent()
    data object CancelPendingAction : ThiaIntent()
    data object RepeatLastAction : ThiaIntent()
    data object Greeting : ThiaIntent()

    // 10. Hybrid Online Knowledge Fallback (used ONLY when offline parser fails on a question)
    data class AskAi(val question: String) : ThiaIntent()

    // 11. Assistant Utility
    data object Help : ThiaIntent()
    data class Unknown(val rawText: String) : ThiaIntent()
}
