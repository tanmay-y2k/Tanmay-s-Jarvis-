package com.example.data

import com.example.data.db.CustomCommandDao
import com.example.data.db.CustomCommandEntity
import com.example.data.db.RoutineToggle
import com.example.nlp.FuzzyMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Repository managing user-created custom voice commands and routines offline via Room.
 */
class CustomCommandRepository(private val dao: CustomCommandDao) {

    val allCommands: Flow<List<CustomCommandEntity>> = dao.observeAll()

    /**
     * Seeds one editable starter example ("Study mode") only on very first launch when empty.
     */
    suspend fun seedStarterRoutineIfEmpty() {
        if (dao.countAll() == 0) {
            dao.insert(
                CustomCommandEntity(
                    triggerPhrase = "Study mode",
                    aliasesCsv = "padhai mode, focus mode, start studying",
                    dndAction = RoutineToggle.ON,
                    flashlightAction = RoutineToggle.UNCHANGED,
                    appPackageName = "",
                    appDisplayName = "",
                    timerMinutes = 25,
                    mediaVolumePercent = 20,
                    customReply = "Study mode activated. Do Not Disturb enabled and 25 minute timer ready."
                )
            )
        }
    }

    suspend fun save(command: CustomCommandEntity) {
        if (command.id == 0L) {
            dao.insert(command)
        } else {
            dao.update(command)
        }
    }

    suspend fun delete(id: Long) {
        dao.deleteById(id)
    }

    /**
     * Returns all enabled trigger phrases and aliases on [Dispatchers.IO] for vocabulary indexing.
     */
    suspend fun getAllTriggersOnce(): List<String> = withContext(Dispatchers.IO) {
        runCatching {
            dao.getEnabledOnce().flatMap { it.allTriggers() }
        }.getOrDefault(emptyList())
    }

    /**
     * Finds the best enabled custom command whose primary trigger or voice alias matches [spokenText].
     */
    suspend fun findMatchingCommand(spokenText: String): CustomCommandEntity? {
        val cleaned = FuzzyMatcher.normalize(spokenText)
        if (cleaned.isBlank()) return null

        val enabled = dao.getEnabledOnce()
        if (enabled.isEmpty()) return null

        var bestMatch: CustomCommandEntity? = null
        var bestScore = 0.0

        for (cmd in enabled) {
            for (trigger in cmd.allTriggers()) {
                val normTrigger = FuzzyMatcher.normalize(trigger)
                if (normTrigger.isEmpty()) continue
                val score = if (cleaned == normTrigger) {
                    1.0
                } else if (cleaned.contains(normTrigger) && normTrigger.length >= 4) {
                    0.93
                } else {
                    FuzzyMatcher.similarity(cleaned, normTrigger)
                }
                if (score > bestScore && score >= 0.78) {
                    bestScore = score
                    bestMatch = cmd
                }
            }
        }
        return bestMatch
    }
}
