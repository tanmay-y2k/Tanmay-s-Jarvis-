package com.example

import com.example.nlp.BrightnessAction
import com.example.nlp.FuzzyMatcher
import com.example.nlp.IntentConfidence
import com.example.nlp.IntentParser
import com.example.nlp.JarvisIntent
import com.example.nlp.SettingsTarget
import com.example.voice.WakeIsolationFilter
import com.example.voice.WakeWordMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local JVM unit tests verifying THIA offline intent parsing, Hindi/Hinglish/English synonyms,
 * flexible word order & filler stripping, question vs casual-chatter classification,
 * and wake-word isolation + adaptive strictness logic.
 */
class IntentParserTest {

    @Test
    fun parsesAccidentalWakeDismissal() {
        assertEquals(JarvisIntent.DismissWake, IntentParser.parse("nothing"))
        assertEquals(JarvisIntent.DismissWake, IntentParser.parse("Thia nothing"))
        assertEquals(JarvisIntent.DismissWake, IntentParser.parse("kuch nahi"))
        assertEquals(JarvisIntent.DismissWake, IntentParser.parse("never mind"))
        assertEquals(JarvisIntent.DismissWake, IntentParser.parse("chhodo"))
        assertEquals(JarvisIntent.DismissWake, IntentParser.parse("कुछ नहीं"))
    }

    @Test
    fun parsesIndianEnglishHinglishAndHindiCommands() {
        assertEquals(JarvisIntent.LaunchApp("whatsapp"), IntentParser.parse("Open WhatsApp."))
        assertEquals(JarvisIntent.LaunchApp("youtube"), IntentParser.parse("YouTube kholo."))
        assertEquals(JarvisIntent.LaunchApp("chrome"), IntentParser.parse("Chrome open kar."))
        assertEquals(JarvisIntent.LaunchApp("calculator"), IntentParser.parse("Calculator kholo."))
        assertEquals(JarvisIntent.SetFlashlight(true), IntentParser.parse("Torch on karo."))
        assertEquals(JarvisIntent.OpenSystemSettings(SettingsTarget.BLUETOOTH), IntentParser.parse("Mera Bluetooth on kar do."))
        assertEquals(JarvisIntent.TellTime, IntentParser.parse("Aaj ka time kya hai?"))
        assertEquals(JarvisIntent.TellBattery, IntentParser.parse("What is the battery percentage?"))
        assertEquals(JarvisIntent.VolumeDown, IntentParser.parse("Volume thoda kam karo."))
    }

    @Test
    fun parsesSynonymsFlexibleOrderAndFillers() {
        assertEquals(JarvisIntent.SetFlashlight(true), IntentParser.parse("batti jala do please yaar"))
        assertEquals(JarvisIntent.SetFlashlight(false), IntentParser.parse("zara roshni... nahi torch band kar do"))
        assertEquals(JarvisIntent.SetFlashlight(false), IntentParser.parse("light off kar do na"))
        assertEquals(JarvisIntent.LockScreen, IntentParser.parse("phone band karo"))
        assertEquals(JarvisIntent.LockScreen, IntentParser.parse("display band"))
        assertEquals(JarvisIntent.VolumeUp, IntentParser.parse("thoda tez kar do awaaz yaar"))
        assertEquals(JarvisIntent.VolumeUp, IntentParser.parse("sound increase please"))
        assertEquals(JarvisIntent.VolumeDown, IntentParser.parse("awaaz kam kar do"))
        assertEquals(JarvisIntent.CallContact("rohit"), IntentParser.parse("zara rohit ko phone lagao"))
        assertEquals(JarvisIntent.LaunchApp("youtube"), IntentParser.parse("chalu karo youtube please"))
        assertEquals(JarvisIntent.ResumeMusic, IntentParser.parse("gaana lagao"))
        assertEquals(JarvisIntent.ResumeMusic, IntentParser.parse("song chalao"))
        assertEquals(JarvisIntent.ResumeMusic, IntentParser.parse("music baja"))
        assertEquals(JarvisIntent.PlaySong("kesariya"), IntentParser.parse("sunao kesariya"))
    }

