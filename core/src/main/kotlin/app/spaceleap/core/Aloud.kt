package app.spaceleap.core

/**
 * Decides whether a reply is read aloud.
 *
 * Off means off by the user's choice: muted by hand, or a pill that opens for typing. While the microphone waits to be held, or after it closed by
 * itself, replies are still spoken.
 */
class Aloud {
    enum class Answer { NOW, AFTER_KEY, NEVER }

    /** The user wants the microphone off. It ends when they talk again or open the pill anew. */
    var isMicOff = false

    /** `isWanted` is "Speak replies" and `evenWhenOff` "Speak when the microphone is off". Nothing is said over a user who holds the microphone. */
    fun answer(isWanted: Boolean, evenWhenOff: Boolean, isHeld: Boolean) = when {
        !isWanted || (isMicOff && !evenWhenOff) -> Answer.NEVER
        isHeld -> Answer.AFTER_KEY
        else -> Answer.NOW
    }
}

/**
 * What is read aloud next, when more comes while something is still being said.
 *
 * Short updates during a task may be overtaken, and the last one is enough. A reply is never lost, and doesn't cut an update off mid-word.
 */
class SpokenQueue {
    enum class Kind { UPDATE, REPLY }
    enum class Next { NOW, LATER, NEVER }

    private var current: Kind? = null
    private var waiting: Pair<Kind, String>? = null
    private var lastUpdate = ""

    /** `NOW` takes the place of whatever is being said. */
    fun add(text: String, kind: Kind): Next {
        if (kind == Kind.UPDATE) {
            // Models repeat themselves when they look at the screen again.
            if (text == lastUpdate) return Next.NEVER
            lastUpdate = text
        }
        when {
            current == null -> { current = kind; return Next.NOW }
            kind == Kind.REPLY && current == Kind.REPLY -> { waiting = null; return Next.NOW }
            kind == Kind.UPDATE && waiting?.first == Kind.REPLY -> return Next.NEVER
        }
        waiting = kind to text
        return Next.LATER
    }

    /** The last text was said to its end. Returns what comes after it. */
    fun ended(): String? {
        val next = waiting
        current = next?.first
        waiting = null
        return next?.second
    }

    /** Silence at once, for good. */
    fun clear() { current = null; waiting = null; lastUpdate = "" }
}
