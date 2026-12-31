package app.spaceleap.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

internal fun element(id: String, role: String, label: String, top: Double = 0.0, isSecure: Boolean = false, isFocused: Boolean = false) =
    ScreenElement(id, role, label, Rect(0.0, top, 100.0, top + 50), isSecure = isSecure, isFocused = isFocused)

internal val screen = Snapshot("Notes", "app.notes", elements = listOf(element("e1", "button", "New note"), element("e2", "field", "Title", 100.0), element("e3", "button", "Send", 200.0)))

internal class FakePhone(var current: Snapshot = screen) : Phone {
    val performed = mutableListOf<Command>()
    /** What drawing programs come to, one after the other. */
    val drawings = mutableListOf<String>()
    override suspend fun evaluate(script: String) = drawings.removeFirst()
    val pictures = mutableListOf<PictureUse>()
    var failing: Command? = null
    var onPerform: () -> Unit = {}
    override suspend fun settle() = Unit
    override suspend fun snapshot(closeUp: Rect?, picture: PictureUse): Snapshot { pictures += picture; return current }
    override suspend fun refresh(snapshot: Snapshot) = current
    override suspend fun perform(command: Command, snapshot: Snapshot, space: CoordinateSpace) {
        if (command == failing) throw CommandError("moved")
        performed += command
        onPerform()
    }
    override suspend fun holds(kind: Expectation, text: String) = text == "yes"
}

/** Each list is one reply. "WAIT" pauses until `gate` opens, "CUT" breaks the connection. */
internal class FakeModel(vararg replies: List<String>) : ModelClient {
    val left = replies.toMutableList()
    val requests = mutableListOf<ModelRequest>()
    val gate = CompletableDeferred<Unit>()
    override fun stream(request: ModelRequest) = flow {
        requests += request
        for (chunk in left.removeFirstOrNull() ?: listOf("done \"out of replies\"\n")) when (chunk) {
            "WAIT" -> gate.await()
            "CUT" -> throw ProviderError("cut", isRetryable = true)
            else -> emit(chunk)
        }
    }
}

private class Hooks(val allow: Boolean = true) : RunnerHooks {
    val asked = mutableListOf<String>()
    var heard: String? = null
    override fun thinking() = Unit
    override fun step(text: String) = Unit
    override fun note(text: String) = Unit
    override fun paused(isPaused: Boolean) = Unit
    override fun heard(text: String) { heard = text }
    override suspend fun confirm(reason: String): Boolean { asked += reason; return allow }
    override suspend fun ask(question: String) = "blue"
    val changed = mutableListOf<OwnAction>()
    override suspend fun own(action: OwnAction): String? { changed += action; return null }
}

@OptIn(ExperimentalCoroutinesApi::class)
class RunnerTest {
    private fun runner(phone: FakePhone, model: FakeModel, hooks: Hooks = Hooks()) = TaskRunner(phone, model, PromptBuilder(), RiskRules(), hooks)
    private val tapOne = Command.Tap(TapKind.TAP, Target.Element("e1"))
    private val end = listOf("done \"end\"\n")

    @Test fun `acts before the reply ends and keeps the order`() = runTest {
        val phone = FakePhone()
        val model = FakeModel(listOf("tap e1\n", "WAIT", "type e2 \"x\"\nexpect text \"yes\"\ndone \"ok\"\n"))
        phone.onPerform = { model.gate.complete(Unit) }
        assertEquals(Outcome.Done("ok"), runner(phone, model).run("t"))
        assertEquals(listOf(tapOne, Command.Type("x", "e2")), phone.performed)
    }

    @Test fun `a refused step never runs`() = runTest {
        val phone = FakePhone()
        val model = FakeModel(listOf("tap e1\ntap e3\ntap e2\n"), listOf("done \"stopped\"\n"))
        val hooks = Hooks(allow = false)
        assertEquals(Outcome.Done("stopped"), runner(phone, model, hooks).run("t"))
        assertEquals(listOf<Command>(tapOne), phone.performed)
        assertEquals(listOf("Tap “Send”"), hooks.asked)
        assertTrue("the user said no" in model.requests[1].text)
    }

