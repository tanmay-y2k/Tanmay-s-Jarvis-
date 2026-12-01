package com.example.nlp

import kotlin.math.max
import kotlin.math.min

/**
 * Lightweight, 100% offline fuzzy string matching utility.
 * Combines normalized Levenshtein similarity, substring containment, and token Jaccard overlap
 * so slight Vosk speech-to-text inaccuracies still match songs, playlists, and contacts reliably.
 */
object FuzzyMatcher {

    data class MatchResult<T>(
        val item: T,
        val matchedText: String,
        val score: Double
    )

    /**
     * Normalizes text to lowercase alphanumeric words with collapsed whitespace.
     */
    fun normalize(input: String): String {
        return input.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Computes Levenshtein edit distance between two strings.
     */
    fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)

        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    /**
     * Returns a similarity score in [0.0, 1.0] where 1.0 is an exact match.
     */
    fun similarity(rawQuery: String, rawCandidate: String): Double {
        val query = normalize(rawQuery)
        val candidate = normalize(rawCandidate)
        if (query.isEmpty() || candidate.isEmpty()) return 0.0
        if (query == candidate) return 1.0

        // Exact substring bonus (e.g., "call john" matching "John Doe" or "play believer" matching "Believer - Imagine Dragons")
        if (candidate.startsWith(query)) return 0.94
        if (candidate.contains(" $query ") || candidate.endsWith(" $query")) return 0.90
        if (candidate.contains(query) && query.length >= 3) return 0.86

        // Token-level similarity: check best fuzzy match for every query word against candidate words
        val queryTokens = query.split(" ").filter { it.isNotBlank() }
        val candidateTokens = candidate.split(" ").filter { it.isNotBlank() }

        val tokenScore = if (queryTokens.isNotEmpty() && candidateTokens.isNotEmpty()) {
            val perTokenBest = queryTokens.map { qToken ->
                candidateTokens.maxOf { cToken ->
                    if (cToken == qToken) 1.0
                    else if (cToken.startsWith(qToken) && qToken.length >= 2) 0.90
                    else {
                        val dist = levenshteinDistance(qToken, cToken)
                        1.0 - (dist.toDouble() / max(qToken.length, cToken.length))
                    }
                }
            }
            perTokenBest.average()
        } else 0.0

        // Full-string Levenshtein similarity
        val fullDist = levenshteinDistance(query, candidate)
        val fullScore = 1.0 - (fullDist.toDouble() / max(query.length, candidate.length))

        return max(fullScore, tokenScore * 0.95)
    }

    /**
     * Ranks a list of candidates against [query], returning items scoring at least [threshold],
     * sorted from highest to lowest similarity.
     */
    fun <T> findMatches(
        query: String,
        candidates: List<T>,
        labelSelector: (T) -> String,
        threshold: Double = 0.58
    ): List<MatchResult<T>> {
        val normQuery = normalize(query)
        if (normQuery.isBlank()) return emptyList()

        return candidates.mapNotNull { item ->
            val label = labelSelector(item)
            val score = similarity(normQuery, label)
            if (score >= threshold) MatchResult(item, label, score) else null
        }.sortedByDescending { it.score }
    }
}
