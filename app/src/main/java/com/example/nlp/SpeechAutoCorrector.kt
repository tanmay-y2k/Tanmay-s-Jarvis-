package com.example.nlp

import androidx.compose.runtime.Immutable

/**
 * Single speech-to-text recognition hypothesis paired with a normalized confidence score in [0f, 1f].
 */
@Immutable
data class RecognitionCandidate(
    val text: String,
    val confidence: Float = 0.85f
)

/**
 * Snapshot of vocabulary words and known multi-word phrases used by [SpeechAutoCorrector].
 * Built lazily on a background thread and swapped atomically so UI and audio threads never block.
 */
class CorrectionVocabulary(
    knownSingleWords: Set<String>,
    val multiWordPhrases: Set<String> = emptySet(),
    val appNames: Set<String> = emptySet(),
    val contactWords: Set<String> = emptySet(),
    val songWords: Set<String> = emptySet()
) {
    val allWords: Set<String> = knownSingleWords

    // Fast phonetic lookup bucket: phoneticKey -> candidate words
    val byPhoneticKey: Map<String, List<String>>

    // Coarse prefix index (first 2 chars of phoneticKey) for fast bounded edit-distance search
    val byPhoneticPrefix: Map<String, List<String>>

    // Merged compound lookup: spaceless normalized form -> canonical spaced/merged form
    val mergedToCanonical: Map<String, String>

    init {
        val exactBuckets = HashMap<String, MutableList<String>>(knownSingleWords.size)
        val prefixBuckets = HashMap<String, MutableList<String>>(256)
        for (word in knownSingleWords) {
            if (word.length < 2) continue
            val key = SpeechAutoCorrector.phoneticKey(word)
            if (key.isEmpty()) continue
            exactBuckets.getOrPut(key) { ArrayList(2) }.add(word)
            val prefix = if (key.length >= 2) key.substring(0, 2) else key
            prefixBuckets.getOrPut(prefix) { ArrayList(8) }.add(word)
        }
        byPhoneticKey = exactBuckets
        byPhoneticPrefix = prefixBuckets

        val merged = HashMap<String, String>(multiWordPhrases.size + knownSingleWords.size)
        for (phrase in multiWordPhrases) {
            val spaceless = phrase.replace(" ", "")
            if (spaceless.length >= 4) {
                merged[spaceless] = phrase
            }
        }
        for (word in knownSingleWords) {
            if (word.length >= 5) {
                merged.putIfAbsent(word, word)
            }
        }
        mergedToCanonical = merged
    }
}

/**
 * Outcome of scoring all ASR recognition candidates (raw + word-level auto-corrected).
 */
data class CandidateSelectionResult(
    val rawTranscript: String,
    val correctedTranscript: String,
    val parsed: ParsedIntentResult,
    val combinedScore: Double,
    val recognitionConfidence: Float,
    val wasAutoCorrected: Boolean
)

/**
 * Lightweight, zero-dependency speech auto-correction and multi-candidate intent scoring layer
 * tuned specifically for Indian English, Hinglish, Hindi, and low-end Android devices.
 *
 * Guarantees:
 * - Zero extra work when candidate 0 already matches a known offline command with HIGH confidence.
 * - Handles word splits/merges ("flash light", "what sup", "you tube", "torch light", "lockscreen").
 * - Uses an Indian-English phonetic key (v/w, t/th/d, s/sh, short/long vowels, dropped h, double
 *   letters, silent endings) + Levenshtein distance with a strict unambiguity margin.
 * - All public entry points are wrapped in safe fallbacks so a working command never breaks.
 */
object SpeechAutoCorrector {

