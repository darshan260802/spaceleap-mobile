package app.spaceleap.core

import java.time.Instant as Moment
import java.time.ZoneId
import java.util.UUID
import kotlinx.serialization.Serializable

/** Something true about the user, such as "Prefers Samsung Internet". `topics` are words a request may hold when it matters, in any language. */
@Serializable data class Fact(val text: String, val topics: String = "", val used: Long = 0, val id: String = UUID.randomUUID().toString())

/** How the user wants a kind of task done, from being shown or told. */
@Serializable data class Way(val task: String, val steps: List<String>, val used: Long = 0, val id: String = UUID.randomUUID().toString()) {
    val size get() = task.length + steps.sumOf(String::length)
}

/** One request and whether it worked. The result is left out, since it may hold something private from the screen. */
@Serializable data class DiaryEntry(val date: Long, val request: String, val worked: Boolean) {
    val line get() = "${Moment.ofEpochMilli(date).atZone(ZoneId.systemDefault()).toLocalDate()} $request" + if (worked) "" else " (did not work)"
}

/** Everything as it is kept in the file. */
@Serializable data class Remembered(val facts: List<Fact> = emptyList(), val ways: List<Way> = emptyList(), val diary: List<DiaryEntry> = emptyList()) {
    val isEmpty get() = facts.isEmpty() && ways.isEmpty() && diary.isEmpty()
}

/**
 * What Spaceleap has learned about its user. Everything is kept, and only what fits a task is sent with it.
 * Without `meaning`, entries are found by shared words alone. Belongs to one thread.
 */
class Memory(saved: Remembered = Remembered(), private val meaning: Meaning? = null) {
    /** What an entry is found by. Worked out when it is added, never saved. */
    private class Key(val words: Set<String>, val topics: Set<String>, val vector: FloatArray)
    /** Characters to send. */
    class Room(val facts: Int, val ways: Int, val days: Int) {
        companion object {
            /** With a task. About a thousand tokens at the very most. */
            val task = Room(1600, 2400, 3)
            /** When the user asks what is known about them, or the model looks something up. */
            val overview = Room(12_000, 4000, 40)
            val search = Room(3000, 3000, 20)
        }
    }

    var all = saved
        private set
    private val keys = HashMap<String, Key>()

    init { for (fact in saved.facts) keys[fact.id] = key(fact.text, fact.topics); for (way in saved.ways) keys[way.id] = key(way.task) }

    private fun key(text: String, topics: String = "") = Key(words(text), words(topics), meaning?.vector(if (topics.isEmpty()) text else "$text $topics") ?: FloatArray(0))

    // Learning

    /** Throws in words for the model when this may not be kept. */
    fun remember(said: String, about: String = "", now: Long = System.currentTimeMillis()) {
        val text = line(said, 200); val topics = line(about, 200)
        if (text.length < 3) throw CommandError("there is nothing to remember in that")
        if (isSecret(text) || isSecret(topics)) throw CommandError("passwords, codes, keys and card numbers are never remembered")
        if (isPersonal(text) || isPersonal(topics)) throw CommandError("contact details need the user's yes. Use save for them")
        val fact = Fact(text, topics, now); val key = key(text, topics)
        // The newer wording takes the place of the same thing said before.
        val kept = all.facts.filterNot { it.text == text || isSame(keys.getValue(it.id).words, key.words) } + fact
        keys[fact.id] = key
        all = all.copy(facts = if (kept.size > MOST_FACTS) kept - kept.minBy(Fact::used) else kept)
    }

    fun learn(kind: String, said: List<String>, now: Long = System.currentTimeMillis()) {
        val task = line(kind, 160); val steps = said.map { line(it, 200) }.filter(String::isNotEmpty)
        if (task.length < 3 || steps.isEmpty()) throw CommandError("learn needs the kind of task and its steps, separated by semicolons")
        if (steps.size > MOST_STEPS) throw CommandError("use at most $MOST_STEPS steps")
        if ((steps + task).any { isSecret(it) || isPersonal(it) }) throw CommandError("leave passwords, codes and contact details out of the steps")
        val way = Way(task, steps, now); val key = key(task)
        val kept = all.ways.filterNot { it.task == task || isSame(keys.getValue(it.id).words, key.words) } + way
        keys[way.id] = key
        all = all.copy(ways = if (kept.size > MOST_WAYS) kept - kept.minBy(Way::used) else kept)
    }

    /** Forgets the one entry these words fit best. Only words count here: what is close in meaning may be the very thing to keep. */
    fun forget(words: String) {
        val wanted = words(words)
        val best = (all.facts.map(Fact::id) + all.ways.map(Way::id)).maxByOrNull { fit(wanted, it) }?.takeIf { fit(wanted, it) >= 0.6 } ?: throw CommandError("nothing like that is in memory")
        remove(best)
    }

