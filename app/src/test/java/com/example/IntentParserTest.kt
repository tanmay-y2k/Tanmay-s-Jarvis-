package com.example

import com.example.nlp.FuzzyMatcher
import com.example.nlp.IntentParser
import com.example.nlp.JarvisIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local JVM unit tests verifying offline rule-based intent parsing and fuzzy matching.
 */
class IntentParserTest {

    @Test
    fun parsesTimeDateBatteryAndFlashlight() {
        assertEquals(JarvisIntent.TellTime, IntentParser.parse("Hey Jarvis what time is it"))
        assertEquals(JarvisIntent.TellDate, IntentParser.parse("what's the date today"))
        assertEquals(JarvisIntent.TellBattery, IntentParser.parse("check battery level"))
        assertEquals(JarvisIntent.SetFlashlight(true), IntentParser.parse("turn on the flashlight"))
        assertEquals(JarvisIntent.SetFlashlight(false), IntentParser.parse("torch off"))
    }

    @Test
    fun parsesCallsAndAmbiguityConfirmation() {
        assertEquals(JarvisIntent.CallContact("alice smith"), IntentParser.parse("Hey Jarvis call Alice Smith"))
        assertEquals(JarvisIntent.ConfirmSelection(0), IntentParser.parse("one", expectingConfirmation = true))
        assertEquals(JarvisIntent.ConfirmSelection(1), IntentParser.parse("the second", expectingConfirmation = true))
        assertEquals(JarvisIntent.CancelPendingAction, IntentParser.parse("cancel", expectingConfirmation = true))
    }

    @Test
    fun parsesScreenAndPowerMenuCommands() {
        assertEquals(JarvisIntent.LockScreen, IntentParser.parse("lock my phone"))
        assertEquals(JarvisIntent.WakeScreen, IntentParser.parse("wake up screen"))
        assertEquals(JarvisIntent.OpenPowerMenu, IntentParser.parse("open power menu"))
    }

    @Test
    fun parsesMusicCommands() {
        assertEquals(JarvisIntent.PlayLikedSongs, IntentParser.parse("play my liked songs"))
        assertEquals(JarvisIntent.PlayPlaylist("workout"), IntentParser.parse("play playlist workout"))
        assertEquals(JarvisIntent.PlaySong("believer"), IntentParser.parse("play believer"))
        assertEquals(JarvisIntent.PauseMusic, IntentParser.parse("pause music"))
        assertEquals(JarvisIntent.ResumeMusic, IntentParser.parse("resume"))
        assertEquals(JarvisIntent.NextTrack, IntentParser.parse("next song"))
        assertEquals(JarvisIntent.PreviousTrack, IntentParser.parse("previous track"))
        assertEquals(JarvisIntent.VolumeUp, IntentParser.parse("volume up"))
        assertEquals(JarvisIntent.VolumeDown, IntentParser.parse("volume down"))
        assertEquals(JarvisIntent.LikeCurrentSong, IntentParser.parse("like this song"))
    }

    @Test
    fun fuzzyMatcherFindsCloseNames() {
        val contacts = listOf("Jonathan Miller", "Alice Johnson", "Michael Chen")
        val matches = FuzzyMatcher.findMatches("jonatan", contacts, { it })
        assertTrue(matches.isNotEmpty())
        assertEquals("Jonathan Miller", matches.first().item)
    }
}
