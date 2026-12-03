package com.example.voice

import com.example.nlp.FuzzyMatcher

/**
 * Offline wake-word matcher tuned for "Thia" in Indian English, Hinglish, and soft/whispered speech.
 *
 * Design goals:
 * - Reacts immediately on Vosk partial text (no waiting for final silence).
 * - Tolerates common Indian English & whispered phonetic recognitions:
 *   "thia", "thea", "tia", "thiya", "theya", "tiya", "diya", "dia", "tea a",
 *   plus optional greeting prefixes ("hey", "ok", "okay", "hello", "hi", "oye", "suno").
 * - Uses [sensitivity] (0.15..0.95) to control matching strictness.
 * - Rejects longer normal sentences and `[unk]`-surrounded continuous family chatter.
 */
object WakeWordMatcher {

    private val FILLER_PREFIXES = setOf("hey", "ok", "okay", "hello", "hi", "oye", "suno", "yo")

    // Core exact single-token spellings that Vosk en-IN / en-US / hi-IN models commonly produce for "Thia"
    private val PRIMARY_EXACT_TOKENS = setOf("thia", "thea", "tia", "thiya", "theya", "tiya")

    // Broader soft/whispered Indian English variants accepted at medium-to-high sensitivity (or with a prefix)
    private val SOFT_EXACT_TOKENS = setOf("diya", "dia", "teya", "tiah", "thiah", "deya")

    // Phonetic targets for fuzzy Levenshtein matching on short partial words
    private val FUZZY_TARGETS = listOf("thia", "thea", "tia", "thiya", "tiya", "diya")

    // Common short English/Hindi words that must NEVER trigger as a standalone wake word
    private val BLOCKED_COMMON_WORDS = setOf(
        "the", "this", "that", "they", "them", "then", "there", "these", "those",
        "than", "to", "too", "two", "it", "is", "in", "a", "an", "at", "as",
        "tea", "see", "she", "he", "me", "we", "be", "my", "by", "hi", "hey",
        "ok", "okay", "hello", "no", "not", "do", "did", "day", "dear", "here",
        "idea", "media", "india", "area", "yeah", "yes", "ya", "kya", "tha", "thi"
    )

    /**
     * Constrained Vosk grammar list covering "Thia" and its Indian English / whispered variants.
     */
    const val VOSK_WAKE_GRAMMAR: String =
        """["thia", "thea", "tia", "thiya", "theya", "tiya", "diya", "dia", "tea a", "tea", "a", "hey thia", "hey thea", "hey tia", "hey thiya", "hey tiya", "hey diya", "hey dia", "ok thia", "okay thia", "hello thia", "hi thia", "hey tea a", "[unk]"]"""

    /**
     * Detects when Vosk's partial/final transcript contains surrounding continuous chatter
     * (e.g., multiple `[unk]` unknown-word markers or more than 3 tokens).
     */
    fun hasSurroundingSpeech(rawText: String): Boolean {
        if (rawText.isBlank()) return false
        val rawTokens = rawText.lowercase().trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (rawTokens.isEmpty()) return false

        val unkCount = rawTokens.count { it == "[unk]" }
        // Any leading [unk] or 2+ [unk] tokens means people were already talking around the word
        if (unkCount >= 2) return true
        if (rawTokens.first() == "[unk]" && rawTokens.size >= 2) return true
        if (rawTokens.size > 4) return true
        return false
    }

    /**
     * Returns true when [rawText] (from Vosk partial or final output) represents the wake word "Thia"
     * rather than a longer normal sentence.
     */
    fun matches(rawText: String, sensitivity: Float): Boolean {
        if (rawText.isBlank()) return false
        if (hasSurroundingSpeech(rawText)) return false

        val clampedSens = sensitivity.coerceIn(0.15f, 0.95f)
        val cleaned = rawText
            .lowercase()
            .replace("[unk]", " ")
            .replace(Regex("[^a-z\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (cleaned.isEmpty()) return false

        val tokens = cleaned.split(" ").filter { it.isNotBlank() }
        if (tokens.isEmpty()) return false

        // Reject longer normal sentences: wake utterances are at most 3 tokens (e.g. "hey tea a")
        if (tokens.size > 3) return false

        // Separate optional greeting prefix ("hey", "ok", "hello", etc.)
        val hasPrefix = tokens.size >= 2 && tokens.first() in FILLER_PREFIXES
        val bodyTokens = if (hasPrefix) tokens.drop(1) else tokens
        if (bodyTokens.isEmpty()) return false

        // Special two-word phonetic split: "tea a" / "hey tea a"
        val bodyJoined = bodyTokens.joinToString(" ")
        if (bodyJoined == "tea a" || bodyJoined == "the a" || bodyJoined == "t a") {
            return hasPrefix || clampedSens >= 0.58f
        }

        // If still more than 1 non-prefix word remains (e.g. "diya went" or "open youtube"),
        // it's a normal multi-word phrase, NOT a standalone wake word.
        if (bodyTokens.size > 1) return false

        val candidate = bodyTokens.first()

        // Never falsely trigger on ultra-common English/Hindi words unless explicitly prefixed (e.g. "hey tea")
        if (candidate in BLOCKED_COMMON_WORDS) {
            return hasPrefix && candidate == "tea" && clampedSens >= 0.65f
        }

        // 1. Primary exact match ("thia", "thea", "tia", "thiya", "theya", "tiya")
        if (candidate in PRIMARY_EXACT_TOKENS) {
            return true
        }

        // 2. Soft Indian English / whispered exact match ("diya", "dia", "teya", etc.)
        if (candidate in SOFT_EXACT_TOKENS) {
            return hasPrefix || clampedSens >= 0.58f
        }

        // 3. Fuzzy phonetic match controlled by sensitivity slider
        if (candidate.length in 3..6) {
            val requiredSimilarity = when {
                clampedSens >= 0.80f -> 0.68
                clampedSens >= 0.60f -> 0.74
                clampedSens >= 0.40f -> 0.80
                else -> 0.88
            }
            val effectiveThreshold = if (hasPrefix) (requiredSimilarity - 0.06).coerceAtLeast(0.62) else requiredSimilarity
            val bestScore = FUZZY_TARGETS.maxOf { target -> FuzzyMatcher.similarity(candidate, target) }
            if (bestScore >= effectiveThreshold) {
                return true
            }
        }

        return false
    }
}