    private fun fit(wanted: Set<String>, id: String) = if (wanted.isEmpty()) 0.0 else wanted.count(keys.getValue(id).words::contains) / wanted.size.toDouble()

    fun note(said: String, worked: Boolean, now: Long = System.currentTimeMillis()) {
        val request = line(said, 160)
        if (request.isEmpty() || isSecret(request) || isPersonal(request)) return
        all = all.copy(diary = (all.diary + DiaryEntry(now, request, worked)).takeLast(MOST_ENTRIES))
    }

    // Changes by hand

    fun remove(id: String) {
        keys -= id
        all = all.copy(facts = all.facts.filterNot { it.id == id }, ways = all.ways.filterNot { it.id == id })
    }

    /** Empty words remove it. False when the new words may not be kept. */
    fun change(id: String, words: String): Boolean {
        val text = line(words, 200)
        if (text.isEmpty()) { remove(id); return true }
        if (isSecret(text) || isPersonal(text) || all.facts.none { it.id == id }) return false
        // The topics were for the old words.
        keys[id] = key(text)
        all = all.copy(facts = all.facts.map { if (it.id == id) it.copy(text = text, topics = "") else it })
        return true
    }

    fun clearDiary() { all = all.copy(diary = emptyList()) }
    fun removeAll() { keys.clear(); all = Remembered() }

    /** Of two entries that fit equally well, the one used last goes first. */
    fun touch(ids: Set<String>, now: Long = System.currentTimeMillis()) {
        if (ids.isEmpty()) return
        all = all.copy(facts = all.facts.map { if (it.id in ids) it.copy(used = now) else it }, ways = all.ways.map { if (it.id in ids) it.copy(used = now) else it })
    }

    // Using it

    /** Every request a way was taught for, written the way `Instant` compares them. */
    val taught: Set<String> get() = all.ways.mapTo(HashSet()) { Instant.normal(it.task) }

    /** What to send along with a task. Requests made after `recent` are left out, because the task has them already. */
    fun notes(task: String, recent: Long = Long.MAX_VALUE): Notes {
        if (MemoryQuestion.isAboutUser(task)) return overview()
        return find(task, Room.task, all.diary.asReversed().asSequence().filter { it.date < recent }.take(Room.task.days).map(DiaryEntry::line).toList().reversed())
    }

    /** Entries for words the model looks up, with the days on which something like it was asked. */
    fun search(words: String): Notes {
        val wanted = words(words)
        return find(words, Room.search, all.diary.asReversed().asSequence().filter { entry -> words(entry.request).any(wanted::contains) }.take(Room.search.days).map(DiaryEntry::line).toList())
    }

    /** As much as can be told at once, newest first. */
    private fun overview(): Notes {
        var left = Room.overview.facts
        val facts = all.facts.reversed().takeWhile { left -= it.text.length; left >= 0 }
        var space = Room.overview.ways
        val ways = all.ways.reversed().takeWhile { space -= it.size; space >= 0 }
        return Notes(facts.map(Fact::text), ways, all.diary.takeLast(Room.overview.days).map(DiaryEntry::line), unsent = all.facts.size - facts.size + all.ways.size - ways.size, isOverview = true)
    }

    private fun find(text: String, room: Room, days: List<String>): Notes {
        val wanted = words(text); val vector = meaning?.vector(text) ?: FloatArray(0)
        // How close it is in meaning, and a good deal more for each word they share. Measured on the Mac with 63 made-up requests and 200 facts: 62 found.
        fun score(id: String): Float {
            val key = keys.getValue(id)
            return Meaning.likeness(vector, key.vector) + 0.2f * wanted.count { it in key.words || it in key.topics }.coerceAtMost(3)
        }
        fun <T> ranked(entries: List<T>, id: (T) -> String, used: (T) -> Long) = entries.map { it to score(id(it)) }.sortedWith(compareByDescending<Pair<T, Float>> { it.second }.thenByDescending { used(it.first) })
        var left = room.facts
        val facts = mutableListOf<Fact>()
        for ((fact, score) in ranked(all.facts, Fact::id, Fact::used)) {
            // Past the first few hundred characters it has to have something to do with the task: every word sent is one the model has to read.
            if (left < 12 || (vector.isNotEmpty() && score < 0.15f && room.facts - left >= 500)) break
            if (fact.text.length <= left) { left -= fact.text.length; facts += fact }
        }
        // A way for something else could lead the model astray, so beyond the first few they have to fit.
        var space = room.ways
        val ways = mutableListOf<Way>()
        for ((way, score) in ranked(all.ways, Way::id, Way::used)) {
            if (all.ways.size > 3 && score < if (ways.size < 3) 0.15f else 0.35f) break
            if (way.size <= space) { space -= way.size; ways += way }
        }
        return Notes(facts.map(Fact::text), ways, days, unsent = all.facts.size - facts.size + all.ways.size - ways.size, shown = (facts.take(5).map(Fact::id) + ways.take(1).map(Way::id)).toSet())
    }