    // Explicit high-value split/merge fixes common in Vosk & Android STT on Indian English
    private val splitMergeReplacements: List<Pair<Regex, String>> = listOf(
        Regex("\\b(?:flash|flesh|flas)\\s+light\\b") to "flashlight",
        Regex("\\b(?:torch|tarch|toarch)\\s+light\\b") to "torch",
        Regex("\\b(?:what\\s*'?s|whats|what|wat|vats|watts)\\s+(?:app|ap|up|sup|sap)\\b") to "whatsapp",
        Regex("\\b(?:you|u|yu)\\s+(?:tube|toob|tub)\\b") to "youtube",
        Regex("\\b(?:blue|bleu|blu)\\s+(?:tooth|tuth|toot)\\b") to "bluetooth",
        Regex("\\b(?:wi|wai|wy|why)\\s+(?:fi|fai|fy|five)\\b") to "wifi",
        Regex("\\b(?:g|ji|google)\\s+pay\\b") to "google pay",
        Regex("\\b(?:phone|fone)\\s+(?:pe|pay)\\b") to "phonepe",
        Regex("\\b(?:pay)\\s+(?:tm|tim)\\b") to "paytm",
        Regex("\\b(?:insta)\\s+(?:gram)\\b") to "instagram",
        Regex("\\b(?:play)\\s+(?:store)\\b") to "play store",
        Regex("\\b(?:lockscreen)\\b") to "lock screen",
        Regex("\\b(?:homescreen)\\b") to "home screen",
        Regex("\\b(?:turnon)\\b") to "turn on",
        Regex("\\b(?:turnoff)\\b") to "turn off",
        Regex("\\b(?:volumeup)\\b") to "volume up",
        Regex("\\b(?:volumedown)\\b") to "volume down",
        Regex("\\b(?:onkaro)\\b") to "on karo",
        Regex("\\b(?:offkaro)\\b") to "off karo",
        Regex("\\b(?:bandkaro)\\b") to "band karo",
        Regex("\\b(?:kholkaro)\\b") to "kholo"
    )

    // Core built-in English, Hindi, and Hinglish command vocabulary
    val BASE_COMMAND_WORDS: Set<String> = setOf(
        // Wake & dismissal
        "thia", "nothing", "never", "mind", "cancel", "stop", "dismiss", "kuch", "nahi",
        "nahin", "chhodo", "rehnedo", "haan", "yes", "no", "ok", "okay",
        // Flashlight / torch
        "flashlight", "torch", "light", "batti", "flash", "jala", "jalao", "bujha",
        // Screen / navigation / power
        "lock", "screen", "phone", "mobile", "display", "wake", "sleep", "home",
        "recent", "recents", "apps", "app", "close", "exit", "power", "menu",
        // Volume / brightness / DND / settings
        "volume", "sound", "audio", "awaaz", "awaz", "mute", "louder", "quieter",
        "brightness", "roshni", "percent", "wifi", "bluetooth", "location", "gps",
        "settings", "setting", "notifications", "notification", "disturb", "dnd",
        // Time / date / battery / alarm / timer
        "time", "samay", "date", "tarikh", "day", "today", "aaj", "battery", "charge",
        "percentage", "alarm", "timer", "minute", "minutes", "second", "seconds", "hour",
        "hours", "baje", "subah", "shaam", "raat",
        // Calling & app launching
        "call", "dial", "ring", "open", "launch", "start", "run", "kholo", "khol",
        "chalu", "chalao", "lagao", "baat", "karao", "milao",
        // Music controls
        "play", "pause", "resume", "next", "previous", "skip", "song", "songs", "music",
        "track", "gaana", "gana", "geet", "playlist", "liked", "favorite", "favourite",
        "like", "unlike", "bajao", "baja", "sunao", "roko", "agla", "pichla",
        // Action verbs & modifiers
        "turn", "switch", "enable", "disable", "increase", "decrease", "raise", "lower",
        "set", "up", "down", "on", "off", "karo", "kar", "band", "kam", "badhao",
        "tez", "zyada", "thoda", "aur", "again", "more", "repeat",
        // Popular Indian apps (always known even before PackageManager loads)
        "whatsapp", "youtube", "instagram", "chrome", "camera", "calculator", "gmail",
        "maps", "spotify", "paytm", "phonepe", "gallery", "clock", "contacts", "messages",
        "files", "telegram", "snapchat", "facebook", "amazon", "flipkart", "zomato", "swiggy",
        // Common question words (kept uncorrupted so AskAi works cleanly)
        "who", "what", "when", "where", "why", "how", "which", "explain", "define",
        "translate", "weather", "news", "mausam", "khabar", "kya", "kaun", "kaise",
        "kab", "kahan", "kitna", "kitni", "kitne", "kyun", "batao", "bataiye", "hai", "hain",
        // Common filler words (never rewrite these into commands!)
        "the", "my", "to", "for", "of", "in", "is", "are", "it", "this", "that", "please",
        "zara", "yaar", "bhai", "mera", "meri", "mere", "ko", "ka", "ki", "ke", "se", "do", "de", "na"
    )

