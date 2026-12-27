package app.spaceleap.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommandTest {
    @Test fun `reads every command`() = mapOf(
        "tap e12" to Command.Tap(TapKind.TAP, Target.Element("e12")),
        "click e1" to Command.Tap(TapKind.TAP, Target.Element("e1")),
        "hold 10,20 \"Song\"" to Command.Tap(TapKind.HOLD, Target.Spot(Point(10.0, 20.0), "Song")),
        "drag e1 to e2" to Command.Drag(Target.Element("e1"), Target.Element("e2")),
        "scroll down 3 e3" to Command.Scroll(Direction.DOWN, 3, Target.Element("e3")),
        "scroll left" to Command.Scroll(Direction.LEFT, 1, null),
        "type \"a \\\"b\\\" \\\\ \\n\\t\"" to Command.Type("a \"b\" \\ \n\t", null),
        "fill e4 \"\"" to Command.Fill("", "e4"),
        "key return" to Command.Key(PhoneKey.ENTER),
        "look 1,2,30,40" to Command.Look(Rect(1.0, 2.0, 30.0, 40.0)),
        "wait 90000" to Command.Wait(5000),
        "expect gone \"Loading\"" to Command.Expect(Expectation.GONE, "Loading"),
        "done" to Command.Done("Done"),
    ).forEach { (line, expected) -> assertEquals(expected, CommandParser.parse(line), line) }

    @Test fun `refuses what it can't be sure of`() =
        listOf("tap", "tap 10,20", "tap 10,20 \"\"", "tap foo", "type hello", "type \"open", "key power", "look 5,5,1,1", "scroll sideways", "dance e1", "tap e1 e2")
            .forEach { assertFailsWith<CommandError>(it) { CommandParser.parse(it) } }

    @Test fun `chunks give the same commands`() {
        val text = "```\ntap e1\n\ntype \"héllo 👋\"\nkey back\n```\n"
        val pieces = CommandStream()
        val whole = CommandStream().feed(text)
        assertEquals(3, whole.size)
        assertEquals(whole, text.flatMap { pieces.feed(it.toString()) })
    }

    @Test fun `quoting survives a round trip`() {
        val text = "a \"b\" \\ \n c"
        assertEquals(Command.Type(text, null), CommandParser.parse("type ${quoted(text)}"))
    }
}

class ScreenTest {
    private val pictured = screen.copy(overview = ScreenImage(byteArrayOf(1), 540, 1170, Rect(0.0, 0.0, 1080.0, 2340.0)))

    @Test fun `pictures fit without being shrunk again`() {
        for ((width, height) in listOf(1080 to 2340, 1440 to 3088, 2340 to 1080, 300 to 200)) {
            val (wide, tall) = ImageSizer.fit(width, height, 1280)
            assertTrue(maxOf(wide, tall) <= 1568 && ((wide + 27) / 28) * ((tall + 27) / 28) <= 1568, "$wide x $tall")
        }
    }

    @Test fun `positions map both ways`() {
        assertEquals(Point(540.0, 1170.0), pictured.screenPoint(Point(270.0, 585.0), CoordinateSpace.PIXELS))
        assertEquals(Point(540.0, 1170.0), pictured.screenPoint(Point(0.5, 0.5), CoordinateSpace.PIXELS))
        assertEquals(Point(500.0, 500.0), pictured.modelPoint(Point(540.0, 1170.0), CoordinateSpace.GRID_1000))
        assertNull(pictured.screenPoint(Point(541.0, 5.0), CoordinateSpace.PIXELS))
    }

    @Test fun `passwords never reach the prompt`() {
        val secret = ScreenElement("e1", "field", "Password", Rect.ZERO, value = "hunter2", isSecure = true)
        assertFalse("hunter2" in PromptBuilder().request("t", emptyList(), emptyList(), screen.copy(elements = listOf(secret))).text)
    }

    @Test fun `address bars are understood`() {
        assertEquals("youtube.com", Site.shown("youtube.com/results?q=lofi")?.let(Site::name))
        for (words in listOf("", "lofi songs", "cats", "3.5")) assertNull(Site.shown(words), words)
    }
}

class RiskTest {
    private val rules = RiskRules(setOf("app.vault"))
    private fun tap(id: String) = Command.Tap(TapKind.TAP, Target.Element(id))

