package com.example.nlp

import com.example.data.prefs.ResponseLanguage

/**
 * Natural, non-repetitive offline conversational response generator supporting
 * Indian English and Hinglish / Hindi responses.
 * Rotates phrasing so Thia never sounds robotic by repeating the exact same line back-to-back.
 */
class ConversationEngine {

    private var wakeCounter = 0
    private var greetingCounter = 0
    private var unknownCounter = 0

    fun shouldUseHindi(userSpokenText: String, preference: ResponseLanguage): Boolean {
        return when (preference) {
            ResponseLanguage.HINDI_HINGLISH -> true
            ResponseLanguage.ENGLISH -> false
            ResponseLanguage.AUTO_MATCH -> IndianTextNormalizer.isHindiOrHinglish(userSpokenText)
        }
    }

    /**
     * Short natural reply when the user says "Thia" to wake the assistant.
     */
    fun wakeAck(preference: ResponseLanguage): String {
        val pool = when (preference) {
            ResponseLanguage.HINDI_HINGLISH -> listOf(
                "Haan, boliye.",
                "Ji, main sun rahi hoon.",
                "Bataiye, kya karna hai?"
            )
            else -> listOf(
                "Yes, I'm listening.",
                "Ready. Go ahead.",
                "I'm here. What do you need?",
                "Listening."
            )
        }
        return pool[wakeCounter++ % pool.size]
    }

    fun greetingReply(hindi: Boolean): String {
        val pool = if (hindi) {
            listOf(
                "Namaste! Main Thia hoon. Aapki kya madad karoon?",
                "Hello! Boliye, kya karna hai?"
            )
        } else {
            listOf(
                "Hello! I'm Thia, ready offline. How can I help?",
                "Hi there. Tell me what you'd like to do."
            )
        }
        return pool[greetingCounter++ % pool.size]
    }

    fun unknownReply(rawText: String, hindi: Boolean): String {
        val pool = if (hindi) {
            listOf(
                "Mujhe \"$rawText\" samajh nahi aaya. Aap app kholne, torch, battery ya music ke liye bol sakte hain.",
                "Maaf kijiye, \"$rawText\" ke liye koi command nahi mila."
            )
        } else {
            listOf(
                "I heard \"$rawText\", but I didn't match a command for that.",
                "I'm not sure how to handle \"$rawText\" offline yet. Try saying help."
            )
        }
        return pool[unknownCounter++ % pool.size]
    }

    fun flashlightReply(enabled: Boolean, hindi: Boolean): String {
        return if (hindi) {
            if (enabled) "Flashlight on kar diya hai." else "Flashlight band kar diya hai."
        } else {
            if (enabled) "Flashlight turned on." else "Flashlight turned off."
        }
    }

    fun openingAppReply(appName: String, hindi: Boolean): String {
        return if (hindi) "$appName khol rahi hoon." else "Opening $appName."
    }

    fun appNotFoundReply(query: String, hindi: Boolean): String {
        return if (hindi) {
            "Aapke phone mein $query app nahi mila."
        } else {
            "I couldn't find $query installed on your phone."
        }
    }

    fun batteryReply(percent: Int, isCharging: Boolean, hindi: Boolean): String {
        return if (hindi) {
            val charge = if (isCharging) " aur phone charge ho raha hai" else ""
            "Aapki battery $percent percent hai$charge."
        } else {
            val charge = if (isCharging) " and charging" else ""
            "Your battery is at $percent percent$charge."
        }
    }

    fun timeReply(formattedTime: String, hindi: Boolean): String {
        return if (hindi) "Abhi $formattedTime baje hain." else "It is $formattedTime."
    }

    fun dateReply(formattedDate: String, hindi: Boolean): String {
        return if (hindi) "Aaj $formattedDate hai." else "Today is $formattedDate."
    }

    fun volumeReply(directionUp: Boolean, percent: Int, hindi: Boolean): String {
        return if (hindi) {
            if (directionUp) "Volume badha kar $percent percent kar diya."
            else "Volume kam kar ke $percent percent kar diya."
        } else {
            if (directionUp) "Volume raised to $percent percent."
            else "Volume lowered to $percent percent."
        }
    }

    fun settingsOpenedReply(target: SettingsTarget, hindi: Boolean): String {
        return if (hindi) "${target.label} settings khol rahi hoon." else "Opening ${target.label} settings."
    }
}
