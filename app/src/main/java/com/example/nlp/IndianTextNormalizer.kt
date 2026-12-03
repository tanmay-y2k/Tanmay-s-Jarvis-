package com.example.nlp

/**
 * Offline Indian English, Hinglish, and Hindi text normalizer.
 *
 * Normalizes common Indian pronunciation variants, Devanagari Hindi phrases, Romanized Hinglish
 * expressions, spoken numbers (Hindi + English), and popular Indian app names before intent matching.
 *
 * NOTE: Offline text normalization significantly improves common Indian English, Hindi, and
 * Hinglish commands, though no offline rule set can guarantee 100% coverage of every regional dialect.
 */
object IndianTextNormalizer {

    // Devanagari -> Romanized Hinglish / English phrase mappings for offline Hindi ASR output
    private val devanagariMap: List<Pair<String, String>> = listOf(
        "थिया" to "thia",
        "तिया" to "thia",
        "दिया" to "thia",
        "कुछ नहीं" to "nothing",
        "रहने दो" to "nothing",
        "छोड़ो" to "nothing",
        "व्हाट्सएप" to "whatsapp",
        "व्हाट्सऐप" to "whatsapp",
        "यूट्यूब" to "youtube",
        "क्रोम" to "chrome",
        "इंस्टाग्राम" to "instagram",
        "कैलकुलेटर" to "calculator",
        "कैमरा" to "camera",
        "सेटिंग्स" to "settings",
        "सेटिंग" to "settings",
        "ब्लूटूथ" to "bluetooth",
        "वाईफाई" to "wifi",
        "वाई फाई" to "wifi",
        "लोकेशन" to "location",
        "टॉर्च" to "torch",
        "फ्लैशलाइट" to "flashlight",
        "बत्ती" to "batti",
        "बैटरी" to "battery",
        "टाइम" to "time",
        "समय" to "time",
        "तारीख" to "date",
        "आज का दिन" to "what day is today",
        "आज की तारीख" to "what is the date",
        "वॉल्यूम" to "volume",
        "आवाज़" to "volume",
        "आवाज" to "volume",
        "ब्राइटनेस" to "brightness",
        "रोशनी" to "brightness",
        "अलार्म" to "alarm",
        "टाइमर" to "timer",
        "गाना" to "song",
        "गीत" to "song",
        "म्यूजिक" to "music",
        "खोलो" to "kholo",
        "खोल दो" to "kholo",
        "चालू करो" to "on karo",
        "ऑन करो" to "on karo",
        "जलाओ" to "jala",
        "जला दो" to "jala",
        "बंद करो" to "band karo",
        "ऑफ करो" to "off karo",
        "कम करो" to "kam karo",
        "घटाओ" to "kam karo",
        "बढ़ाओ" to "badhao",
        "बढाओ" to "badhao",
        "तेज करो" to "badhao",
        "रोको" to "pause",
        "बजाओ" to "bajao",
        "सुनाओ" to "sunao",
        "चलाओ" to "chalao",
        "लगाओ" to "lagao",
        "अगला" to "next",
        "पिछला" to "previous",
        "कॉल करो" to "call",
        "फोन लगाओ" to "call",
        "फोन करो" to "call",
        "स्क्रीन लॉक" to "lock screen",
        "होम स्क्रीन" to "home screen",
        "मिनट" to "minutes",
        "सेकंड" to "seconds",
        "बजे" to "o clock",
        "सुबह" to "am",
        "शाम" to "pm",
        "रात" to "pm",
        "क्या" to "kya",
        "कौन" to "kaun",
        "कैसे" to "kaise",
        "कब" to "kab",
        "कहाँ" to "kahan",
        "कितना" to "kitna",
        "बताओ" to "batao",
        "हां" to "haan",
        "हाँ" to "haan",
        "नहीं" to "nahi"
    )

    // Common Indian English / Hinglish pronunciation spellings -> canonical tokens
    private val pronunciationReplacements: List<Pair<Regex, String>> = listOf(
        Regex("\\b(watsapp|whats app|watts app|whatsap|whatsappp|whtsapp)\\b") to "whatsapp",
        Regex("\\b(u tube|you tube|yutube|youtoob|utube)\\b") to "youtube",
        Regex("\\b(insta|insta gram|instgram)\\b") to "instagram",
        Regex("\\b(gpay|g pay|googlepay)\\b") to "google pay",
        Regex("\\b(phone pay|phone pe|fonepe)\\b") to "phonepe",
        Regex("\\b(pay tm|patym)\\b") to "paytm",
        Regex("\\b(camra|kamra)\\b") to "camera",
        Regex("\\b(calci|calculater)\\b") to "calculator",
        Regex("\\b(wi fi|wai fai|wyfy)\\b") to "wifi",
        Regex("\\b(blue tooth|blutooth|blututh)\\b") to "bluetooth",
        Regex("\\b(flash light|fleshlight|tarch|toarch|torchlight)\\b") to "flashlight",
        Regex("\\b(batry|battry|batery)\\b") to "battery",
        Regex("\\b(valume|vollume|awaz|awaaz)\\b") to "volume",
        Regex("\\b(britness|brightnes|roshni|chamak)\\b") to "brightness",
        Regex("\\b(gaana|gana|geet)\\b") to "song",
        Regex("\\b(kholo|khol do|khol de|kholna|khol)\\b") to "kholo",
        Regex("\\b(chalu karo|chalu kar do|chalu kar|on kar do|on karo|on kar)\\b") to "on karo",
        Regex("\\b(band karo|band kar do|band kar|bujha do|off kar do|off karo|off kar)\\b") to "off karo",
        Regex("\\b(thoda kam karo|kam kar do|kam karo|kam kar|neeche karo|slow karo|dheema karo)\\b") to "kam karo",
        Regex("\\b(thoda badhao|badha do|badhao|tej karo|zyada karo|jyada karo|upar karo|full karo)\\b") to "badhao"
    )

