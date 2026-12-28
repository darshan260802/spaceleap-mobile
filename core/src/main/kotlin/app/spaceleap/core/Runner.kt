package app.spaceleap.core

import java.util.concurrent.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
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
    suspend fun ask(question: String): String?
    /** Does something about Spaceleap itself. Returns what went wrong, or null. */
    suspend fun own(action: OwnAction): String?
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
    private var touches = 0

    private var request = ""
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

    // Control

    /** Takes effect at once: a reply still being written is dropped, since it was planned without this. */
    fun steer(message: String) = steering.update { it + message }
    fun hold(reason: String) = holds.update { it + reason }
    fun release(reason: String) = holds.update { it - reason }

    /** Touching the screen may change it, so the plan is made afresh. */
    fun pause(reason: String) {
        touches += 1
        pauses.update { it + reason }
    }

    fun resume(reason: String) = pauses.update { it - reason }

    /**
     * The first plan that suits the current screen is tried. If any part of it doesn't fit, the model takes over from there.
     * `corrected` is the same request with a name put right by its sound, used when nothing is called what was literally heard.
     */
    suspend fun run(task: String, plans: List<LocalPlan> = emptyList(), corrected: Pair<String, List<LocalPlan>>? = null): Outcome = try {
        request = task
        val literal = if (corrected == null) plans else plans.filter { plan -> plan.steps.any { it.target != null } }
        follow(literal) ?: if (corrected == null) loop() else {
            hooks.heard(corrected.first)
            request = corrected.first
            follow(corrected.second) ?: loop()
        }
    } catch (error: CancellationException) { throw error
    } catch (error: ProviderError) { Outcome.Failed(error.message)
    } catch (error: CommandError) { Outcome.Failed(error.message.replaceFirstChar(Char::uppercase)) }

    // Local plans

    private suspend fun follow(plans: List<LocalPlan>): Outcome? {
        if (plans.isEmpty()) return null
        waitWhilePaused()
        snapshot = phone.snapshot(null, PictureUse.NONE)
        val plan = plans.firstOrNull { it.startSite == null || it.startSite == snapshot.site } ?: return null
        for ((index, step) in plan.steps.withIndex()) {
            if (index > 0) phone.settle()
            val line = find(step, waits = index > 0) ?: return null
            if (index == 0) turnTouches = touches
            appMayChange = index > 0
            if (run(line, hasReplyEnded = true) != Move.NEXT) return null
        }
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
        repeat(maxTurns) {
            // While the user may still be speaking the model can already think. Only acting waits.
            waitWhilePaused(isActing = false)
            steering.value.forEach { journal += JournalEntry("USER SAYS", it) }
            steering.value = emptyList()

            phone.settle()
            snapshot = phone.snapshot(closeUp, picture())
            closeUp = null
            wantsPicture = false
            hasProgressed = false
            appMayChange = false
            // A fresh look at the screen is what lets the model judge the result itself.
            isProven = true
            turnTouches = touches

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
        val isVisual = words.any(VISUAL::contains) || (words.first() !in INSTRUCTIONS && words.any(PERHAPS_VISUAL::contains))
        return if (wantsPicture || lastTurnFailed || closeUp != null || isVisual) PictureUse.ALWAYS else PictureUse.IF_NEEDED
    }

    private suspend fun turn(): Move {
        hooks.thinking()
        val lines = CommandStream()
        val held = mutableListOf<ParsedLine>()
        var move = Move.NEXT

        model.stream(prompt.request(request, earlier, journal, snapshot)).untilSteered().takeWhile { text ->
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
        if (touches != turnTouches || steering.value.isNotEmpty()) return Move.REPLAN
        val command = line.command ?: return fail(line, line.error.orEmpty())

        when (command) {
            is Command.Say -> { if (isOffer(command.text)) return acceptOffer(command.text); hooks.note(command.text); return Move.NEXT }
            is Command.Answer -> return when {
                isOffer(command.text) -> acceptOffer(command.text)
                isRefusal(command.text) && !hasGivenUp && Instant.normal(request).substringBefore(' ') in INSTRUCTIONS -> doubt(line)
                else -> finish(Outcome.Done(command.text))
            }
            is Command.Ask -> {
                if (isOffer(command.text)) return acceptOffer(command.text)
                val answer = hooks.ask(command.text)
                journal += JournalEntry("You asked: ${command.text}", answer?.let { "USER SAYS: $it" } ?: "no answer")
                hasProgressed = true
                return Move.REPLAN
            }
            is Command.Done -> {
                if (isOffer(command.text)) return acceptOffer(command.text)
                if (isRefusal(command.text) && !hasGivenUp) return doubt(line)
                // Small models sometimes report success without having done anything. Once is worth a challenge; a second time it may be right.
                if (actions == 0 && !hasClaimed) {
                    hasClaimed = true
                    journal += JournalEntry(line.source, "REJECTED: you have not carried out any command yet. Do the task now, step by step. Only if the screen shows it is already done, reply done again")
                    return Move.REPLAN
                }
                if (!isProven) {
                    journal += JournalEntry("done", "not accepted yet: look at the screen now and confirm the result first")
                    return Move.REPLAN
                }
                return finish(Outcome.Done(command.text))
            }
            Command.Ignore -> {
                if (prompt.isHeard && actions == 0) return finish(Outcome.Overheard)
                journal += JournalEntry(line.source, "REJECTED: this was asked of you. Carry on with it")
                return Move.REPLAN
            }
            is Command.Own -> return own(command, line, hasReplyEnded)
            is Command.Fail -> {
                if (isRefusal(command.text) && !hasGivenUp) return doubt(line)
                if (actions == 0 && !hasGivenUp) {
                    hasGivenUp = true
                    journal += JournalEntry(line.source, "REJECTED: nothing has been tried yet. If what is needed is in another app, switch to it with open and carry on")
                    return Move.REPLAN
                }
                return finish(Outcome.Failed(command.text))
            }
            is Command.Look -> {
                if (snapshot.isProtected) return fail(line, "this app doesn't allow pictures")
                closeUp = command.area?.let { area ->
                    val from = snapshot.screenPoint(Point(area.left, area.top), prompt.space)
                    val to = snapshot.screenPoint(Point(area.right, area.bottom), prompt.space)
                    if (from == null || to == null) return fail(line, "that area is outside the image")
                    Rect(from.x, from.y, to.x, to.y)
                }
                wantsPicture = true
                journal += JournalEntry(line.source, if (closeUp == null) "picture attached" else "close-up attached")
                hasProgressed = true
                return Move.REPLAN
            }
            is Command.Wait -> { delay(command.milliseconds); journal += JournalEntry(line.source, "ok"); return Move.NEXT }
            is Command.Expect -> {
                hooks.step(command.summary(snapshot))
                withTimeoutOrNull(patience) { retry { phone.holds(command.kind, command.text).takeIf { it } } }
                    ?: run {
                        journal += JournalEntry(line.source, "FAILED: did not happen. Later lines were skipped")
                        return Move.REPLAN
                    }
                journal += JournalEntry(line.source, "ok")
                if (command.kind != Expectation.GONE) isProven = true
                return Move.NEXT
            }
            else -> Unit
        }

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
                if (!hooks.confirm(risk.reason)) {
                    journal += JournalEntry(line.source, "the user said no; do not try this again")
                    hasProgressed = true
                    return Move.REPLAN
                }
                // Time passed while the question was open, so check that nothing moved underneath it.
                val after = phone.refresh(snapshot)
                if (after.appId != snapshot.appId || after.focused?.label != snapshot.focused?.label) return fail(line, "the screen changed while waiting for permission")
            }
        }

        hooks.step(command.summary(snapshot))
        val summary = if (command is Command.Url) "Opening ${command.address.take(100)}" else command.summary(snapshot).take(80)
        try { phone.perform(command, snapshot, prompt.space) } catch (error: CommandError) { return fail(line, error.message) }
        actions += 1
        taken += summary
        // Opening an app checks for itself that the app came forward.
        isProven = command is Command.Open
        journal += JournalEntry(line.source, "ok")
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
                if (!hooks.confirm("Set “${setting.about}” to $value")) {
                    journal += JournalEntry(line.source, "the user said no; do not try this again")
                    hasProgressed = true
                    return Move.REPLAN
                }
            }
        }
        hooks.step(command.summary(snapshot))
        hooks.own(action)?.let { return fail(line, it) }
        actions += 1
        isProven = true
        hasProgressed = true
        journal += JournalEntry(line.source, "ok")
        return Move.NEXT
    }

    // Helpers

    /** "I can't play that copyrighted song", with the play button on the screen. */
    private fun isRefusal(text: String) = text.lowercase().replace('’', '\'').let { plain -> REFUSALS.any(plain::startsWith) }

    /** The first refusal is often a misunderstanding of what is being asked, so it is looked at once more. A second one stands. */
    private fun doubt(line: ParsedLine): Move {
        hasGivenUp = true
        wantsPicture = true
        journal += JournalEntry(line.source, "NOT SENT YET: think again. You only press the buttons the user would press in their own apps. If the thing asked for can be done that way, look at the screen and carry on. If it really can't or shouldn't be done, say so again in one short sentence, without advice")
        return Move.REPLAN
    }

    /** Passes a reply through, but lets `steer` end it before the model says another word. */
    private fun Flow<String>.untilSteered(): Flow<String> = channelFlow {
        // An error travels behind the text, so whatever arrived before it is still carried out.
        val source = launch { try { collect { send(Result.success(it)) } } catch (error: ProviderError) { send(Result.failure(error)) } }
        val watcher = launch { steering.first { it.isNotEmpty() }; source.cancel() }
        source.join()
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

    private fun fail(line: ParsedLine, reason: String): Move {
        journal += JournalEntry(line.source, "FAILED: $reason. Later lines were skipped")
        return Move.REPLAN
    }

    private suspend fun waitWhilePaused(isActing: Boolean = true) {
        if (isActing) holds.first { it.isEmpty() }
        if (pauses.value.isEmpty()) return
        hooks.paused(true)
        pauses.first { it.isEmpty() }
        hooks.paused(false)
    }

    private companion object {
        val VISUAL = setOf("picture", "photo", "image", "colour", "color", "icon", "looks", "red", "green", "blue", "yellow", "chart", "graph", "map", "describe")
        val PERHAPS_VISUAL = setOf("look", "see", "what", "what's", "explain", "read", "this", "these", "screen", "yeh", "ye", "kya")
        /** A request that starts with one of these tells Spaceleap to do something, rather than asking about something. */
        val INSTRUCTIONS = setOf("open", "search", "play", "send", "reply", "write", "type", "email", "message", "text", "call", "close", "delete", "create", "add", "set", "turn", "start", "download", "install",
            "copy", "paste", "rename", "buy", "book", "order", "google", "schedule", "remind", "save", "share", "launch")
        val REFUSALS = listOf("i can't", "i cannot", "i can not", "i won't", "i'm unable", "i am unable", "i'm not able", "i'm sorry", "sorry,", "unable to")
        val OFFERS = listOf("do you want me to", "would you like me to", "want me to", "should i", "shall i", "may i", "can i", "do you want to proceed", "would you like to proceed",
            "is it ok if i", "is it okay if i", "let me know if you")
    }
}
