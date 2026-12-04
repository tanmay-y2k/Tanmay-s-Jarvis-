package com.example

import com.example.nlp.CorrectionVocabulary
import com.example.nlp.IntentConfidence
import com.example.nlp.JarvisIntent
import com.example.nlp.RecognitionCandidate
import com.example.nlp.SettingsTarget
import com.example.nlp.SpeechAutoCorrector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests verifying Indian-English phonetic auto-correction, vocabulary matching,
 * ambiguity rejection, split/merge fixes, and N-best candidate scoring.
 */
class SpeechAutoCorrectorTest {

    @Test
    fun phoneticKey_normalizesIndianEnglishEquivalences() {
        // v/w + double letters
        assertEquals(
            SpeechAutoCorrector.phoneticKey("whatsapp"),
            SpeechAutoCorrector.phoneticKey("vatsapp")
        )
        // c/k + double vowels
        assertEquals(
            SpeechAutoCorrector.phoneticKey("call"),
            SpeechAutoCorrector.phoneticKey("kaal")
        )
        // ck/k
        assertEquals(
            SpeechAutoCorrector.phoneticKey("lock"),
            SpeechAutoCorrector.phoneticKey("lok")
        )
        // vowels + silent trailing e
        assertEquals(
            SpeechAutoCorrector.phoneticKey("volume"),
            SpeechAutoCorrector.phoneticKey("volyum")
        )
        // vowel shift + th/t
        assertEquals(
            SpeechAutoCorrector.phoneticKey("bluetooth"),
            SpeechAutoCorrector.phoneticKey("bleutooth")
        )
        // s/sh + short vowels
        assertEquals(
            SpeechAutoCorrector.phoneticKey("flash"),
            SpeechAutoCorrector.phoneticKey("flesh")
        )
    }

    @Test
    fun autoCorrectTranscript_fixesUserExamplesAndSplitsMerges() {
        assertEquals("flashlight on karo", SpeechAutoCorrector.autoCorrectTranscript("flash light on karo"))
        assertEquals("flashlight on", SpeechAutoCorrector.autoCorrectTranscript("flesh light on"))
        assertEquals("lock screen", SpeechAutoCorrector.autoCorrectTranscript("lok screen"))
        assertEquals("volume up", SpeechAutoCorrector.autoCorrectTranscript("volyum up"))
        assertEquals("bluetooth on karo", SpeechAutoCorrector.autoCorrectTranscript("bleutooth on karo"))
        assertEquals("open whatsapp", SpeechAutoCorrector.autoCorrectTranscript("open vatsapp"))
        assertEquals("open whatsapp", SpeechAutoCorrector.autoCorrectTranscript("open what sup"))
        assertEquals("open whatsapp", SpeechAutoCorrector.autoCorrectTranscript("open what's app"))
        assertEquals("open whatsapp", SpeechAutoCorrector.autoCorrectTranscript("open whats app"))
        assertEquals("call karo", SpeechAutoCorrector.autoCorrectTranscript("kaal karo"))
        assertEquals("open youtube", SpeechAutoCorrector.autoCorrectTranscript("open you tube"))
        assertEquals("torch on karo", SpeechAutoCorrector.autoCorrectTranscript("torch light on karo"))
    }

    @Test
    fun autoCorrectTranscript_matchesDynamicAppsContactsAndSongs() {
        val dynamicVocab = CorrectionVocabulary(
            knownSingleWords = SpeechAutoCorrector.BASE_COMMAND_WORDS + setOf(
                "rohit", "priya", "kesariya", "arijit", "hotstar"
            ),
            multiWordPhrases = SpeechAutoCorrector.BASE_MULTIWORD_PHRASES,
            appNames = setOf("hotstar"),
            contactWords = setOf("rohit", "priya"),
            songWords = setOf("kesariya", "arijit")
        )

        assertEquals(
            "call rohit",
            SpeechAutoCorrector.autoCorrectTranscript("kaal roheet", dynamicVocab)
        )
        assertEquals(
            "play kesariya",
            SpeechAutoCorrector.autoCorrectTranscript("play kesaria", dynamicVocab)
        )
        assertEquals(
            "open hotstar",
            SpeechAutoCorrector.autoCorrectTranscript("open hotstaar", dynamicVocab)
        )
    }