    @Test fun `a risky step waits for the whole reply`() = runTest {
        val phone = FakePhone()
        assertEquals(Outcome.Done("end"), runner(phone, FakeModel(listOf("tap e3\n", "CUT"), end, end)).run("t"))
        assertTrue(phone.performed.isEmpty())
    }

    @Test fun `a cut-off line never runs`() = runTest {
        val phone = FakePhone()
        assertEquals(Outcome.Done("end"), runner(phone, FakeModel(listOf("type e2 \"a\"\ntap e1", "CUT"), end)).run("t"))
        assertEquals(listOf<Command>(Command.Type("a", "e2")), phone.performed)
    }

    @Test fun `a failure skips the rest`() = runTest {
        val phone = FakePhone().apply { failing = tapOne }
        val model = FakeModel(listOf("tap e1\ntap e2\n"), end, end)
        assertEquals(Outcome.Done("end"), runner(phone, model).run("t"))
        assertTrue(phone.performed.isEmpty())
        assertTrue("FAILED: moved" in model.requests[1].text)
    }

    @Test fun `an unmet expectation plans again`() = runTest {
        val phone = FakePhone()
        assertEquals(Outcome.Done("end"), runner(phone, FakeModel(listOf("expect text \"yes\"\nexpect screen \"no\"\ntap e1\n"), end, end)).run("t"))
        assertTrue(phone.performed.isEmpty())
    }

    @Test fun `steering drops a reply that is still being written`() = runTest {
        val phone = FakePhone()
        val model = FakeModel(listOf("tap e1\n", "WAIT", "tap e2\n"), end)
        val runner = runner(phone, model)
        phone.onPerform = { runner.steer("use the other one") }
        assertEquals(Outcome.Done("end"), runner.run("t"))
        assertEquals(1, phone.performed.size)
        assertTrue("USER SAYS -> use the other one" in model.requests[1].text)
    }

    @Test fun `touching the screen pauses and then plans again`() = runTest {
        val phone = FakePhone()
        val model = FakeModel(listOf("tap e1\ntap e2\n"), end)
        val runner = runner(phone, model)
        phone.onPerform = { runner.pause("touch") }
        val outcome = async { runner.run("t") }
        runCurrent()
        assertEquals(1, phone.performed.size)
        assertTrue(outcome.isActive)
        runner.resume("touch")
        assertEquals(Outcome.Done("end"), outcome.await())
        assertEquals(1, phone.performed.size)
    }

    @Test fun `nothing is done while the user is speaking`() = runTest {
        val phone = FakePhone()
        val runner = runner(phone, FakeModel(listOf("tap e1\ndone\n"), end))
        runner.hold("speech")
        val outcome = async { runner.run("t") }
        settleDown()
        assertTrue(phone.performed.isEmpty())
        runner.release("speech")
        outcome.await()
        assertEquals(1, phone.performed.size)
    }

    private fun TestScope.settleDown() = runCurrent()

    @Test fun `an early done and an offer are sent back`() = runTest {
        val phone = FakePhone()
        val model = FakeModel(end, listOf("ask \"Do you want me to open it?\"\n"), listOf("tap e1\nexpect text \"yes\"\n", "done \"ok\"\n"))
        assertEquals(Outcome.Done("ok"), runner(phone, model).run("t"))
        assertTrue("REJECTED" in model.requests[1].text)
        assertTrue("Yes, do it now" in model.requests[2].text)
    }

    @Test fun `plans run without the model and hand over when they don't fit`() = runTest {
        val phone = FakePhone()
        val model = FakeModel(end, end)
        assertEquals(Outcome.Done("Tapped"), runner(phone, model).run("t", listOf(LocalPlan(listOf(Step("tap e0", "new note")), "Tapped"))))
        assertEquals(listOf<Command>(tapOne), phone.performed)
        assertTrue(model.requests.isEmpty())
        runner(phone, model).run("t", listOf(LocalPlan(listOf(Step("tap e0", "nothing like this")), "Tapped")))
        assertEquals(2, model.requests.size)
    }

    @Test fun `a misheard name is put right only when nothing matches literally`() = runTest {
        val hooks = Hooks()
        val plan = LocalPlan(listOf(Step("open \"GitHub\"")), "GitHub is open")
        val phone = FakePhone()
        assertEquals(Outcome.Done("GitHub is open"), runner(phone, FakeModel(), hooks).run("open get up", listOf(LocalPlan(listOf(Step("tap e0", "get up")), "x")), "open GitHub" to listOf(plan)))
        assertEquals("open GitHub", hooks.heard)
        assertEquals(listOf<Command>(Command.Open("GitHub")), phone.performed)
    }

