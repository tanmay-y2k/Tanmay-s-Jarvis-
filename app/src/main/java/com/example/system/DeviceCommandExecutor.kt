package com.example.system

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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
import com.example.data.LearnedPhraseRepository
import com.example.data.db.CustomCommandEntity
import com.example.data.db.RoutineToggle
import com.example.data.prefs.JarvisPreferences
import com.example.data.prefs.JarvisSettings
import com.example.diagnostics.CrashLogger
import com.example.music.MusicController
import com.example.music.MusicRepository
import com.example.nlp.BrightnessAction
import com.example.nlp.ConversationEngine
import com.example.nlp.FuzzyMatcher
import com.example.nlp.IntentConfidence
import com.example.nlp.IntentParser
import com.example.nlp.JarvisIntent
import com.example.nlp.OnlineKnowledgeClient
import com.example.nlp.ParsedIntentResult
import com.example.nlp.RecognitionCandidate
import com.example.nlp.SettingsTarget
import com.example.nlp.SpeechAutoCorrector
import com.example.nlp.VocabularyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ContactEntry(
    val displayName: String,
    val phoneNumber: String
)

/**
 * Outcome of executing a spoken or typed command.
 * - [silentDismiss]: true when the user said "nothing" / "kuch nahi" OR an 8+ word casual chatter
 *   sentence was ignored silently, telling the voice service to return cleanly to STANDBY.
 * - [expectFollowUp]: true when Thia asked a question and wants to listen for the user's answer.
 * - [recordAsFalseWake]: true when the wake word fired with no usable command so adaptive strictness tracks it.
 */
data class ExecutionResult(
    val spokenResponse: String,
    val expectFollowUp: Boolean = false,
    val silentDismiss: Boolean = false,
    val recordAsFalseWake: Boolean = false,
    val keepMusicPlayingAfterReply: Boolean = false
)

/**
 * Unified offline-first command execution engine for Thia.
 *
 * Strict execution order (offline commands NEVER wait on network):
 * 1. Immediate accidental-wake dismissal ("nothing", "kuch nahi", "never mind").
 * 2. Active follow-up / disambiguation / retry / Wi-Fi consent state.
 * 3. Instant candidate-0 fast path (Custom Commands, Learned Phrases, exact HIGH IntentParser match -> 0 extra cost).
 * 4. Multi-candidate scoring + Indian-English word-level [SpeechAutoCorrector].
 * 5. Fallback second-pass Vosk grammar recognition on the last 4s audio buffer ONLY when confidence is still LOW.
 * 6. Confidence handling: HIGH -> run (+ learn auto-corrected alias); MEDIUM -> short confirm (+ learn on yes);
 *    LOW -> AskAi for questions, silent ignore for 8+ word chatter, or "Dobara boliye." / "Please say that again." ONCE.
 */