    @Test fun `asks before anything that can't be taken back`() {
        assertEquals(Risk.Safe, rules.assess(tap("e1"), screen))
        assertIs<Risk.Confirm>(rules.assess(tap("e3"), screen))
        for (label in listOf("Voice call", "Pay ₹200", "Delete chat", "Log out", "Don’t save")) assertTrue(RiskRules.isRisky(label), label)
        for (label in listOf("Settings", "Calls", "Payments history", "Next")) assertFalse(RiskRules.isRisky(label), label)
    }

    @Test fun `a named place is checked against what is really there`() {
        val pictured = screen.copy(overview = ScreenImage(byteArrayOf(1), 1080, 2340, Rect(0.0, 0.0, 1080.0, 2340.0)))
        assertIs<Risk.Confirm>(rules.assess(Command.Tap(TapKind.TAP, Target.Spot(Point(50.0, 225.0), "Continue")), pictured))
    }

    @Test fun `passwords and blocked apps are off limits`() {
        val locked = screen.copy(elements = listOf(element("e1", "field", "PIN", isSecure = true, isFocused = true)))
        assertIs<Risk.Blocked>(rules.assess(Command.Type("1234", null), locked))
        assertIs<Risk.Blocked>(rules.assess(Command.Key(PhoneKey.ENTER), locked))
        val vault = screen.copy(appId = "app.vault")
        assertIs<Risk.Blocked>(rules.assess(tap("e1"), vault))
        assertEquals(Risk.Safe, rules.assess(Command.Key(PhoneKey.BACK), vault))
        assertIs<Risk.Blocked>(rules.assess(Command.Url("intent://x"), screen))
    }

    @Test fun `sending with the keyboard is asked about too`() {
        val chat = screen.copy(elements = listOf(element("e1", "field", "Message", isFocused = true)))
        assertIs<Risk.Confirm>(rules.assess(Command.Key(PhoneKey.ENTER), chat))
    }

    @Test fun `settings may be browsed but not changed`() {
        val settings = screen.copy(appId = "com.android.settings", elements = listOf(element("e1", "item", "Display"), element("e2", "switch", "Dark mode")))
        assertEquals(Risk.Safe, rules.assess(tap("e1"), settings))
        assertIs<Risk.Confirm>(rules.assess(tap("e2"), settings))
    }
}

class LocalTest {
    private fun app(name: String) = mapOf("whatsapp" to "WhatsApp", "youtube" to "YouTube")[name]
    private fun line(request: String) = Instant.plan(request, ::app)?.steps?.single()

    @Test fun `simple requests need no model`() {
        assertEquals(Step("open \"WhatsApp\""), line("Hey Spaceleap, can you open WhatsApp please"))
        assertEquals(Step("key back"), line("Go back."))
        assertEquals(Step("tap e0", "new chat"), line("tap on new chat"))
        assertNull(line("open whatsapp and send hi to mom"))
        assertNull(line("order a pizza"))
    }

    @Test fun `a near tie counts as not knowing`() {
        assertEquals("e1", Reflex.pick("new note", screen.elements)?.id)
        assertNull(Reflex.pick("new note", screen.elements + element("e9", "button", "New note")))
        assertNull(Reflex.pick("archive", screen.elements))
    }

    @Test fun `sites are searched directly`() {
        fun address(request: String) = Web.plans(request) { false }.singleOrNull()?.steps?.single()?.line
        assertEquals("url \"https://www.youtube.com/results?search_query=arz%20kiya%20hai\"", address("search YouTube for Arz Kiya Hai"))
        assertEquals(address("search youtube for lofi songs"), address("Search for lofi songs on YouTube"))
        assertNull(address("search youtube for lofi and play the first one"))
        assertTrue(Web.plans("open youtube") { true }.isEmpty())
        assertEquals(setOf("youtube.com"), Web.plans("search for cats") { false }.filter { it.startSite == "youtube.com" }.map { it.startSite }.toSet())
    }

    @Test fun `made-up addresses are noticed`() {
        assertTrue(Web.isGuess("https://models.com", "go to models", "https://platform.example.org/home"))
        assertFalse(Web.isGuess("https://models.com", "go to models.com", "https://platform.example.org/home"))
        assertFalse(Web.isGuess("https://www.youtube.com/", "go to youtube", "https://example.org"))
    }
}

