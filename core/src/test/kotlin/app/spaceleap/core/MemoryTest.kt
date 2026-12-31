package app.spaceleap.core

import java.io.File
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Cases carried over from the Mac app. */
class MemoryTest {
    private fun Memory.texts() = all.facts.map(Fact::text)

    @Test fun `keeps the newer wording once and forgets only the best match`() {
        val memory = Memory()
        memory.remember("Prefers window seats on flights")
        memory.remember("prefers window seats on flights.")
        memory.remember("Prefers dark mode")
        assertEquals(listOf("prefers window seats on flights.", "Prefers dark mode"), memory.texts())
        memory.forget("window seats")
        assertEquals(listOf("Prefers dark mode"), memory.texts())
        assertFailsWith<CommandError> { memory.forget("favourite restaurant") }
    }

    @Test fun `never keeps secrets, and contact details only with a yes`() {
        val memory = Memory()
        for (text in listOf("Password is hunter2", "The PIN is 4821", "card 4111 1111 1111 1111", "api key: sk-abcdefghijklmnop")) {
            assertFailsWith<CommandError>(text) { memory.remember(text) }
            assertFailsWith<CommandError>(text) { memory.learn("sign in", listOf("type it", text)) }
            assertFailsWith<CommandError>(text) { PersonalDetail.checked(listOf(PersonalDetail("login", text))) }
            memory.note(text, worked = true)
        }
        for (text in listOf("Email is asha@example.com", "Phone +91 98765 43210")) assertFailsWith<CommandError>(text) { memory.remember(text) }
        assertTrue(memory.all.isEmpty)
        for (text in listOf("Uses 1Password for passwords", "Flies on 2026-12-30", "Works on the 2026 budget")) memory.remember(text)
        assertEquals(3, memory.all.facts.size)
        for ((answer, isYes) in listOf("Yes" to true, "yeah save it please" to true, "No" to false, "no, don’t save it" to false, "not now" to false, "maybe" to false, "" to false)) assertEquals(isYes, PersonalDetail.isYes(answer), answer)
    }

    @Test fun `a taught way replaces the old one`() {
        val memory = Memory()
        memory.learn("export the weekly report", listOf("open Files"))
        memory.learn("Export the weekly report", listOf("open Sheets", " ", "choose Export"))
        assertEquals(listOf(listOf("open Sheets", "choose Export")), memory.all.ways.map(Way::steps))
        assertTrue(Instant.normal("Please export the weekly report.") in memory.taught)
        assertEquals(listOf("click on File", "now press Export"), Teaching.steps(listOf("click on File", "now press Export")))
        assertEquals(listOf("click on File"), Teaching.steps(listOf("click on File", "this is how we do it")))
        assertNull(Teaching.steps(listOf("click the other one")))
        assertNull(Teaching.steps(listOf("make it blue", "a bit darker")))
    }

    @Test fun `sends what fits and stays small`() {
        val memory = Memory()
        memory.remember("Flies from Ahmedabad airport", now = 0)
        repeat(400) { memory.remember("Topic$it word$it detail$it thing$it extra$it") }
        val notes = memory.notes("book a flight from ahmedabad")
        assertEquals("Flies from Ahmedabad airport", notes.facts.first())
        assertTrue(notes.facts.sumOf(String::length) <= 1600 && notes.unsent == 401 - notes.facts.size && notes.lines.any { "recall \"topic\"" in it })
        memory.note("send the invoice to Nimora", worked = true, now = 1000)
        repeat(60) { memory.note("task number$it", worked = true) }
        assertTrue("send the invoice to Nimora" in memory.search("invoice").found)
        assertEquals("nothing about that is in memory", Memory().search("giraffe").found)
        val about = memory.notes("What do you know about me?")
        assertTrue(about.isOverview && about.facts.size > 200)
        assertTrue("Nothing yet." in Memory().notes("who am I").lines)
    }

    @Serializable private class Case(val query: String, val fact: Int)
    @Serializable private class Sample(val facts: List<String>, val topics: List<String>, val cases: List<Case>, val mixed: List<Case>)

    /** 200 made-up facts, and requests that hardly share a word with the one they need. */
    @Test fun `finds facts by their meaning`() {
        val folder = File("../app/src/main/assets/memory")
        val meaning = Meaning(ByteBuffer.wrap(File(folder, "meaning.bin").readBytes()), File(folder, "words.txt").readText().split("\n"))
        val sample = Json.decodeFromString<Sample>(javaClass.getResource("/memory-facts.json")!!.readText())
        val memory = Memory(meaning = meaning)
        sample.facts.zip(sample.topics) { fact, topics -> memory.remember(fact, topics) }
        fun found(cases: List<Case>) = cases.count { sample.facts[it.fact] in memory.notes(it.query).facts }
        assertTrue(found(sample.cases) >= 61, "${found(sample.cases)} of ${sample.cases.size}")
        assertEquals(8, found(sample.mixed))
        assertTrue(memory.notes("scroll down").facts.sumOf(String::length) < 700)
        // The same list tells English from other languages.
        assertTrue(listOf("weather", "remember").all(meaning::knows) && listOf("chalao", "karvanu", "मौसम").none(meaning::knows))
    }

    @Test fun `survives the file, and one from before topics`() {
        val memory = Memory()
        memory.remember("Prefers dark mode", "theme look")
        memory.learn("send the report", listOf("open Gmail"))
        val text = Json.encodeToString(memory.all)
        assertEquals(memory.all, Memory(Json.decodeFromString(text)).all)
        assertTrue(Memory(Json.decodeFromString("""{"facts":[{"text":"Likes tea"}]}""")).notes("tea").facts == listOf("Likes tea"))
    }

    @Test fun `reads its commands`() {
        assertEquals(Command.Memorize(MemoryAction.Remember("Likes tea", "drink chai")), CommandParser.parse("remember \"Likes tea\" \"drink chai\""))
        assertEquals(Command.Recall(null), CommandParser.parse("recall"))
        assertEquals(Command.Memorize(MemoryAction.Learn("send it", listOf("open Gmail", "tap Send"))), CommandParser.parse("learn \"send it\" \"open Gmail; tap Send\""))
        assertEquals(Command.Save(listOf(PersonalDetail("email", "a@b.com"), PersonalDetail("phone", "+91 98765 43210"))), CommandParser.parse("save \"Email\" \"a@b.com\" \"phone\" \"+91 98765 43210\""))
        assertFailsWith<CommandError> { CommandParser.parse("save") }
    }

    @Test fun `goes with the task and not with the instructions`() {
        val on = PromptBuilder(remembers = true)
        val text = on.request("t", emptyList(), emptyList(), screen, Notes(listOf("Likes tea"), details = listOf("email"))).text
        assertTrue("- Likes tea" in text && "recall: email" in text)
        assertTrue("recall" in on.instructions && "Your memory" !in PromptBuilder().instructions)
        assertFalse("Likes tea" in PromptBuilder().request("t", emptyList(), emptyList(), screen, Notes(listOf("Likes tea"))).text)
    }

    @Test fun `counts quick presses`() {
        val taps = TapCounter()
        assertEquals(listOf(1, 2, 3, 1), listOf(1000L, 1300L, 1600L, 3000L).map(taps::pressed))
    }
}