class DeviceCommandExecutor(
    private val context: Context,
    private val musicRepository: MusicRepository,
    private val musicController: MusicController,
    private val appLauncher: AppLauncherManager,
    private val customCommandRepository: CustomCommandRepository,
    private val learnedPhraseRepository: LearnedPhraseRepository,
    private val preferences: JarvisPreferences,
    private val conversationEngine: ConversationEngine = ConversationEngine(),
    private val vocabularyManager: VocabularyManager? = null
) {
    private sealed class PendingChoice {
        data class Contacts(val entries: List<ContactEntry>) : PendingChoice()
        data class Apps(val entries: List<InstalledApp>) : PendingChoice()
        data class ConfirmIntent(
            val intent: JarvisIntent,
            val canonicalCommand: String,
            val actionLabel: String,
            val originalMistakenPhrase: String = ""
        ) : PendingChoice()
        data class LearnClarification(val originalUnknownPhrase: String) : PendingChoice()
        data class RetryAfterLowConfidence(
            val originalMistakenPhrase: String,
            val preferHindi: Boolean
        ) : PendingChoice()
        data class ConfirmOnlineLookup(val question: String, val preferHindi: Boolean) : PendingChoice()
        data class EnableInternetForQuestion(val question: String, val preferHindi: Boolean) : PendingChoice()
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

    private fun setPending(choice: PendingChoice, ttlMs: Long = 25_000L) {
        pendingChoice = choice
        pendingExpiresAtMs = System.currentTimeMillis() + ttlMs
    }

    suspend fun handleSpokenText(rawText: String): ExecutionResult {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return ExecutionResult(spokenResponse = "", silentDismiss = true)
        }
        return handleRecognitionCandidates(
            candidates = listOf(RecognitionCandidate(trimmed, 0.90f)),
            onNeedSecondPassGrammar = null
        )
    }

    /**
     * Evaluates N-best speech recognition candidates with zero-cost fast-path bypass,
     * phonetic word auto-correction, and optional second-pass Vosk grammar fallback.
     */
    suspend fun handleRecognitionCandidates(
        candidates: List<RecognitionCandidate>,
        onNeedSecondPassGrammar: (suspend () -> List<RecognitionCandidate>)? = null
    ): ExecutionResult {
        return handleRecognitionCandidatesInternal(
            candidates = candidates,
            onNeedSecondPassGrammar = onNeedSecondPassGrammar,
            allowLowRetry = true
        )
    }

    private suspend fun handleRecognitionCandidatesInternal(
        candidates: List<RecognitionCandidate>,
        onNeedSecondPassGrammar: (suspend () -> List<RecognitionCandidate>)?,
        allowLowRetry: Boolean
    ): ExecutionResult {
        val validCandidates = candidates
            .map { it.copy(text = it.text.trim()) }
            .filter { it.text.isNotEmpty() }
        if (validCandidates.isEmpty()) {
            return ExecutionResult(spokenResponse = "", silentDismiss = true)
        }

        val rawText = validCandidates.first().text
        return try {
            val settings = preferences.getSettingsOnce()
            val useHindi = conversationEngine.shouldUseHindi(rawText, settings.responseLanguage)

            val parsedDirect = IntentParser.parseWithConfidence(
                rawInput = rawText,
                expectingConfirmation = hasPendingConfirmation()
            )

            // 1. Always respect accidental-wake dismissal ("nothing", "kuch nahi") first!
            if (parsedDirect.intent is JarvisIntent.DismissWake) {
                val hadPending = hasPendingConfirmation()
                pendingChoice = null
                return ExecutionResult(
                    spokenResponse = "",
                    expectFollowUp = false,
                    silentDismiss = true,
                    recordAsFalseWake = !hadPending
                )
            }

            // 2. Handle active pending follow-ups (confirmations, retry, learning, Wi-Fi consent, contacts, apps)
            if (hasPendingConfirmation()) {
                val activePending = pendingChoice
                pendingChoice = null
                return handleActivePending(
                    pending = activePending!!,
                    candidates = validCandidates,
                    rawText = rawText,
                    parsed = parsedDirect,
                    settings = settings,
                    useHindi = useHindi,
                    onNeedSecondPassGrammar = onNeedSecondPassGrammar
                )
            }

            // 3. FAST PATH (ZERO EXTRA COST): Check candidate 0 directly against Custom Commands,
            // Learned Phrases, and HIGH-confidence IntentParser before touching auto-correction!
            val directCustomMatch = runCatching { customCommandRepository.findMatchingCommand(rawText) }.getOrNull()
            if (directCustomMatch != null) {
                val result = executeCustomRoutine(directCustomMatch, useHindi)
                runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                return result
            }

            val directLearnedMatch = runCatching { learnedPhraseRepository.findMatchingLearnedPhrase(rawText) }.getOrNull()
            if (directLearnedMatch != null) {
                val learnedParsed = IntentParser.parseWithConfidence(directLearnedMatch.canonicalCommand)
                if (learnedParsed.intent !is JarvisIntent.Unknown) {
                    val result = execute(learnedParsed.intent, useHindi)
                    runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                    return result
                }
            }

            val vocabulary = runCatching {
                vocabularyManager?.getVocabularyFast() ?: SpeechAutoCorrector.DEFAULT_VOCABULARY
            }.getOrDefault(SpeechAutoCorrector.DEFAULT_VOCABULARY)

            if (SpeechAutoCorrector.canSkipAutoCorrection(rawText, parsedDirect, vocabulary)) {
                val result = execute(parsedDirect.intent, useHindi)
                if (!result.silentDismiss) {
                    runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                }
                return result
            }

            // 4. Multi-candidate scoring + word-level Indian-English phonetic auto-correction

            var bestSelection = runCatching {
                SpeechAutoCorrector.selectBestCandidate(
                    candidates = validCandidates,
                    vocabulary = vocabulary,
                    expectingConfirmation = false
                )
            }.getOrElse {
                com.example.nlp.CandidateSelectionResult(
                    rawTranscript = rawText,
                    correctedTranscript = rawText,
                    parsed = parsedDirect,
                    combinedScore = 0.0,
                    recognitionConfidence = validCandidates.first().confidence,
                    wasAutoCorrected = false
                )
            }

            // Check if any alternate or auto-corrected candidate matches a Custom Command or Learned Phrase
            if (bestSelection.parsed.confidence != IntentConfidence.HIGH) {
                val altCheckTexts = buildList {
                    if (bestSelection.correctedTranscript.isNotBlank() && !bestSelection.correctedTranscript.equals(rawText, true)) {
                        add(bestSelection.correctedTranscript)
                    }
                    validCandidates.drop(1).forEach { cand ->
                        add(cand.text)
                        val corrected = SpeechAutoCorrector.autoCorrectTranscript(cand.text, vocabulary)
                        if (!corrected.equals(cand.text, true)) add(corrected)
                    }
                }.distinct()

                for (altText in altCheckTexts) {
                    val altCustom = runCatching { customCommandRepository.findMatchingCommand(altText) }.getOrNull()
                    if (altCustom != null) {
                        val result = executeCustomRoutine(altCustom, useHindi)
                        saveAutoCorrectedAliasSafe(rawText, altCustom.triggerPhrase, altCustom.triggerPhrase)
                        runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                        return result
                    }
                    val altLearned = runCatching { learnedPhraseRepository.findMatchingLearnedPhrase(altText) }.getOrNull()
                    if (altLearned != null) {
                        val learnedParsed = IntentParser.parseWithConfidence(altLearned.canonicalCommand)
                        if (learnedParsed.intent !is JarvisIntent.Unknown) {
                            val result = execute(learnedParsed.intent, useHindi)
                            runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                            return result
                        }
                    }
                }
            }

            // 5. Fallback second-pass grammar recognition ONLY when first pass is still LOW
            // (never runs on questions or long casual chatter, never blocks fast path)
            if (bestSelection.parsed.confidence == IntentConfidence.LOW &&
                onNeedSecondPassGrammar != null &&
                !IntentParser.looksLikeQuestion(rawText) &&
                !IntentParser.isLongCasualChatter(rawText)
            ) {
                val grammarCandidates = runCatching { onNeedSecondPassGrammar() }.getOrDefault(emptyList())
                if (grammarCandidates.isNotEmpty()) {
                    // Check grammar candidates against Custom Commands & Learned Phrases first
                    for (gCand in grammarCandidates) {
                        val gCustom = runCatching { customCommandRepository.findMatchingCommand(gCand.text) }.getOrNull()
                        if (gCustom != null) {
                            val result = executeCustomRoutine(gCustom, useHindi)
                            saveAutoCorrectedAliasSafe(rawText, gCustom.triggerPhrase, gCustom.triggerPhrase)
                            runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                            return result
                        }
                        val gLearned = runCatching { learnedPhraseRepository.findMatchingLearnedPhrase(gCand.text) }.getOrNull()
                        if (gLearned != null) {
                            val learnedParsed = IntentParser.parseWithConfidence(gLearned.canonicalCommand)
                            if (learnedParsed.intent !is JarvisIntent.Unknown) {
                                val result = execute(learnedParsed.intent, useHindi)
                                runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                                return result
                            }
                        }
                    }

                    val grammarSelection = runCatching {
                        SpeechAutoCorrector.selectBestCandidate(
                            candidates = grammarCandidates,
                            vocabulary = vocabulary,
                            expectingConfirmation = false
                        )
                    }.getOrNull()

                    if (grammarSelection != null &&
                        grammarSelection.parsed.intent !is JarvisIntent.Unknown &&
                        grammarSelection.parsed.confidence != IntentConfidence.LOW
                    ) {
                        bestSelection = grammarSelection.copy(
                            rawTranscript = rawText,
                            wasAutoCorrected = true
                        )
                    }
                }
            }

            // 6. Execute based on final confidence tier
            val finalParsed = bestSelection.parsed
            val effectiveHindi = conversationEngine.shouldUseHindi(bestSelection.correctedTranscript, settings.responseLanguage)
            when (finalParsed.confidence) {
                IntentConfidence.HIGH -> {
                    val result = execute(finalParsed.intent, effectiveHindi)
                    if (bestSelection.wasAutoCorrected && finalParsed.canonicalCommand.isNotBlank()) {
                        val label = if (effectiveHindi) {
                            finalParsed.actionSummaryHi.ifBlank { finalParsed.canonicalCommand }
                        } else {
                            finalParsed.actionSummaryEn.ifBlank { finalParsed.canonicalCommand }
                        }
                        saveAutoCorrectedAliasSafe(rawText, finalParsed.canonicalCommand, label)
                    }
                    if (!result.silentDismiss) {
                        runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                    }
                    return result
                }
                IntentConfidence.MEDIUM -> {
                    val summary = if (effectiveHindi) {
                        finalParsed.actionSummaryHi.ifBlank { finalParsed.actionSummaryEn }
                    } else {
                        finalParsed.actionSummaryEn
                    }
                    setPending(
                        PendingChoice.ConfirmIntent(
                            intent = finalParsed.intent,
                            canonicalCommand = finalParsed.canonicalCommand,
                            actionLabel = summary,
                            originalMistakenPhrase = rawText
                        )
                    )
                    val prompt = conversationEngine.confirmMediumActionReply(summary, effectiveHindi)
                    return ExecutionResult(spokenResponse = prompt, expectFollowUp = true)
                }
                IntentConfidence.LOW -> {
                    return handleLowConfidenceInput(
                        rawText = rawText,
                        settings = settings,
                        useHindi = useHindi,
                        allowLowRetry = allowLowRetry
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "Safe catch in handleRecognitionCandidates for \"$rawText\"", t)
            ExecutionResult(
                spokenResponse = "Sorry, I hit an error running that command."
            )
        }
    }

    private suspend fun saveAutoCorrectedAliasSafe(
        mistakenPhrase: String,
        canonicalCommand: String,
        actionLabel: String
    ) {
        runCatching {
            val cleanMistake = mistakenPhrase.trim()
            if (cleanMistake.length in 3..48 && cleanMistake.split(" ").size <= 5) {
                learnedPhraseRepository.saveLearnedPhrase(
                    rawUnknownPhrase = cleanMistake,
                    canonicalCommand = canonicalCommand,
                    actionLabel = actionLabel
                )
            }
        }
    }

    private suspend fun handleLowConfidenceInput(
        rawText: String,
        settings: JarvisSettings,
        useHindi: Boolean,
        allowLowRetry: Boolean
    ): ExecutionResult {
        // Check if it looks like a real question -> Hybrid AskAi path
        if (IntentParser.looksLikeQuestion(rawText)) {
            if (!settings.allowOnlineAnswers) {
                return ExecutionResult(conversationEngine.onlineDisabledReply(useHindi))
            }
            return routeOnlineQuestion(question = rawText, settings = settings, preferHindi = useHindi)
        }

        // Ignore 8+ word casual family chatter silently (never speak "I didn't understand")
        if (IntentParser.isLongCasualChatter(rawText)) {
            return ExecutionResult(
                spokenResponse = "",
                expectFollowUp = false,
                silentDismiss = true,
                recordAsFalseWake = true
            )
        }

        // Optional Gemini 3s strict-JSON intent fallback ONLY when online mode is allowed without prompt
        // and Gemini API key is configured. Never runs for offline commands already matched above.
        if (settings.allowOnlineAnswers &&
            !settings.askBeforeUsingInternet &&
            settings.geminiApiKey.isNotBlank() &&
            isDeviceOnline()
        ) {
            val mappedIntent = OnlineKnowledgeClient.classifyIntentWithGemini(rawText, settings.geminiApiKey)
            if (mappedIntent != null && mappedIntent !is JarvisIntent.Unknown) {
                if (mappedIntent is JarvisIntent.AskAi) {
                    val answer = OnlineKnowledgeClient.answerQuestion(rawText, settings.geminiApiKey, useHindi)
                    runCatching { musicRepository.logCommand(rawText, answer) }
                    return ExecutionResult(answer)
                }
                val result = execute(mappedIntent, useHindi)
                runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                return result
            }
        }

        // LOW confidence: ask "Dobara boliye." / "Please say that again." ONCE without repeating
        // the misheard transcript back as a command.
        if (allowLowRetry) {
            setPending(
                PendingChoice.RetryAfterLowConfidence(
                    originalMistakenPhrase = rawText,
                    preferHindi = useHindi
                ),
                ttlMs = 15_000L
            )
            return ExecutionResult(
                spokenResponse = conversationEngine.sayAgainReply(useHindi),
                expectFollowUp = true
            )
        }

        return ExecutionResult(
            spokenResponse = if (useHindi) "Maaf kijiye, abhi samajh nahi aaya." else "Sorry, I couldn't catch that.",
            expectFollowUp = false
        )
    }

    private suspend fun handleActivePending(
        pending: PendingChoice,
        candidates: List<RecognitionCandidate>,
        rawText: String,
        parsed: ParsedIntentResult,
        settings: JarvisSettings,
        useHindi: Boolean,
        onNeedSecondPassGrammar: (suspend () -> List<RecognitionCandidate>)?
    ): ExecutionResult {
        val anyYes = candidates.any { IntentParser.isYesConfirmation(it.text) }
        val anyNo = candidates.any { IntentParser.isNoRejection(it.text) }

        return when (pending) {
            is PendingChoice.Contacts -> {
                if (parsed.intent is JarvisIntent.CancelPendingAction || anyNo) {
                    return ExecutionResult(if (useHindi) "Theek hai, call cancel kar diya." else "Okay, call cancelled.")
                }
                if (parsed.intent is JarvisIntent.ConfirmSelection) {
                    val target = pending.entries.getOrNull(parsed.intent.index)
                    if (target != null) ExecutionResult(placePhoneCall(target))
                    else ExecutionResult("That choice wasn't valid. Call cancelled.")
                } else {
                    handleRecognitionCandidatesInternal(candidates, onNeedSecondPassGrammar, allowLowRetry = false)
                }
            }
            is PendingChoice.Apps -> {
                if (parsed.intent is JarvisIntent.CancelPendingAction || anyNo) {
                    return ExecutionResult(if (useHindi) "Theek hai, cancel kar diya." else "Okay, cancelled.")
                }
                if (parsed.intent is JarvisIntent.ConfirmSelection) {
                    val target = pending.entries.getOrNull(parsed.intent.index)
                    if (target != null) {
                        val ok = appLauncher.launchPackage(target.packageName)
                        if (ok) ExecutionResult(conversationEngine.openingAppReply(target.label, useHindi))
                        else ExecutionResult("Couldn't open ${target.label}.")
                    } else {
                        ExecutionResult("That choice wasn't valid. Cancelled.")
                    }
                } else {
                    handleRecognitionCandidatesInternal(candidates, onNeedSecondPassGrammar, allowLowRetry = false)
                }
            }
            is PendingChoice.ConfirmIntent -> {
                when {
                    anyYes -> {
                        val result = execute(pending.intent, useHindi)
                        // User confirmed the MEDIUM match -> save alias so next time it runs immediately!
                        if (pending.originalMistakenPhrase.isNotBlank() && pending.canonicalCommand.isNotBlank()) {
                            saveAutoCorrectedAliasSafe(
                                mistakenPhrase = pending.originalMistakenPhrase,
                                canonicalCommand = pending.canonicalCommand,
                                actionLabel = pending.actionLabel
                            )
                        }
                        runCatching { musicRepository.logCommand(rawText, result.spokenResponse) }
                        result
                    }
                    anyNo || parsed.intent is JarvisIntent.CancelPendingAction -> {
                        ExecutionResult(if (useHindi) "Theek hai, cancel kar diya." else "Okay, cancelled.")
                    }
                    parsed.confidence == IntentConfidence.HIGH && parsed.intent !is JarvisIntent.Unknown -> {
                        execute(parsed.intent, useHindi)
                    }
                    else -> {
                        ExecutionResult(if (useHindi) "Theek hai, cancel kar diya." else "Okay, cancelled.")
                    }
                }
            }
            is PendingChoice.RetryAfterLowConfidence -> {
                if (anyNo || parsed.intent is JarvisIntent.CancelPendingAction) {
                    return ExecutionResult(if (pending.preferHindi) "Theek hai, chhod diya." else "Okay, never mind.")
                }
                // Re-run full candidate + auto-correct + second-pass pipeline WITHOUT looping another retry
                handleRecognitionCandidatesInternal(
                    candidates = candidates,
                    onNeedSecondPassGrammar = onNeedSecondPassGrammar,
                    allowLowRetry = false
                )
            }
            is PendingChoice.LearnClarification -> {
                if (anyNo || parsed.intent is JarvisIntent.CancelPendingAction) {
                    return ExecutionResult(if (useHindi) "Theek hai, chhod diya." else "Okay, never mind.")
                }

                val customFollowUp = runCatching { customCommandRepository.findMatchingCommand(rawText) }.getOrNull()
                if (customFollowUp != null) {
                    val exec = executeCustomRoutine(customFollowUp, useHindi)
                    learnedPhraseRepository.saveLearnedPhrase(
                        rawUnknownPhrase = pending.originalUnknownPhrase,
                        canonicalCommand = customFollowUp.triggerPhrase,
                        actionLabel = customFollowUp.triggerPhrase
                    )
                    val combinedReply = conversationEngine.learnedPhraseReply(
                        phrase = pending.originalUnknownPhrase,
                        executionReply = exec.spokenResponse,
                        hindi = useHindi
                    )
                    runCatching { musicRepository.logCommand(rawText, combinedReply) }
                    return exec.copy(spokenResponse = combinedReply)
                }

                if (parsed.intent !is JarvisIntent.Unknown &&
                    parsed.intent !is JarvisIntent.Greeting &&
                    parsed.intent !is JarvisIntent.AskAi
                ) {
                    val exec = execute(parsed.intent, useHindi)
                    val canonical = parsed.canonicalCommand.ifBlank { rawText }
                    val label = if (useHindi) parsed.actionSummaryHi.ifBlank { canonical } else parsed.actionSummaryEn.ifBlank { canonical }
                    learnedPhraseRepository.saveLearnedPhrase(
                        rawUnknownPhrase = pending.originalUnknownPhrase,
                        canonicalCommand = canonical,
                        actionLabel = label
                    )
                    val combinedReply = conversationEngine.learnedPhraseReply(
                        phrase = pending.originalUnknownPhrase,
                        executionReply = exec.spokenResponse,
                        hindi = useHindi
                    )
                    runCatching { musicRepository.logCommand(rawText, combinedReply) }
                    return exec.copy(spokenResponse = combinedReply)
                }

                if (IntentParser.looksLikeQuestion(rawText) && settings.allowOnlineAnswers) {
                    return routeOnlineQuestion(rawText, settings, useHindi)
                }

                ExecutionResult(
                    spokenResponse = if (useHindi) "Theek hai, abhi ke liye chhod diya." else "Okay, I'll leave that for now."
                )
            }
            is PendingChoice.ConfirmOnlineLookup -> {
                if (anyYes) {
                    return executeAskAiNow(pending.question, settings, pending.preferHindi)
                }
                ExecutionResult(if (pending.preferHindi) "Theek hai, online check nahi kiya." else "Okay, staying offline.")
            }
            is PendingChoice.EnableInternetForQuestion -> {
                if (!anyYes) {
                    return ExecutionResult(if (pending.preferHindi) "Theek hai, cancel kar diya." else "Okay, staying offline.")
                }

                if (isDeviceLocked()) {
                    return ExecutionResult(conversationEngine.unlockPhoneForWifiReply())
                }

                val launchedPanel = openInternetConnectivityPanel()
                if (!launchedPanel) {
                    return ExecutionResult(conversationEngine.unlockPhoneForWifiReply())
                }

                // Wait up to 30 seconds for connectivity to come online, then automatically retry!
                val connected = awaitInternetConnectivity(timeoutMs = 30_000L)
                if (!connected) {
                    return ExecutionResult(
                        if (pending.preferHindi) {
                            "30 second mein internet connect nahi hua. Connect hone par dobara puchiyega."
                        } else {
                            "Internet didn't connect within 30 seconds. Please ask again once connected."
                        }
                    )
                }

                return executeAskAiNow(pending.question, settings, pending.preferHindi)
            }
        }
    }

    private suspend fun routeOnlineQuestion(
        question: String,
        settings: JarvisSettings,
        preferHindi: Boolean
    ): ExecutionResult {
        if (!isDeviceOnline()) {
            setPending(PendingChoice.EnableInternetForQuestion(question, preferHindi), ttlMs = 25_000L)
            return ExecutionResult(
                spokenResponse = conversationEngine.needInternetAskWifiReply(),
                expectFollowUp = true
            )
        }

        if (settings.askBeforeUsingInternet) {
            setPending(PendingChoice.ConfirmOnlineLookup(question, preferHindi), ttlMs = 25_000L)
            return ExecutionResult(
                spokenResponse = conversationEngine.askBeforeInternetReply(preferHindi),
                expectFollowUp = true
            )
        }

        return executeAskAiNow(question, settings, preferHindi)
    }

    private suspend fun executeAskAiNow(
        question: String,
        settings: JarvisSettings,
        preferHindi: Boolean
    ): ExecutionResult {
        val answer = OnlineKnowledgeClient.answerQuestion(
            question = question,
            geminiApiKey = settings.geminiApiKey,
            preferHindi = preferHindi
        )
        runCatching { musicRepository.logCommand(question, answer) }
        return ExecutionResult(spokenResponse = answer)
    }

    private fun isDeviceOnline(): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }.recoverCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }.getOrDefault(false)
    }

    private fun isDeviceLocked(): Boolean {
        return runCatching {
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            km?.isKeyguardLocked == true
        }.getOrDefault(false)
    }

    private fun openInternetConnectivityPanel(): Boolean {
        val primaryIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            context.startActivity(primaryIntent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Connectivity panel unavailable, trying Wi-Fi settings fallback", e)
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                true
            }.getOrDefault(false)
        }
    }

    private suspend fun awaitInternetConnectivity(timeoutMs: Long): Boolean {
        if (isDeviceOnline()) return true

        val connectedDeferred = CompletableDeferred<Boolean>()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (!connectedDeferred.isCompleted) {
                    connectedDeferred.complete(true)
                }
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    !connectedDeferred.isCompleted
                ) {
                    connectedDeferred.complete(true)
                }
            }
        }

        val registered = runCatching {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(req, callback)
            true
        }.getOrDefault(false)

        return try {
            if (!registered) {
                // Safe polling fallback up to timeoutMs
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline) {
                    if (isDeviceOnline()) return true
                    kotlinx.coroutines.delay(500L)
                }
                isDeviceOnline()
            } else {
                withTimeoutOrNull(timeoutMs) {
                    if (isDeviceOnline()) true else connectedDeferred.await()
                } ?: isDeviceOnline()
            }
        } finally {
            if (registered) {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
        }
    }

    private suspend fun execute(intent: JarvisIntent, hindi: Boolean): ExecutionResult {
        return when (intent) {
            JarvisIntent.DismissWake -> {
                pendingChoice = null
                ExecutionResult(
                    spokenResponse = "",
                    silentDismiss = true,
                    recordAsFalseWake = true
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
            is JarvisIntent.ConfirmSelection -> ExecutionResult("Nothing is waiting for selection.")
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
            is JarvisIntent.PlaySong -> playSongByQueryResult(intent.songQuery, hindi)
            JarvisIntent.PlayLikedSongs -> playLikedSongsResult(hindi)
            is JarvisIntent.PlayPlaylist -> playPlaylistByQueryResult(intent.playlistQuery, hindi)
            JarvisIntent.PauseMusic -> {
                runCatching { musicController.pause() }
                    .onFailure { CrashLogger.logMusicStep("PauseMusic ERROR: ${it.message}") }
                ExecutionResult(if (hindi) "Music pause kar diya." else "Music paused.")
            }
            JarvisIntent.ResumeMusic -> resumeOrStartMusicResult(hindi)
            JarvisIntent.NextTrack -> {
                lastRepeatableIntent = intent
                try {
                    val moved = musicController.next()
                    val title = musicController.playbackState.value.currentSong?.title
                    when {
                        moved && title != null -> ExecutionResult("Playing next: $title.", keepMusicPlayingAfterReply = true)
                        moved -> ExecutionResult("Skipping to next track.", keepMusicPlayingAfterReply = true)
                        else -> ExecutionResult(if (hindi) "Queue ke aakhiri gaane par hain." else "You are already at the end of the queue.")
                    }
                } catch (t: Throwable) {
                    Log.e(TAG, "NextTrack failed safely", t)
                    CrashLogger.logMusicStep("NextTrack ERROR: ${t.javaClass.simpleName}: ${t.message}")
                    ExecutionResult(musicFailedReply(hindi))
                }
            }
            JarvisIntent.PreviousTrack -> {
                lastRepeatableIntent = intent
                try {
                    val ok = musicController.previous()
                    val title = musicController.playbackState.value.currentSong?.title
                    if (title != null) ExecutionResult("Playing $title.", keepMusicPlayingAfterReply = ok)
                    else ExecutionResult("Going back to the previous track.", keepMusicPlayingAfterReply = ok)
                } catch (t: Throwable) {
                    Log.e(TAG, "PreviousTrack failed safely", t)
                    CrashLogger.logMusicStep("PreviousTrack ERROR: ${t.javaClass.simpleName}: ${t.message}")
                    ExecutionResult(musicFailedReply(hindi))
                }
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
            is JarvisIntent.AskAi -> {
                val s = preferences.getSettingsOnce()
                if (!s.allowOnlineAnswers) ExecutionResult(conversationEngine.onlineDisabledReply(hindi))
                else routeOnlineQuestion(intent.question, s, hindi)
            }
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
                setPending(PendingChoice.Apps(lookup.options), ttlMs = 20_000L)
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
            setPending(PendingChoice.Contacts(closeCompetitors.map { it.item }), ttlMs = 20_000L)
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

    private fun musicFailedReply(hindi: Boolean): String {
        return if (hindi) "Music nahi baj paya." else "Couldn't play music."
    }

    private suspend fun resumeOrStartMusicResult(hindi: Boolean): ExecutionResult {
        return try {
            CrashLogger.logMusicStep("Voice command: ResumeMusic / Play Music")
            val resumed = musicController.resume()
            if (resumed) {
                CrashLogger.logMusicStep("ResumeMusic succeeded on existing queue")
                ExecutionResult(
                    spokenResponse = if (hindi) "Music phir se chala rahi hoon." else "Resuming music.",
                    keepMusicPlayingAfterReply = true
                )
            } else {
                val songs = musicRepository.getAllSongsOrScan()
                CrashLogger.logMusicStep("ResumeMusic scanned songs=${songs.size}")
                if (songs.isEmpty()) {
                    ExecutionResult(if (hindi) "Phone mein koi audio file nahi mili." else "No audio files were found on your device.")
                } else {
                    val started = musicController.playQueue(songs, 0)
                    if (started) {
                        ExecutionResult(
                            spokenResponse = "Playing ${songs.first().title}.",
                            keepMusicPlayingAfterReply = true
                        )
                    } else {
                        ExecutionResult(musicFailedReply(hindi))
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "ResumeMusic failed safely", t)
            CrashLogger.logMusicStep("ResumeMusic ERROR: ${t.javaClass.simpleName}: ${t.message}")
            ExecutionResult(musicFailedReply(hindi))
        }
    }

    private suspend fun playSongByQueryResult(query: String, hindi: Boolean): ExecutionResult {
        return try {
            CrashLogger.logMusicStep("Voice command: PlaySong heard=\"$query\"")
            val songs = musicRepository.getAllSongsOrScan()
            CrashLogger.logMusicStep("PlaySong scanned songs=${songs.size}")
            if (songs.isEmpty()) {
                return ExecutionResult(
                    if (hindi) "Phone mein koi audio file nahi mili." else "No audio files were found on your device."
                )
            }

            val trimmedQuery = query.trim()
            val genericPlayRequest = trimmedQuery.isEmpty() ||
                trimmedQuery.equals("music", ignoreCase = true) ||
                trimmedQuery.equals("song", ignoreCase = true) ||
                trimmedQuery.equals("songs", ignoreCase = true) ||
                trimmedQuery.equals("gaana", ignoreCase = true) ||
                trimmedQuery.equals("gana", ignoreCase = true)

            val startIdx: Int
            val chosenTitle: String
            val chosenArtist: String

            if (genericPlayRequest) {
                startIdx = 0
                chosenTitle = songs.first().title
                chosenArtist = songs.first().artist
            } else {
                val match = FuzzyMatcher.findMatches(
                    query = trimmedQuery,
                    candidates = songs,
                    labelSelector = { "${it.title} ${it.artist}" },
                    threshold = 0.52
                ).firstOrNull()

                if (match == null) {
                    CrashLogger.logMusicStep("PlaySong: no match found for \"$trimmedQuery\"")
                    return ExecutionResult(
                        if (hindi) "$trimmedQuery naam ka koi gaana nahi mila." else "I couldn't find a song matching $trimmedQuery on your phone."
                    )
                }
                startIdx = songs.indexOfFirst { it.id == match.item.id }.coerceAtLeast(0)
                chosenTitle = match.item.title
                chosenArtist = match.item.artist
            }

            val started = musicController.playQueue(songs, startIdx)
            CrashLogger.logMusicStep("PlaySong playQueue(startIdx=$startIdx) -> started=$started")
            if (started) {
                ExecutionResult(
                    spokenResponse = "Playing $chosenTitle by $chosenArtist.",
                    keepMusicPlayingAfterReply = true
                )
            } else {
                ExecutionResult(musicFailedReply(hindi))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "playSongByQuery failed safely for \"$query\"", t)
            CrashLogger.logMusicStep("PlaySong ERROR: ${t.javaClass.simpleName}: ${t.message}")
            ExecutionResult(musicFailedReply(hindi))
        }
    }

    private suspend fun playLikedSongsResult(hindi: Boolean): ExecutionResult {
        return try {
            CrashLogger.logMusicStep("Voice command: PlayLikedSongs")
            val liked = musicRepository.getLikedSongsOnce()
            CrashLogger.logMusicStep("PlayLikedSongs count=${liked.size}")
            if (liked.isEmpty()) {
                return ExecutionResult(
                    if (hindi) "Abhi koi liked songs nahi hain." else "You don't have any liked songs yet."
                )
            }
            val started = musicController.playQueue(liked, 0)
            CrashLogger.logMusicStep("PlayLikedSongs playQueue -> started=$started")
            if (started) {
                ExecutionResult(
                    spokenResponse = "Playing your ${liked.size} liked songs, starting with ${liked.first().title}.",
                    keepMusicPlayingAfterReply = true
                )
            } else {
                ExecutionResult(musicFailedReply(hindi))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "playLikedSongs failed safely", t)
            CrashLogger.logMusicStep("PlayLikedSongs ERROR: ${t.javaClass.simpleName}: ${t.message}")
            ExecutionResult(musicFailedReply(hindi))
        }
    }

    private suspend fun playPlaylistByQueryResult(query: String, hindi: Boolean): ExecutionResult {
        return try {
            CrashLogger.logMusicStep("Voice command: PlayPlaylist heard=\"$query\"")
            val playlists = musicRepository.getPlaylistsOnce()
            CrashLogger.logMusicStep("PlayPlaylist totalPlaylists=${playlists.size}")
            if (playlists.isEmpty()) {
                return ExecutionResult(
                    if (hindi) "Abhi koi playlist nahi bani hai." else "You haven't created any playlists yet."
                )
            }

            val match = FuzzyMatcher.findMatches(
                query = query,
                candidates = playlists,
                labelSelector = { it.name },
                threshold = 0.52
            ).firstOrNull()

            if (match == null) {
                CrashLogger.logMusicStep("PlayPlaylist: no match for \"$query\"")
                return ExecutionResult(
                    if (hindi) "$query naam ki playlist nahi mili." else "I couldn't find a playlist named $query."
                )
            }

            val tracks = match.item.songs
            if (tracks.isEmpty()) {
                return ExecutionResult("Playlist ${match.item.name} is empty.")
            }

            val started = musicController.playQueue(tracks, 0)
            CrashLogger.logMusicStep("PlayPlaylist playQueue(tracks=${tracks.size}) -> started=$started")
            if (started) {
                ExecutionResult(
                    spokenResponse = "Playing playlist ${match.item.name}.",
                    keepMusicPlayingAfterReply = true
                )
            } else {
                ExecutionResult(musicFailedReply(hindi))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "playPlaylistByQuery failed safely for \"$query\"", t)
            CrashLogger.logMusicStep("PlayPlaylist ERROR: ${t.javaClass.simpleName}: ${t.message}")
            ExecutionResult(musicFailedReply(hindi))
        }
    }

    private suspend fun likeCurrentSong(liked: Boolean): String {
        return try {
            val current = musicController.playbackState.value.currentSong
                ?: return "No song is currently playing."
            musicRepository.setLiked(current.id, liked)
            if (liked) {
                "Added ${current.title} to your liked songs."
            } else {
                "Removed ${current.title} from your liked songs."
            }
        } catch (t: Throwable) {
            Log.e(TAG, "likeCurrentSong failed safely", t)
            "I couldn't update your liked songs right now."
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
