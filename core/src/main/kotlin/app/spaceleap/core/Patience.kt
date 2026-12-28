package app.spaceleap.core

/**
 * How long to wait after somebody goes quiet before doing what they said. People stop to think in the middle of a sentence.
 * The AI model starts working at the first pause and takes over a second, so for most requests this wait costs nothing.
 */
enum class Patience(private val factor: Double) {
    QUICK(0.6), NATURAL(1.0), PATIENT(1.7);

    /** Seconds from the last sound. `isKnown` is for a request that is complete as it stands, such as "scroll down". */
    fun wait(text: String, isKnown: Boolean): Double = factor * when {
        // The words leave no doubt: "open Notes and".
        Phrases.isUnfinished(text) || isDangling(text) -> 3.0
        isKnown -> 0.6
        // The Mac app also hears it from the tone. Without that, this is its middle way.
        else -> 1.6
    }

    companion object {
        private val alone = setOf("open", "search", "play", "type", "write", "send", "find", "show", "make", "create", "add", "tap", "click", "tell", "go", "set", "turn", "put", "call", "message")
        private val openings = setOf("search for", "look up", "go to", "send a message", "write a", "make a", "create a", "make a new", "create a new", "i need", "i want you to", "can you", "tell me", "show me", "find me")
        private val endings = setOf("which", "whose", "where", "what", "how", "like", "than", "between", "without", "until", "while", "after", "before", "except", "using", "named", "every", "some", "are", "was", "will", "would",
            "should", "could", "it's", "that's", "i'm", "we", "they")

        /** Requests that need something after them, however they sounded. */
        fun isDangling(text: String): Boolean {
            val words = Instant.normal(text).split(" ").filter(String::isNotEmpty)
            return if (words.size <= 1) words.firstOrNull() in alone else words.joinToString(" ") in openings || words.last() in endings
        }
    }
}
