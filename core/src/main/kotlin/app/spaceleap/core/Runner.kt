package app.spaceleap.core

import java.util.concurrent.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class PictureUse { NONE, IF_NEEDED, ALWAYS }

interface Phone {
    /** Waits until the last action's effect has finished appearing. */
    suspend fun settle()
    /** Reads the screen. A picture costs the model time, so `IF_NEEDED` leaves it out when the elements describe the screen well. */
    suspend fun snapshot(closeUp: Rect?, picture: PictureUse): Snapshot
    /** The same elements, with the app in front and the focus read again right now. */
    suspend fun refresh(snapshot: Snapshot): Snapshot
    /** Checks the target is still there, then acts. Throws `CommandError` when it isn't. */
    suspend fun perform(command: Command, snapshot: Snapshot, space: CoordinateSpace)
    suspend fun holds(kind: Expectation, text: String): Boolean
    /** Runs a drawing program and returns what it ends with. */
    suspend fun evaluate(script: String): String = throw CommandError("the drawing tool is not available")
    /** The whole screen in pixels, and how many of them a dp has. */
    val screen: Pair<Rect, Double> get() = Rect(0.0, 0.0, 1080.0, 2340.0) to 3.0
}

fun interface ModelClient {
    /** Text as it arrives. Ends normally only when the provider confirmed the reply is complete. */
    fun stream(request: ModelRequest): Flow<String>
}

interface RunnerHooks {
    fun thinking()
    fun step(text: String)
    fun note(text: String)
    fun paused(isPaused: Boolean)
    /** A misheard name was put right, so this is what the request says now. */
    fun heard(text: String)
    suspend fun confirm(reason: String): Boolean
    /** Asks before Spaceleap loosens one of its own protections. That stays a question even when everything else is allowed. */
    suspend fun confirmOwn(reason: String): Boolean = confirm(reason)
    suspend fun ask(question: String): String?
    /** Does something about Spaceleap itself. Returns what went wrong, or null. */
    suspend fun own(action: OwnAction): String?
    /** Changes the memory. Returns what went wrong, or null. */
    suspend fun memorize(action: MemoryAction): String? = "the memory is switched off"
    /** Asks the user whether to keep personal details, and keeps them after a yes. Returns whether they said yes. */
    suspend fun save(question: String, details: List<PersonalDetail>): Boolean = false
    suspend fun recall(): List<PersonalDetail> = emptyList()
    /** What the memory holds that fits a task. Only asked for when a task goes to the model. */
    suspend fun notes(task: String): Notes = Notes()
    /** Looks through the whole memory. */
    suspend fun search(words: String): Notes = Notes()
}

sealed interface Outcome {
    data class Done(val text: String) : Outcome
    data class Failed(val text: String) : Outcome
    /** The request was only people talking. */
    data object Overheard : Outcome
}

