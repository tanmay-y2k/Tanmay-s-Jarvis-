package com.example

import com.example.nlp.BrightnessAction
import com.example.nlp.FuzzyMatcher
import com.example.nlp.IntentParser
import com.example.nlp.JarvisIntent
import com.example.nlp.SettingsTarget
import com.example.voice.WakeWordMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local JVM unit tests verifying THIA offline intent parsing across Indian English,
 * Hinglish, Devanagari Hindi, accidental-wake dismissal ("nothing"), app launching,
 * device controls, alarms/timers, music, fuzzy matching, and whisper-friendly wake matching.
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

        // Longer normal sentences containing similar words must NOT falsely wake
        assertFalse(WakeWordMatcher.matches("I met diya at the market today", defaultSens))
        assertFalse(WakeWordMatcher.matches("please bring tea and biscuits", defaultSens))
        assertFalse(WakeWordMatcher.matches("the weather is nice", defaultSens))
        assertFalse(WakeWordMatcher.matches("tea", defaultSens))
        assertFalse(WakeWordMatcher.matches("this", defaultSens))

        // Low sensitivity is stricter on soft variants like standalone "dia"
        assertFalse(WakeWordMatcher.matches("dia", 0.25f))
        assertTrue(WakeWordMatcher.matches("thia", 0.25f))
    }
}