    @Test
    fun findBestWordCorrection_rejectsAmbiguousMatches() {
        // Two phonetically identical words ("manish" and "maneesh" -> same key) with similar edit distance
        val ambiguousVocab = CorrectionVocabulary(
            knownSingleWords = setOf("manish", "maneesh")
        )
        val result = SpeechAutoCorrector.findBestWordCorrection("manesh", ambiguousVocab)
        assertNull("Ambiguous correction should be rejected rather than guessed", result)
    }

    @Test
    fun selectBestCandidate_picksBetterSecondCandidateAndScoresConfidence() {
        val candidates = listOf(
            RecognitionCandidate(text = "flosh lite off", confidence = 0.72f),
            RecognitionCandidate(text = "flashlight off", confidence = 0.68f),
            RecognitionCandidate(text = "flash late of", confidence = 0.45f)
        )

        val selected = SpeechAutoCorrector.selectBestCandidate(candidates)
        assertEquals(JarvisIntent.SetFlashlight(false), selected.parsed.intent)
        assertEquals(IntentConfidence.HIGH, selected.parsed.confidence)
        assertEquals("flashlight off", selected.correctedTranscript)
        assertFalse(selected.wasAutoCorrected)
    }

    @Test
    fun selectBestCandidate_autoCorrectsIndianAccentHinglishCommands() {
        val flashRes = SpeechAutoCorrector.selectBestCandidate(
            listOf(RecognitionCandidate("flesh light on karo", 0.80f))
        )
        assertEquals(JarvisIntent.SetFlashlight(true), flashRes.parsed.intent)
        assertEquals(IntentConfidence.HIGH, flashRes.parsed.confidence)

        val lockRes = SpeechAutoCorrector.selectBestCandidate(
            listOf(RecognitionCandidate("lok screen", 0.82f))
        )
        assertEquals(JarvisIntent.LockScreen, lockRes.parsed.intent)
        assertEquals(IntentConfidence.HIGH, lockRes.parsed.confidence)
        assertTrue(lockRes.wasAutoCorrected)

        val volRes = SpeechAutoCorrector.selectBestCandidate(
            listOf(RecognitionCandidate("volyum kam karo", 0.78f))
        )
        assertEquals(JarvisIntent.VolumeDown, volRes.parsed.intent)
        assertEquals(IntentConfidence.HIGH, volRes.parsed.confidence)

        val btRes = SpeechAutoCorrector.selectBestCandidate(
            listOf(RecognitionCandidate("bleutooth on karo", 0.75f))
        )
        assertEquals(JarvisIntent.OpenSystemSettings(SettingsTarget.BLUETOOTH), btRes.parsed.intent)
        assertEquals(IntentConfidence.HIGH, btRes.parsed.confidence)

        val waRes = SpeechAutoCorrector.selectBestCandidate(
            listOf(RecognitionCandidate("vatsapp kholo", 0.79f))
        )
        assertTrue(waRes.parsed.intent is JarvisIntent.LaunchApp)
        assertEquals("whatsapp", (waRes.parsed.intent as JarvisIntent.LaunchApp).appQuery)
    }

    @Test
    fun selectBestCandidate_fastPathSkipsAutoCorrectionOnExactHighMatch() {
        val res = SpeechAutoCorrector.selectBestCandidate(
            listOf(
                RecognitionCandidate("turn on flashlight", 0.91f),
                RecognitionCandidate("turn off flashlight", 0.50f)
            )
        )
        assertEquals(JarvisIntent.SetFlashlight(true), res.parsed.intent)
        assertEquals(IntentConfidence.HIGH, res.parsed.confidence)
        assertFalse(res.wasAutoCorrected)
    }
}
