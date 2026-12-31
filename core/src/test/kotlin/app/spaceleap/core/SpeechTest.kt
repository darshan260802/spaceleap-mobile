package app.spaceleap.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What was said, whether it was meant, and whether it was finished. Cases carried over from the Mac app. */
class AddressedTest {
    private fun judge(words: String) = Addressed.judge(words, isWorking = true)

    @Test fun `knows what is meant for it`() {
        for (words in listOf("Open the second one.", "no, the other one", "Spaceleap, what are you doing?", "search for cheaper ones instead", "also send it to Priya", "Actually make it blue", "and make it blue", "scroll down"))
            assertEquals(Addressed.Verdict.YES, judge(words), words)
        for (words in listOf("he told me yesterday", "Did you have lunch?", "Bro, are you coming?", "I was thinking about it", "how are you", "we went there last week", "you should see this movie", ""))
            assertEquals(Addressed.Verdict.NO, judge(words), words)
        for (words in listOf("the blue one looks nice", "send him the report", "what about Friday", "that is not right", "and he said no")) assertEquals(Addressed.Verdict.UNSURE, judge(words), words)
        assertEquals(Addressed.Verdict.YES, Addressed.judge("Email her the invoice", isWorking = false))
    }

    @Test fun `reads the model's score`() {
        for ((reply, score) in listOf("85" to 85, " 7." to 7, "Score: 40" to 40, "0" to 0, "" to null, "yes" to null, "900" to null)) assertEquals(score, Addressed.score(reply), reply)
        val text = Addressed.question("the other one", "open Notes", listOf("play a song -> done"), "YouTube").text
        assertEquals("RECENT REQUESTS\nplay a song -> done\n\nUNDER WAY\nopen Notes\n\nAPP IN FRONT\nYouTube\n\nWORDS JUST HEARD\nthe other one", text)
    }

    /** They start like requests, so only the model can tell. Known commands and the name don't need it. */
    @Test fun `asks about requests to people`() {
        for (care in listOf(Addressed.Care.BALANCED, Addressed.Care.STRICT)) {
            assertEquals(Addressed.Verdict.UNSURE, Addressed.judge("open the door please", isWorking = false, care = care))
            assertEquals(Addressed.Verdict.YES, Addressed.judge("scroll down", isWorking = true, care = care, isKnown = true))
            assertEquals(Addressed.Verdict.YES, Addressed.judge("Spaceleap, open the door", isWorking = false, care = care))
            assertEquals(Addressed.Verdict.NO, Addressed.judge("he told me yesterday", isWorking = false, care = care))
        }
        assertEquals(Addressed.Verdict.YES, Addressed.judge("open the door please", isWorking = false))
    }

    @Test fun `hears the wake phrase and nothing like it`() {
        for ((heard, rest) in listOf("Hey buddy" to "", "Hey, buddy." to "", "Hey body" to "", "Heybuddy, open YouTube." to "open YouTube", "um hey buddy scroll down" to "scroll down"))
            assertEquals(rest, WakePhrase.rest(heard, listOf("Hey buddy")), heard)
        for (heard in listOf("a body was found", "everybody", "hey", "I said to him hey buddy", "hey there buddy", "hay bale", "")) assertNull(WakePhrase.rest(heard, listOf("Hey buddy")), heard)
        assertEquals("go", WakePhrase.rest("OK computer go", listOf("Oye computer", "Okay computer", "OK computer")))
        assertEquals("", WakePhrase.rest("सुनो दोस्त", listOf("सुनो दोस्त")))
        assertNull(WakePhrase.problem("Hey buddy"))
        for (phrase in listOf("", "hey", "stop it", "please")) assertNotNull(WakePhrase.problem(phrase), phrase)
    }

    @Test fun `holding is not pressing`() {
        val key = TalkKeyGate()
        key.pressed()
        assertTrue(key.isWaiting)
        assertEquals(listOf(TalkKeyGate.Event.BEGAN, TalkKeyGate.Event.ENDED), listOf(key.held(), key.released()))
        key.pressed()
        assertEquals(listOf(null, null, null), listOf(key.interrupted(), key.held(), key.released()))
        key.pressed()
        assertEquals(listOf(TalkKeyGate.Event.BEGAN, TalkKeyGate.Event.CANCELLED, null), listOf(key.held(), key.interrupted(), key.released()))
        key.pressed()
        assertEquals(listOf(null, null), listOf(key.released(), key.held()))
    }
}

