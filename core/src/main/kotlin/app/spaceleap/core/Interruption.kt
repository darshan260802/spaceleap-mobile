package app.spaceleap.core

/**
 * Decides whether somebody who talks while a reply is read aloud is talking to Spaceleap, and keeps what they said until that is known.
 * Noise, other talk and the reply itself, which may leak into the microphone, change nothing.
 */
class Interruption(
    /** Writes any script in Latin letters, since recognisers choose their own. */
    private val latin: (String) -> String = { it },
) {
    enum class Answer { NO, YES,
        /** It could be either. The model decides. */
        ASK }

    private class Piece(val id: Int, val text: String, val time: Long)
    private var pieces = emptyList<Piece>()
    private var lastId = 0

    /** `reply` is what is being read aloud. `isKnown` means the words are a command Spaceleap knows by heart. */
    fun judge(words: String, reply: String, situation: VoiceIntent.Situation = VoiceIntent.Situation.IDLE, step: String = "", care: Addressed.Care = Addressed.Care.BALANCED,
              isKnown: Boolean = false, isEnglish: Boolean = true): Answer {
        if (Echo.isEcho(words, reply, latin)) return Answer.NO
        val own = Echo.without(reply, words, latin)
        when (VoiceIntent.read(own, situation, step)) {
            VoiceIntent.Stop, VoiceIntent.Allow, VoiceIntent.Deny -> return Answer.YES
            VoiceIntent.Ignore -> return Answer.NO
            is VoiceIntent.Say -> Unit
        }
        val verdict = Addressed.judge(own, situation == VoiceIntent.Situation.WORKING, care, isKnown, isEnglish)
        // A question was asked, so nearly anything the user says next is the answer.
        if (situation == VoiceIntent.Situation.ASKING) return if (verdict == Addressed.Verdict.NO && own.split(" ").size > 3) Answer.NO else Answer.YES
        return when (verdict) { Addressed.Verdict.YES -> Answer.YES; Addressed.Verdict.NO -> Answer.NO; Addressed.Verdict.UNSURE -> Answer.ASK }
    }

    /** Keeps the words of a finished phrase until it is clear whether they count. */
    fun keep(text: String, at: Long): Int {
        lastId += 1
        if (text.isNotEmpty()) pieces = pieces + Piece(lastId, text, at)
        return lastId
    }

    /** They were meant for somebody else. */
    fun drop(id: Int) { pieces = pieces.filterNot { it.id == id } }

    /** False when they were taken along with other words, or dropped. */
    fun holds(id: Int) = pieces.any { it.id == id }

    /** Everything the user said over the reply, from the first word, in order. `last` are words that weren't kept before. */
    fun take(last: String = "", at: Long): String {
        val all = pieces.filter { at - it.time <= REACH }.fold("") { said, piece -> Phrases.join(said, piece.text) }
        pieces = emptyList()
        return Phrases.join(all, last)
    }

    fun clear() { pieces = emptyList() }

    /** Words said this long before the ones that count still belong to them, such as "wait" and then the request. */
    private companion object { const val REACH = 6000L }
}

/** Recognises the reply's own words when the microphone picks them up from the speaker. */
object Echo {
    private val space = Regex("\\s+")
    private val noLetters = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val sounds = listOf("ph" to "f", "[cq]" to "k", "z" to "j", "w" to "v", "x" to "ks", "n" to "m", "[aeiouhy]" to "", "(.)\\1+" to "$1").map { (from, to) -> Regex(from) to to }

    /** Nearly all the words stand next to each other in the reply too. A few may have been misheard. */
    fun isEcho(text: String, reply: String, latin: (String) -> String = { it }): Boolean {
        val isForeign = isForeign(reply)
        val heard = words(text, isForeign, latin)
        return heard.isNotEmpty() && marks(heard, words(reply, isForeign, latin), least = 2).count { it } >= heard.size * 0.8
    }

    /** A "stop" that is heard now may then be the reply's own. */
    fun saysStop(reply: String) = VoiceIntent.stopWords(reply) > 0

    /** The text without longer passages of the reply. All of it when nothing else would be left. */
    fun without(reply: String, text: String, latin: (String) -> String = { it }): String {
        val isForeign = isForeign(reply)
        val parts = text.split(space).filter { words(it, false, latin).isNotEmpty() }
        val marks = marks(parts.map { words(it, isForeign, latin).joinToString("") }, words(reply, isForeign, latin), least = 4)
        return if (true !in marks || false !in marks) text else parts.filterIndexed { index, _ -> !marks[index] }.joinToString(" ")
    }

    private fun isForeign(reply: String) = Script.of(reply) != Script.LATIN

    /** With `bySound` only the consonants count, and those that are easily written differently are one: "खोल" and "khol" are then the same. */
    private fun words(text: String, bySound: Boolean, latin: (String) -> String): List<String> {
        val plain = (if (bySound) latin(text) else text).lowercase().filter { it != '\'' && it != '’' }.split(noLetters).filter(String::isNotEmpty)
        return if (!bySound) plain else plain.map { word -> sounds.fold(word) { bones, (from, to) -> bones.replace(from, to) }.ifEmpty { word } }
    }

    /** Which words are part of a run of at least `least` that the reply has in the same order. */
    private fun marks(heard: List<String>, said: List<String>, least: Int): List<Boolean> {
        val found = BooleanArray(heard.size)
        for (start in heard.indices) for (from in said.indices) {
            var length = 0
            while (start + length < heard.size && from + length < said.size && heard[start + length] == said[from + length]) length += 1
            if (length >= least) found.fill(true, start, start + length)
        }
        return found.toList()
    }
}

/** The letters a text is written in. For Hindi, Gujarati and other languages with their own, that tells the language too. */
enum class Script(private val range: IntRange, val language: String?) {
    LATIN(0..0x24F, null), GREEK(0x370..0x3FF, "el"), CYRILLIC(0x400..0x52F, "ru"), HEBREW(0x590..0x5FF, "he"), ARABIC(0x600..0x77F, "ar"), DEVANAGARI(0x900..0x97F, "hi"), BENGALI(0x980..0x9FF, "bn"),
    GURMUKHI(0xA00..0xA7F, "pa"), GUJARATI(0xA80..0xAFF, "gu"), ORIYA(0xB00..0xB7F, "or"), TAMIL(0xB80..0xBFF, "ta"), TELUGU(0xC00..0xC7F, "te"), KANNADA(0xC80..0xCFF, "kn"), MALAYALAM(0xD00..0xD7F, "ml"),
    THAI(0xE00..0xE7F, "th"), KANA(0x3040..0x30FF, "ja"), HAN(0x3400..0x9FFF, "zh"), HANGUL(0xAC00..0xD7AF, "ko");

    companion object {
        /** Names in Latin letters are common in every language, so they need a clear majority. */
        fun of(text: String): Script {
            val counts = text.codePoints().toArray().filter(Character::isLetter).groupingBy { letter -> entries.firstOrNull { letter in it.range } ?: LATIN }.eachCount().toMutableMap()
            // Japanese uses both.
            if (KANA in counts) counts.remove(HAN)?.let { counts[KANA] = counts.getValue(KANA) + it }
            val latin = counts.remove(LATIN) ?: 0
            val most = counts.maxByOrNull { it.value } ?: return LATIN
            return if (most.value >= (most.value + latin) * 0.3) most.key else LATIN
        }
    }
}
