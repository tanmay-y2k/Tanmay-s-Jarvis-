package com.example.data

import com.example.data.db.LearnedPhraseDao
import com.example.data.db.LearnedPhraseEntity
import com.example.nlp.FuzzyMatcher
import com.example.nlp.IndianTextNormalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Repository managing learned voice phrase mappings offline via Room on [Dispatchers.IO].
 */
class LearnedPhraseRepository(private val dao: LearnedPhraseDao) {

    val allLearnedPhrases: Flow<List<LearnedPhraseEntity>> =
        dao.observeAll().flowOn(Dispatchers.IO)

    /**
     * Saves or updates a normalized spoken phrase -> canonical known command mapping.
     */
    suspend fun saveLearnedPhrase(
        rawUnknownPhrase: String,
        canonicalCommand: String,
        actionLabel: String = ""
    ) = withContext(Dispatchers.IO) {
        val normalizedPhrase = normalizeKey(rawUnknownPhrase)
        val cleanCanonical = canonicalCommand.trim()
        if (normalizedPhrase.length < 2 || cleanCanonical.isBlank()) return@withContext
        // Avoid infinite self-mapping
        if (normalizeKey(cleanCanonical) == normalizedPhrase) return@withContext

        dao.upsert(
            LearnedPhraseEntity(
                spokenPhrase = normalizedPhrase,
                canonicalCommand = cleanCanonical,
                actionLabel = actionLabel.ifBlank { cleanCanonical },
                createdAt = System.currentTimeMillis()
            )
        )
        // Enforce hard cap (max 300 aliases) so Room stays tiny on 3 GB RAM devices
        dao.trimToMaxCount(MAX_LEARNED_ALIASES)
    }

    suspend fun getAllPhrasesOnce(): List<LearnedPhraseEntity> = withContext(Dispatchers.IO) {
        runCatching { dao.getAllOnce() }.getOrDefault(emptyList())
    }

    /**
     * Finds a previously learned alias matching [rawInput] synchronously on IO thread.
     */
    suspend fun findMatchingLearnedPhrase(rawInput: String): LearnedPhraseEntity? = withContext(Dispatchers.IO) {
        val normalizedInput = normalizeKey(rawInput)
        if (normalizedInput.isBlank()) return@withContext null

        val all = dao.getAllOnce()
        if (all.isEmpty()) return@withContext null

        // Exact normalized match first
        all.firstOrNull { it.spokenPhrase == normalizedInput }?.let { return@withContext it }

        // High-confidence fuzzy match so slight pronunciation drift still triggers
        val best = FuzzyMatcher.findMatches(
            query = normalizedInput,
            candidates = all,
            labelSelector = { it.spokenPhrase },
            threshold = 0.84
        ).firstOrNull()

        best?.item
    }

    suspend fun delete(id: Long) = withContext(Dispatchers.IO) {
        dao.deleteById(id)
    }

    suspend fun clearAll() = withContext(Dispatchers.IO) {
        dao.clearAll()
    }

    private fun normalizeKey(text: String): String {
        return IndianTextNormalizer.normalize(text)
            .replace(Regex("^(hey\\s+thia|ok\\s+thia|hi\\s+thia|hello\\s+thia|thia|thea|tia)[,\\s]*"), "")
            .trim()
    }

    companion object {
        const val MAX_LEARNED_ALIASES = 300
    }
}
