package app.spaceleap.core

/**
 * Recognises a few harmless requests however they are worded: "head to the top of this page", "keep scrolling down".
 *
 * Every word has to be known. One that isn't, such as "sidebar" or "comments", means the request is about something else, and the
 * model gets it. That is what keeps this safe, so a word belongs here only if it can't change what is meant.
 */
internal object WordRules {
    /** One of `topic` and one of `sign` are needed. */
    private class Rule(val line: String, val summary: String, val topic: Set<String>, val sign: Set<String>, val extra: Set<String>)

    private val top = Rule("scroll up 10", "Went to the top", setOf("top"), setOf("top"), setOf("scroll", "scrolling", "head", "return"))
    private val bottom = Rule("scroll down 10", "Went to the bottom", setOf("bottom"), setOf("bottom"), setOf("scroll", "scrolling", "head", "down"))
    private val down = Rule("scroll down", "Scrolled down", setOf("scroll", "scrolling"), setOf("down", "lower"), setOf("keep", "carry", "continue"))
    private val up = Rule("scroll up", "Scrolled up", setOf("scroll", "scrolling"), setOf("up", "higher"), setOf("keep", "carry", "continue"))

    private val filler = setOf(
        "a", "an", "the", "me", "my", "this", "that", "it", "for", "to", "of", "on", "in", "up", "out", "please", "can", "could", "we", "you", "i", "want", "need", "let", "let's", "have", "get", "give",
        "one", "some", "more", "bit", "little", "further", "again", "just", "page", "here", "now", "over", "go", "move", "take", "bring", "show", "see", "jump", "switch", "change", "back", "very",
        "right", "all", "way", "whole", "straight", "there", "browser", "site", "screen",
    )
    /** Said about a thing, these ask for it to be moved, not for going somewhere. */
    private val movers = setOf("move", "take", "bring", "get", "change", "switch", "give")
    private val things = setOf("this", "that", "the", "my", "it", "a")
    private val refusals = setOf("don't", "dont", "not", "never", "no", "stop", "without", "and", "then", "until")
    private val questions = setOf("what", "what's", "which", "who", "why", "how", "is", "where", "when", "does", "do", "are")

    /** `request` is in the form `Instant.normal` gives. */
    fun plan(request: String): LocalPlan? {
        val list = request.split(" ").filter(String::isNotEmpty)
        val words = list.toSet()
        if (list.isEmpty() || list.size > 9 || words.any(refusals::contains) || list.first() in questions) return null
        for ((word, next) in list.zipWithNext()) {
            if (word in movers && next in things) return null
            // A corner of the screen, not the start or end of the page.
            if (word in setOf("top", "bottom") && next in setOf("left", "right")) return null
        }
        val rule = listOf(top, bottom, down, up).singleOrNull { rule ->
            words.any(rule.topic::contains) && words.any(rule.sign::contains) && (rule.topic + rule.sign + rule.extra + filler).containsAll(words)
        } ?: return null
        val chosen = if (words.containsAll(setOf("all", "way"))) when (rule) { down -> bottom; up -> top; else -> rule } else rule
        // It may go on with "and open the last one", so the speaker gets a moment.
        return LocalPlan(listOf(Step(chosen.line)), chosen.summary, isOpenEnded = true)
    }
}