    private val own = OwnSettings(listOf(OwnSettings.Setting("pace", "Time to think", "natural", listOf("quick", "natural")),
        OwnSettings.Setting("approve-by-voice", "Approve steps by voice", "off", listOf("on", "off"), guarded = setOf("on"))))
    private fun runner(phone: FakePhone, model: FakeModel, prompt: PromptBuilder, hooks: Hooks = Hooks()) = TaskRunner(phone, model, prompt, RiskRules(), hooks)

    @Test fun `people talking end the task only when nobody asked for it`() = runTest {
        assertEquals(Outcome.Overheard, runner(FakePhone(), FakeModel(listOf("ignore\n")), PromptBuilder(isHeard = true)).run("the weather is nice"))
        val model = FakeModel(listOf("ignore\n"), listOf("tap e1\nexpect text \"yes\"\ndone \"ok\"\n"))
        assertEquals(Outcome.Done("ok"), runner(FakePhone(), model).run("t"))
        assertTrue("REJECTED" in model.requests[1].text)
    }

    @Test fun `a first refusal is looked at once more and a second one stands`() = runTest {
        val refusal = listOf("fail \"I can’t play that copyrighted song\"\n")
        assertEquals(Outcome.Done("Playing"), runner(FakePhone(), FakeModel(refusal, listOf("tap e1\nexpect text \"yes\"\ndone \"Playing\"\n"))).run("play it"))
        val model = FakeModel(refusal, refusal)
        assertEquals(Outcome.Failed("I can’t play that copyrighted song"), runner(FakePhone(), model).run("play it"))
        assertTrue("think again" in model.requests[1].text)
    }

    @Test fun `its own settings change, and loosening a protection is asked about`() = runTest {
        val hooks = Hooks(allow = false)
        val model = FakeModel(listOf("set pace quick\nset approve-by-voice on\n"), listOf("set colour red\n"), listOf("done \"Quicker now\"\n"))
        assertEquals(Outcome.Done("Quicker now"), runner(FakePhone(), model, PromptBuilder(own = own), hooks).run("don't wait so long"))
        assertEquals(listOf<OwnAction>(OwnAction.Change("pace", "quick")), hooks.changed)
        assertEquals(listOf("Set “Approve steps by voice” to on"), hooks.asked)
        assertTrue("YOURSELF (Spaceleap, this app)\npace = natural  (quick, natural) Time to think" in model.requests[0].text)
        assertTrue("you have no setting called colour" in model.requests[2].text)
    }

    @Test fun `an instruction is clear without a picture and a question may not be`() = runTest {
        for ((request, expected) in listOf("send this to Sam" to PictureUse.IF_NEEDED, "what is this" to PictureUse.ALWAYS, "open the red one" to PictureUse.ALWAYS)) {
            val phone = FakePhone()
            runner(phone, FakeModel(end, end)).run(request)
            assertEquals(expected, phone.pictures.first(), request)
        }
    }

    @Test fun `thinking starts while acting waits`() = runTest {
        val phone = FakePhone()
        val model = FakeModel(listOf("tap e1\nexpect text \"yes\"\ndone \"end\"\n"))
        val runner = runner(phone, model)
        runner.hold("pause")
        val run = async { runner.run("t") }
        advanceTimeBy(30_000)
        assertEquals(1, model.requests.size)
        assertTrue(phone.performed.isEmpty() && !run.isCompleted)
        runner.release("pause")
        assertEquals(Outcome.Done("end"), run.await())
        assertEquals(listOf<Command>(tapOne), phone.performed)
        assertEquals(1, runner.steps.size)
    }

    @Test fun `a surprise app stops the plan`() = runTest {
        val phone = FakePhone()
        phone.onPerform = { phone.current = screen.copy(appName = "Dialer", appId = "app.dialer") }
        val model = FakeModel(listOf("type e2 \"a\"\ntap e1\n"), end)
        runner(phone, model).run("t")
        assertEquals(1, phone.performed.size)
        assertTrue("Dialer came to the front" in model.requests[1].text)
    }
}
