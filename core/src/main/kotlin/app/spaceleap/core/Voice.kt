package app.spaceleap.core

/** Joins phrases a recogniser ended like sentences, where the speaker clearly carried on. */
object Phrases {
    private val unfinished = setOf(
        "and", "or", "but", "then", "to", "the", "a", "an", "of", "in", "into", "on", "for", "with", "from", "called", "named", "titled", "saying",
        "that", "my", "is", "at", "by", "about", "um", "uh", "so", "because", "if", "when", "like", "please", "can", "you", "i", "want", "also", "his", "her", "their",
    )
    private val joining = setOf("and", "then", "but", "or", "for", "to", "on", "in", "with", "from", "at", "by", "about", "called", "of", "the", "a", "is", "that")
    private fun word(part: String?) = part.orEmpty().lowercase().filter { it.isLetter() || it == '\'' }

    /** Whether the words stop where nobody would end a request. */
    fun isUnfinished(text: String) = word(text.trim().split(" ").lastOrNull()) in unfinished || text.trimEnd().endsWith(",")

    fun join(first: String, second: String): String {
        if (first.isEmpty() || second.isEmpty()) return first + second
        val carriesOn = word(second.split(" ").firstOrNull()) in joining
        val start = if (carriesOn || word(first.split(" ").lastOrNull()) in unfinished) first.trimEnd('.', ',', '?', '!') else first
        return start + " " + if (carriesOn) second.replaceFirstChar(Char::lowercase) else second
    }
}

/**
 * What the user has asked for so far. People pause mid-sentence, so speech after a pause belongs to the same request
 * until Spaceleap has acted on it. After that it is a correction or an addition.
 */
class SpokenRequest {
    sealed interface Next {
        /** Start, or start again, with the whole request. */
        data class Start(val request: String) : Next
        data class Steer(val change: String) : Next
    }

    var text = ""
        private set
    private var hasActed = false

    /** Whether words said now would still belong to this request. */
    val isOpen get() = text.isNotEmpty() && !hasActed

    fun add(words: String, isRunning: Boolean): Next {
        if (!isRunning || text.isEmpty()) {
            text = words
            hasActed = false
            return Next.Start(words)
        }
        text = Phrases.join(text, words)
        return if (hasActed) Next.Steer(words) else Next.Start(text)
    }

    fun clear() { text = "" }
    fun acted() { hasActed = true }
    fun correct(words: String) { text = words }
}

/**
 * Parts of an unfinished request that wait to hear whether they were meant for it, in the order they were said. Each may take seconds, and people go
 * on talking. A part is never passed on before the ones said earlier, and none gets lost.
 */
class SpokenPieces {
    class Piece(val text: String, internal val id: Int) { var isMeant: Boolean? = null; internal set }
    private val waiting = ArrayDeque<Piece>()
    private var lastId = 0
    val isEmpty get() = waiting.isEmpty()

    fun add(text: String) = Piece(text, ++lastId).also(waiting::addLast)

    /** Returns every part whose turn has come. None for a part that was cleared. */
    fun settle(piece: Piece, isMeant: Boolean): List<Piece> {
        if (piece !in waiting) return emptyList()
        piece.isMeant = isMeant
        return buildList { while (waiting.firstOrNull()?.isMeant != null) add(waiting.removeFirst()) }
    }

    /** The request is over. Answers that still come in change nothing. */
    fun clear() = waiting.clear()
}

/** Small talk answered on the spot, without the model. */
object Greeting {
    private val replies = buildMap {
        for (word in listOf("hi", "hello", "hi there", "hello there")) put(word, "Hi! Where to?")
        for (word in listOf("hey", "hey there")) put(word, "Hey! Where to?")
        for (time in listOf("morning", "afternoon", "evening")) put("good $time", "Good $time! Where to?")
        put("good night", "Good night!")
        for (word in listOf("how are you", "how are you doing")) put(word, "Doing great. Where to?")
        for (word in listOf("thanks", "thank you", "thanks a lot", "thank you so much")) put(word, "Any time.")
        for (word in listOf("bye", "goodbye", "bye bye")) put(word, "See you soon!")
        put("who are you", "I’m ${Brand.NAME}. Tell me what you need, and I do it in your apps.")
        put("what's your name", "I’m ${Brand.NAME}.")
    }

    fun reply(text: String): String? {
        val plain = plainWords(text)
        if (plain.isEmpty()) return null
        val unnamed = plain.split(" ").filter { it != Brand.spoken }.joinToString(" ")
        // Just the name is a greeting too. "Hi, how are you" answers the second part.
        if (unnamed.isEmpty()) return "Yes? Where to?"
        return replies[unnamed] ?: listOf("hi ", "hello ", "hey ").firstOrNull(unnamed::startsWith)?.let { replies[unnamed.removePrefix(it)] }
    }
}

private val notWords = Regex("[^\\p{L}\\p{M}\\p{N}']+")
internal fun plainWords(text: String) = Brand.joined(text.lowercase().replace('’', '\'').split(notWords).filter(String::isNotEmpty).joinToString(" "))

sealed interface VoiceIntent {
    enum class Situation { IDLE, WORKING, CONFIRMING, ASKING }

    data object Ignore : VoiceIntent
    data object Stop : VoiceIntent
    data object Allow : VoiceIntent
    data object Deny : VoiceIntent
    /** A new request, a correction or an answer, depending on the situation. */
    data class Say(val text: String) : VoiceIntent