class VoiceTest {
    @Test fun `pauses join and corrections steer`() {
        val spoken = SpokenRequest()
        assertEquals(SpokenRequest.Next.Start("Open WhatsApp."), spoken.add("Open WhatsApp.", false))
        assertEquals(SpokenRequest.Next.Start("Open WhatsApp and message Mom"), spoken.add("And message Mom", true))
        spoken.acted()
        assertEquals(SpokenRequest.Next.Steer("No, Dad"), spoken.add("No, Dad", true))
        assertEquals(SpokenRequest.Next.Start("Go home"), spoken.add("Go home", false))
        assertTrue(Phrases.isUnfinished("send a message to"))
    }

    @Test fun `the situation decides what words mean`() {
        fun read(text: String, situation: VoiceIntent.Situation) = VoiceIntent.read(text, situation)
        assertEquals(VoiceIntent.Stop, read("Stop.", VoiceIntent.Situation.WORKING))
        assertEquals(VoiceIntent.Stop, read("रुको", VoiceIntent.Situation.WORKING))
        assertEquals(VoiceIntent.Allow, read("Yes, go ahead", VoiceIntent.Situation.CONFIRMING))
        assertEquals(VoiceIntent.Ignore, read("yeah", VoiceIntent.Situation.WORKING))
        assertEquals(VoiceIntent.Say("yes"), read("yes", VoiceIntent.Situation.ASKING))
        assertEquals("Hi! Where to?", Greeting.reply("Hello, Space Leap!"))
    }

    @Test fun `misheard names are found by sound`() {
        val names = listOf("GitHub", "YouTube", "Contacts", "WhatsApp")
        assertEquals("open GitHub", SoundAlike.corrected("open get up", names))
        assertNull(SoundAlike.corrected("open contact us", names))
        assertNull(SoundAlike.corrected("open youtube", names))
    }
}

class ProviderTest {
    private val request = ModelRequest("rules", "hello", listOf(ScreenImage(byteArrayOf(1, 2), 1, 1, Rect.ZERO)))
    private fun read(kind: ProviderKind, vararg lines: String): String { val reader = ReplyReader(kind); return lines.joinToString("") { reader.line(it) } + reader.finish() }

    @Test fun `each service gets its own shape`() {
        val plan = RequestBuilder.build(request, ProviderConfig(ProviderKind.CHATGPT, model = "m", thinking = Thinking.OFF, isFast = true), "t")
        assertEquals("https://api.openai.com/v1/responses", plan.url)
        for (part in listOf("\"effort\":\"none\"", "\"store\":false", "\"service_tier\":\"priority\"", "input_image")) assertContains(plan.body, part)
        val claude = RequestBuilder.build(request, ProviderConfig(ProviderKind.ANTHROPIC, model = "m"), "k")
        assertEquals("k", claude.headers["x-api-key"])
        assertContains(claude.body, "\"media_type\":\"image/jpeg\"")
        assertFalse("detail" in RequestBuilder.build(request, ProviderConfig(ProviderKind.CHAT_COMPLETIONS, "http://192.168.1.4:1234/v1", "m"), "").body)
    }

    @Test fun `keys never travel in the open`() {
        assertFailsWith<ProviderError> { RequestBuilder.url("http://example.com/v1", "/responses") }
        assertFailsWith<ProviderError> { RequestBuilder.url("http://192.168.1.4.evil.com/v1", "/responses") }
    }

    @Test fun `replies are read to a proper end`() {
        assertEquals("hi", read(ProviderKind.RESPONSES, "event: x", "data: {\"type\":\"response.output_text.delta\",\"delta\":\"hi\"}", "data: {\"type\":\"response.completed\"}"))
        assertEquals("hi", read(ProviderKind.ANTHROPIC, "data: {\"type\":\"content_block_delta\",\"delta\":{\"text\":\"hi\"}}", "data: {\"type\":\"message_stop\"}"))
        assertEquals("ok", read(ProviderKind.CHAT_COMPLETIONS, "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}"))
        assertEquals("whole", read(ProviderKind.CHAT_COMPLETIONS, "{\"choices\":[{\"message\":{\"content\":\"whole\"}}]}"))
    }

    @Test fun `a reply that may be cut short is not trusted`() {
        assertFailsWith<ProviderError> { read(ProviderKind.CHAT_COMPLETIONS, "data: {\"choices\":[{\"delta\":{\"content\":\"tap e1\"}}]}") }
        assertFailsWith<ProviderError> { read(ProviderKind.RESPONSES, "data: {\"type\":\"response.output_text.delta\",\"delta\":\"done\\n\"}") }
        assertEquals("bad key", assertFailsWith<ProviderError> { throw ProviderError.from(401, "{\"error\":{\"message\":\"bad key\"}}") }.message)
    }
}
