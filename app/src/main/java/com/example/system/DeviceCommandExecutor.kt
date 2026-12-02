package com.example.system

import android.Manifest
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.data.CustomCommandRepository
import com.example.data.db.CustomCommandEntity
import com.example.data.db.RoutineToggle
import com.example.data.prefs.JarvisPreferences
import com.example.music.MusicController
import com.example.music.MusicRepository
import com.example.nlp.BrightnessAction
import com.example.nlp.ConversationEngine
import com.example.nlp.FuzzyMatcher
import com.example.nlp.IntentParser
import com.example.nlp.JarvisIntent
import com.example.nlp.SettingsTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ContactEntry(
    val displayName: String,
    val phoneNumber: String
)

/**
 * Outcome of executing a spoken or typed command.
 * - [silentDismiss]: true when the user said "nothing" / "kuch nahi" to cancel an accidental wake-up,
 *   instructing the voice service to stop listening immediately and return quietly to STANDBY.
 * - [expectFollowUp]: true when Thia asked a clarification question (e.g., ambiguous contact or app).
 */
data class ExecutionResult(
    val spokenResponse: String,
    val expectFollowUp: Boolean = false,
    val silentDismiss: Boolean = false
)

/**
 * Unified offline command execution engine for Thia.
 * Executes custom Room routines, Smart App Launcher, official Android device controls
 * (flashlight, brightness, Wi-Fi/BT/Location/Display/Apps/Notifications settings, alarms, timers,
 * Do Not Disturb, screen lock/wake, home/recents/power menu), fuzzy contact calling, and Media3 music.
 */