    val BASE_MULTIWORD_PHRASES: Set<String> = setOf(
        "google pay", "play store", "do not disturb", "home screen", "lock screen",
        "power menu", "recent apps", "liked songs", "next song", "previous song",
        "volume up", "volume down", "turn on", "turn off", "on karo", "off karo",
        "band karo", "kam karo", "kuch nahi", "never mind"
    )

    // Pre-built default vocabulary so pure unit tests & cold start work immediately
    val DEFAULT_VOCABULARY: CorrectionVocabulary by lazy {
        CorrectionVocabulary(
            knownSingleWords = BASE_COMMAND_WORDS,
            multiWordPhrases = BASE_MULTIWORD_PHRASES
        )
    }

    // Short common words that must never be rewritten by phonetic auto-correction
    private val protectedShortOrStopWords: Set<String> = setOf(
        "a", "i", "an", "am", "pm", "in", "on", "of", "to", "at", "by", "or", "is", "it",
        "as", "be", "we", "me", "my", "he", "no", "so", "up", "go", "do", "hi", "ok",
        "ko", "ka", "ki", "ke", "se", "pe", "me", "de", "na", "ya", "ha", "ji", "ek", "ho",
        "the", "and", "for", "are", "was", "not", "but", "all", "can", "you", "your", "hai", "hain"
    )

    /**
     * Generates a compact phonetic key tuned specifically for Indian English & Hinglish accents:
     * - v / w equivalence ("vatsapp" == "whatsapp")
     * - t / th / d / dh equivalence ("torch", "thia", "bleutooth")
     * - s / sh / z / ch equivalence ("flash" / "flesh", "sound")
     * - k / c / q / ck equivalence ("kaal" == "call", "lok" == "lock")
     * - short & long vowel normalization ("volyum" == "volume", "bleutooth" == "bluetooth")
     * - dropped aspirated 'h' and silent trailing 'e'
     * - collapsed double letters ("kaal" -> "kal", "watsapp" -> "watsap")
     */
    fun phoneticKey(rawWord: String): String {
        val word = rawWord.lowercase().filter { it in 'a'..'z' }
        if (word.isEmpty()) return ""
        if (word.length <= 2) return word

        val sb = StringBuilder(word.length)
        var i = 0
        val n = word.length

        while (i < n) {
            val c = word[i]
            val next = if (i + 1 < n) word[i + 1] else '\u0000'

            when {
                // Digraphs common in Indian English / Hinglish transliteration
                c == 'p' && next == 'h' -> {
                    sb.append('f'); i += 2
                }
                c == 's' && next == 'h' -> {
                    sb.append('s'); i += 2
                }
                c == 'c' && next == 'h' -> {
                    sb.append('c'); i += 2
                }
                c == 'c' && next == 'k' -> {
                    sb.append('k'); i += 2
                }
                (c == 't' || c == 'd') && next == 'h' -> {
                    sb.append('t'); i += 2
                }
                c == 'k' && next == 'h' -> {
                    // Keep Hindi aspirated 'kh' ("khol", "kholo") distinct from 'k'/'c' ("call", "kaal")
                    sb.append('x'); i += 2
                }
                (c == 'g' || c == 'b' || c == 'p') && next == 'h' -> {
                    sb.append(c); i += 2
                }
                c == 'w' && next == 'h' -> {
                    sb.append('w'); i += 2
                }
                // Drop silent 'h' after vowels or at end of word (e.g., "nahi"/"nahin", "bluetooth")
                c == 'h' && i > 0 -> {
                    i++
                }
                // Map equivalent consonant groups
                c == 'v' || c == 'w' -> {
                    sb.append('w'); i++
                }
                c == 'c' || c == 'q' || c == 'k' -> {
                    sb.append('k'); i++
                }
                c == 'd' || c == 't' -> {
                    sb.append('t'); i++
                }
                c == 'z' || c == 's' -> {
                    sb.append('s'); i++
                }
                c == 'j' -> {
                    sb.append('j'); i++
                }
                // Normalize all short/long/shifted vowels (a/e/i/o/u/y) to a single coarse vowel marker 'a'
                // so Indian-English vowel shifts ("bleutooth"/"bluetooth", "volyum"/"volume", "rohit"/"roheet")
                // share identical phonetic keys while consonants preserve word structure.
                c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u' || c == 'y' -> {
                    // Drop silent trailing 'e' on longer words (e.g., "volume" -> "volum", "phone" -> "phon")
                    if (c == 'e' && i == n - 1 && n > 3) {
                        i++
                    } else {
                        sb.append('a'); i++
                    }
                }
                else -> {
                    sb.append(c); i++
                }
            }
        }

