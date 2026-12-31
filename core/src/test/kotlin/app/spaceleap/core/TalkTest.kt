package app.spaceleap.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Stopping, answering and cutting in. Cases carried over from the Mac app. */
class TalkTest {
    /** On the Mac the user once shouted "stop" and it went on working. Missing a stop is far worse than stopping once too often. */
    @Test fun `every way people shout it is a stop`() {
        for (words in listOf("Stop.", "Stop, stop, stop!", "stop stop stop stop stop", "STOP!", "Stop it, stop it!", "Hey, stop!", "Bro, stop.", "I said stop!", "Wait, stop.", "No, stop!", "Stop now, please.", "Okay stop.",
            "Spaceleap, stop! Stop!", "Just stop.", "Stop bro", "Stop doing that", "Broke, stop it.", "Open Notes. Stop!", "રોકો")) for (situation in listOf(VoiceIntent.Situation.WORKING, VoiceIntent.Situation.IDLE))
            assertEquals(VoiceIntent.Stop, VoiceIntent.read(words, situation), words)
        for (words in listOf("Stop the music.", "Don't stop.", "Where is the bus stop?", "Never stop.", "Stop the timer and open Notes", "Find a stop near me", "no don't stop", "Please don't stop", "Next stop, please",
            "Play some music, then stop.", "Tell Maya I am late, stop by later")) assertNotEquals(VoiceIntent.Stop, VoiceIntent.read(words, VoiceIntent.Situation.WORKING), words)
        assertTrue(VoiceIntent.isStop("Friday stop", listOf("Friday")) && !VoiceIntent.isStop("Friday stop") && VoiceIntent.isStop("Friday, stop!") && VoiceIntent.isStop("Hey buddy, stop", listOf("Hey buddy")))
        assertEquals(VoiceIntent.Deny, VoiceIntent.read("No, stop.", VoiceIntent.Situation.CONFIRMING))
    }

    @Test fun `a plain yes or no is an answer, and the model judges the rest`() {
        fun read(words: String) = VoiceIntent.read(words, VoiceIntent.Situation.CONFIRMING, "Tap “Send”")
        for (words in listOf("Yes.", "yeah", "Okay.", "Yes, please.", "yes yes", "Sure.", "haan", "હા.", "हाँ।", "Send it")) assertEquals(VoiceIntent.Allow, read(words), words)
        for (words in listOf("No.", "Nope", "don't do that", "નહીં", "नहीं।", "nah")) assertEquals(VoiceIntent.Deny, read(words), words)
        for (words in listOf("yes but send it to Priya", "That’s good.", "okay what is this", "Delete it")) assertEquals(VoiceIntent.Say(words), read(words), words)
        assertEquals(VoiceIntent.Ignore, read("Um."))
        assertEquals(listOf(Consent.ALLOW, Consent.DENY, Consent.CHANGE), listOf("allow", "Deny.\n", " change").map(Consent::read))
        for (unclear in listOf("", "I would allow this", "allow deny", "yes", "42")) assertEquals(Consent.OTHER, Consent.read(unclear), unclear)
    }

    @Test fun `other languages and talk about itself are never dropped unasked`() {
        val people = Addressed.Verdict.NO
        for (care in Addressed.Care.entries) {
            for (words in listOf("aaj kaun sa din he", "us gaane ko chalao", "aaje kayo vaar chhe")) for (isWorking in listOf(true, false)) assertEquals(Addressed.Verdict.UNSURE, Addressed.judge(words, isWorking, care, isEnglish = false), words)
            for (words in listOf("Friday start a audio recording", "Friday, open Notes", "Hey Friday, search for trains")) assertEquals(Addressed.Verdict.YES, Addressed.judge(words, false, care, names = listOf("Friday")), words)
            for (words in listOf("I will be calling you Friday so update your wake phrase", "From now on your name is Friday")) assertEquals(Addressed.Verdict.YES, Addressed.judge(words, true, care), words)
        }
        for (words in listOf("You're too slow today, think less", "That was wrong, you clicked the other one", "You should ask me before you send anything")) assertEquals(Addressed.Verdict.UNSURE, Addressed.judge(words, true, Addressed.Care.BALANCED), words)
        for (words in listOf("he said you were late", "are you coming to lunch on Friday", "what did you do yesterday")) assertEquals(people, Addressed.judge(words, false, Addressed.Care.BALANCED), words)
        assertEquals(Addressed.Verdict.YES, Addressed.judge("this is how we do it", false))
        assertTrue(WakePhrase.isAlone("Jarve.", listOf("Jarvis")) && !WakePhrase.isAlone("Jarvis open YouTube", listOf("Jarvis")) && !WakePhrase.isAlone("service", listOf("Jarvis")))
    }

    private val reply = "I found three flights to Lisbon. The cheapest flight leaves on Friday at 9:40, and it’s only $128. Want me to book it?"

