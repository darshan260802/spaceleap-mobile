package app.spaceleap.core

/** Takes out what people say while thinking: "umm", "hmm" and words said twice. Corrections such as "no, wait" stay. */
object SpokenTidy {
    private val sounds = setOf("um", "umm", "ummm", "uh", "uhh", "uhhh", "uhm", "erm", "ehm", "hm", "hmm", "hmmm", "mm", "mmm", "mmmm", "mhm", "mmhmm")
    /** These are also words, so they only count when set apart by a comma or a full stop. */
    private val doubtful = setOf("hum", "ah", "ahh", "eh", "er")
    /** Said twice, these are always a stumble. */
    private val small = setOf("the", "a", "an", "to", "and", "of", "my", "i", "for", "with")
    private val numbers = setOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "twenty", "thirty", "forty", "fifty",
        "sixty", "seventy", "eighty", "ninety", "hundred", "thousand")

    fun tidy(text: String): String {
        if (wantsExactWords(text)) return text
        val words = text.split(space).filter(String::isNotEmpty)
        val kept = mutableListOf<String>()
        for (word in words) {
            val plain = core(word)
            val last = kept.lastOrNull()?.let(::core).orEmpty()
            val isMeasure = plain == "mm" && last.lastOrNull()?.isDigit() == true
            if ((plain in sounds && !isMeasure) || (plain in doubtful && ending(word).isNotEmpty())) {
                // The sentence still ends where it ended.
                val end = ending(word).lastOrNull()
                if (end != null && end != ',' && kept.isNotEmpty()) kept[kept.lastIndex] = bare(kept.last()) + end
                continue
            }
            val previous = kept.lastOrNull()
            if (previous != null && plain.isNotEmpty() && plain == last) {
                val isStumble = previous.endsWith(",") || (previous.endsWith(".") && word.first().isLowerCase())
                if (plain in small || (isRepeatable(plain) && isStumble)) { kept[kept.lastIndex] = bare(previous) + ending(word); continue }
            }
            // Taking a sound out can leave "and, check".
            if (previous != null && previous.endsWith(",") && last in small) kept[kept.lastIndex] = bare(previous)
            kept += word
        }
        val result = kept.joinToString(" ")
        return if (words.firstOrNull()?.first()?.isUpperCase() == true) result.replaceFirstChar(Char::uppercase) else result
    }

    /** "Play it on YouTube and then stop" asks for nothing after playing. A model may take that "stop" for the whole request. */
    fun withoutEnding(text: String): String {
        val end = if (wantsExactWords(text)) null else ending.find(text)
        val rest = text.take(end?.range?.first ?: return text)
        return if (rest.trim().split(space).size >= 2) rest else text
    }

    /** Those last words on their own, said after a pause. */
    internal fun isEnding(plain: String) = plain in setOf("and then stop", "then stop", "and stop", "and then stop there", "then stop there", "and then you can stop", "then you can stop")

    /** Requests to type something are read word for word. */
    fun wantsExactWords(text: String): Boolean {
        val lower = text.lowercase()
        return lower.startsWith("type ") || lower.startsWith("dictate ") || listOf("and type ", "then type ", "word for word", "exactly as i say").any { it in lower }
    }

    private val space = Regex("\\s+")
    private val ending = Regex("[\\s,.]+(?:and then|then|and)[\\s,]+stop(?:\\s+(?:there|here|after that))?[\\s.!]*$", RegexOption.IGNORE_CASE)
    private fun core(word: String) = word.lowercase().filter { it.isLetterOrDigit() || it == '\'' }
    private fun ending(word: String) = word.takeLastWhile { it in ",.!?…" }
    private fun bare(word: String) = word.dropLastWhile { it in ",.!?…" }
    /** "Twenty, twenty" is a number being read out. */
    private fun isRepeatable(word: String) = word !in numbers && word.none(Char::isDigit)
}