class PatienceTest {
    @Test fun `waits longest when the words are cut off`() {
        for (text in listOf("Open Notes and", "Send this to", "I want you to", "Search for", "Play", "Make a new", "Find the one which")) assertEquals(3.0, Patience.NATURAL.wait(text, isKnown = false), text)
        assertTrue(Patience.NATURAL.wait("Scroll down", isKnown = true) < 1 && Patience.NATURAL.wait("Send the report", isKnown = false) in 1.4..1.8)
        assertTrue(Patience.QUICK.wait("Send it", false) < Patience.NATURAL.wait("Send it", false) && Patience.NATURAL.wait("Send it", false) < Patience.PATIENT.wait("Send it", false))
    }
}

class SpokenTidyTest {
    @Test fun `only the thinking sounds go`() {
        for ((said, expected) in listOf(
            "Umm, open, uh, open GitHub and, um, check my notifications." to "Open GitHub and check my notifications.", "Hum, MM, play the, the third one." to "Play the third one.",
            "Um." to "", "Mm-hmm. Hum." to "", "Open Notes, um." to "Open Notes.", "Don't, don't delete the file." to "Don't delete the file.", "Open. open GitHub." to "Open GitHub.",
            "Open Brave, no wait, open Safari." to "Open Brave, no wait, open Safari.", "Dial twenty, twenty, one, one." to "Dial twenty, twenty, one, one.", "Set it to 10 mm." to "Set it to 10 mm.",
            "Hum a tune." to "Hum a tune.", "Stop." to "Stop.", "" to "", "Type I like um" to "Type I like um",
        )) assertEquals(expected, SpokenTidy.tidy(said), said)
    }

    @Test fun `finishing is not stopping`() {
        for ((said, expected) in listOf("Play Ye Tune Kya Kiya in YouTube and then stop." to "Play Ye Tune Kya Kiya in YouTube", "Open Notes, then stop there" to "Open Notes", "Play it and stop" to "Play it", "Stop" to "Stop",
            "Then stop" to "Then stop", "Type hello and then stop" to "Type hello and then stop", "Start the timer and then stop it" to "Start the timer and then stop it", "Find the bus stop" to "Find the bus stop"))
            assertEquals(expected, SpokenTidy.withoutEnding(said), said)
        assertEquals(VoiceIntent.Ignore, VoiceIntent.read("And then stop.", VoiceIntent.Situation.WORKING))
    }
}

class ApprovalTest {
    private fun read(words: String) = VoiceIntent.read(words, VoiceIntent.Situation.CONFIRMING, "Tap “Send”")

    @Test fun `approval has to be clear`() {
        for (words in listOf("Allow", "Yes, go ahead", "okay do it", "Send it", "yes send the message", "Go ahead please")) assertEquals(VoiceIntent.Allow, read(words), words)
        for (words in listOf("yes but later", "yesterday", "don't send it", "delete it", "wait, go ahead later")) assertTrue(read(words) != VoiceIntent.Allow, words)
        assertEquals(VoiceIntent.Deny, read("No"))
    }
}

class OwnTest {
    private fun line(request: String) = Instant.plan(request) { if (it == "settings") "Settings" else null }?.steps?.first()?.line

    @Test fun `knows itself`() {
        for ((request, expected) in listOf("Open your settings." to "settings general", "open your voice settings" to "settings voice", "Show me Spaceleap's settings" to "settings general", "Switch to push to talk mode" to "set opening push-to-talk",
            "turn on push-to-talk" to "set opening push-to-talk", "Turn off push to talk" to "set opening listen", "switch to live mode" to "set opening listen", "Update yourself" to "update")) {
            assertEquals(expected, line(request), request)
            assertIs<Command.Own>(CommandParser.parse(expected))
        }
        assertEquals("open \"Settings\"", line("open settings"))
        for (request in listOf("explain what push to talk means", "open your settings and send me a picture", "search for push to talk radios", "open the settings of this page")) assertFalse(line(request).orEmpty().startsWith("set"), request)
    }

    @Test fun `checks values`() {
        val own = OwnSettings(listOf(OwnSettings.Setting("opening", "", "listen", listOf("listen", "push-to-talk")), OwnSettings.Setting("wake-phrase", "", "Hey buddy", emptyList())))
        assertEquals("push-to-talk", own.checked("opening", "Push-To-Talk").second)
        assertEquals("Hey Max", own.checked("wake-phrase", "Hey Max").second)
        assertFailsWith<CommandError> { own.checked("opening", "loud") }
        assertFailsWith<CommandError> { own.checked("api-key", "x") }
        assertEquals(Command.Own(OwnAction.Change("wake-phrase", "Hey Max")), CommandParser.parse("set wake-phrase \"Hey Max\""))
    }