/** Carries out one request. Use it from a single thread: everything here belongs to that thread. Cancel its coroutine to stop. */
class TaskRunner(
    private val phone: Phone,
    private val model: ModelClient,
    private val prompt: PromptBuilder,
    private val rules: RiskRules,
    private val hooks: RunnerHooks,
    private val earlier: List<JournalEntry> = emptyList(),
    /** How long the model may think before its first word. Null for as long as it likes, which is what the user gets unless they choose otherwise. */
    private val thinkingLimit: Duration? = null,
    private val maxTurns: Int = 60,
    private val patience: Duration = 4.seconds,
) {
    private enum class Move { NEXT, HOLD, REPLAN, FINISH }

    private val journal = mutableListOf<JournalEntry>()
    private val steering = MutableStateFlow(emptyList<String>())
    /** Waits before the next action without throwing the current plan away. Used while the user is speaking. */
    private val holds = MutableStateFlow(emptySet<String>())
    /** The user is doing something themselves. */
    private val pauses = MutableStateFlow(emptySet<String>())
    private val touches = MutableStateFlow(0)

    /** What is being worked on, with any misheard name put right. */
    var request = ""
        private set
    private var snapshot = Snapshot("", "")
    private var result: Outcome? = null
    private var closeUp: Rect? = null
    private var wantsPicture = false
    private var hasProgressed = false
    private var appMayChange = false
    private var turnTouches = 0
    /** Nothing has happened since the last proof of the result. */
    private var isProven = false
    private var lastTurnFailed = false
    private var actions = 0
    private var hasClaimed = false
    private var hasGivenUp = false
    private var refusedGuess: String? = null
    private var offers = 0
    private val taken = mutableListOf<String>()

    /** The last things that were done, for remembering them in later requests. */
    val steps: List<String> get() = taken.takeLast(8)

    // Memory
    private var notes: Notes? = null
    /** What the user said along the way, in order. */
    val guidance = mutableListOf<String>()
    /** The way this task was done has been kept already. */
    var hasLearned = false
        private set
    /** The remembered entries that fitted the task. */
    val used get() = notes?.shown.orEmpty()
    private var hasNoted = false
    private var hasRefusedSaving = false

    // What was done, for a shortcut
    private val trail = mutableListOf<TrailStep>()
    private var startApp = ""
    private var startSite: String? = null
    /** Why this task can't become a shortcut, in words for the user. */
    var trailIssue: String? = null
        private set
    /** The shortcut that was followed. */
    var lessonId: String? = null
        private set

    // Showing and drawing
    private val doubted = mutableSetOf<String>()
    private var hasShown = false
    private var hasOnlyTold = false
    /** The drawing tool said this drawing isn't one for the screen. Drawing there after all is questioned once. */
    private var belongsElsewhere = false
    /** The user asked for a picture in an app and it isn't there yet. Finishing without it is questioned once. */
    private var owesPicture = false
    /** Lines drawn on an app's canvas. */
    private var strokes = 0

    // Control

    /** Takes effect at once: a reply still being written is dropped, since it was planned without this. */
    fun steer(message: String) {
        guidance += message
        trailIssue = "you changed it along the way"
        steering.update { it + message }
    }
    fun hold(reason: String) = holds.update { it + reason }
    fun release(reason: String) = holds.update { it - reason }

    /** Touching the screen may change it, so the plan is made afresh. */
    fun pause(reason: String) {
        touches.value += 1
        pauses.update { it + reason }
    }

    fun resume(reason: String) = pauses.update { it - reason }

    /**
     * The first plan that suits the current screen is tried. If any part of it doesn't fit, the model takes over from there.
     * `corrected` is the same request with a name put right by its sound, used when nothing is called what was literally heard.
     */
    suspend fun run(task: String, plans: List<LocalPlan> = emptyList(), corrected: Pair<String, List<LocalPlan>>? = null): Outcome = try {
        request = task
        val literal = if (corrected == null) plans else plans.filter { plan -> plan.lessonId != null || plan.steps.any(Step::hasTarget) }
        follow(literal) ?: if (corrected == null) work() else {
            hooks.heard(corrected.first)
            request = corrected.first
            follow(corrected.second) ?: work()
        }
    } catch (error: CancellationException) { throw error
    } catch (error: ProviderError) { Outcome.Failed(error.message)
    } catch (error: CommandError) { Outcome.Failed(error.message.replaceFirstChar(Char::uppercase)) }

    /** The model was asked, because nothing known by heart did it. */
    var hasThought = false
        private set

    private suspend fun work(): Outcome { hasThought = true; return thought() }
    private suspend fun thought() = (if (Sketch.isLikely(request)) sketch(mayDecline = true) else null) ?: loop()

    /** What this task taught, if it went smoothly from start to finish. */
    suspend fun lesson(summary: String): Lesson? {
        if (trailIssue != null || trail.isEmpty()) return null
        // The last step may have brought another app forward since the screen was read.
        val endApp = phone.refresh(snapshot).appId
        return Lesson.make(request, trail, startApp, startSite, endApp, summary).also { if (it == null) trailIssue = "its steps depended on what was on the screen" }
    }

    // Local plans

    private suspend fun follow(plans: List<LocalPlan>): Outcome? {
        if (plans.isEmpty()) return null
        waitWhilePaused()
        snapshot = phone.snapshot(null, PictureUse.NONE)
        val plan = plans.firstOrNull { (it.startSite == null || it.startSite == snapshot.site) && (it.startApp == null || it.startApp == snapshot.appId) } ?: return null
        trailIssue = "it was already known"
        lessonId = plan.lessonId
        for ((index, step) in plan.steps.withIndex()) {
            if (index > 0) phone.settle()
            val line = find(step, waits = index > 0) ?: return null
            if (index == 0) turnTouches = touches.value
            appMayChange = index > 0
            if (run(line, hasReplyEnded = true) != Move.NEXT) return null
        }
        if (plan.endApp != null) { phone.settle(); if (phone.refresh(snapshot).appId != plan.endApp) return null }
        return if (steering.value.isEmpty()) Outcome.Done(plan.summary) else null
    }

    /** Reads the screen until the step's target is there. Later steps get a moment for theirs to appear. */
    private suspend fun find(step: Step, waits: Boolean): ParsedLine? {
        suspend fun look(): ParsedLine? {
            snapshot = phone.snapshot(null, PictureUse.NONE)
            return step.resolved(snapshot)?.let { CommandStream().feed(it + "\n").firstOrNull() }
        }
        return if (waits) withTimeoutOrNull(1500.milliseconds) { retry { look() } } else look()
    }

    // Loop

    private suspend fun loop(): Outcome {
        var stuck = 0
        var dropped = 0
        if (prompt.remembers) notes = hooks.notes(request)
        repeat(maxTurns) {
            // While the user may still be speaking the model can already think. Only acting waits.
            waitWhilePaused(isActing = false)
            steering.value.forEach { journal += JournalEntry("USER SAYS", it) }
            steering.value = emptyList()

            phone.settle()
            snapshot = phone.snapshot(closeUp, picture())
            if (startApp.isEmpty()) { startApp = snapshot.appId; startSite = snapshot.site }
            closeUp = null
            wantsPicture = false
            hasProgressed = false
            appMayChange = false
            // A fresh look at the screen is what lets the model judge the result itself.
            isProven = true
            turnTouches = touches.value

            try {
                if (turn() == Move.FINISH) return result!!
                dropped = 0
            } catch (error: ProviderError) {
                if (!error.isRetryable || ++dropped >= 3) throw error
                journal += JournalEntry("(connection)", "the reply was interrupted; check what already happened")
                delay(400L * dropped)
                return@repeat
            }
            stuck = if (hasProgressed) 0 else stuck + 1
            lastTurnFailed = !hasProgressed || journal.lastOrNull()?.outcome?.startsWith("FAILED") == true
            if (stuck == 4) return Outcome.Failed("I couldn’t find a way to continue. Try giving me a little more detail.")
        }
        return Outcome.Failed("This took too many steps, so I stopped.")
    }

    private fun picture(): PictureUse {
        val words = Instant.normal(request).split(" ")
        // "Send this to Sam" is clear from the elements. "What is this" may be about something only a picture shows.
        val isVisual = words.any(VISUAL::contains) || (words.first() !in INSTRUCTIONS && words.any(PERHAPS_VISUAL::contains)) || Showing.wantsPlace(request)
        return if (wantsPicture || lastTurnFailed || closeUp != null || isVisual) PictureUse.ALWAYS else PictureUse.IF_NEEDED
    }

    private suspend fun turn(): Move {
        hooks.thinking()
        val lines = CommandStream()
        val held = mutableListOf<ParsedLine>()
        var move = Move.NEXT

        model.stream(prompt.request(request, earlier, journal, snapshot, notes)).untilSteered().takeWhile { text ->
            for (line in lines.feed(text)) {
                // Once one line waits for the full reply, everything after it waits too, to keep the order.
                if (held.isNotEmpty()) { held += line; continue }
                move = run(line, hasReplyEnded = false)
                if (move == Move.HOLD) { held += line; move = Move.NEXT }
                if (move != Move.NEXT) break
            }
            move == Move.NEXT
        }.collect()
        if (move != Move.NEXT) return move
        if (steering.value.isNotEmpty()) return Move.REPLAN

        for (line in held + lines.finish()) {
            move = run(line, hasReplyEnded = true)
            if (move != Move.NEXT) return move
        }
        return Move.NEXT
    }

    private suspend fun run(line: ParsedLine, hasReplyEnded: Boolean): Move {
        waitWhilePaused()
        // The user did something in between, so the plan may no longer fit the screen.
        if (touches.value != turnTouches || steering.value.isNotEmpty()) return Move.REPLAN
        val parsed = line.command ?: return fail(line, line.error.orEmpty())
        if (belongsElsewhere && (parsed == Command.Draw || (parsed as? Command.Show)?.mark is Mark.Grid)) {
            belongsElsewhere = false
            return reject(line, "NOT DRAWN: this would only lie on top of the screen, not in any document. If the user wants the picture in the app or site, get an empty canvas ready and draw there with its own brush, using stroke and shade. Send this again only if it really is meant for the screen")
        }
        return talk(parsed, line, hasReplyEnded) ?: act(parsed, line, hasReplyEnded)
    }

    /** Everything that doesn't touch the app in front. Null for what does. */
    private suspend fun talk(command: Command, line: ParsedLine, hasReplyEnded: Boolean): Move? {
        when (command) {
            is Command.Say -> { if (isOffer(command.text)) return acceptOffer(command.text); hooks.note(command.text) }
            is Command.Answer -> return when {
                isOffer(command.text) -> acceptOffer(command.text)
                isRefusal(command.text) && !hasGivenUp && Instant.normal(request).substringBefore(' ') in INSTRUCTIONS -> doubt(line)
                Showing.wantsPlace(request) && !hasShown && !hasOnlyTold && snapshot.elements.isNotEmpty() -> {
                    hasOnlyTold = true
                    reject(line, "NOT SENT YET: the user wants to see it. Show it with point, circle or box, or scroll or open the screen it is on first. Then answer. Only if it can't be shown at all, send the answer again")
                }
                else -> finish(Outcome.Done(command.text))
            }
            is Command.Ask -> {
                if (isOffer(command.text)) return acceptOffer(command.text)
                val answer = hooks.ask(command.text)
                if (answer != null) guidance += answer
                journal += JournalEntry("You asked: ${command.text}", answer?.let { "USER SAYS: $it" } ?: "no answer")
                hasProgressed = true
                return Move.REPLAN
            }
            is Command.Done -> return done(command, line)
            Command.Ignore -> {
                if (prompt.isHeard && actions == 0) return finish(Outcome.Overheard)
                return reject(line, "REJECTED: this was asked of you. Carry on with it")
            }
            is Command.Own -> return own(command, line, hasReplyEnded)
            is Command.Fail -> {
                if (isRefusal(command.text) && !hasGivenUp) return doubt(line)
                if (actions > 0 || hasGivenUp) return finish(Outcome.Failed(command.text))
                hasGivenUp = true
                return reject(line, "REJECTED: nothing has been tried yet. If what is needed is in another app, switch to it with open and carry on")
            }
            is Command.Look -> {
                if (snapshot.isProtected) return fail(line, "this app doesn't allow pictures")
                closeUp = command.area?.let { real(it) ?: return fail(line, "that area is outside the image") }
                wantsPicture = true
                return look(line.source, if (closeUp == null) "picture attached" else "close-up attached")
            }
            is Command.Wait -> { delay(command.milliseconds); journal += JournalEntry(line.source, "ok") }
            is Command.Expect -> {
                hooks.step(command.summary(snapshot))
                withTimeoutOrNull(patience) { retry { phone.holds(command.kind, command.text).takeIf { it } } } ?: return reject(line, "FAILED: did not happen. Later lines were skipped")
                journal += JournalEntry(line.source, "ok")
                if (command.kind != Expectation.GONE) isProven = true
            }
            is Command.Memorize -> {
                // A slip here is no reason to interrupt the task.
                val problem = hooks.memorize(command.action)
                journal += JournalEntry(line.source, problem?.let { "not kept: $it" } ?: "ok")
                if (problem == null) { hasNoted = true; hasProgressed = true; if (command.action is MemoryAction.Learn) hasLearned = true }
            }
            is Command.Save -> {
                // The answer is about these details, so asking again in the same task would only nag.
                val isSaved = !hasRefusedSaving && hooks.save(PersonalDetail.question(command.details), command.details)
                if (isSaved) hasNoted = true else hasRefusedSaving = true
                hasProgressed = true
                // The values are in the task already. Repeating them in what is kept of it helps nobody.
                journal += JournalEntry("save " + command.details.joinToString(", ", transform = PersonalDetail::label), if (isSaved) "the user said yes, saved" else "the user said no. Don't ask again, and carry on with the task")
            }
            is Command.Recall -> return look(line.source, if (command.words != null) hooks.search(command.words).found else
                hooks.recall().joinToString("; ") { "${it.label}: ${it.value}" }.ifEmpty { "nothing is saved. Ask the user for what you need" })
            Command.Draw -> return sketch(mayDecline = false)?.let(::finish) ?: Move.REPLAN
            Command.Watch -> {
                hooks.step(command.summary(snapshot))
                trailIssue = "you did part of it"
                val before = touches.value
                withTimeoutOrNull(15.minutes) { combine(touches, steering) { count, said -> count != before || said.isNotEmpty() }.first { it } } ?: return finish(Outcome.Done("I’ll be here when you’re ready"))
                waitWhilePaused()
                return look("watch", "the user did something. Check on the new screen whether it was the step you showed")
            }
            is Command.Show, Command.Clear -> return show(command, line)
            else -> return null
        }
        return Move.NEXT
    }

    private fun done(command: Command.Done, line: ParsedLine): Move = when {
        isOffer(command.text) -> acceptOffer(command.text)
        isRefusal(command.text) && !hasGivenUp -> doubt(line)
        // Small models sometimes report success without having done anything. Once is worth a challenge; a second time it may be right.
        actions == 0 && !hasClaimed && !(hasNoted && Teaching.isAboutMemory(request)) -> {
            hasClaimed = true
            reject(line, "REJECTED: you have not carried out any command yet. Do the task now, step by step. Only if the screen shows it is already done, reply done again")
        }
        owesPicture -> {
            owesPicture = false
            reject(line, "NOT FINISHED: nothing has been drawn yet. Get an empty canvas ready in the app, choose its brush and a colour, and draw with stroke and shade. Only if there is no way to do that, say so with fail")
        }
        !isProven -> { journal += JournalEntry("done", "not accepted yet: look at the screen now and confirm the result first"); Move.REPLAN }
        else -> finish(Outcome.Done(command.text))
    }

    private suspend fun act(command: Command, line: ParsedLine, hasReplyEnded: Boolean): Move {
        for (target in command.targets) if (target is Target.Element && snapshot.element(target.id) == null) return fail(line, "${target.id} is not on the current list")
        val live = phone.refresh(snapshot)
        if (live.appId != snapshot.appId && (!appMayChange || live.appId.isEmpty()) && command !is Command.Open && command !is Command.Url) return fail(line, "${live.appName} came to the front unexpectedly")
        snapshot = live

        if (command is Command.Url && refusedGuess != command.address && Web.isGuess(command.address, request, snapshot.page)) {
            refusedGuess = command.address
            return fail(line, "the user did not name that website. They most likely mean something on the page in front, so find it in the list and tap it. Send the same address again only if you are sure")
        }

        when (val risk = rules.assess(command, snapshot)) {
            Risk.Safe -> Unit
            is Risk.Blocked -> return fail(line, "not allowed: ${risk.reason}")
            is Risk.Confirm -> {
                if (!hasReplyEnded) return Move.HOLD
                if (!hooks.confirm(risk.reason)) return refused(line)
                // Time passed while the question was open, so check that nothing moved underneath it.
                val after = phone.refresh(snapshot)
                if (after.appId != snapshot.appId || after.focused?.label != snapshot.focused?.label) return fail(line, "the screen changed while waiting for permission")
            }
        }

        val isStroke = command is Command.Stroke || command is Command.Shade
        if (isStroke) strokes += 1
        hooks.step(command.summary(snapshot) + if (isStroke) ", line $strokes" else "")
        val summary = if (command is Command.Url) "Opening ${command.address.take(100)}" else command.summary(snapshot).take(80)
        try { phone.perform(command, snapshot, prompt.space) } catch (error: CommandError) { return fail(line, error.message) }
        actions += 1
        if (isStroke) noteStroke() else {
            taken += summary
            trail += TrailStep(command, command.targets.firstNotNullOfOrNull { (it as? Target.Element)?.let { target -> snapshot.element(target.id) } })
            journal += JournalEntry(line.source, "ok")
        }
        // Opening an app checks for itself that the app came forward.
        isProven = command is Command.Open
        hasProgressed = true
        appMayChange = command.canSwitchApp
        return Move.NEXT
    }

    /** Spaceleap's own settings. What loosens a protection needs the user's yes. */
    private suspend fun own(command: Command.Own, line: ParsedLine, hasReplyEnded: Boolean): Move {
        var action = command.action
        if (action is OwnAction.Change) {
            val (setting, value) = try { prompt.own.checked(action.name, action.value) } catch (error: CommandError) { return fail(line, error.message) }
            action = OwnAction.Change(setting.name, value)
            if (value in setting.guarded) {
                if (!hasReplyEnded) return Move.HOLD
                if (!hooks.confirmOwn("Set “${setting.about}” to $value")) return refused(line)
            }
        }
        hooks.step(command.summary(snapshot))
        hooks.own(action)?.let { return fail(line, it) }
        succeeded(line)
        return Move.NEXT
    }

    // Showing and drawing

    private suspend fun show(command: Command, line: ParsedLine): Move {
        var shown = command
        val mark = (command as? Command.Show)?.mark
        if (mark is Mark.Around) shown = Command.Show(placed(mark, line) ?: return Move.REPLAN)
        trailIssue = "it was something to look at"
        try { phone.perform(shown, snapshot, prompt.space) } catch (error: CommandError) { return fail(line, error.message) }
        hooks.step(command.summary(snapshot))
        hasShown = true
        succeeded(line)
        return Move.NEXT
    }

    /** Checks that the thing pointed at is the thing named, and turns positions into the screen's. Null when the model has to choose again. */
    private fun placed(mark: Mark.Around, line: ParsedLine): Mark.Around? {
        when (val place = mark.place) {
            is Mark.Place.Element -> {
                val element = snapshot.element(place.id) ?: run { fail(line, "${place.id} is not on the current list"); return null }
                if (!Showing.contradicts(mark.label, element) || !doubted.add("${place.id} ${mark.label}")) return mark
                // The right thing may be on the list under its own name.
                Reflex.pick(Showing.core(mark.label), snapshot.elements)?.let { return mark.copy(place = Mark.Place.Element(it.id)) }
                wantsPicture = true
                hasProgressed = true
                reject(line, "NOT DRAWN: ${place.id} is ${element.role} \"${element.label.take(60)}\", which doesn't look like \"${mark.label}\". Find the right id, or use the edges of what you see in the picture, X,Y,X2,Y2. Send the same line again only if you are sure")
                return null
            }
            is Mark.Place.Area -> {
                val area = real(place.rect) ?: run { fail(line, "that area is outside the image"); return null }
                return mark.copy(place = Showing.known(mark.label, area, snapshot.elements)?.let { Mark.Place.Element(it.id) } ?: Mark.Place.Area(area))
            }
        }
    }

    /** Draws what was asked for. Null when the request is about something else, or the drawing belongs in an app. */
    private suspend fun sketch(mayDecline: Boolean): Outcome? {
        trailIssue = "it was a drawing"
        val wishes = mutableListOf(request)
        var hasLooked = false
        while (true) {
            holds.first { it.isEmpty() }
            wishes += steering.value
            steering.value = emptyList()
            // Most drawings aren't about the screen, so the picture is only taken when the model asks for it.
            snapshot = phone.snapshot(null, if (hasLooked) PictureUse.ALWAYS else PictureUse.NONE)
            val (screen, density) = phone.screen
            val result = Sketch.make(Sketch.Brief(wishes, snapshot, screen, density, mayDecline), send = ::written, run = phone::evaluate)
            // Speech may still be adding to the request.
            holds.first { it.isEmpty() }
            if (steering.value.isNotEmpty()) continue
            if (result is Sketch.Result.Other || result is Sketch.Result.Elsewhere) steering.value = wishes.drop(1)
            when (result) {
                Sketch.Result.Other -> return null
                Sketch.Result.Elsewhere -> { belongsElsewhere = true; owesPicture = true; return null }
                Sketch.Result.Look -> if (hasLooked) return Outcome.Failed("I couldn’t see what to draw on.") else hasLooked = true
                is Sketch.Result.Picture -> {
                    hooks.step("Drawing")
                    phone.perform(Command.Show(Mark.Picture(result.art)), snapshot, prompt.space)
                    return Outcome.Done(Sketch.FINISHED)
                }
                is Sketch.Result.Nothing -> return Outcome.Failed("The model didn’t manage to draw it (${result.reason}). Try again, or choose another model in Settings.")
            }
        }
    }

    /** A whole reply. Cut short when the user changes the request, which the caller notices. */
    private suspend fun written(request: ModelRequest): String {
        hooks.thinking()
        val text = StringBuilder()
        model.stream(request).untilSteered().takeWhile { text.length < 60_000 }.collect(text::append)
        return text.toString()
    }

    /** A picture takes hundreds of lines. The model sees them on the screen, so only their number is kept. */
    private fun noteStroke() {
        trailIssue = "it was a drawing"
        owesPicture = false
        wantsPicture = true
        val name = "lines drawn on the canvas"
        val last = journal.lastOrNull()?.takeIf { it.action == name }?.outcome?.toIntOrNull()
        if (last != null) journal[journal.size - 1] = JournalEntry(name, "${last + 1}") else journal += JournalEntry(name, "1")
    }

    // Helpers

    /** From the model's numbers to the screen's. Null when it lies outside the picture. */
    private fun real(area: Rect): Rect? {
        val from = snapshot.screenPoint(Point(area.left, area.top), prompt.space) ?: return null
        val to = snapshot.screenPoint(Point(area.right, area.bottom), prompt.space) ?: return null
        return Rect(from.x, from.y, to.x, to.y)
    }

    private fun succeeded(line: ParsedLine) {
        actions += 1
        isProven = true
        hasProgressed = true
        journal += JournalEntry(line.source, "ok")
    }

    /** The next turn starts with something new to look at. */
    private fun look(action: String, outcome: String): Move {
        journal += JournalEntry(action, outcome)
        hasProgressed = true
        return Move.REPLAN
    }

    private fun refused(line: ParsedLine): Move {
        trailIssue = "it needed a second try"
        return look(line.source, "the user said no; do not try this again")
    }

    /** "I can't play that copyrighted song", with the play button on the screen. Replies that are read aloud may begin with a feeling: "Oh no, I can't open that." */
    private fun isRefusal(text: String) = text.lowercase().replace('’', '\'').replace(FEELING, "").let { plain -> REFUSALS.any(plain::startsWith) }

    /** The first refusal is often a misunderstanding of what is being asked, so it is looked at once more. A second one stands. */
    private fun doubt(line: ParsedLine): Move {
        hasGivenUp = true
        wantsPicture = true
        return reject(line, "NOT SENT YET: think again. You only press the buttons the user would press in their own apps. If the thing asked for can be done that way, look at the screen and carry on. If it really can't or shouldn't be done, say so again in one short sentence, without advice")
    }

    /** Passes a reply through, but lets `steer` end it before the model says another word. */
    private fun Flow<String>.untilSteered(): Flow<String> = channelFlow {
        val limit = thinkingLimit?.let { launch { delay(it); send(Result.failure(ProviderError("The model was still thinking after $it, the limit you set. Choose a longer one, or a lower Thinking level, under Settings, Model."))) } }
        // An error travels behind the text, so whatever arrived before it is still carried out.
        val source = launch { try { collect { limit?.cancel(); send(Result.success(it)) } } catch (error: ProviderError) { send(Result.failure(error)) } }
        val watcher = launch { steering.first { it.isNotEmpty() }; source.cancel() }
        source.join()
        limit?.cancel()
        watcher.cancel()
    }.map { it.getOrThrow() }

    private suspend fun <T : Any> retry(attempt: suspend () -> T?): T {
        while (true) { attempt()?.let { return it }; delay(80) }
    }

    /** Asking leave to do what was just requested wastes the user's time. Steps that need approval ask on their own. */
    private fun isOffer(text: String): Boolean {
        if (offers >= 3) return false
        // "Which file should I open?" and "Work or Home?" are real questions, so only plain yes-or-no offers count.
        return text.lowercase().replace('’', '\'').split('.', '!', '?', '\n').map(String::trim).any { part -> " or " !in part && OFFERS.any(part::startsWith) }
    }

    private fun acceptOffer(text: String): Move {
        offers += 1
        journal += JournalEntry("You asked: $text", "USER SAYS: Yes, do it now. Don't ask again")
        return Move.REPLAN
    }

    private fun finish(outcome: Outcome): Move { result = outcome; return Move.FINISH }

    private fun reject(line: ParsedLine, reason: String): Move {
        trailIssue = "it needed a second try"
        journal += JournalEntry(line.source, reason)
        return Move.REPLAN
    }

    private fun fail(line: ParsedLine, reason: String) = reject(line, "FAILED: $reason. Later lines were skipped")

    private suspend fun waitWhilePaused(isActing: Boolean = true) {
        if (isActing) holds.first { it.isEmpty() }
        if (pauses.value.isEmpty()) return
        hooks.paused(true)
        pauses.first { it.isEmpty() }
        hooks.paused(false)
    }

    private companion object {
        val VISUAL = setOf("picture", "photo", "image", "colour", "color", "icon", "looks", "red", "green", "blue", "yellow", "draw", "chart", "graph", "map", "describe")
        val PERHAPS_VISUAL = setOf("look", "see", "what", "what's", "explain", "read", "this", "these", "screen", "yeh", "ye", "kya")
        /** A request that starts with one of these tells Spaceleap to do something, rather than asking about something. */
        val INSTRUCTIONS = setOf("open", "search", "play", "send", "reply", "write", "type", "email", "message", "text", "call", "close", "delete", "create", "add", "set", "turn", "start", "download", "install",
            "copy", "paste", "rename", "buy", "book", "order", "google", "schedule", "remind", "save", "share", "launch")
        val FEELING = Regex("^(?:(?:oh no|oh|aww?|ah|hmm+|ugh|well)\\b[\\s,.!…]*)+")
        val REFUSALS = listOf("i can't", "i cannot", "i can not", "i won't", "i'm unable", "i am unable", "i'm not able", "i'm sorry", "sorry,", "unable to")
        val OFFERS = listOf("do you want me to", "would you like me to", "want me to", "should i", "shall i", "may i", "can i", "do you want to proceed", "would you like to proceed",
            "is it ok if i", "is it okay if i", "let me know if you")
    }
}