    companion object {
        private val stops = setOf("stop", "stop it", "stop that", "stop now", "stop stop", "please stop", "stop please", "cancel", "cancel that", "cancel it", "never mind", "nevermind",
            "abort", "halt", "stop ${Brand.spoken}", "${Brand.spoken} stop", "stop listening", "stop the task", "cancel the task", "ruko", "ruk jao", "bas", "रुको", "रुक जाओ", "बस", "બસ", "રોકો", "અટકો")
        private val stopping = setOf("stop", "cancel", "abort", "halt")
        /** What people say around a "stop" without asking for anything else. */
        private val aroundStop = setOf(
            "it", "that", "this", "now", "please", "just", "hey", "hi", "oh", "oi", "ah", "wait", "no", "yes", "yeah", "ok", "okay", "right", "already", "immediately", "at", "once", "here", "there",
            "i", "said", "say", "you", "can", "could", "will", "would", "bro", "buddy", "man", "dude", "guys", "everything", "all", "doing", "working", "talking", "speaking", "reading", "listening", Brand.spoken,
        )
        private val never = setOf("don't", "dont", "not", "never", "won't", "can't", "cannot")

        /**
         * Whether this asks to stop and for nothing else, however it is shouted: "Stop, stop, stop!", "Bro, stop it now." `names` are what the
         * assistant is called. A missed stop is far worse than one too many.
         */
        fun isStop(text: String, names: List<String> = emptyList()): Boolean {
            fun words(part: String) = plainWords(part).split(" ").filter(String::isNotEmpty)
            val all = words(text)
            if (all.joinToString(" ") in stops) return true
            if (all.none(stopping::contains)) return false
            if (all.first() in stopping && all.drop(1).joinToString(" ") in denies) return true
            if (all.any(never::contains)) return false
            val called = names.flatMap(::words)
            fun isPure(part: List<String>) = part.any(stopping::contains) && part.all { it in stopping || it in aroundStop || it in called }
            // A word shouted before it is easily misheard: "Broke, stop it." for "Bro, stop it."
            val parts = text.split(*",.!?;…।".toCharArray()).map(::words).filter(List<String>::isNotEmpty)
            return isPure(all) || (parts.size > 1 && isPure(parts.last()) && parts.dropLast(1).sumOf(List<String>::size) <= 3)
        }

        /** How often it is asked for in one breath. */
        internal fun stopWords(text: String) = plainWords(text).split(" ").count(stopping::contains)

        /** Said in answer to a question these are enough. For everything else people say, `Consent` asks the model. */
        private val agrees = setOf("yes", "yeah", "yep", "yup", "ok", "okay", "sure", "alright", "haan", "haa", "हाँ", "हां", "हा", "હા", "sí", "si", "oui", "ja")
        private val allows = setOf("allow", "allowed", "approve", "approved", "go ahead", "go for it", "do it", "do that", "confirm", "confirmed", "proceed", "continue", "carry on", "permit")
        private val opening = setOf("yes", "yeah", "yep", "ok", "okay", "sure", "please", "just", "now", "i", Brand.spoken)
        private val closing = setOf("please", "it", "that", "this", "now", "them", "thanks", "the", "message", "mail", "email", "file", "yes")
        private val refusing = setOf("don't", "dont", "not", "no", "never", "stop", "wait", "instead")
        private val denies = setOf("no", "nope", "don't", "don't allow", "do not allow", "don't do it", "don't do that", "no don't", "deny", "no stop", "nah", "no no", "nahi", "nahin", "नहीं", "ना", "ના", "નહીં", "non", "nein")
        /** Neither an answer nor anything else. "That's good" and "perfect" may be one. */
        private val hesitations = setOf("um", "uh", "hmm", "mm", "ah", "oh", "so", "and", "the")
        private val fillers = setOf("yeah", "yes", "no", "ok", "okay", "um", "uh", "hmm", "mm", "mhm", "ah", "oh", "thanks", "thank you", "great", "nice", "cool", "good", "perfect",
            "you", "bye", "hello", "hi", "hey", "so", "and", "the", Brand.spoken, "hey ${Brand.spoken}", "right", "wow")

        /** Whether this clearly gives permission for `step`, such as "Tap “Send”". */
        private fun allows(plain: String, step: String): Boolean {
            var words = plain.split(" ")
            // "Yes", "yes, please" and "okay, sure". It was asked a moment ago, so that is the answer.
            if (words.any(agrees::contains) && words.all { it in agrees || it in opening || it == "thanks" }) return true
            if (words.size > 7 || words.any(refusing::contains)) return false
            words = words.dropWhile(opening::contains)
            if (words.joinToString(" ") in allows) return true
            words = words.dropLastWhile(closing::contains)
            if (words.joinToString(" ") in allows) return true
            // "Send it" allows pressing Send, and nothing else.
            return words.singleOrNull()?.let { it.length >= 3 && it in plainWords(step).split(" ") } == true
        }

        /** `step` is what is waiting for permission. */
        fun read(text: String, situation: Situation, step: String = ""): VoiceIntent {
            val plain = plainWords(text)
            return when {
                plain.isEmpty() -> Ignore
                situation == Situation.CONFIRMING && plain in denies -> Deny
                isStop(text) -> Stop
                SpokenTidy.isEnding(plain) -> Ignore
                situation == Situation.ASKING -> Say(text)
                situation == Situation.CONFIRMING -> if (allows(plain, step)) Allow else if (plain in hesitations) Ignore else Say(text)
                situation == Situation.IDLE && Greeting.reply(text) != null -> Say(text)
                plain in fillers -> Ignore
                else -> Say(text)
            }
        }
    }
}