    // Spoken Hindi & English number words -> digits for alarms, timers, brightness & confirmations
    private val numberWordMap: Map<String, String> = mapOf(
        "zero" to "0", "shunya" to "0",
        "one" to "1", "ek" to "1", "aik" to "1",
        "two" to "2", "do" to "2",
        "three" to "3", "teen" to "3",
        "four" to "4", "char" to "4", "chaar" to "4",
        "five" to "5", "paanch" to "5", "panch" to "5",
        "six" to "6", "chhe" to "6", "che" to "6", "chhah" to "6",
        "seven" to "7", "saat" to "7", "sat" to "7",
        "eight" to "8", "aath" to "8", "ath" to "8",
        "nine" to "9", "nau" to "9",
        "ten" to "10", "das" to "10",
        "eleven" to "11", "gyarah" to "11",
        "twelve" to "12", "barah" to "12",
        "fifteen" to "15", "pandrah" to "15",
        "twenty" to "20", "bees" to "20",
        "twenty five" to "25", "pachis" to "25",
        "thirty" to "30", "tees" to "30",
        "forty" to "40", "chalis" to "40",
        "forty five" to "45", "paintalis" to "45",
        "fifty" to "50", "pachas" to "50",
        "sixty" to "60", "saath" to "60",
        "seventy" to "70", "eighty" to "80", "ninety" to "90", "hundred" to "100"
    )

    private val hindiMarkers = setOf(
        "kholo", "karo", "kya", "hai", "hain", "aaj", "mera", "meri", "kitna", "kitni",
        "baja", "baje", "kam", "badhao", "thoda", "lagao", "chalu", "band", "batti",
        "jala", "jalao", "sunao", "chalao", "kuch", "nahi", "chhodo", "rehnedo",
        "subah", "shaam", "raat", "gaana", "bajao", "roko", "agla", "pichla",
        "tarikh", "samay", "jao", "dikhado", "kaun", "kaise", "kab", "kahan",
        "kyun", "batao", "bataiye", "haan", "theek", "karna", "chahte"
    )

    /**
     * Detects whether text contains Devanagari Hindi script.
     */
    fun containsDevanagari(rawText: String): Boolean {
        return rawText.any { it in '\u0900'..'\u097F' }
    }

    /**
     * Detects whether the user spoke Hindi / Hinglish so Thia can match their language naturally.
     */
    fun isHindiOrHinglish(rawText: String): Boolean {
        if (containsDevanagari(rawText)) return true
        val words = rawText.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
        return words.any { it in hindiMarkers }
    }

    /**
     * Normalizes Devanagari Hindi, Hinglish, Indian English pronunciations, and spoken numbers.
     */
    fun normalize(rawText: String): String {
        var text = rawText.trim()
        if (text.isEmpty()) return ""

        // 1. Replace Devanagari terms first before stripping non-ASCII punctuation
        for ((dev, mapped) in devanagariMap) {
            if (text.contains(dev)) {
                text = text.replace(dev, " $mapped ")
            }
        }

        // 2. Lowercase and clean punctuation while keeping colons for times like "6:30"
        text = text.lowercase()
            .replace(Regex("[^a-z0-9:\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // 3. Apply Indian English & Hinglish pronunciation normalization
        for ((pattern, replacement) in pronunciationReplacements) {
            text = text.replace(pattern, replacement)
        }

        // 4. Normalize compound spoken numbers first ("twenty five"), then single words
        text = text.replace(Regex("\\btwenty five\\b"), "25")
            .replace(Regex("\\bforty five\\b"), "45")
            .replace(Regex("\\bthirty five\\b"), "35")
            .replace(Regex("\\bfifteen\\b"), "15")

        val tokens = text.split(" ").map { token ->
            // Avoid replacing "do" inside phrases like "what can you do" or "kar do"
            if (token == "do") token else numberWordMap[token] ?: token
        }

        return tokens.joinToString(" ").replace(Regex("\\s+"), " ").trim()
    }
}
