package com.example.system

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.PowerManager
import android.provider.ContactsContract
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.music.MusicController
import com.example.music.MusicRepository
import com.example.nlp.FuzzyMatcher
import com.example.nlp.IntentParser
import com.example.nlp.JarvisIntent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ContactEntry(
    val displayName: String,
    val phoneNumber: String
)

data class ExecutionResult(
    val spokenResponse: String,
    val expectFollowUp: Boolean = false
)

/**
 * Executes parsed [JarvisIntent] commands completely offline against Android system APIs:
 * - Time, date, battery status
 * - CameraManager flashlight torch
 * - ContactsContract fuzzy lookup + CALL_PHONE (with spoken ambiguity confirmation)
 * - DevicePolicyManager.lockNow() & PowerManager screen wake lock
 * - Media3 MusicController & Room MusicRepository
 * - Optional AccessibilityService power menu
 */
class DeviceCommandExecutor(
    private val context: Context,
    private val musicRepository: MusicRepository,
    private val musicController: MusicController
) {
    // Holds pending ambiguous contact choices when user says e.g. "call Alex" and multiple match
    private var pendingContactChoices: List<ContactEntry> = emptyList()
    private var pendingExpiresAtMs: Long = 0L

    fun hasPendingConfirmation(): Boolean {
        if (pendingContactChoices.isEmpty()) return false
        if (System.currentTimeMillis() > pendingExpiresAtMs) {
            pendingContactChoices = emptyList()
            return false
        }
        return true
    }

    /**
     * Parses raw text and executes the resulting command, logging it locally to Room.
     */
    suspend fun handleSpokenText(rawText: String): ExecutionResult {
        val intent = IntentParser.parse(rawText, expectingConfirmation = hasPendingConfirmation())
        val result = execute(intent)
        runCatching {
            musicRepository.logCommand(spoken = rawText, response = result.spokenResponse)
        }
        return result
    }

    suspend fun execute(intent: JarvisIntent): ExecutionResult {
        return when (intent) {
            JarvisIntent.TellTime -> ExecutionResult(getCurrentTimeReply())
            JarvisIntent.TellDate -> ExecutionResult(getCurrentDateReply())
            JarvisIntent.TellBattery -> ExecutionResult(getBatteryReply())
            is JarvisIntent.SetFlashlight -> ExecutionResult(toggleFlashlight(intent.enabled))
            is JarvisIntent.CallContact -> handleCallContact(intent.contactQuery)
            is JarvisIntent.ConfirmSelection -> handleConfirmContact(intent.index)
            JarvisIntent.CancelPendingAction -> {
                pendingContactChoices = emptyList()
                ExecutionResult("Okay, cancelled.")
            }
            JarvisIntent.LockScreen -> ExecutionResult(lockScreen())
            JarvisIntent.WakeScreen -> ExecutionResult(wakeScreen())
            is JarvisIntent.PlaySong -> ExecutionResult(playSongByQuery(intent.songQuery))
            JarvisIntent.PlayLikedSongs -> ExecutionResult(playLikedSongs())
            is JarvisIntent.PlayPlaylist -> ExecutionResult(playPlaylistByQuery(intent.playlistQuery))
            JarvisIntent.PauseMusic -> {
                musicController.pause()
                ExecutionResult("Music paused.")
            }
            JarvisIntent.ResumeMusic -> {
                val resumed = musicController.resume()
                if (resumed) ExecutionResult("Resuming music.")
                else {
                    val songs = musicRepository.getAllSongsOrScan()
                    if (songs.isNotEmpty()) {
                        musicController.playQueue(songs, 0)
                        ExecutionResult("Playing ${songs.first().title}.")
                    } else {
                        ExecutionResult("No music is loaded right now.")
                    }
                }
            }
            JarvisIntent.NextTrack -> {
                val moved = musicController.next()
                val title = musicController.playbackState.value.currentSong?.title
                if (moved && title != null) ExecutionResult("Playing next: $title.")
                else if (moved) ExecutionResult("Skipping to next track.")
                else ExecutionResult("You are already at the end of the queue.")
            }
            JarvisIntent.PreviousTrack -> {
                musicController.previous()
                val title = musicController.playbackState.value.currentSong?.title
                if (title != null) ExecutionResult("Playing $title.")
                else ExecutionResult("Going back to the previous track.")
            }
            JarvisIntent.VolumeUp -> {
                val pct = musicController.volumeUp()
                ExecutionResult("Volume up to $pct percent.")
            }
            JarvisIntent.VolumeDown -> {
                val pct = musicController.volumeDown()
                ExecutionResult("Volume down to $pct percent.")
            }
            JarvisIntent.MuteVolume -> {
                musicController.muteVolume()
                ExecutionResult("Media volume muted.")
            }
            JarvisIntent.LikeCurrentSong -> ExecutionResult(likeCurrentSong(true))
            JarvisIntent.UnlikeCurrentSong -> ExecutionResult(likeCurrentSong(false))
            JarvisIntent.OpenPowerMenu -> ExecutionResult(openPowerMenu())
            JarvisIntent.Help -> ExecutionResult(
                "You can ask for the time, date, or battery; turn the flashlight on or off; " +
                    "call a contact; lock or wake the screen; open the power menu; " +
                    "or play songs, liked tracks, and playlists."
            )
            is JarvisIntent.Unknown -> ExecutionResult(
                "I heard \"${intent.rawText}\", but I didn't recognize that command."
            )
        }
    }

    // ==================== 1. TIME, DATE, BATTERY ====================

    private fun getCurrentTimeReply(): String {
        val formatter = SimpleDateFormat("h:mm a", Locale.getDefault())
        return "It is ${formatter.format(Date())}."
    }

    private fun getCurrentDateReply(): String {
        val formatter = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault())
        return "Today is ${formatter.format(Date())}."
    }

    private fun getBatteryReply(): String {
        val statusIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = statusIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = statusIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = statusIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        if (level < 0) return "I could not read the battery level."
        val pct = (level * 100) / scale.coerceAtLeast(1)
        val chargingSuffix = if (isCharging) " and charging" else ""
        return "Battery is at $pct percent$chargingSuffix."
    }

    // ==================== 2. FLASHLIGHT ====================

    private fun toggleFlashlight(enabled: Boolean): String {
        return try {
            val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facingBack = chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
                hasFlash && facingBack
            } ?: cameraManager.cameraIdList.firstOrNull { id ->
                cameraManager.getCameraCharacteristics(id)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }

            if (cameraId == null) {
                "This device does not have a flashlight."
            } else {
                cameraManager.setTorchMode(cameraId, enabled)
                if (enabled) "Flashlight turned on." else "Flashlight turned off."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Flashlight error", e)
            "I couldn't change the flashlight right now."
        }
    }

    // ==================== 3. CONTACTS & CALLING ====================

    private suspend fun handleCallContact(query: String): ExecutionResult {
        val hasContacts = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasContacts) {
            return ExecutionResult("I need Contacts permission first. Please enable it in Jarvis permissions.")
        }

        val contacts = loadDeviceContacts()
        if (contacts.isEmpty()) {
            return ExecutionResult("I couldn't find any contacts with phone numbers on your phone.")
        }

        val matches = FuzzyMatcher.findMatches(
            query = query,
            candidates = contacts,
            labelSelector = { it.displayName },
            threshold = 0.56
        )

        if (matches.isEmpty()) {
            return ExecutionResult("I couldn't find a contact matching $query.")
        }

        // If top 2+ contacts are close in score and distinct people, ask the user to confirm!
        val top = matches.first()
        val closeCompetitors = matches.take(3).filter {
            it.score >= top.score - 0.12 && it.item.phoneNumber != top.item.phoneNumber
        }

        if (closeCompetitors.size > 1 && top.score < 0.99) {
            pendingContactChoices = closeCompetitors.map { it.item }
            pendingExpiresAtMs = System.currentTimeMillis() + 20_000L
            val spokenOptions = pendingContactChoices.mapIndexed { idx, entry ->
                "${idx + 1}: ${entry.displayName}"
            }.joinToString(", or ")
            return ExecutionResult(
                spokenResponse = "I found multiple contacts. Say one, two, or cancel. $spokenOptions.",
                expectFollowUp = true
            )
        }

        return ExecutionResult(placePhoneCall(top.item))
    }

    private fun handleConfirmContact(index: Int): ExecutionResult {
        val target = pendingContactChoices.getOrNull(index)
        pendingContactChoices = emptyList()
        return if (target != null) {
            ExecutionResult(placePhoneCall(target))
        } else {
            ExecutionResult("That choice wasn't valid. Call cancelled.")
        }
    }

    private suspend fun loadDeviceContacts(): List<ContactEntry> = withContext(Dispatchers.IO) {
        val list = mutableListOf<ContactEntry>()
        val seenKeys = mutableSetOf<String>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        runCatching {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndexOrThrow(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameCol)?.trim().orEmpty()
                    val num = cursor.getString(numCol)?.trim().orEmpty()
                    if (name.isNotEmpty() && num.isNotEmpty()) {
                        val key = "${name.lowercase()}|${num.filter { it.isDigit() }}"
                        if (seenKeys.add(key)) {
                            list.add(ContactEntry(name, num))
                        }
                    }
                }
            }
        }
        list
    }

    private fun placePhoneCall(contact: ContactEntry): String {
        val hasCallPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED

        val action = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(action).apply {
            data = Uri.parse("tel:${Uri.encode(contact.phoneNumber)}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            context.startActivity(intent)
            if (hasCallPerm) "Calling ${contact.displayName}."
            else "Opening dialer for ${contact.displayName}. Grant Phone permission for direct calls."
        } catch (e: Exception) {
            Log.e(TAG, "Failed to place call", e)
            "I couldn't start the phone call to ${contact.displayName}."
        }
    }

    // ==================== 4. SCREEN LOCK & WAKE ====================

    private fun lockScreen(): String {
        if (!JarvisDeviceAdminReceiver.isAdminActive(context)) {
            return "Screen lock requires Device Admin permission. Please enable it in Jarvis setup."
        }
        return try {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            dpm.lockNow()
            "Locking screen."
        } catch (e: Exception) {
            Log.e(TAG, "Lock screen failed", e)
            "Unable to lock the screen."
        }
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen(): String {
        return try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val wakeLock = powerManager.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "Jarvis:ScreenWakeLock"
            )
            wakeLock.acquire(5_000L)
            "Screen is on."
        } catch (e: Exception) {
            Log.e(TAG, "Wake screen failed", e)
            "I couldn't wake the screen."
        }
    }

    // ==================== 5. BUILT-IN MP3 PLAYER ====================

    private suspend fun playSongByQuery(query: String): String {
        val songs = musicRepository.getAllSongsOrScan()
        if (songs.isEmpty()) {
            return "No audio files were found on your device. Make sure Music permission is granted."
        }

        // Match against both "title" and "title artist"
        val match = FuzzyMatcher.findMatches(
            query = query,
            candidates = songs,
            labelSelector = { "${it.title} ${it.artist}" },
            threshold = 0.52
        ).firstOrNull()

        if (match == null) {
            return "I couldn't find a song matching $query on your phone."
        }

        val startIdx = songs.indexOfFirst { it.id == match.item.id }.coerceAtLeast(0)
        val started = musicController.playQueue(songs, startIdx)
        return if (started) {
            "Playing ${match.item.title} by ${match.item.artist}."
        } else {
            "I couldn't start the music player."
        }
    }

    private suspend fun playLikedSongs(): String {
        val liked = musicRepository.getLikedSongsOnce()
        if (liked.isEmpty()) {
            return "You don't have any liked songs yet. Say like this song while playing music."
        }
        val started = musicController.playQueue(liked, 0)
        return if (started) {
            "Playing your ${liked.size} liked songs, starting with ${liked.first().title}."
        } else {
            "I couldn't start your liked songs."
        }
    }

    private suspend fun playPlaylistByQuery(query: String): String {
        val playlists = musicRepository.getPlaylistsOnce()
        if (playlists.isEmpty()) {
            return "You haven't created any playlists yet."
        }

        val match = FuzzyMatcher.findMatches(
            query = query,
            candidates = playlists,
            labelSelector = { it.name },
            threshold = 0.52
        ).firstOrNull()

        if (match == null) {
            return "I couldn't find a playlist named $query."
        }

        val tracks = match.item.songs
        if (tracks.isEmpty()) {
            return "Playlist ${match.item.name} is empty."
        }

        val started = musicController.playQueue(tracks, 0)
        return if (started) {
            "Playing playlist ${match.item.name}."
        } else {
            "I couldn't start playlist ${match.item.name}."
        }
    }

    private suspend fun likeCurrentSong(liked: Boolean): String {
        val current = musicController.playbackState.value.currentSong
            ?: return "No song is currently playing."
        musicRepository.setLiked(current.id, liked)
        return if (liked) {
            "Added ${current.title} to your liked songs."
        } else {
            "Removed ${current.title} from your liked songs."
        }
    }

    // ==================== 6. OPTIONAL ACCESSIBILITY POWER MENU ====================

    private fun openPowerMenu(): String {
        return if (JarvisAccessibilityService.openPowerMenu()) {
            "Opening the power menu."
        } else {
            "Power menu requires the optional Jarvis Accessibility Service. Enable it in Settings."
        }
    }

    companion object {
        private const val TAG = "DeviceCommandExecutor"
    }
}
