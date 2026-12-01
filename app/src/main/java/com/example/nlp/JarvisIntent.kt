package com.example.nlp

/**
 * Strongly-typed representation of every offline command Jarvis understands.
 * Produced deterministically by [IntentParser] from raw Vosk speech text.
 */
sealed class JarvisIntent {
    // 1. Device Status
    data object TellTime : JarvisIntent()
    data object TellDate : JarvisIntent()
    data object TellBattery : JarvisIntent()

    // 2. Flashlight
    data class SetFlashlight(val enabled: Boolean) : JarvisIntent()

    // 3. Phone Calls
    data class CallContact(val contactQuery: String) : JarvisIntent()

    // 4. Screen Control
    data object LockScreen : JarvisIntent()
    data object WakeScreen : JarvisIntent()

    // 5. Built-In MP3 Player Controls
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

    // 6. Optional Accessibility Power Menu
    data object OpenPowerMenu : JarvisIntent()

    // 7. Confirmation / Follow-up (used when a contact name is ambiguous)
    data class ConfirmSelection(val index: Int) : JarvisIntent()
    data object CancelPendingAction : JarvisIntent()

    // 8. Assistant Utility
    data object Help : JarvisIntent()
    data class Unknown(val rawText: String) : JarvisIntent()
}