    @Test
    fun distinguishesQuestionsFromCasualChatterAndOfflineCommands() {
        // Offline time/battery commands MUST stay high confidence, never routed to AskAi
        val timeRes = IntentParser.parseWithConfidence("Aaj ka time kya hai?")
        assertEquals(IntentConfidence.HIGH, timeRes.confidence)
        assertEquals(JarvisIntent.TellTime, timeRes.intent)

        // Open-ended questions produce LOW offline match + looksLikeQuestion = true
        val wikiRes = IntentParser.parseWithConfidence("who is the prime minister of india")
        assertEquals(IntentConfidence.LOW, wikiRes.confidence)
        assertTrue(IntentParser.looksLikeQuestion("who is the prime minister of india"))
        assertTrue(IntentParser.looksLikeQuestion("batao aaj ka mausam kaisa hai"))

        // 8+ word non-question family conversation is treated as casual chatter (ignored silently)
        val chatter = "everyone is coming home for dinner tonight after eight"
        assertEquals(IntentConfidence.LOW, IntentParser.parseWithConfidence(chatter).confidence)
        assertTrue(IntentParser.isLongCasualChatter(chatter))
        assertFalse(IntentParser.isLongCasualChatter("what is the distance between delhi and mumbai today"))
    }

    @Test
    fun parsesDeviceControlsAlarmsTimersBrightnessAndNavigation() {
        assertEquals(JarvisIntent.OpenSystemSettings(SettingsTarget.WIFI), IntentParser.parse("open wifi settings"))
        assertEquals(JarvisIntent.OpenSystemSettings(SettingsTarget.LOCATION), IntentParser.parse("open location settings"))
        assertEquals(JarvisIntent.OpenSystemSettings(SettingsTarget.DISPLAY), IntentParser.parse("display settings"))
        assertEquals(JarvisIntent.AdjustBrightness(BrightnessAction.SET, 70), IntentParser.parse("set brightness to 70 percent"))
        assertEquals(JarvisIntent.AdjustBrightness(BrightnessAction.UP), IntentParser.parse("increase brightness"))
        assertEquals(JarvisIntent.SetTimer(300), IntentParser.parse("set a timer for 5 minutes"))
        assertEquals(JarvisIntent.SetAlarm(7, 30), IntentParser.parse("set alarm for 7:30 am"))
        assertEquals(JarvisIntent.SetDoNotDisturb(true), IntentParser.parse("turn on do not disturb"))
        assertEquals(JarvisIntent.GoHome, IntentParser.parse("go to home screen"))
        assertEquals(JarvisIntent.OpenRecents, IntentParser.parse("open recent apps"))
        assertEquals(JarvisIntent.CloseCurrentApp, IntentParser.parse("close this app"))
    }

    @Test
    fun parsesCallsMusicAndConfirmation() {
        assertEquals(JarvisIntent.CallContact("alice smith"), IntentParser.parse("Thia call Alice Smith"))
        assertEquals(JarvisIntent.ConfirmSelection(0), IntentParser.parse("one", expectingConfirmation = true))
        assertEquals(JarvisIntent.ConfirmSelection(1), IntentParser.parse("second", expectingConfirmation = true))
        assertEquals(JarvisIntent.CancelPendingAction, IntentParser.parse("cancel", expectingConfirmation = true))
        assertEquals(JarvisIntent.PlayLikedSongs, IntentParser.parse("play my liked songs"))
        assertEquals(JarvisIntent.PlayPlaylist("workout"), IntentParser.parse("play playlist workout"))
        assertEquals(JarvisIntent.PlaySong("believer"), IntentParser.parse("play believer"))
        assertEquals(JarvisIntent.LikeCurrentSong, IntentParser.parse("like this song"))
        assertEquals(JarvisIntent.RepeatLastAction, IntentParser.parse("thoda aur"))
    }

    @Test
    fun fuzzyMatcherFindsCloseNames() {
        val contacts = listOf("Jonathan Miller", "Alice Johnson", "Michael Chen")
        val matches = FuzzyMatcher.findMatches("jonatan", contacts, { it })
        assertTrue(matches.isNotEmpty())
        assertEquals("Jonathan Miller", matches.first().item)
    }

