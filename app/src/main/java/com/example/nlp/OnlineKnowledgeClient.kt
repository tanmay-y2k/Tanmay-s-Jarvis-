package com.example.nlp

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Lightweight, zero-dependency HTTPS REST client using [HttpURLConnection] and [org.json].
 *
 * Strictly invoked ONLY AFTER the offline parser returns no confident local match:
 * 1. [answerQuestion]: Calls Gemini (`x-goog-api-key` header) if user entered an API key,
 *    or falls back to the public Wikipedia REST summary API when no key is set.
 * 2. [classifyIntentWithGemini]: Optional 3-second timeout strict-JSON intent classifier
 *    fallback for unusual phrasing when Gemini API key is configured.
 */
object OnlineKnowledgeClient {

    private const val TAG = "OnlineKnowledgeClient"
    private const val GEMINI_MODEL_URL =
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"

    private const val ASK_SYSTEM_PROMPT =
        "You are Thia, a friendly voice assistant. Answer in 1 to 3 short spoken sentences, " +
            "using the exact same language the user used (Hindi, English, or Hinglish). " +
            "Do not use markdown, asterisks, bullet points, numbered lists, or emojis."

    private const val INTENT_CLASSIFY_PROMPT =
        "Map the user phrase to ONE known assistant action and output ONLY valid JSON (no markdown).\n" +
            "Allowed intent values: TELL_TIME, TELL_DATE, TELL_BATTERY, SET_FLASHLIGHT (boolean enabled), " +
            "LOCK_SCREEN, WAKE_SCREEN, GO_HOME, OPEN_RECENTS, CLOSE_APP, OPEN_POWER_MENU, " +
            "VOLUME_UP, VOLUME_DOWN, MUTE_VOLUME, PAUSE_MUSIC, RESUME_MUSIC, NEXT_TRACK, PREVIOUS_TRACK, " +
            "PLAY_LIKED_SONGS, LIKE_SONG, BRIGHTNESS_UP, BRIGHTNESS_DOWN, BRIGHTNESS_SET (int percent), " +
            "DND (boolean enabled), OPEN_SETTINGS (string target: WIFI|BLUETOOTH|LOCATION|DISPLAY|APPS|NOTIFICATIONS|MAIN), " +
            "LAUNCH_APP (string query), CALL_CONTACT (string query), PLAY_SONG (string query), " +
            "PLAY_PLAYLIST (string query), SET_TIMER (int seconds), ASK_AI, UNKNOWN.\n" +
            "Example: {\"intent\":\"SET_FLASHLIGHT\",\"enabled\":true}\n" +
            "If uncertain or conversational question, return {\"intent\":\"UNKNOWN\"}."

    suspend fun answerQuestion(
        question: String,
        geminiApiKey: String,
        preferHindi: Boolean
    ): String {
        val cleanKey = geminiApiKey.trim()
        if (cleanKey.isNotEmpty()) {
            val geminiAnswer = withTimeoutOrNull(9_500L) {
                askGeminiRest(question, cleanKey)
            }
            if (!geminiAnswer.isNullOrBlank()) {
                return geminiAnswer
            }
        }

        // Fallback to public Wikipedia REST API when no Gemini key is set (or Gemini fails)
        val wikiAnswer = withTimeoutOrNull(7_000L) {
            fetchWikipediaSummary(question, preferHindi)
        }
        if (!wikiAnswer.isNullOrBlank()) {
            return wikiAnswer
        }

        return if (preferHindi) {
            "Maaf kijiye, is sawaal ka sahi jawab online nahi mil paaya."
        } else {
            "Sorry, I couldn't find a short answer for that online right now."
        }
    }

