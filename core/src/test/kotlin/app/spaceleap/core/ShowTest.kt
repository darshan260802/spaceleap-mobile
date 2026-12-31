package app.spaceleap.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest

/** Showing, drawing, games, shortcuts and what the memory does during a task. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShowTest {
    private class Hooks(val saves: Boolean = true) : RunnerHooks {
        val kept = mutableListOf<MemoryAction>(); val questions = mutableListOf<String>(); var details = emptyList<PersonalDetail>(); val asked = mutableListOf<String>(); val notes = mutableListOf<String>()
        override fun thinking() = Unit
        override fun step(text: String) = Unit
        override fun note(text: String) { notes += text }
        override fun paused(isPaused: Boolean) = Unit
        override fun heard(text: String) = Unit
        override suspend fun confirm(reason: String) = true
        override suspend fun ask(question: String) = "Asha, asha@example.com"
        override suspend fun own(action: OwnAction): String? = null
        override suspend fun memorize(action: MemoryAction): String? { kept += action; return null }
        override suspend fun save(question: String, details: List<PersonalDetail>): Boolean { questions += question; if (saves) this.details = details; return saves }
        override suspend fun recall() = details
        override suspend fun notes(task: String): Notes { asked += task; return Notes(listOf("Likes tea")) }
        override suspend fun search(words: String) = Notes(listOf("Prefers window seats"))
    }

    private fun runner(phone: FakePhone, model: FakeModel, hooks: Hooks = Hooks(), limit: kotlin.time.Duration? = null) = TaskRunner(phone, model, PromptBuilder(remembers = true), RiskRules(), hooks, thinkingLimit = limit)
    private val finish = listOf("tap e1\nexpect text \"yes\"\ndone \"ok\"\n")

    // Memory during a task

    @Test fun `asks before keeping personal details and uses them later`() = runTest {
        val hooks = Hooks()
        val model = FakeModel(listOf("ask \"What is your name and email?\"\n"), listOf("tap e1\n", "save \"name\" \"Asha\" \"email\" \"asha@example.com\"\nexpect text \"yes\"\ndone \"Booked\"\n"))
        assertEquals(Outcome.Done("Booked"), runner(FakePhone(), model, hooks).run("book a flight"))
        assertEquals(listOf("Should I save your name and email for next time?"), hooks.questions)
        val second = FakeModel(listOf("recall\n"), finish)
        assertEquals(Outcome.Done("ok"), runner(FakePhone(), second, hooks).run("book another flight"))
        assertTrue("recall -> name: Asha; email: asha@example.com" in second.requests[1].text)
        // A no holds for the whole task.
        val refusing = Hooks(saves = false)
        runner(FakePhone(), FakeModel(listOf("tap e1\nsave \"email\" \"a@b.com\"\nsave \"email\" \"a@b.com\"\nexpect text \"yes\"\ndone \"ok\"\n")), refusing).run("sign me up")
        assertEquals(1, refusing.questions.size)
    }

    @Test fun `the memory is read only when the model is needed, and noting is enough only when it was asked`() = runTest {
        val hooks = Hooks()
        runner(FakePhone(), FakeModel(), hooks).run("scroll down", listOf(LocalPlan(listOf(Step("scroll down")), "ok")))
        assertTrue(hooks.asked.isEmpty())
        val model = FakeModel(listOf("recall \"seats\"\n"), finish)
        assertEquals(Outcome.Done("ok"), runner(FakePhone(), model, hooks).run("book it"))
        assertTrue("- Likes tea" in model.requests[0].text && "- Prefers window seats" in model.requests[1].text)
        val asked = FakeModel(listOf("remember \"Likes tea\"\ndone \"Got it\"\n"))
        assertEquals(Outcome.Done("Got it"), runner(FakePhone(), asked).run("remember that I like tea"))
        val other = FakeModel(listOf("remember \"Likes tea\"\ndone \"Opened\"\n"), finish)
        assertEquals(Outcome.Done("ok"), runner(FakePhone(), other).run("open my tea list"))
    }

    @Test fun `thinking is limited only when the user wants it`() = runTest {
        val outcome = runner(FakePhone(), FakeModel(listOf("WAIT", "done \"never\"\n")), limit = 1.minutes).run("t")
        assertTrue("limit you set" in (outcome as Outcome.Failed).text)
        val patient = async { runner(FakePhone(), FakeModel(listOf("WAIT", "done \"never\"\n"))).run("t") }
        advanceTimeBy(3_600_000)
        assertTrue(patient.isActive)
        patient.cancel()
    }

    // Showing

    @Test fun `where is it is answered by showing it`() = runTest {
        val phone = FakePhone()
        val model = FakeModel(listOf("answer \"It is at the top\"\n"), listOf("point e1 \"${screen.elements[0].label}\"\nanswer \"Right there\"\n"))
        assertEquals(Outcome.Done("Right there"), runner(phone, model).run("where is it"))
        assertTrue("wants to see it" in model.requests[1].text)
        assertEquals(1, phone.performed.size)
        // The right label next to the wrong id is questioned, or put right from the list.
        val wrong = FakeModel(listOf("point e1 \"Giraffe\"\n"), listOf("point e1 \"Giraffe\"\nanswer \"There\"\n"))
        assertEquals(Outcome.Done("There"), runner(FakePhone(), wrong).run("where is the giraffe"))
        assertTrue("doesn't look like" in wrong.requests[1].text)
    }

    @Test fun `teaching waits for the user`() = runTest {
        val phone = FakePhone()
        val label = screen.elements[0].label
        val model = FakeModel(listOf("point e1 \"$label\"\nwatch\n"), listOf("answer \"That was all\"\n"))
        val runner = runner(phone, model)
        val run = async { runner.run("show me how to do it") }
        advanceTimeBy(60_000)
        assertTrue(run.isActive && model.requests.size == 1)
        runner.pause("touch"); runner.resume("touch")
        assertEquals(Outcome.Done("That was all"), run.await())
    }

    @Test fun `noughts and crosses is played here`() {
        val board = Drawing("g1", "grid", Rect(0.0, 0.0, 300.0, 300.0), columns = 3, rows = 3)
        assertEquals(listOf("write g1.5 \"X\"", "write g1.1 \"O\""), Noughts.plan("X in the centre", listOf(board))!!.steps.map(Step::line))
        assertEquals("You win! Say “again” for another game.", Noughts.plan("top right", listOf(board.copy(cells = mapOf(1 to "X", 2 to "X", 4 to "O", 5 to "O"))))!!.summary)
        assertTrue("I win" in Noughts.plan("bottom left", listOf(board.copy(cells = mapOf(1 to "O", 2 to "O", 5 to "X", 9 to "X"))))!!.summary)
        assertNull(Noughts.plan("open the top right menu please", listOf(board)))
        assertNull(Noughts.plan("X in the centre", emptyList()))
        assertEquals(Rect(200.0, 100.0, 300.0, 200.0), board.cell(6))
        assertTrue("1 2 3" in board.describe())
    }

    @Test fun `labels stay on the screen and off the target`() {
        val area = Rect(0.0, 0.0, 1080.0, 2340.0)
        for (target in listOf(Rect(10.0, 10.0, 100.0, 90.0), Rect(980.0, 2250.0, 1070.0, 2330.0), Rect(400.0, 1100.0, 700.0, 1200.0))) for (reach in listOf(MarkLayout.ARROW, MarkLayout.BESIDE)) {
            val layout = MarkLayout.place(500.0, 120.0, target, area, reach, 3.0)
            assertTrue(layout.label.left >= 0 && layout.label.right <= 1080 && layout.label.top >= 0 && layout.label.bottom <= 2340, "$target")
            assertTrue(layout.label.intersect(target).isEmpty, "$target $layout")
        }
    }

    // Drawing

    @Test fun `a drawing goes to the drawing tool, and what is wrong goes back once`() = runTest {
        val phone = FakePhone().apply { drawings += listOf("""{"error":"x is not a number"}""", """{"parts":[{"tag":"circle","style":{"cx":"500","cy":"500","r":"400"}}],"canvas":[1000,1000]}""") }
        val model = FakeModel(listOf("circle(a, b)"), listOf("```js\ncanvas(1000,1000)\ncircle(500,500,400)\n```"))
        assertEquals(Outcome.Done(Sketch.FINISHED), runner(phone, model).run("draw a ball"))
        assertTrue("x is not a number" in model.requests[1].text)
        val art = ((phone.performed.single() as Command.Show).mark as Mark.Picture).art
        assertEquals("canvas(1000,1000)\ncircle(500,500,400)", art.source)
        assertTrue(art.parts.size == 1 && !art.isOnScreen)
        val far = Artwork(listOf(SketchPart("rect", mapOf("x" to "2000", "y" to "0", "width" to "10", "height" to "10")), SketchPart("text", mapOf("x" to "0", "y" to "0", "font-size" to "5"), "Hi")), 1000.0, 1000.0)
        assertTrue(Sketch.issues(far).any { "outside the canvas" in it } && Sketch.issues(far).any { "too small" in it })
    }

    @Test fun `a drawing for an app is made with its own tools`() = runTest {
        val phone = FakePhone()
        val model = FakeModel(listOf("app"), listOf("tap e1\ndraw\n"), listOf("done \"Ready to draw\"\n"), listOf("stroke 10,10 20,30 40,30\nshade 8 100,100 200,100 200,200\nstroke 5,5 9,9\n"), listOf("done \"There it is\"\n"))
        assertEquals(Outcome.Done("There it is"), runner(phone, model).run("create a new note and draw a giraffe"))
        assertTrue("NOT DRAWN" in model.requests[2].text && "NOT FINISHED" in model.requests[3].text)
        assertEquals(4, phone.performed.size)
        // Hundreds of lines would fill the conversation. Their number is enough.
        assertTrue("lines drawn on the canvas -> 3" in model.requests[4].text && "stroke 10,10" !in model.requests[4].text)
        assertFailsWith<CommandError> { CommandParser.parse("shade 100,100 200,100 200,200") }
    }

    @Test fun `brushes follow the points`() {
        val corners = listOf(Point(0.0, 0.0), Point(100.0, 0.0), Point(100.0, 60.0), Point(0.0, 60.0))
        val line = Strokes.smooth(corners)
        assertTrue(line.first() == corners[0] && corners.all { corner -> line.any { kotlin.math.hypot(it.x - corner.x, it.y - corner.y) < 0.01 } })
        val fill = Strokes.shade(corners, 10.0)
        assertTrue(fill.size == 1 && fill[0].all { it in Rect(0.0, 0.0, 100.0, 60.0) } && fill[0].map(Point::y).toSet().size >= 6)
        val legs = listOf(0 to 0, 100 to 0, 100 to 100, 80 to 100, 80 to 30, 20 to 30, 20 to 100, 0 to 100).map { (x, y) -> Point(x.toDouble(), y.toDouble()) }
        assertTrue(Strokes.shade(legs, 6.0).all { stroke -> stroke.all { it.y < 31 || it.x <= 20 || it.x >= 80 } })
    }

    /** Written out for trying it in a JavaScript engine, which the unit tests don't have. */
    @Test fun `the script for a program is complete`() {
        val brief = Sketch.Brief(listOf("x"), screen, Rect(0.0, 0.0, 1080.0, 2340.0), 3.0, false)
        val folder = File("build/scripts").apply { mkdirs() }
        File(folder, "good.js").writeText(brief.script("const c = canvas(600, 900)\nrect(10, 10, 100, 50, \"#fff\")\nat(300, 300, () => { circle(0, 0, 50) }, {scale: 2})\narrow(e1, e2)\ntext(\"Hi\", c.centerX, 800)"))
        File(folder, "bad.js").writeText(brief.script("circle(1, 2)"))
        File(folder, "broken.js").writeText(brief.script("rect(("))
        assertNotNull(brief.picture("""{"parts":[]}""", "x").first)
    }

    // Shortcuts

    @Test fun `a request that worked becomes a shortcut for the next one like it`() {
        val button = ScreenElement("e3", "button", "Search", Rect(0.0, 0.0, 10.0, 10.0))
        val trail = listOf(TrailStep(Command.Open("Spotify"), null), TrailStep(Command.Tap(TapKind.TAP, Target.Element("e3")), button), TrailStep(Command.Type("lofi beats", null), null), TrailStep(Command.Key(PhoneKey.ENTER), null))
        val lesson = Lesson.make("search spotify for lofi beats", trail, "home", null, "com.spotify.music", "Found it")!!
        val plan = lesson.plan("Search Spotify for Arz Kiya Hai")!!
        assertEquals(listOf("open \"Spotify\"", "tap e0", "type \"arz kiya hai\"", "key enter"), plan.steps.map(Step::line))
        assertEquals("tap e3", plan.steps[1].resolved(screen.copy(elements = listOf(button))))
        assertNull(lesson.plan("search spotify for lofi and then play it"))
        // It typed something the user hadn't said, or went somewhere the request doesn't name.
        assertNull(Lesson.make("log in", listOf(TrailStep(Command.Type("asha", null), null)), "a", null, "a", ""))
        assertNull(Lesson.make("search for cats", listOf(TrailStep(Command.Url("https://www.youtube.com/results?search_query=cats"), null)), "a", null, "a", ""))
        val here = Lesson.make("search for cats", listOf(TrailStep(Command.Url("https://www.youtube.com/results?search_query=cats"), null)), "a", "youtube.com", "a", "")!!
        assertEquals("url \"https://www.youtube.com/results?search_query=big%20dogs\"", here.plan("search for big dogs")!!.steps[0].line)
    }
}