    @Test
    fun wakeWordMatcherHandlesIndianVariantsAndRejectsSentences() {
        val defaultSens = 0.78f
        val variants = listOf(
            "thia", "thea", "tia", "thiya", "theya", "tiya", "diya", "dia", "tea a",
            "hey thia", "ok thea", "hello tia", "hey diya", "ok tea a"
        )
        variants.forEach { phrase ->
            assertTrue("Expected wake match for '$phrase'", WakeWordMatcher.matches(phrase, defaultSens))
        }

        // Longer normal sentences or [unk] chatter must NOT falsely wake
        assertFalse(WakeWordMatcher.matches("I met diya at the market today", defaultSens))
        assertFalse(WakeWordMatcher.matches("[unk] [unk] thia", defaultSens))
        assertFalse(WakeWordMatcher.matches("[unk] diya", defaultSens))
        assertFalse(WakeWordMatcher.matches("please bring tea and biscuits", defaultSens))
        assertFalse(WakeWordMatcher.matches("the weather is nice", defaultSens))
        assertFalse(WakeWordMatcher.matches("tea", defaultSens))
        assertFalse(WakeWordMatcher.matches("this", defaultSens))

        // Low sensitivity is stricter on soft variants like standalone "dia"
        assertFalse(WakeWordMatcher.matches("dia", 0.25f))
        assertTrue(WakeWordMatcher.matches("thia", 0.25f))
    }

    @Test
    fun wakeIsolationFilterRejectsFamilyConversationAndTracksAdaptiveStrictness() {
        var fakeNow = 10_000L
        val filter = WakeIsolationFilter(clockMs = { fakeNow })

        // 1. Quiet pause -> speech burst -> needs 2 consecutive partials (or 1 final)
        fakeNow += 320L
        filter.onAudioEnergyFrame(rawRms = 60f, quietHomeMode = false, nowMs = fakeNow)
        fakeNow += 64L
        filter.onAudioEnergyFrame(rawRms = 420f, quietHomeMode = false, nowMs = fakeNow)
        // First partial alone does not trigger
        assertFalse(filter.evaluateTranscript("thia", isFinal = false, baseSensitivity = 0.78f, quietHomeMode = false, nowMs = fakeNow))
        fakeNow += 64L
        filter.onAudioEnergyFrame(rawRms = 450f, quietHomeMode = false, nowMs = fakeNow)
        // Second consecutive partial triggers cleanly (~64 ms)
        assertTrue(filter.evaluateTranscript("thia", isFinal = false, baseSensitivity = 0.78f, quietHomeMode = false, nowMs = fakeNow))

        // 2. Reject mid-sentence wake during continuous 2-second speech with NO pause
        filter.resetAudioWindow()
        for (i in 1..25) {
            fakeNow += 70L
            filter.onAudioEnergyFrame(rawRms = 900f, quietHomeMode = false, nowMs = fakeNow)
        }
        assertFalse(filter.evaluateTranscript("thia", isFinal = true, baseSensitivity = 0.78f, quietHomeMode = false, nowMs = fakeNow))

        // 3. Soft whisper in quiet room still passes even if RMS stays modest
        filter.resetAudioWindow()
        fakeNow += 400L
        filter.onAudioEnergyFrame(rawRms = 75f, quietHomeMode = false, nowMs = fakeNow)
        assertTrue(filter.evaluateTranscript("thia", isFinal = true, baseSensitivity = 0.78f, quietHomeMode = false, nowMs = fakeNow))

        // 4. Quiet home mode rejects weak "dia" without breaking "thia"
        assertFalse(filter.evaluateTranscript("dia", isFinal = true, baseSensitivity = 0.78f, quietHomeMode = true, nowMs = fakeNow))

        // 5. Adaptive strictness activates for 30 minutes after 3 dismissals within 10 minutes
        assertFalse(filter.isAdaptiveStrictnessActive(fakeNow))
        filter.recordFalseOrEmptyWake(fakeNow)
        fakeNow += 60_000L
        filter.recordFalseOrEmptyWake(fakeNow)
        fakeNow += 60_000L
        filter.recordFalseOrEmptyWake(fakeNow)
        assertTrue(filter.isAdaptiveStrictnessActive(fakeNow))
        assertTrue(filter.isAdaptiveStrictnessActive(fakeNow + 20 * 60_000L))
        assertFalse(filter.isAdaptiveStrictnessActive(fakeNow + 31 * 60_000L))
    }
}