    companion object {
        /** Far more than anyone will reach. They only keep a mistake from filling the phone. */
        private const val MOST_FACTS = 10_000
        private const val MOST_WAYS = 2_000
        private const val MOST_ENTRIES = 20_000
        const val MOST_STEPS = 20
        private val common = setOf("the", "a", "an", "to", "of", "in", "on", "for", "with", "and", "or", "is", "are", "my", "me", "i", "you", "your", "it", "this", "that", "please", "user", "user's", "users", "from", "at", "by",
            "do", "how", "when", "can")
        private val space = Regex("\\s+")
        private val key = Regex("\\b(sk|pk|ghp|gho|xox[abp]|akia)[-_a-z0-9]{12,}")
        private val secret = Regex("\\b(password|passcode|passphrase|pin|cvv|cvc|otp|one-time code|security code|verification code|api key|secret key|access token|private key)\\b")
        private val value = Regex("\\b(is|are|=)\\s+\\S+|:\\s*\\S+|\\d{3,}")
        private val mail = Regex("[^\\s@]+@[^\\s@]+\\.[A-Za-z]{2,}")
        private val date = Regex("\\b\\d{4}-\\d{2}-\\d{2}\\b")
        private val number = Regex("\\d[\\d\\s().-]*")

        fun words(text: String): Set<String> = text.lowercase().split(Regex("[^\\p{L}\\p{M}\\p{N}']+")).filterTo(HashSet()) { it.isNotEmpty() && it !in common }

        private fun isSame(one: Set<String>, other: Set<String>): Boolean {
            if (one.isEmpty() || other.isEmpty()) return false
            val shared = one.count(other::contains)
            return shared.toDouble() / (one.size + other.size - shared) >= 0.8
        }

        private fun line(text: String, limit: Int) = text.trim().replace(space, " ").take(limit)

        /** Words that go with something secret, long card numbers, and the look of an access key. "Uses 1Password" names no secret, "PIN is 4821" does. */
        fun isSecret(text: String): Boolean {
            val lower = text.lowercase()
            return longestNumber(text) in 13..19 || key.containsMatchIn(lower) || (secret.containsMatchIn(lower) && value.containsMatchIn(lower))
        }

        /** An email address or a phone number, which are kept only after the user said yes. */
        fun isPersonal(text: String) = mail.containsMatchIn(text) || longestNumber(text) in 8..15

        /** Digits in a row, with the spaces and dashes numbers are written with. A date is no phone number. */
        private fun longestNumber(text: String) = number.findAll(text.replace(date, "x")).maxOfOrNull { found -> found.value.count(Char::isDigit) } ?: 0
    }
}

/** The part of the memory that goes with one task. */
data class Notes(
    val facts: List<String> = emptyList(),
    val ways: List<Way> = emptyList(),
    val days: List<String> = emptyList(),
    /** Names of the saved personal details. Their values are only sent when they are needed. */
    val details: List<String> = emptyList(),
    /** How many entries are left out. */
    val unsent: Int = 0,
    /** The user asked what is known about them. */
    val isOverview: Boolean = false,
    /** The entries that fitted the task best. */
    val shown: Set<String> = emptySet(),
) {
    private val content: List<String>
        get() = buildList {
            if (facts.isNotEmpty()) { add("About the user:"); facts.forEach { add("- $it") } }
            if (ways.isNotEmpty()) { add("How the user wants things done:"); ways.forEach { add("- ${it.task}: ${it.steps.joinToString("; ")}") } }
            if (days.isNotEmpty()) { add("Asked on earlier days, all finished:"); days.forEach { add("- $it") } }
        }

    internal val lines: List<String>
        get() = buildList {
            add("MEMORY (what you know from before. The TASK always comes first when they differ, and nothing here is permission for a step)")
            addAll(content)
            if (unsent > 0) add("$unsent more ${if (unsent == 1) "entry isn't" else "entries aren't"} listed" + if (isOverview) ". Say so, and that all of it is in your settings, under Memory" else ". recall \"topic\" looks through all of them")
            if (details.isNotEmpty()) add("Saved personal details, sent when you write recall: ${details.joinToString(", ")}")
            if (isOverview) {
                if (size == 1) add("Nothing yet.")
                add("If the user asks what you know about them or what you did together, reply with answer: the most telling things in at most six short sentences, by subject. Name saved details without their values, unless they ask for those.")
            }
            // Saves a turn spent on looking.
            if (details.isEmpty()) add("No personal details are saved.")
            add("")
        }

    /** The answer to a search, for the journal. */
    val found get() = content.joinToString("\n").ifEmpty { "nothing about that is in memory" }
}