    @Test fun `versions and releases`() {
        fun v(text: String) = Version.of(text)!!
        assertTrue(v("1.10.0") > v("1.9.9") && v("v1.2") == v("1.2.0") && v("2") > v("1.99") && v("1.1.0") >= v("1.1"))
        for (text in listOf("", "one", "1..2", "1.2-beta", "1.2.3.4.5")) assertNull(Version.of(text), text)
        fun json(extra: String = "", file: String = "A.apk", host: String = "github.com") =
            """{"tag_name":"v1.2.0","html_url":"https://github.com/x/y/releases/tag/v1.2.0","body":"New\n\n- One\n\n## Install\n1. Copy"$extra,"assets":[{"name":"$file","browser_download_url":"https://$host/x/y/$file"}]}"""
        assertEquals(Release(v("1.2.0"), "New\n\n- One", "https://github.com/x/y/releases/tag/v1.2.0", "https://github.com/x/y/A.apk"), Release.of(json()))
        for (bad in listOf(json(",\"prerelease\":true"), json(file = "A.dmg"), json(host = "evil.com"), "{}", "not json")) assertNull(Release.of(bad), bad)
    }
}

class WordRulesTest {
    private fun line(request: String) = Instant.plan(request) { null }?.steps?.first()?.takeIf { it.target == null }?.line

    @Test fun `knows other wordings`() {
        for ((request, expected) in listOf("head to the top of this page" to "scroll up 10", "scroll right down to the bottom" to "scroll down 10", "keep scrolling down" to "scroll down", "scroll up just a little more" to "scroll up",
            "scroll all the way down" to "scroll down 10")) assertEquals(expected, line(request), request)
        for (request in listOf("take this to the top", "don't scroll down", "scroll down to the comments", "go to the top right", "what's at the top of the page", "scroll the sidebar down")) assertNull(line(request), request)
    }

    /** The Mac app's labelled requests. None may be taken for something it isn't. */
    @Test fun `nothing in the test set is misread`() {
        val lines = mapOf("scrollDown" to "scroll down", "scrollUp" to "scroll up", "scrollTop" to "scroll up 10", "scrollBottom" to "scroll down 10")
        var label = ""
        var known = 0
        var asked = 0
        for (row in javaClass.getResource("/requests.txt")!!.readText().lines()) {
            if (row.startsWith("## ")) { label = row.substringAfterLast(' '); continue }
            if (row.isBlank() || row.startsWith("#")) continue
            if (label in lines) asked += 1
            val found = line(row)?.takeIf(lines.values::contains) ?: continue
            assertEquals(lines[label], found, row)
            known += 1
        }
        // Half of them, like on the Mac. The rest goes to the model, which is never wrong to ask.
        assertTrue(known * 2 >= asked, "only $known of $asked")
    }
}

class VoiceGateTest {
    /**
     * On 2026-12-31 the user's wake phrase was never noticed: the gate opened only above a fixed level, which speech at arm's length doesn't reach on
     * a phone. 55 dB is a quiet voice, 60 to 65 ordinary speech, and 75 somebody close to the phone.
     */
    @Test fun `hears ordinary speech at the loudness a phone gives it`() {
        val random = Random(1)
        fun around(decibels: Double) = VoiceGate.level(decibels) * (0.75 + random.nextDouble() / 2)
        for (room in listOf(30.0, 40.0, 50.0)) for (voice in listOf(55.0, 60.0, 65.0, 75.0)) if (voice - room > 8) {
            val gate = VoiceGate()
            fun feed(seconds: Double, level: (Int) -> Double) = (0 until (seconds / 0.02).toInt()).mapNotNull { gate.hear(level(it), 0.02) }
            assertEquals(emptyList(), feed(1.5) { around(room) }, "$room")
            // Syllables: louder and quieter eight times a second.
            repeat(3) {
                assertEquals(listOf(VoiceGate.Event.BEGAN), feed(0.8) { at -> around(room) + around(voice) * (if (at / 3 % 2 == 0) 1.3 else 0.35) }, "$voice in $room")
                assertEquals(listOf(VoiceGate.Event.ENDED), feed(1.4) { around(room) }, "$voice in $room")
            }
        }
    }

    @Test fun `opens on speech, closes after a pause and gets used to noise`() {
        val gate = VoiceGate()
        fun feed(level: Double, seconds: Double) = (0 until (seconds / 0.02).toInt()).mapNotNull { gate.hear(level, 0.02) }
        assertEquals(emptyList(), feed(0.001, 1.0))
        assertEquals(listOf(VoiceGate.Event.BEGAN), feed(0.05, 1.0))
        assertEquals(listOf(VoiceGate.Event.ENDED), feed(0.001, 1.0))
        assertEquals(listOf(VoiceGate.Event.BEGAN, VoiceGate.Event.ENDED), feed(0.03, 40.0))
    }
}
