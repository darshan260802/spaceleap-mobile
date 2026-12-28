package app.spaceleap.core

import kotlin.math.max

/**
 * Recognisers write names they don't know as ordinary words that sound the same: "get up" for GitHub. Where a request must
 * name an app or a site, the words are compared by sound with the names that exist.
 */
object SoundAlike {
    /** Sites people ask for by name. Installed apps are added to these. */
    val sites = listOf("GitHub", "YouTube", "Google", "Google Maps", "Wikipedia", "Reddit", "Netflix", "Flipkart")
    private val openers = listOf("open up the ", "open up ", "open the ", "open ", "go to the ", "go to ", "launch ", "switch to ", "take me to ", "visit ")

    /** The request with a misheard name put right, or null when nothing needs it or it isn't clear enough. */
    fun corrected(request: String, names: Collection<String>): String? {
        val text = Instant.normal(request)
        openers.firstOrNull(text::startsWith)?.let { opener ->
            val rest = text.removePrefix(opener)
            val end = listOf(" and ", " then ", " for ", " in ", " on ").map(rest::indexOf).filter { it >= 0 }.minOrNull() ?: rest.length
            // "For" may also be a part of the name as it was heard.
            for (cut in listOf(rest.length, end)) name(rest.take(cut), names)?.let { return opener + it + rest.drop(cut) }
            return null
        }
        if (text.startsWith("search ") && !text.startsWith("search for ") && " for " in text) {
            val split = text.indexOf(" for ")
            return name(text.substring(7, split), names)?.let { "search " + it + text.drop(split) }
        }
        val split = text.lastIndexOf(" on ")
        return if (split < 0) null else name(text.drop(split + 4), names)?.let { text.take(split + 4) + it }
    }

    fun name(words: String, names: Collection<String>): String? {
        fun isName(text: String) = names.any { letters(it) == letters(text) }
        if (isName(words)) return null
        val said = listOf(" website", " site", " app", ".com").fold(words) { text, ending -> text.removeSuffix(ending) }
        val first = said.split(" ").first()
        if (said.isBlank() || said.split(" ").size > 4 || isName(said)) return null
        // "Contact us" was heard well. It only looks like the app Contacts.
        if (first.length >= 5 && first.length != said.length && names.any { letters(it).startsWith(first) }) return null
        val heard = sounds(said)
        val ranked = names.toSet().map { it to likeness(heard, sounds(it)) }.sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
        val best = ranked.firstOrNull()?.takeIf { it.second >= 0.79 } ?: return null
        val second = ranked.drop(1).firstOrNull { letters(it.first) != letters(best.first) }
        return if (second != null && best.second - second.second < 0.06) null else best.first
    }

    private fun letters(text: String) = text.lowercase().filter(Char::isLetterOrDigit)

    private val digits = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
    private val spellings = listOf("tch" to "C", "sch" to "sk", "ch" to "C", "sh" to "S", "tion" to "San", "ph" to "f", "gh" to "g", "th" to "t", "wh" to "w", "ck" to "k", "dg" to "j",
        "x" to "ks", "q" to "k", "ce" to "sa", "ci" to "sa", "cy" to "sa", "c" to "k", "w" to "v", "z" to "s")

    /** One letter per sound. All vowels become "a": accents differ most in those. */
    internal fun sounds(text: String): String {
        var plain = text.lowercase()
        digits.forEachIndexed { digit, word -> plain = plain.replace(digit.toString(), word) }
        plain = plain.filter(Char::isLetter)
        for ((written, spoken) in spellings) plain = plain.replace(written, spoken)
        return buildString {
            for (letter in plain) {
                val sound = if (letter in "aeiouy") 'a' else letter
                if (sound != 'h' && lastOrNull() != sound) append(sound)
            }
        }
    }

    private val close = listOf("pb" to 0.25, "td" to 0.25, "kg" to 0.25, "fv" to 0.25, "sS" to 0.25, "SC" to 0.25, "jC" to 0.35, "jg" to 0.4, "mn" to 0.4,
        "lr" to 0.5, "mb" to 0.5, "bv" to 0.4, "pf" to 0.4, "js" to 0.5).flatMap { (pair, cost) -> listOf((pair[0] to pair[1]) to cost, (pair[1] to pair[0]) to cost) }.toMap()

    /** 1 for the same sounds. Each different consonant counts against the length of the name, a vowel hardly. */
    private fun likeness(a: String, b: String): Double {
        val size = max(a.count { it != 'a' }, b.count { it != 'a' })
        // Short names are too easily like something else.
        if (size < 3) return 0.0
        fun alone(sound: Char) = when (sound) { 'a' -> 0.12; 'r' -> 0.8; else -> 0.85 }
        var row = b.runningFold(0.0) { sum, sound -> sum + alone(sound) }
        for (one in a) {
            val next = mutableListOf(row[0] + alone(one))
            b.forEachIndexed { index, other ->
                val swap = if (one == other) 0.0 else if (one == 'a' || other == 'a') 1.0 else close[one to other] ?: 1.0
                next += minOf(row[index] + swap, row[index + 1] + alone(one), next[index] + alone(other))
            }
            row = next
        }
        // The first sound is the one heard best.
        val start = if (a[0] == b[0] || (a[0] to b[0]) in close) 0.0 else 0.5
        return max(0.0, 1 - (row[b.length] + start) / size)
    }
}