class DeviceCommandExecutor(
    private val context: Context,
    private val musicRepository: MusicRepository,
    private val musicController: MusicController,
    private val appLauncher: AppLauncherManager,
    private val customCommandRepository: CustomCommandRepository,
    private val preferences: JarvisPreferences,
    private val conversationEngine: ConversationEngine = ConversationEngine()
) {
    private sealed class PendingChoice {
        data class Contacts(val entries: List<ContactEntry>) : PendingChoice()
        data class Apps(val entries: List<InstalledApp>) : PendingChoice()
    }

    private var pendingChoice: PendingChoice? = null
    private var pendingExpiresAtMs: Long = 0L

    // Tracks last repeatable action for context-aware follow-ups like "a bit more" / "thoda aur"
    private var lastRepeatableIntent: JarvisIntent? = null

    fun hasPendingConfirmation(): Boolean {
        if (pendingChoice == null) return false
        if (System.currentTimeMillis() > pendingExpiresAtMs) {
            pendingChoice = null
            return false
        }
        return true
    }

    /**
     * Parses raw text (English, Indian English, Hinglish, or Hindi), checks user Custom Commands first,
     * then built-in intents, executes offline, and logs locally to Room.
     */
    suspend fun handleSpokenText(rawText: String): ExecutionResult {
        return try {
            val settings = preferences.getSettingsOnce()
            val useHindi = conversationEngine.shouldUseHindi(rawText, settings.responseLanguage)

            // 1. Check immediate accidental-wake dismissal ("nothing", "kuch nahi") first!
            val parsed = IntentParser.parse(rawText, expectingConfirmation = hasPendingConfirmation())
            if (parsed is JarvisIntent.DismissWake) {
                pendingChoice = null
                return ExecutionResult(
                    spokenResponse = if (useHindi) "Theek hai, main standby par hoon." else "Standing by.",
                    expectFollowUp = false,
                    silentDismiss = true
                )
            }

            // 2. If not answering a pending confirmation, check user-created Custom Commands / Routines!
            if (!hasPendingConfirmation()) {
                val customMatch = runCatching { customCommandRepository.findMatchingCommand(rawText) }.getOrNull()
                if (customMatch != null) {
                    val result = executeCustomRoutine(customMatch, useHindi)
                    runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                    return result
                }
            }

            val result = execute(parsed, useHindi)
            if (!result.silentDismiss) {
                runCatching {
                    musicRepository.logCommand(spoken = rawText, response = result.spokenResponse)
                }
            }
            result
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Safe catch in handleSpokenText for \"$rawText\"", t)
            ExecutionResult(
                spokenResponse = "Sorry, I hit an error running that command."
            )
        }
    }

    private suspend fun execute(intent: JarvisIntent, hindi: Boolean): ExecutionResult {
        return when (intent) {
            JarvisIntent.DismissWake -> {
                pendingChoice = null
                ExecutionResult(
                    spokenResponse = if (hindi) "Theek hai, standby." else "Standing by.",
                    silentDismiss = true
                )
            }
            JarvisIntent.Greeting -> ExecutionResult(conversationEngine.greetingReply(hindi))
            JarvisIntent.RepeatLastAction -> {
                val prev = lastRepeatableIntent
                if (prev != null) execute(prev, hindi)
                else ExecutionResult(if (hindi) "Repeat karne ke liye koi pichla command nahi hai." else "There's no recent action to repeat.")
            }
            JarvisIntent.TellTime -> ExecutionResult(getCurrentTimeReply(hindi))
            JarvisIntent.TellDate -> ExecutionResult(getCurrentDateReply(hindi))
            JarvisIntent.TellBattery -> ExecutionResult(getBatteryReply(hindi))
            is JarvisIntent.SetFlashlight -> ExecutionResult(toggleFlashlight(intent.enabled, hindi))
            is JarvisIntent.CallContact -> handleCallContact(intent.contactQuery, hindi)
            is JarvisIntent.LaunchApp -> handleLaunchApp(intent.appQuery, hindi)
            is JarvisIntent.ConfirmSelection -> handlePendingSelection(intent.index, hindi)
            JarvisIntent.CancelPendingAction -> {
                pendingChoice = null
                ExecutionResult(if (hindi) "Theek hai, cancel kar diya." else "Okay, cancelled.")
            }
            JarvisIntent.GoHome -> ExecutionResult(navigateHome(hindi))
            JarvisIntent.OpenRecents -> ExecutionResult(openRecents(hindi))
            JarvisIntent.CloseCurrentApp -> ExecutionResult(closeCurrentApp(hindi))
            JarvisIntent.LockScreen -> ExecutionResult(lockScreen(hindi))
            JarvisIntent.WakeScreen -> ExecutionResult(wakeScreen(hindi))
            is JarvisIntent.OpenSystemSettings -> ExecutionResult(openSystemSettings(intent.target, hindi))
            is JarvisIntent.AdjustBrightness -> {
                lastRepeatableIntent = intent
                ExecutionResult(adjustBrightness(intent.action, intent.targetPercent, hindi))
            }
            is JarvisIntent.SetAlarm -> ExecutionResult(setSystemAlarm(intent.hour24, intent.minute, intent.label, hindi))
            is JarvisIntent.SetTimer -> ExecutionResult(setSystemTimer(intent.durationSeconds, intent.label, hindi))
            is JarvisIntent.SetDoNotDisturb -> ExecutionResult(setDoNotDisturb(intent.enabled, hindi))
            is JarvisIntent.PlaySong -> ExecutionResult(playSongByQuery(intent.songQuery, hindi))
            JarvisIntent.PlayLikedSongs -> ExecutionResult(playLikedSongs(hindi))
            is JarvisIntent.PlayPlaylist -> ExecutionResult(playPlaylistByQuery(intent.playlistQuery, hindi))
            JarvisIntent.PauseMusic -> {
                musicController.pause()
                ExecutionResult(if (hindi) "Music pause kar diya." else "Music paused.")
            }
            JarvisIntent.ResumeMusic -> {
                val resumed = musicController.resume()
                if (resumed) ExecutionResult(if (hindi) "Music phir se chala rahi hoon." else "Resuming music.")
                else {
                    val songs = musicRepository.getAllSongsOrScan()
                    if (songs.isNotEmpty()) {
                        musicController.playQueue(songs, 0)
                        ExecutionResult("Playing ${songs.first().title}.")
                    } else {
                        ExecutionResult(if (hindi) "Abhi koi gaana load nahi hai." else "No music is loaded right now.")
                    }
                }
            }
            JarvisIntent.NextTrack -> {
                lastRepeatableIntent = intent
                val moved = musicController.next()
                val title = musicController.playbackState.value.currentSong?.title
                if (moved && title != null) ExecutionResult("Playing next: $title.")
                else if (moved) ExecutionResult("Skipping to next track.")
                else ExecutionResult("You are already at the end of the queue.")
            }
            JarvisIntent.PreviousTrack -> {
                lastRepeatableIntent = intent
                musicController.previous()
                val title = musicController.playbackState.value.currentSong?.title
                if (title != null) ExecutionResult("Playing $title.")
                else ExecutionResult("Going back to the previous track.")
            }
            JarvisIntent.VolumeUp -> {
                lastRepeatableIntent = intent
                val pct = musicController.volumeUp()
                ExecutionResult(conversationEngine.volumeReply(true, pct, hindi))
            }
            JarvisIntent.VolumeDown -> {
                lastRepeatableIntent = intent
                val pct = musicController.volumeDown()
                ExecutionResult(conversationEngine.volumeReply(false, pct, hindi))
            }
            JarvisIntent.MuteVolume -> {
                musicController.muteVolume()
                ExecutionResult(if (hindi) "Media volume mute kar diya." else "Media volume muted.")
            }
            JarvisIntent.LikeCurrentSong -> ExecutionResult(likeCurrentSong(true))
            JarvisIntent.UnlikeCurrentSong -> ExecutionResult(likeCurrentSong(false))
            JarvisIntent.OpenPowerMenu -> ExecutionResult(openPowerMenu())
            JarvisIntent.Help -> ExecutionResult(
                if (hindi) {
                    "Aap mujhse WhatsApp ya YouTube kholne, torch on off karne, battery aur time puchne, alarm ya timer lagane, call karne, aur gaane bajane ke liye bol sakte hain."
                } else {
                    "You can ask me to open apps like WhatsApp or YouTube, check time, date or battery, toggle flashlight, adjust volume or brightness, set alarms or timers, call contacts, run custom routines, or play local music."
                }
            )
            is JarvisIntent.Unknown -> ExecutionResult(conversationEngine.unknownReply(intent.rawText, hindi))
        }
    }

    // ==================== CUSTOM ROUTINE EXECUTION ====================

    private fun executeCustomRoutine(cmd: CustomCommandEntity, hindi: Boolean): ExecutionResult {
        val actionsDone = mutableListOf<String>()

        if (cmd.dndAction == RoutineToggle.ON) {
            setDoNotDisturb(true, hindi)
            actionsDone.add("Do Not Disturb on")
        } else if (cmd.dndAction == RoutineToggle.OFF) {
            setDoNotDisturb(false, hindi)
            actionsDone.add("Do Not Disturb off")
        }

        if (cmd.flashlightAction == RoutineToggle.ON) {
            toggleFlashlight(true, hindi)
            actionsDone.add("flashlight on")
        } else if (cmd.flashlightAction == RoutineToggle.OFF) {
            toggleFlashlight(false, hindi)
            actionsDone.add("flashlight off")
        }

        if (cmd.mediaVolumePercent in 0..100) {
            musicController.setVolumePercent(cmd.mediaVolumePercent / 100f)
            actionsDone.add("volume set to ${cmd.mediaVolumePercent}%")
        }

        if (cmd.timerMinutes > 0) {
            setSystemTimer(cmd.timerMinutes * 60, cmd.triggerPhrase, hindi)
            actionsDone.add("${cmd.timerMinutes} minute timer")
        }

        if (cmd.appPackageName.isNotBlank()) {
            val launched = appLauncher.launchPackage(cmd.appPackageName)
            if (launched) {
                actionsDone.add("opened ${cmd.appDisplayName.ifBlank { cmd.appPackageName }}")
            }
        }

        val reply = cmd.customReply.takeIf { it.isNotBlank() }
            ?: if (actionsDone.isNotEmpty()) {
                "${cmd.triggerPhrase} activated: ${actionsDone.joinToString(", ")}."
            } else {
                "${cmd.triggerPhrase} executed."
            }
        return ExecutionResult(reply)
    }

    // ==================== SMART APPLICATION LAUNCHER ====================

    private suspend fun handleLaunchApp(query: String, hindi: Boolean): ExecutionResult {
        return when (val lookup = appLauncher.findMatchingApp(query)) {
            is AppLaunchLookupResult.ExactMatch -> {
                val ok = appLauncher.launchPackage(lookup.app.packageName)
                if (ok) ExecutionResult(conversationEngine.openingAppReply(lookup.app.label, hindi))
                else ExecutionResult("I couldn't launch ${lookup.app.label}.")
            }
            is AppLaunchLookupResult.Ambiguous -> {
                pendingChoice = PendingChoice.Apps(lookup.options)
                pendingExpiresAtMs = System.currentTimeMillis() + 20_000L
                val spokenOptions = lookup.options.mapIndexed { idx, app ->
                    "${idx + 1}: ${app.label}"
                }.joinToString(", or ")
                ExecutionResult(
                    spokenResponse = if (hindi) {
                        "Kai apps mile hain. Ek, do ya cancel boliye. $spokenOptions."
                    } else {
                        "I found multiple matching apps. Say one, two, or cancel. $spokenOptions."
                    },
                    expectFollowUp = true
                )
            }
            AppLaunchLookupResult.NotFound -> {
                ExecutionResult(conversationEngine.appNotFoundReply(query, hindi))
            }
        }
    }

    // ==================== NAVIGATION & SYSTEM SETTINGS ====================

    private fun navigateHome(hindi: Boolean): String {
        if (JarvisAccessibilityService.performHome()) {
            return if (hindi) "Home screen par ja rahi hoon." else "Going to the home screen."
        }
        return try {
            val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(homeIntent)
            if (hindi) "Home screen par ja rahi hoon." else "Going to the home screen."
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open home screen", e)
            "Unable to open the home screen."
        }
    }

    private fun openRecents(hindi: Boolean): String {
        return if (JarvisAccessibilityService.openRecents()) {
            if (hindi) "Recent apps khol rahi hoon." else "Opening recent apps."
        } else {
            "Opening recent apps requires the optional Thia Accessibility Helper in Settings."
        }
    }

    private fun closeCurrentApp(hindi: Boolean): String {
        // Android security policy does not allow third-party apps to force-kill other apps;
        // returning to Home screen is the official, safe user-approved equivalent.
        return if (JarvisAccessibilityService.performHome()) {
            if (hindi) "App se bahar aa kar home screen par ja rahi hoon." else "Returning to the home screen."
        } else {
            navigateHome(hindi)
        }
    }

    private fun openSystemSettings(target: SettingsTarget, hindi: Boolean): String {
        val action = when (target) {
            SettingsTarget.WIFI -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_WIFI
            } else {
                Settings.ACTION_WIFI_SETTINGS
            }
            SettingsTarget.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
            SettingsTarget.LOCATION -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            SettingsTarget.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
            SettingsTarget.APPS -> Settings.ACTION_APPLICATION_SETTINGS
            SettingsTarget.NOTIFICATIONS -> Settings.ACTION_APP_NOTIFICATION_SETTINGS
            SettingsTarget.MAIN -> Settings.ACTION_SETTINGS
        }

        return try {
            val intent = Intent(action).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (target == SettingsTarget.NOTIFICATIONS) {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
            }
            context.startActivity(intent)
            conversationEngine.settingsOpenedReply(target, hindi)
        } catch (e: Exception) {
            // Fallback to general Wi-Fi or main settings if OEM omits Panel intent
            runCatching {
                val fallback = Intent(
                    if (target == SettingsTarget.WIFI) Settings.ACTION_WIFI_SETTINGS else Settings.ACTION_SETTINGS
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(fallback)
                conversationEngine.settingsOpenedReply(target, hindi)
            }.getOrElse {
                "I couldn't open ${target.label} settings on this device."
            }
        }
    }

    // ==================== BRIGHTNESS, ALARMS, TIMERS & DND ====================

    private fun adjustBrightness(action: BrightnessAction, targetPercent: Int?, hindi: Boolean): String {
        if (!Settings.System.canWrite(context)) {
            runCatching {
                val intent = Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
            return if (hindi) {
                "Brightness badalne ke liye Modify System Settings allow kijiye. Maine settings khol di hai."
            } else {
                "Please allow Modify System Settings so Thia can adjust screen brightness. I've opened the setting for you."
            }
        }

        return try {
            val cr = context.contentResolver
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            val current = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
            val nextVal = when (action) {
                BrightnessAction.UP -> (current + 52).coerceAtMost(255)
                BrightnessAction.DOWN -> (current - 52).coerceAtLeast(15)
                BrightnessAction.SET -> (((targetPercent ?: 50).coerceIn(5, 100) / 100f) * 255f).toInt()
            }
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, nextVal)
            val pct = ((nextVal / 255f) * 100f).toInt()
            if (hindi) "Screen brightness $pct percent kar di hai." else "Screen brightness set to $pct percent."
        } catch (e: Exception) {
            Log.e(TAG, "Brightness update failed", e)
            "I couldn't change screen brightness on this device."
        }
    }

    private fun setSystemAlarm(hour24: Int, minute: Int, label: String?, hindi: Boolean): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour24)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, label ?: "Thia Alarm")
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val formatted = "%d:%02d".format(if (hour24 % 12 == 0) 12 else hour24 % 12, minute)
            val suffix = if (hour24 < 12) "AM" else "PM"
            if (hindi) "$formatted $suffix ka alarm set kar rahi hoon." else "Setting an alarm for $formatted $suffix."
        } catch (e: Exception) {
            Log.e(TAG, "Alarm intent failed", e)
            "No compatible clock app was found to set an alarm."
        }
    }

    private fun setSystemTimer(durationSeconds: Int, label: String?, hindi: Boolean): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, durationSeconds)
                putExtra(AlarmClock.EXTRA_MESSAGE, label ?: "Thia Timer")
                putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val mins = durationSeconds / 60
            val secs = durationSeconds % 60
            val readable = when {
                mins > 0 && secs > 0 -> "$mins minutes and $secs seconds"
                mins > 0 -> "$mins minutes"
                else -> "$secs seconds"
            }
            if (hindi) "$readable ka timer laga rahi hoon." else "Starting a timer for $readable."
        } catch (e: Exception) {
            Log.e(TAG, "Timer intent failed", e)
            "No compatible clock app was found to start a timer."
        }
    }

    private fun setDoNotDisturb(enabled: Boolean, hindi: Boolean): String {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            runCatching {
                val intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
            return if (hindi) {
                "Do Not Disturb ke liye permission chahiye. Maine Do Not Disturb access khol diya hai."
            } else {
                "Please approve Do Not Disturb access for Thia in the screen I just opened."
            }
        }
        return try {
            val filter = if (enabled) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
            nm.setInterruptionFilter(filter)
            if (hindi) {
                if (enabled) "Do Not Disturb on kar diya hai." else "Do Not Disturb band kar diya hai."
            } else {
                if (enabled) "Do Not Disturb enabled." else "Do Not Disturb disabled."
            }
        } catch (e: Exception) {
            Log.e(TAG, "DND toggle failed", e)
            "Unable to change Do Not Disturb right now."
        }
    }

    // ==================== TIME, DATE, BATTERY, FLASHLIGHT ====================

    private fun getCurrentTimeReply(hindi: Boolean): String {
        val formatter = SimpleDateFormat("h:mm a", Locale.getDefault())
        return conversationEngine.timeReply(formatter.format(Date()), hindi)
    }

    private fun getCurrentDateReply(hindi: Boolean): String {
        val formatter = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault())
        return conversationEngine.dateReply(formatter.format(Date()), hindi)
    }

    private fun getBatteryReply(hindi: Boolean): String {
        val statusIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = statusIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = statusIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = statusIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        if (level < 0) return "I could not read the battery level."
        val pct = (level * 100) / scale.coerceAtLeast(1)
        return conversationEngine.batteryReply(pct, isCharging, hindi)
    }

    private fun toggleFlashlight(enabled: Boolean, hindi: Boolean): String {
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
                conversationEngine.flashlightReply(enabled, hindi)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Flashlight error", e)
            "I couldn't change the flashlight right now."
        }
    }

    // ==================== CONTACTS & CALLING ====================

    private suspend fun handleCallContact(query: String, hindi: Boolean): ExecutionResult {
        val hasContacts = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasContacts) {
            return ExecutionResult("I need Contacts permission first. Please enable it in Thia permissions.")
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

        val top = matches.first()
        val closeCompetitors = matches.take(3).filter {
            it.score >= top.score - 0.12 && it.item.phoneNumber != top.item.phoneNumber
        }

        if (closeCompetitors.size > 1 && top.score < 0.99) {
            pendingChoice = PendingChoice.Contacts(closeCompetitors.map { it.item })
            pendingExpiresAtMs = System.currentTimeMillis() + 20_000L
            val spokenOptions = closeCompetitors.mapIndexed { idx, match ->
                "${idx + 1}: ${match.item.displayName}"
            }.joinToString(", or ")
            return ExecutionResult(
                spokenResponse = if (hindi) {
                    "Kai contacts mile hain. Ek, do ya cancel boliye. $spokenOptions."
                } else {
                    "I found multiple contacts. Say one, two, or cancel. $spokenOptions."
                },
                expectFollowUp = true
            )
        }

        return ExecutionResult(placePhoneCall(top.item))
    }

    private fun handlePendingSelection(index: Int, hindi: Boolean): ExecutionResult {
        val choice = pendingChoice
        pendingChoice = null
        return when (choice) {
            is PendingChoice.Contacts -> {
                val target = choice.entries.getOrNull(index)
                if (target != null) ExecutionResult(placePhoneCall(target))
                else ExecutionResult("That choice wasn't valid. Call cancelled.")
            }
            is PendingChoice.Apps -> {
                val target = choice.entries.getOrNull(index)
                if (target != null) {
                    val ok = appLauncher.launchPackage(target.packageName)
                    if (ok) ExecutionResult(conversationEngine.openingAppReply(target.label, hindi))
                    else ExecutionResult("Couldn't open ${target.label}.")
                } else {
                    ExecutionResult("That choice wasn't valid. Cancelled.")
                }
            }
            null -> ExecutionResult("Nothing is waiting for confirmation.")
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

    // ==================== SCREEN LOCK & WAKE ====================

    private fun lockScreen(hindi: Boolean): String {
        if (!JarvisDeviceAdminReceiver.isAdminActive(context)) {
            return "Screen lock requires Device Admin permission. Please enable it in Thia setup."
        }
        return try {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            dpm.lockNow()
            if (hindi) "Screen lock kar rahi hoon." else "Locking screen."
        } catch (e: Exception) {
            Log.e(TAG, "Lock screen failed", e)
            "Unable to lock the screen."
        }
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen(hindi: Boolean): String {
        return try {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val wakeLock = powerManager.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "Thia:ScreenWakeLock"
            )
            wakeLock.acquire(5_000L)
            if (hindi) "Screen on kar di hai." else "Screen is on."
        } catch (e: Exception) {
            Log.e(TAG, "Wake screen failed", e)
            "I couldn't wake the screen."
        }
    }

    // ==================== BUILT-IN MP3 PLAYER ====================

    private suspend fun playSongByQuery(query: String, hindi: Boolean): String {
        val songs = musicRepository.getAllSongsOrScan()
        if (songs.isEmpty()) {
            return if (hindi) "Phone mein koi audio file nahi mili." else "No audio files were found on your device."
        }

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

    private suspend fun playLikedSongs(hindi: Boolean): String {
        val liked = musicRepository.getLikedSongsOnce()
        if (liked.isEmpty()) {
            return if (hindi) "Abhi koi liked songs nahi hain." else "You don't have any liked songs yet."
        }
        val started = musicController.playQueue(liked, 0)
        return if (started) {
            "Playing your ${liked.size} liked songs, starting with ${liked.first().title}."
        } else {
            "I couldn't start your liked songs."
        }
    }

    private suspend fun playPlaylistByQuery(query: String, hindi: Boolean): String {
        val playlists = musicRepository.getPlaylistsOnce()
        if (playlists.isEmpty()) {
            return if (hindi) "Abhi koi playlist nahi bani hai." else "You haven't created any playlists yet."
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

    private fun openPowerMenu(): String {
        return if (JarvisAccessibilityService.openPowerMenu()) {
            "Opening the power menu."
        } else {
            "Power menu requires the optional Thia Accessibility Helper. Enable it in Settings."
        }
    }

    companion object {
        private const val TAG = "DeviceCommandExecutor"
    }
}