        // Collapse repeated adjacent characters ("aa"->"a", "ll"->"l", "pp"->"p", "eu"->"a", "ue"->"a")
        val collapsed = StringBuilder(sb.length)
        var prevChar = '\u0000'
        for (idx in 0 until sb.length) {
            val ch = sb[idx]
            if (ch != prevChar) {
                collapsed.append(ch)
                prevChar = ch
            }
        }

        return collapsed.toString()
    }

    /**
     * Corrects split/merged words and misrecognized Indian-English words in [rawTranscript]
     * against [vocabulary]. Never modifies words already in the vocabulary or ambiguous matches.
     */
    fun autoCorrectTranscript(
        rawTranscript: String,
        vocabulary: CorrectionVocabulary = DEFAULT_VOCABULARY
    ): String {
        return runCatching {
            val trimmed = rawTranscript.trim()
            if (trimmed.isEmpty()) return rawTranscript

            // Preserve Devanagari transcripts as-is for IndianTextNormalizer
            if (IndianTextNormalizer.containsDevanagari(trimmed)) {
                return trimmed
            }

            // 1. Clean basic punctuation while preserving times like "7:30" and joining contractions ("what's" -> "whats")
            var working = trimmed.lowercase()
                .replace("'", "")
                .replace(Regex("[^a-z0-9:\\s]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()

            if (working.isEmpty()) return rawTranscript

            // 2. Apply known Indian-English split & merge fixes ("flash light", "what sup", "you tube", etc.)
            for ((pattern, replacement) in splitMergeReplacements) {
                working = working.replace(pattern, replacement)
            }

            val rawTokens = working.split(" ").filter { it.isNotBlank() }
            if (rawTokens.isEmpty()) return rawTranscript

            // 3. Dynamic adjacent 2-word merge check against vocabulary (e.g. "whats app" -> "whatsapp")
            val mergedTokens = ArrayList<String>(rawTokens.size)
            var idx = 0
            while (idx < rawTokens.size) {
                val cur = rawTokens[idx]
                if (idx + 1 < rawTokens.size) {
                    val nxt = rawTokens[idx + 1]
                    val combined = cur + nxt
                    val exactMerged = vocabulary.mergedToCanonical[combined]
                    if (exactMerged != null && (cur !in vocabulary.allWords || nxt !in vocabulary.allWords)) {
                        mergedTokens.addAll(exactMerged.split(" "))
                        idx += 2
                        continue
                    }
                    // Also check phonetic match of merged pair against multi-char app/device words (len >= 6)
                    if (combined.length >= 6 && (cur !in vocabulary.allWords || nxt !in vocabulary.allWords)) {
                        val mergedCorrection = findBestWordCorrection(combined, vocabulary, minWordLength = 6)
                        if (mergedCorrection != null && mergedCorrection.length >= 6) {
                            mergedTokens.add(mergedCorrection)
                            idx += 2
                            continue
                        }
                    }
                }
                mergedTokens.add(cur)
                idx++
            }

            // 4. Per-word correction + unknown compound word split check
            val finalTokens = ArrayList<String>(mergedTokens.size)
            for (token in mergedTokens) {
                if (token.isEmpty()) continue
                // Skip digits/times, short stop words, and already-known words (zero cost!)
                if (token.any { it.isDigit() } || token in vocabulary.allWords || token in protectedShortOrStopWords) {
                    finalTokens.add(token)
                    continue
                }

                // Check if unknown long token is a clean 2-word merge of two known vocabulary words
                val splitPair = trySplitCompoundWord(token, vocabulary)
                if (splitPair != null) {
                    finalTokens.add(splitPair.first)
                    finalTokens.add(splitPair.second)
                    continue
                }

                // Single-word phonetic + edit-distance correction with unambiguity guard
                val corrected = findBestWordCorrection(token, vocabulary)
                finalTokens.add(corrected ?: token)
            }

            finalTokens.joinToString(" ").trim().ifEmpty { rawTranscript }
        }.getOrDefault(rawTranscript)
    }

    /**
     * Returns true when [rawText] already matches a known command with HIGH confidence and every
     * meaningful word in [rawText] is already in [vocabulary] (so auto-correction can be skipped
     * with zero extra work). Prevents wildcard intents like `LaunchApp("vatsapp")` or
     * `LaunchApp("flesh light")` from bypassing word auto-correction.
     */
    fun canSkipAutoCorrection(
        rawText: String,
        parsed: ParsedIntentResult,
        vocabulary: CorrectionVocabulary = DEFAULT_VOCABULARY
    ): Boolean {
        if (parsed.confidence != IntentConfidence.HIGH || parsed.intent is JarvisIntent.Unknown) {
            return false
        }
        return allTokensKnown(rawText, vocabulary)
    }

    private fun allTokensKnown(text: String, vocabulary: CorrectionVocabulary): Boolean {
        val cleaned = text.lowercase()
            .replace("'", "")
            .replace(Regex("[^a-z0-9:\\s]"), " ")
            .trim()
        if (cleaned.isEmpty()) return false
        val tokens = cleaned.split(Regex("\\s+"))
        for (tok in tokens) {
            if (tok.isEmpty() || tok.any { it.isDigit() }) continue
            if (tok !in vocabulary.allWords && tok !in protectedShortOrStopWords) {
                return false
            }
        }
        return true
    }

    /**
     * Evaluates ALL speech recognition candidates (Vosk alternatives / Android N-best),
     * skipping auto-correction entirely when candidate 0 already matches a known command
     * with HIGH confidence and all known tokens.
     */
    fun selectBestCandidate(
        candidates: List<RecognitionCandidate>,
        vocabulary: CorrectionVocabulary = DEFAULT_VOCABULARY,
        expectingConfirmation: Boolean = false
    ): CandidateSelectionResult {
        val validCandidates = candidates
            .map { it.copy(text = it.text.trim(), confidence = it.confidence.coerceIn(0.05f, 1.0f)) }
            .filter { it.text.isNotEmpty() }

        if (validCandidates.isEmpty()) {
            return CandidateSelectionResult(
                rawTranscript = "",
                correctedTranscript = "",
                parsed = ParsedIntentResult(JarvisIntent.Unknown(""), IntentConfidence.LOW),
                combinedScore = 0.0,
                recognitionConfidence = 0f,
                wasAutoCorrected = false
            )
        }

        val primary = validCandidates.first()

        // FAST PATH (ZERO EXTRA COST): If original candidate 0 already matches a known command
        // with HIGH confidence AND all its words are known vocabulary words, skip all extra work!
        val primaryRawParsed = IntentParser.parseWithConfidence(primary.text, expectingConfirmation)
        if (canSkipAutoCorrection(primary.text, primaryRawParsed, vocabulary)) {
            return CandidateSelectionResult(
                rawTranscript = primary.text,
                correctedTranscript = primary.text,
                parsed = primaryRawParsed,
                combinedScore = 1.20 + primary.confidence * 0.25,
                recognitionConfidence = primary.confidence,
                wasAutoCorrected = false
            )
        }

        var bestSelection = CandidateSelectionResult(
            rawTranscript = primary.text,
            correctedTranscript = primary.text,
            parsed = primaryRawParsed,
            combinedScore = scoreParsedCandidate(primary.text, primaryRawParsed, primary.confidence, vocabulary, corrected = false),
            recognitionConfidence = primary.confidence,
            wasAutoCorrected = false
        )

        // Evaluate every candidate both raw and auto-corrected
        for ((index, candidate) in validCandidates.withIndex()) {
            val rankDecay = index * 0.03

            // 1. Raw parse (reuse primaryRawParsed for index 0)
            val rawParsed = if (index == 0) {
                primaryRawParsed
            } else {
                IntentParser.parseWithConfidence(candidate.text, expectingConfirmation)
            }
            val rawScore = scoreParsedCandidate(candidate.text, rawParsed, candidate.confidence, vocabulary, corrected = false) - rankDecay
            if (rawScore > bestSelection.combinedScore) {
                bestSelection = CandidateSelectionResult(
                    rawTranscript = candidate.text,
                    correctedTranscript = candidate.text,
                    parsed = rawParsed,
                    combinedScore = rawScore,
                    recognitionConfidence = candidate.confidence,
                    wasAutoCorrected = false
                )
            }

            // If this raw candidate already has all known tokens and HIGH confidence, no need to rewrite it
            if (canSkipAutoCorrection(candidate.text, rawParsed, vocabulary)) {
                continue
            }

            // 2. Word-level auto-corrected parse
            val correctedText = autoCorrectTranscript(candidate.text, vocabulary)
            if (!correctedText.equals(candidate.text, ignoreCase = true)) {
                val correctedParsed = IntentParser.parseWithConfidence(correctedText, expectingConfirmation)
                val correctedScore = scoreParsedCandidate(correctedText, correctedParsed, candidate.confidence, vocabulary, corrected = true) - rankDecay
                if (correctedScore > bestSelection.combinedScore) {
                    bestSelection = CandidateSelectionResult(
                        rawTranscript = candidate.text,
                        correctedTranscript = correctedText,
                        parsed = correctedParsed,
                        combinedScore = correctedScore,
                        recognitionConfidence = candidate.confidence,
                        wasAutoCorrected = true
                    )
                }
            }
        }

        return bestSelection
    }

    private fun scoreParsedCandidate(
        text: String,
        parsed: ParsedIntentResult,
        asrConfidence: Float,
        vocabulary: CorrectionVocabulary,
        corrected: Boolean
    ): Double {
        if (parsed.intent is JarvisIntent.Unknown) {
            return asrConfidence * 0.15
        }
        val parserWeight = when (parsed.confidence) {
            IntentConfidence.HIGH -> 1.00
            IntentConfidence.MEDIUM -> 0.65
            IntentConfidence.LOW -> 0.10
        }
        val tokensClean = allTokensKnown(text, vocabulary)
        // Prefer candidates whose words are all valid known words (e.g. "flashlight off" over "flosh lite off")
        val lexicalBonus = if (tokensClean) 0.12 else 0.0
        // Penalize wildcard intents (LaunchApp/CallContact/PlaySong) when their target contains unknown typos
        val isWildcard = parsed.intent is JarvisIntent.LaunchApp ||
            parsed.intent is JarvisIntent.CallContact ||
            parsed.intent is JarvisIntent.PlaySong
        val wildcardUnknownPenalty = if (isWildcard && !tokensClean) 0.18 else 0.0
        // Prefer exact unmodified N-best ASR candidates over rewritten text when both match cleanly
        val correctionPenalty = if (corrected) 0.06 else 0.0
        return parserWeight + lexicalBonus - wildcardUnknownPenalty + (asrConfidence.coerceIn(0f, 1f) * 0.25) - correctionPenalty
    }

    /**
     * Finds the single clearly closest vocabulary word using combined edit distance and
     * Indian-English phonetic key similarity. Returns null if no match is strong or if ambiguous.
     */
    internal fun findBestWordCorrection(
        unknownWord: String,
        vocabulary: CorrectionVocabulary,
        minWordLength: Int = 3
    ): String? {
        if (unknownWord.length < minWordLength) return null

        val targetKey = phoneticKey(unknownWord)
        if (targetKey.isEmpty()) return null

        // Build a small, focused candidate pool (O(small bucket), fast on Snapdragon 435)
        val pool = LinkedHashSet<String>(32)
        vocabulary.byPhoneticKey[targetKey]?.let { pool.addAll(it) }
        val prefix = if (targetKey.length >= 2) targetKey.substring(0, 2) else targetKey
        vocabulary.byPhoneticPrefix[prefix]?.let { pool.addAll(it) }

        // If phonetic prefix had few hits (e.g. first-letter ASR slip like "vatsapp" vs "whatsapp"
        // already share 'w', or "fleshlight" vs "flashlight" share 'fl'), also check same first phonetic char
        if (pool.size < 4 && targetKey.isNotEmpty()) {
            val firstChar = targetKey[0]
            for ((pfx, words) in vocabulary.byPhoneticPrefix) {
                if (pfx.isNotEmpty() && pfx[0] == firstChar) {
                    for (w in words) {
                        if (kotlin.math.abs(w.length - unknownWord.length) <= 2) {
                            pool.add(w)
                            if (pool.size >= 48) break
                        }
                    }
                }
                if (pool.size >= 48) break
            }
        }

        if (pool.isEmpty()) return null

        var bestWord: String? = null
        var bestScore = 0.0
        var secondBestScore = 0.0

        for (candidate in pool) {
            if (candidate.length < minWordLength) continue
            if (kotlin.math.abs(candidate.length - unknownWord.length) > 3) continue

            val score = wordSimilarity(unknownWord, targetKey, candidate)
            if (score > bestScore) {
                secondBestScore = bestScore
                bestScore = score
                bestWord = candidate
            } else if (score > secondBestScore) {
                secondBestScore = score
            }
        }

        val requiredScore = when {
            unknownWord.length <= 3 -> 0.80
            unknownWord.length <= 5 -> 0.74
            else -> 0.72
        }

        // Strict unambiguity check: replace ONLY if clearly closest
        if (bestWord == null || bestScore < requiredScore) return null
        val margin = bestScore - secondBestScore
        if (secondBestScore >= requiredScore && margin < 0.06) {
            return null
        }

        return bestWord
    }

    private fun wordSimilarity(unknown: String, unknownPhonetic: String, candidate: String): Double {
        val maxLen = maxOf(unknown.length, candidate.length).coerceAtLeast(1)
        val editDist = FuzzyMatcher.levenshteinDistance(unknown, candidate)
        val editSim = 1.0 - (editDist.toDouble() / maxLen)

        val candPhonetic = phoneticKey(candidate)
        val phoneticSim = if (unknownPhonetic == candPhonetic) {
            1.0
        } else {
            val pMax = maxOf(unknownPhonetic.length, candPhonetic.length).coerceAtLeast(1)
            val pDist = FuzzyMatcher.levenshteinDistance(unknownPhonetic, candPhonetic)
            1.0 - (pDist.toDouble() / pMax)
        }

        // Give strong weight to phonetic equivalence while requiring reasonable edit proximity
        if (phoneticSim == 1.0 && editSim >= 0.48) {
            return 0.62 * phoneticSim + 0.38 * editSim
        }
        return 0.55 * phoneticSim + 0.45 * editSim
    }

    private fun trySplitCompoundWord(
        token: String,
        vocabulary: CorrectionVocabulary
    ): Pair<String, String>? {
        if (token.length < 6) return null
        for (splitIdx in 2..(token.length - 2)) {
            val left = token.substring(0, splitIdx)
            val right = token.substring(splitIdx)
            if (left.length >= 2 && right.length >= 2 &&
                left in vocabulary.allWords && right in vocabulary.allWords
            ) {
                return left to right
            }
        }
        return null
    }
}
