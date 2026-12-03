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
    val intent: JarvisIntent,
    val confidence: IntentConfidence,
    val actionSummaryEn: String = "",
    val actionSummaryHi: String = "",
    val canonicalCommand: String = ""
)

/**
 * Strongly-typed representation of every command Thia understands
 * in Indian English, Hinglish, and Hindi, plus the optional hybrid AskAi intent.
 */
sealed class JarvisIntent {
    // 0. Accidental Wake-Up Dismissal ("nothing", "kuch nahi", "never mind")
    data object DismissWake : JarvisIntent()

    // 1. Device Status
    data object TellTime : JarvisIntent()
    data object TellDate : JarvisIntent()
    data object TellBattery : JarvisIntent()

    // 2. Flashlight
    data class SetFlashlight(val enabled: Boolean) : JarvisIntent()

    // 3. Phone Calls
    data class CallContact(val contactQuery: String) : JarvisIntent()

    // 4. Screen & Navigation Controls
    data object LockScreen : JarvisIntent()
    data object WakeScreen : JarvisIntent()
    data object GoHome : JarvisIntent()
    data object OpenRecents : JarvisIntent()
    data object CloseCurrentApp : JarvisIntent()

    // 5. Smart Application Launcher
    data class LaunchApp(val appQuery: String) : JarvisIntent()

    // 6. Official System Settings, Brightness, Alarms, Timers & DND
    data class OpenSystemSettings(val target: SettingsTarget) : JarvisIntent()
    data class AdjustBrightness(
        val action: BrightnessAction,
        val targetPercent: Int? = null
    ) : JarvisIntent()
    data class SetAlarm(
        val hour24: Int,
        val minute: Int,
        val label: String? = null
    ) : JarvisIntent()
    data class SetTimer(
        val durationSeconds: Int,
        val label: String? = null
    ) : JarvisIntent()
    data class SetDoNotDisturb(val enabled: Boolean) : JarvisIntent()

    // 7. Built-In MP3 Player Controls
    data class PlaySong(val songQuery: String) : JarvisIntent()
    data object PlayLikedSongs : JarvisIntent()
    data class PlayPlaylist(val playlistQuery: String) : JarvisIntent()
    data object PauseMusic : JarvisIntent()
    data object ResumeMusic : JarvisIntent()
    data object NextTrack : JarvisIntent()
    data object PreviousTrack : JarvisIntent()
    data object VolumeUp : JarvisIntent()
    data object VolumeDown : JarvisIntent()
    data object MuteVolume : JarvisIntent()
    data object LikeCurrentSong : JarvisIntent()
    data object UnlikeCurrentSong : JarvisIntent()

    // 8. Optional Accessibility Power Menu
    data object OpenPowerMenu : JarvisIntent()

    // 9. Conversational Follow-Ups & Confirmation
    data class ConfirmSelection(val index: Int) : JarvisIntent()
    data object CancelPendingAction : JarvisIntent()
    data object RepeatLastAction : JarvisIntent()
    data object Greeting : JarvisIntent()

    // 10. Hybrid Online Knowledge Fallback (used ONLY when offline parser fails on a question)
    data class AskAi(val question: String) : JarvisIntent()

    // 11. Assistant Utility
    data object Help : JarvisIntent()
    data class Unknown(val rawText: String) : JarvisIntent()
}