    @Test fun `cutting in on a reply`() {
        val over = Interruption()
        val relaxed = Addressed.Care.RELAXED
        // Its own voice changes nothing.
        for (heard in listOf("The cheapest flight leaves on Friday at 9 40", "the cheapest fright leaves on Friday at 9 40", "Want me to book it")) assertEquals(Interruption.Answer.NO, over.judge(heard, reply, care = relaxed), heard)
        for (heard in listOf("search for a later one", "stop")) assertEquals(Interruption.Answer.YES, over.judge(heard, reply, care = relaxed), heard)
        for (heard in listOf("he told me yesterday", "we went there for lunch", "", "um", "yeah")) assertEquals(Interruption.Answer.NO, over.judge(heard, reply), heard)
        assertEquals(Interruption.Answer.ASK, over.judge("could you close the door", reply))
        assertEquals(Interruption.Answer.YES, over.judge("the second one", reply, VoiceIntent.Situation.ASKING))
        assertEquals("no, search for trains", Echo.without(reply, "The cheapest flight leaves on Friday no, search for trains"))
        assertEquals("search for the cheapest train", Echo.without(reply, "search for the cheapest train"))
        assertTrue(Echo.saysStop("Say “Stop” and I’ll end it.") && !Echo.isEcho("open Notes", ""))
        // The recogniser may write another language down in Latin letters.
        val latin = { text: String -> if (Script.of(text) == Script.DEVANAGARI) "mainne krom khol diya hai" else text }
        assertTrue(Echo.isEcho("maine chrome khol diya", "मैंने क्रोम खोल दिया है।", latin) && !Echo.isEcho("gaana band karo", "मैंने क्रोम खोल दिया है।", latin))
    }

    @Test fun `everything said over the reply is kept in order`() {
        val over = Interruption()
        over.keep("Wait", 10_000)
        val aside = over.keep("close the door", 11_000)
        val first = over.keep("not that one", 12_000)
        over.drop(aside)
        assertTrue(over.holds(first) && !over.holds(aside))
        assertEquals("Wait not that one search for a later one", over.take("search for a later one", 13_000))
        assertTrue(!over.holds(first) && over.take(at = 13_000).isEmpty())
        over.keep("Wait", 20_000)
        assertEquals("open Notes", over.take("open Notes", 40_000))
    }

    @Test fun `parts of a request come out in the order they were said`() {
        val pieces = SpokenPieces()
        val (a, b, c) = listOf("a", "b", "c").map(pieces::add)
        assertTrue(pieces.settle(c, true).isEmpty())
        assertEquals(listOf("a"), pieces.settle(a, true).map(SpokenPieces.Piece::text))
        assertEquals(listOf("b" to false, "c" to true), pieces.settle(b, false).map { it.text to it.isMeant })
        val old = pieces.add("old")
        pieces.clear()
        assertTrue(pieces.settle(old, true).isEmpty())
    }

    @Test fun `replies are spoken unless the microphone was switched off`() {
        val aloud = Aloud()
        assertEquals(Aloud.Answer.NOW, aloud.answer(isWanted = true, evenWhenOff = false, isHeld = false))
        assertEquals(Aloud.Answer.AFTER_KEY, aloud.answer(isWanted = true, evenWhenOff = false, isHeld = true))
        aloud.isMicOff = true
        assertEquals(listOf(Aloud.Answer.NEVER, Aloud.Answer.NOW), listOf(false, true).map { aloud.answer(isWanted = true, evenWhenOff = it, isHeld = false) })
        assertEquals(Aloud.Answer.NEVER, aloud.answer(isWanted = false, evenWhenOff = true, isHeld = false))

        val queue = SpokenQueue(); val (update, reply) = SpokenQueue.Kind.entries
        assertEquals(listOf(SpokenQueue.Next.NOW, SpokenQueue.Next.LATER, SpokenQueue.Next.NEVER), listOf(queue.add("Looking", update), queue.add("Found it!", reply), queue.add("Checking", update)))
        assertEquals("Found it!", queue.ended())
        assertNull(queue.ended())
        queue.add("Done", reply)
        assertEquals(SpokenQueue.Next.NOW, queue.add("Which one?", reply))
    }

    /** The natural voice once read "$128" as "$20". */
    @Test fun `amounts are written out for the voice`() {
        for ((text, said) in listOf(
            "It’s only $128." to "It’s only one hundred twenty-eight dollars.",
            "The total is ₹1,240, with ₹189 of tax." to "The total is one thousand two hundred forty rupees, with one hundred eighty-nine rupees of tax.",
            "₹1,24,000 or $1,240,000" to "one lakh twenty-four thousand rupees or one million two hundred forty thousand dollars",
            "That is $9.50, not $1." to "That is nine dollars fifty, not one dollar.",
            "Battery at 45%, up 2.5%." to "Battery at forty-five percent, up two point five percent.",
            "You have 1,532 unread mails and 700 more." to "You have one thousand five hundred thirty-two unread mails and seven hundred more.",
            "At 4:10 PM on 5 January 2027, flight AI302, call 9876543210, code 0471, version 1.14.2." to "At 4:10 PM on 5 January 2027, flight AI302, call 9876543210, code 0471, version 1.14.2.",
        )) assertEquals(said, SpokenNumbers.written(text, "en"))
        assertEquals("कुल एक हज़ार दो सौ चालीस रुपये", SpokenNumbers.written("कुल ₹1,240", "hi"))
        assertEquals("Das sind 1240 Euro", SpokenNumbers.written("Das sind €1,240", "de"))
    }

    @Test fun `the setup is shown once and goes on where it was`() {
        val fresh = SetupProgress()
        assertEquals(SetupStep.PERMISSIONS, fresh.start)
        assertEquals(SetupStep.MEMORY, fresh.reached(SetupStep.MEMORY).start)
        val over = fresh.reached(SetupStep.MEMORY).ended()
        assertTrue(over.isOver && over.start == SetupStep.PERMISSIONS && over.reached(SetupStep.MODEL) == over)
        assertFalse(fresh.isOver)
    }
}