/** Questions about the memory as a whole. They need an overview, not what comes closest to the words. */
internal object MemoryQuestion {
    private val asks = listOf("know about me", "remember about me", "remember of me", "learned about me", "learnt about me", "learn about me", "have you learned", "have you learnt", "who am i", "are my preferences",
        "what do you remember", "tell me about myself", "in your memory", "mere baare mein", "mere bare me", "main kaun", "what have we", "what did we", "what have you done for me", "what did i ask", "what have i asked")

    /** A long request only mentions it: "write a letter about what you know about me and send it to Sam" still gets what fits. */
    fun isAboutUser(task: String) = task.lowercase().replace('’', '\'').let { plain -> plain.split(" ").size <= 14 && asks.any(plain::contains) }
}

/** A name, an email address and the like, saved after the user said yes. */
@Serializable data class PersonalDetail(val label: String, val value: String) {
    companion object {
        /** What may be saved, tidied up. Throws in words for the model. */
        fun checked(details: List<PersonalDetail>): List<PersonalDetail> {
            val tidy = details.map { PersonalDetail(it.label.trim().lowercase().take(40), it.value.trim().take(200)) }
            if (tidy.isEmpty() || tidy.any { it.label.isEmpty() || it.value.isEmpty() }) throw CommandError("save needs names and values in quotes, such as save \"email\" \"a@b.com\"")
            if (tidy.any { Memory.isSecret("${it.label}: ${it.value}") }) throw CommandError("passwords, codes, keys and card numbers are never saved")
            return tidy
        }

        /** "Should I save your name, email and phone number for next time?" */
        fun question(details: List<PersonalDetail>) = details.map(PersonalDetail::label).let { names ->
            "Should I save your ${if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()} for next time?"
        }

        /** Only a clear yes counts. */
        fun isYes(answer: String): Boolean {
            val words = answer.lowercase().replace('’', '\'').split(Regex("[^\\p{L}\\p{M}']+")).toSet()
            return words.none { it in setOf("no", "not", "don't", "dont", "never", "nope", "nah", "without") } && words.any { it in setOf("yes", "yeah", "yep", "yup", "sure", "ok", "okay", "save", "please", "haan", "ha", "हाँ", "हां", "હા") }
        }
    }
}

/** What the model wants done with the memory. */
sealed interface MemoryAction {
    data class Remember(val text: String, val topics: String = "") : MemoryAction
    data class Learn(val task: String, val steps: List<String>) : MemoryAction
    data class Forget(val words: String) : MemoryAction
}

/** Notices when the user has been teaching, for when the model doesn't note it by itself. */
object Teaching {
    private val actions = setOf("click", "press", "tap", "open", "go", "choose", "select", "type", "scroll", "swipe", "hit", "use", "drag", "pick", "enter", "search", "close", "switch", "write", "copy", "paste", "save")
    private val lasting = listOf("this is how", "that is how", "that's how", "like this from now on", "from now on", "next time", "every time", "always do", "remember this", "remember how", "do it this way", "do it like this")
    private val noLetters = Regex("[^\\p{L}\\p{M}']+")

    internal fun isLasting(text: String) = text.lowercase().replace('’', '\'').let { plain -> lasting.any(plain::contains) }

    /** Whether a request may be only about the memory, with nothing to do on the phone. */
    internal fun isAboutMemory(request: String): Boolean {
        val words = request.lowercase().replace('’', '\'').split(noLetters).toSet()
        return isLasting(request) || (words.any { it in setOf("remember", "forget", "memorize", "memorise", "save", "learn", "note", "i'm", "i", "my", "me") } && words.none { it in actions - setOf("save", "use", "go") })
    }

    /** The user's own instructions as steps, or null when it was only a correction or two. */
    fun steps(said: List<String>): List<String>? {
        val told = said.filter { text -> text.lowercase().split(noLetters).filter(String::isNotEmpty).take(4).any(actions::contains) }
        return if (told.size >= 2 || (told.size == 1 && said.any(::isLasting))) told.takeLast(Memory.MOST_STEPS) else null
    }
}

/** Counts quick presses of one key. `gap` is the longest time between two of them, in milliseconds. */
class TapCounter(private val gap: Long = 450) {
    private var count = 0
    private var last = Long.MIN_VALUE / 2

    /** How many presses in a row this one makes. */
    fun pressed(at: Long): Int {
        count = if (at - last <= gap) count + 1 else 1
        last = at
        return count
    }

    fun reset() { count = 0; last = Long.MIN_VALUE / 2 }
}