    /**
     * Asks Gemini to map an unrecognized short utterance to ONE strict JSON intent (3s hard timeout).
     */
    suspend fun classifyIntentWithGemini(
        rawText: String,
        geminiApiKey: String
    ): JarvisIntent? {
        val cleanKey = geminiApiKey.trim()
        if (cleanKey.isEmpty() || rawText.isBlank()) return null

        return withTimeoutOrNull(3_000L) {
            withContext(Dispatchers.IO) {
                var conn: HttpURLConnection? = null
                try {
                    val payload = JSONObject().apply {
                        put(
                            "systemInstruction",
                            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", INTENT_CLASSIFY_PROMPT)))
                        )
                        put(
                            "contents",
                            JSONArray().put(
                                JSONObject().put(
                                    "parts",
                                    JSONArray().put(JSONObject().put("text", rawText))
                                )
                            )
                        )
                        put(
                            "generationConfig",
                            JSONObject()
                                .put("temperature", 0.0)
                                .put("maxOutputTokens", 120)
                                .put("responseMimeType", "application/json")
                        )
                    }

                    conn = (URL(GEMINI_MODEL_URL).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 2_000
                        readTimeout = 2_500
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("x-goog-api-key", cleanKey)
                    }

                    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                        writer.write(payload.toString())
                    }

                    if (conn.responseCode !in 200..299) return@withContext null
                    val rawJson = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use {
                        it.readText()
                    }
                    val text = extractGeminiCandidateText(rawJson) ?: return@withContext null
                    parseStrictIntentJson(text, rawText)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Gemini JSON intent classification failed safely", t)
                    null
                } finally {
                    runCatching { conn?.disconnect() }
                }
            }
        }
    }

    private suspend fun askGeminiRest(question: String, apiKey: String): String? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            val payload = JSONObject().apply {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", ASK_SYSTEM_PROMPT)))
                )
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray().put(JSONObject().put("text", question))
                        )
                    )
                )
                put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.4)
                        .put("maxOutputTokens", 180)
                )
            }

            conn = (URL(GEMINI_MODEL_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 5_000
                readTimeout = 7_500
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("x-goog-api-key", apiKey)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
            }

            val code = conn.responseCode
            if (code !in 200..299) {
                Log.w(TAG, "Gemini REST HTTP $code")
                return@withContext null
            }

            val body = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
            val rawReply = extractGeminiCandidateText(body) ?: return@withContext null
            sanitizeForSpeech(rawReply)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Gemini REST call failed safely", t)
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private suspend fun fetchWikipediaSummary(question: String, preferHindi: Boolean): String? =
        withContext(Dispatchers.IO) {
            try {
                val topic = extractWikipediaTopic(question)
                if (topic.isBlank()) return@withContext null

                val wikiHost = if (IndianTextNormalizer.containsDevanagari(question) || preferHindi && question.any { it in '\u0900'..'\u097F' }) {
                    "https://hi.wikipedia.org"
                } else {
                    "https://en.wikipedia.org"
                }

                // 1. Search Wikipedia for best matching page title
                val encodedQuery = URLEncoder.encode(topic, "UTF-8")
                val searchUrl = "$wikiHost/w/api.php?action=query&list=search&srsearch=$encodedQuery&format=json&srlimit=1"
                val searchBody = httpGet(searchUrl, timeoutMs = 4_000)
                val bestTitle = searchBody?.let {
                    runCatching {
                        val root = JSONObject(it)
                        val arr = root.optJSONObject("query")?.optJSONArray("search")
                        if (arr != null && arr.length() > 0) arr.getJSONObject(0).optString("title", "") else ""
                    }.getOrDefault("")
                }.orEmpty().ifBlank { topic }

                // 2. Fetch concise REST v1 summary
                val titleSlug = URLEncoder.encode(bestTitle.replace(' ', '_'), "UTF-8").replace("+", "%20")
                val summaryUrl = "$wikiHost/api/rest_v1/page/summary/$titleSlug"
                val summaryBody = httpGet(summaryUrl, timeoutMs = 4_000) ?: return@withContext null

                val extract = JSONObject(summaryBody).optString("extract", "").trim()
                if (extract.isBlank()) return@withContext null

                // Return 1 to 2 clean spoken sentences
                val cleaned = sanitizeForSpeech(extract)
                val sentences = cleaned.split(Regex("(?<=[.!?।])\\s+"))
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                sentences.take(2).joinToString(" ").ifBlank { cleaned }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Wikipedia summary lookup failed safely", t)
                null
            }
        }

    private fun httpGet(urlString: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "ThiaVoiceAssistant/1.0 (Android)")
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) null
            else BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } finally {
            runCatching { conn?.disconnect() }
        }
    }

    private fun extractGeminiCandidateText(rawJson: String): String? {
        return runCatching {
            val root = JSONObject(rawJson)
            val candidates = root.optJSONArray("candidates") ?: return null
            if (candidates.length() == 0) return null
            val parts = candidates.getJSONObject(0)
                .optJSONObject("content")
                ?.optJSONArray("parts") ?: return null
            if (parts.length() == 0) return null
            parts.getJSONObject(0).optString("text", "").trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun parseStrictIntentJson(rawText: String, originalQuery: String): JarvisIntent? {
        return runCatching {
            val jsonOnly = rawText
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val obj = JSONObject(jsonOnly)
            when (obj.optString("intent", "UNKNOWN").uppercase()) {
                "TELL_TIME" -> JarvisIntent.TellTime
                "TELL_DATE" -> JarvisIntent.TellDate
                "TELL_BATTERY" -> JarvisIntent.TellBattery
                "SET_FLASHLIGHT" -> JarvisIntent.SetFlashlight(obj.optBoolean("enabled", true))
                "LOCK_SCREEN" -> JarvisIntent.LockScreen
                "WAKE_SCREEN" -> JarvisIntent.WakeScreen
                "GO_HOME" -> JarvisIntent.GoHome
                "OPEN_RECENTS" -> JarvisIntent.OpenRecents
                "CLOSE_APP" -> JarvisIntent.CloseCurrentApp
                "OPEN_POWER_MENU" -> JarvisIntent.OpenPowerMenu
                "VOLUME_UP" -> JarvisIntent.VolumeUp
                "VOLUME_DOWN" -> JarvisIntent.VolumeDown
                "MUTE_VOLUME" -> JarvisIntent.MuteVolume
                "PAUSE_MUSIC" -> JarvisIntent.PauseMusic
                "RESUME_MUSIC" -> JarvisIntent.ResumeMusic
                "NEXT_TRACK" -> JarvisIntent.NextTrack
                "PREVIOUS_TRACK" -> JarvisIntent.PreviousTrack
                "PLAY_LIKED_SONGS" -> JarvisIntent.PlayLikedSongs
                "LIKE_SONG" -> JarvisIntent.LikeCurrentSong
                "BRIGHTNESS_UP" -> JarvisIntent.AdjustBrightness(BrightnessAction.UP)
                "BRIGHTNESS_DOWN" -> JarvisIntent.AdjustBrightness(BrightnessAction.DOWN)
                "BRIGHTNESS_SET" -> JarvisIntent.AdjustBrightness(
                    BrightnessAction.SET,
                    obj.optInt("percent", 50).coerceIn(5, 100)
                )
                "DND" -> JarvisIntent.SetDoNotDisturb(obj.optBoolean("enabled", true))
                "OPEN_SETTINGS" -> {
                    val target = runCatching {
                        SettingsTarget.valueOf(obj.optString("target", "MAIN").uppercase())
                    }.getOrDefault(SettingsTarget.MAIN)
                    JarvisIntent.OpenSystemSettings(target)
                }
                "LAUNCH_APP" -> obj.optString("query", "").trim()
                    .takeIf { it.isNotEmpty() }?.let { JarvisIntent.LaunchApp(it) }
                "CALL_CONTACT" -> obj.optString("query", "").trim()
                    .takeIf { it.isNotEmpty() }?.let { JarvisIntent.CallContact(it) }
                "PLAY_SONG" -> obj.optString("query", "").trim()
                    .takeIf { it.isNotEmpty() }?.let { JarvisIntent.PlaySong(it) }
                "PLAY_PLAYLIST" -> obj.optString("query", "").trim()
                    .takeIf { it.isNotEmpty() }?.let { JarvisIntent.PlayPlaylist(it) }
                "SET_TIMER" -> JarvisIntent.SetTimer(obj.optInt("seconds", 60).coerceAtLeast(1))
                "ASK_AI" -> JarvisIntent.AskAi(originalQuery)
                else -> null
            }
        }.getOrNull()
    }

    private fun extractWikipediaTopic(question: String): String {
        return question
            .replace("?", " ")
            .replace(
                Regex(
                    "(?i)\\b(what is|what are|who is|who was|where is|when was|why is|how does|tell me about|explain|define|kya hai|kaun hai|ke baare mein|batao|bataiye|please)\\b"
                ),
                " "
            )
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun sanitizeForSpeech(text: String): String {
        return text
            .replace(Regex("[*_`#>]"), " ")
            .replace(Regex("\\([^)]*\\)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
