package com.example.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Action mode for tri-state toggles in custom routines (e.g., DND or Flashlight).
 * -1 = Do not change, 0 = Turn OFF, 1 = Turn ON.
 */
object RoutineToggle {
    const val UNCHANGED = -1
    const val OFF = 0
    const val ON = 1
}

/**
 * User-created offline custom voice command / multi-step routine stored in Room.
 *
 * Example:
 *   triggerPhrase = "Study mode"
 *   aliasesCsv = "padhai mode, focus time, start studying"
 *   dndAction = RoutineToggle.ON
 *   appPackageName = "com.android.calculator2"
 *   timerMinutes = 25
 */
@Entity(tableName = "custom_commands")
data class CustomCommandEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val triggerPhrase: String,
    val aliasesCsv: String = "",
    val dndAction: Int = RoutineToggle.UNCHANGED,
    val flashlightAction: Int = RoutineToggle.UNCHANGED,
    val appPackageName: String = "",
    val appDisplayName: String = "",
    val timerMinutes: Int = 0,
    val mediaVolumePercent: Int = -1, // -1 = unchanged, 0..100 = target %
    val customReply: String = "",
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
) {
    /**
     * Returns the primary trigger phrase plus all non-blank voice aliases.
     */
    fun allTriggers(): List<String> {
        val extras = aliasesCsv.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return listOf(triggerPhrase.trim()) + extras
    }
}
