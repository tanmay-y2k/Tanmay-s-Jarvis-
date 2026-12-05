package com.example.nlp

import com.example.data.prefs.ResponseLanguage

/**
 * Natural, non-repetitive offline conversational response generator supporting
 * Indian English and Hinglish / Hindi responses.
 * Rotates short conversational phrasing so Thia never sounds robotic by repeating the same line.
 */
class ConversationEngine {

    private var wakeCounter = 0
    private var greetingCounter = 0
    private var unknownCounter = 0
    private var timeCounter = 0
    private var batteryCounter = 0
    private var flashCounter = 0
    private var appCounter = 0
    private var volCounter = 0

    fun shouldUseHindi(userSpokenText: String, preference: ResponseLanguage): Boolean {
        return when (preference) {
            ResponseLanguage.HINDI_HINGLISH -> true
            ResponseLanguage.ENGLISH -> false
            ResponseLanguage.AUTO_MATCH -> IndianTextNormalizer.isHindiOrHinglish(userSpokenText)
        }
    }

    /**
     * Short natural reply when the user enables optional spoken wake replies.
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
                "Listening."
            )
        }
        return pool[wakeCounter++ % pool.size]
    }

    fun greetingReply(hindi: Boolean): String {
        val pool = if (hindi) {
            listOf(
                "Namaste! Main Thia hoon, Tanmay's Hands-free Intelligent Assistant. Boliye kya karna hai?",
                "Hello! Main taiyaar hoon. Aapki kya madad karoon?"
            )
        } else {
            listOf(
                "Hello! I'm Thia, Tanmay's Hands-free Intelligent Assistant, ready offline. How can I help?",
                "Hi there. Tell me what you'd like to do."
            )
        }
        return pool[greetingCounter++ % pool.size]
    }

    fun unknownReply(rawText: String, hindi: Boolean): String {
        val pool = if (hindi) {
            listOf(
                "Aap kya karna chahte hain?",
                "Mujhe yeh samajh nahi aaya. Aap kya karna chahte hain?"
            )
        } else {
            listOf(
                "What would you like me to do?",
                "I'm not sure what you want for \"$rawText\". Tell me the command so I can remember it."
            )
        }
        return pool[unknownCounter++ % pool.size]
    }

    fun sayAgainReply(hindi: Boolean): String {
        return if (hindi) "Dobara boliye." else "Please say that again."
    }

    fun confirmMediumActionReply(actionDescription: String, hindi: Boolean): String {
        return if (hindi) {
            "Kya aap $actionDescription karna chahte hain?"
        } else {
            "Did you want me to $actionDescription? Say yes or no."
        }
    }

    fun learnedPhraseReply(phrase: String, executionReply: String, hindi: Boolean): String {
        return if (hindi) {
            "$executionReply Maine \"$phrase\" yaad rakh liya hai."
        } else {
            "$executionReply I'll remember \"$phrase\" for next time."
        }
    }

    fun needInternetAskWifiReply(): String {
        return "Iske liye internet chahiye. Kya main Wi-Fi on karun?"
    }

    fun askBeforeInternetReply(hindi: Boolean): String {
        return if (hindi) {
            "Iska jawab dene ke liye internet use karna hoga. Kya main online dekhun?"
        } else {
            "I need internet to look that up. Shall I check online?"
        }
    }

    fun unlockPhoneForWifiReply(): String {
        return "Phone unlock karke dobara boliye."
    }

    fun onlineDisabledReply(hindi: Boolean): String {
        return if (hindi) {
            "Online answers Settings mein band hain. Aap Settings se allow kar sakte hain."
        } else {
            "Online answers are turned off in Settings."
        }
    }

    fun flashlightReply(enabled: Boolean, hindi: Boolean): String {
        val pool = if (hindi) {
            if (enabled) listOf("Flashlight on kar diya hai.", "Torch jala diya hai.", "Light on ho gayi hai.")
            else listOf("Flashlight band kar diya hai.", "Torch off kar diya hai.", "Light band ho gayi hai.")
        } else {
            if (enabled) listOf("Flashlight turned on.", "Torch is on.", "Light is on now.")
            else listOf("Flashlight turned off.", "Torch is off.", "Light is off now.")
        }
        return pool[flashCounter++ % pool.size]
    }

    fun openingAppReply(appName: String, hindi: Boolean): String {
        val pool = if (hindi) {
            listOf("$appName khol rahi hoon.", "$appName open kar diya.", "Chaliye, $appName kholti hoon.")
        } else {
            listOf("Opening $appName.", "Launching $appName now.", "Here is $appName.")
        }
        return pool[appCounter++ % pool.size]
    }

    fun appNotFoundReply(query: String, hindi: Boolean): String {
        return if (hindi) {
            "Aapke phone mein $query app nahi mila."
        } else {
            "I couldn't find $query installed on your phone."
        }
    }

    fun batteryReply(percent: Int, isCharging: Boolean, hindi: Boolean): String {
        val pool = if (hindi) {
            val charge = if (isCharging) " aur phone charge ho raha hai" else ""
            listOf(
                "Abhi battery $percent percent hai$charge.",
                "Battery level $percent percent par hai$charge."
            )
        } else {
            val charge = if (isCharging) " and charging" else ""
            listOf(
                "Battery is at $percent percent$charge.",
                "You have $percent percent battery left$charge."
            )
        }
        return pool[batteryCounter++ % pool.size]
    }

    fun timeReply(formattedTime: String, hindi: Boolean): String {
        val pool = if (hindi) {
            listOf("Abhi $formattedTime baje hain.", "Time $formattedTime ho raha hai.")
        } else {
            listOf("It is $formattedTime.", "The time is $formattedTime.")
        }
        return pool[timeCounter++ % pool.size]
    }

    fun dateReply(formattedDate: String, hindi: Boolean): String {
        return if (hindi) "Aaj $formattedDate hai." else "Today is $formattedDate."
    }

    fun volumeReply(directionUp: Boolean, percent: Int, hindi: Boolean): String {
        val pool = if (hindi) {
            if (directionUp) listOf("Awaaz badha kar $percent percent kar di hai.", "Volume $percent percent kar diya.")
            else listOf("Awaaz kam kar ke $percent percent kar di hai.", "Volume $percent percent par set hai.")
        } else {
            if (directionUp) listOf("Volume raised to $percent percent.", "Turned volume up to $percent percent.")
            else listOf("Volume lowered to $percent percent.", "Turned volume down to $percent percent.")
        }
        return pool[volCounter++ % pool.size]
    }

    fun settingsOpenedReply(target: SettingsTarget, hindi: Boolean): String {
        return if (hindi) "${target.label} settings khol rahi hoon." else "Opening ${target.label} settings."
    }
}
