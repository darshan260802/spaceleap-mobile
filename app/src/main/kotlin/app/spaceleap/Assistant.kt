package app.spaceleap

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.spaceleap.assistant.ListeningService
import app.spaceleap.control.AppIndex
import app.spaceleap.control.ControlService
import app.spaceleap.control.LivePhone
import app.spaceleap.core.Addressed
import app.spaceleap.core.Brand
import app.spaceleap.core.Greeting
import app.spaceleap.core.Instant
import app.spaceleap.core.JournalEntry
import app.spaceleap.core.LocalPlan
import app.spaceleap.core.Outcome
import app.spaceleap.core.OwnAction
import app.spaceleap.core.PromptBuilder
import app.spaceleap.core.ProviderError
import app.spaceleap.core.RiskRules
import app.spaceleap.core.RunnerHooks
import app.spaceleap.core.SoundAlike
import app.spaceleap.core.SpokenRequest
import app.spaceleap.core.SpokenTidy
import app.spaceleap.core.TalkKeyGate
import app.spaceleap.core.TaskRunner
import app.spaceleap.core.VoiceIntent
import app.spaceleap.core.WakePhrase
import app.spaceleap.core.Web
import app.spaceleap.providers.ChatGptAuth
import app.spaceleap.providers.ConnectionTester
import app.spaceleap.providers.HttpModelClient
import app.spaceleap.providers.PlanModel
import app.spaceleap.providers.Secrets
import app.spaceleap.providers.SignInService
import app.spaceleap.ui.MainActivity
import app.spaceleap.voice.Listener
import app.spaceleap.voice.PhraseEar
import app.spaceleap.voice.Speaker
import app.spaceleap.voice.WakeRecorder
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface Phase {
    data object Idle : Phase
    data class Working(val step: String) : Phase
    data object Paused : Phase
    data class Confirming(val reason: String) : Phase
    data class Asking(val question: String) : Phase
    data class Finished(val text: String, val isGood: Boolean) : Phase

    val isRunning get() = this !is Idle && this !is Finished
}

sealed interface TestState {
    data object None : TestState
    data object Running : TestState
    data class Passed(val milliseconds: Long, val seesImages: Boolean) : TestState
    data class Failed(val reason: String) : TestState
}

/** Decides what every word, touch and button means right now. Lives on the main thread. */
class Assistant(private val app: Application) {
    private val scope = MainScope()
    val settings = SettingsStore(app)
    private val secrets = Secrets(app)
    private val auth = ChatGptAuth(app, secrets)
    val apps = AppIndex(app)
    val updater = Updater(app, scope, settings)
    val wakeRecorder = WakeRecorder(app, scope)

    // What the interface shows

    var isOpen by mutableStateOf(false); private set
    var phase by mutableStateOf<Phase>(Phase.Idle); private set
    /** The model is being waited for, as opposed to something being done. */
    var isThinking by mutableStateOf(false); private set
    /** The request being worked on. */
    var request by mutableStateOf(""); private set
    var hint by mutableStateOf<String?>(null); private set
    /** Something heard that wasn't a request. */
    var passing by mutableStateOf<String?>(null); private set
    /** Goes up with every step, which makes the character leap. */
    var leaps by mutableIntStateOf(0); private set
    var hasControl by mutableStateOf(false); private set
    var planEmail by mutableStateOf(auth.email); private set
    var planModels by mutableStateOf<List<PlanModel>>(emptyList()); private set
    var planProblem by mutableStateOf<String?>(null); private set
    var isSigningIn by mutableStateOf(false); private set
    var testState by mutableStateOf<TestState>(TestState.None); private set
    /** Why the wake phrase can't be waited for, in words for the user. */
    var wakeProblem by mutableStateOf<String?>(null); private set
    /** What the pill says while the microphone waits to be held. */
    val talkHint get() = if (settings.now.opening == Opening.WAITS) "Hold the mic to talk" else null

    private var run: Job? = null
    private var runner: TaskRunner? = null
    private val spoken = SpokenRequest()
    private val earlier = ArrayDeque<Pair<Long, JournalEntry>>()
    private var decision: CompletableDeferred<Boolean>? = null
    private var question: CompletableDeferred<String?>? = null
    private var pauseCheck: Job? = null
    /** Asks whether what was heard was meant for Spaceleap. */
    private var meantCheck: Job? = null
    private var takeover: Job? = null
    private var goodbye: Job? = null
    private var silences = 0
    /** When the user has been quiet for long enough that they are probably done. */
    private var actsAt = 0L
    private var quietSince = 0L

    private enum class Talk { NONE, HELD, CLOSING }
    /** What the held microphone or key is doing. While it is held, everything heard is meant for Spaceleap. */
    private var talk = Talk.NONE
    private var talkEnd: Job? = null
    /** Whether the microphone was on, and the pill shown, before it was held. */
    private var wasLive = false
    private var openedByTalk = false

    private var hasHeardPhrase = false
    private val speaker = Speaker(app) { action -> scope.launch { action() } }
    val listener = Listener(app, scope, object : Listener.Events {
        override fun speechBegan() = this@Assistant.speechBegan()
        override fun hearing(text: String) = this@Assistant.hearing(text)
        override fun heard(text: String, quietSince: Long) { this@Assistant.quietSince = quietSince; this@Assistant.heard(text, isDirect = talk != Talk.NONE) }
        override fun hesitated() { silences = 0; actsAt = maxOf(actsAt, SystemClock.uptimeMillis() + 1500); if (talk == Talk.CLOSING) endTalk() else releaseWhenDone() }
        override fun silence() = this@Assistant.silence()
        override fun failed(reason: String) { talk = Talk.NONE; hint = reason; release(); closeSoon() }
    })
    private val ear = PhraseEar(app, scope, object : PhraseEar.Events {
        override fun words(text: String, isFinal: Boolean) = this@Assistant.overheard(text, isFinal)
        override fun failed(reason: String) { wakeProblem = reason; ListeningService.stop(app) }
    })

    init {
        // Nobody calls it with the screen off, and listening then would only use the battery.
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { if (intent.action == Intent.ACTION_SCREEN_OFF) ear.stop() else waitForPhrase() }
        }, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_SCREEN_ON) })
    }

    // Opening and closing

    val hasMicrophone get() = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val isDefaultAssistant get() = app.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
    val hasModel get() = settings.now.provider.model.isNotBlank() && (settings.now.connection != Connection.CHATGPT || planEmail != null)

    fun controlChanged() {
        hasControl = ControlService.instance != null
        waitForPhrase()
    }

    /** The user called. Opens the pill, and listens unless they chose otherwise. Shows what is still missing when something is. */
    fun summon() {
        if (!open()) return
        when (settings.now.opening) {
            Opening.LISTENS -> startListening()
            Opening.WAITS -> closeSoon()
            Opening.TYPES -> ControlService.instance?.startTyping()
        }
    }

    private fun open(): Boolean {
        val control = ControlService.instance
        if (control == null || !hasModel) {
            app.startActivity(MainActivity.intent(app))
            return false
        }
        goodbye?.cancel()
        hint = null
        silences = 0
        if (!phase.isRunning) phase = Phase.Idle
        if (!isOpen) leaps += 1
        isOpen = true
        control.showPill(true)
        // Android lets the microphone be used later only if this starts now, while Spaceleap was just called.
        if (hasMicrophone) ListeningService.start(app)
        scope.launch(Dispatchers.Default) { apps.refresh() }
        client().warmUp()
        updater.checkDaily()
        return true
    }

    fun close() {
        stop()
        listener.stop()
        goodbye?.cancel()
        talk = Talk.NONE
        phase = Phase.Idle
        isOpen = false
        ControlService.instance?.showPill(false)
        if (settings.now.wakePhrases.isEmpty()) ListeningService.stop(app)
        waitForPhrase()
    }

    fun startListening() {
        if (listener.isOn) return
        speaker.stop()
        ear.stop()
        if (!hasMicrophone) { hint = "Allow the microphone in ${Brand.NAME}’s settings, or type instead."; return }
        if (!ListeningService.start(app)) return microphoneRefused()
        hint = null
        silences = 0
        goodbye?.cancel()
        listener.start(settings.now.language, settings.now.prefersOnDevice, listOf(Brand.NAME) + apps.names)
    }

    fun stopListening() {
        listener.stop()
        release()
        waitForPhrase()
        if (!phase.isRunning) closeSoon()
    }

    /** A tap on the microphone. When it is meant to be held, the tap says so. */
    fun tapMicrophone() = when {
        listener.isOn -> stopListening()
        settings.now.opening == Opening.WAITS -> { hint = "Keep holding it while you talk"; closeSoon() }
        else -> startListening()
    }

    fun microphoneRefused() {
        listener.stop()
        ear.stop()
        if (!isOpen) { if (settings.now.wakes) wakeProblem = "Open ${Brand.NAME} once, and I’ll listen for your phrase again. Android asks for that after a restart."; return }
        hint = "Android didn’t let me listen this time. Tap the microphone to try again."
        closeSoon()
    }

    /** Closes by itself when nobody has needed it for a while. */
    private fun closeSoon() {
        goodbye?.cancel()
        goodbye = scope.launch { delay(45_000); if (!phase.isRunning && talk == Talk.NONE) close() }
    }

    /** The microphone would only hear the keys, and the pill mustn't close under the user's fingers. */
    fun typing(isTyping: Boolean) {
        if (!isTyping) return closeSoon()
        stopListening()
        goodbye?.cancel()
    }

    private fun silence(): Boolean {
        if (talk == Talk.HELD) return true
        if (talk == Talk.CLOSING) { endTalk(); return listener.isOn }
        if (phase.isRunning) { release(); return true }
        silences += 1
        if (silences < 2) return true
        // A result stays up to be read. Without one there is nothing left to show.
        if (phase is Phase.Idle && hint == null) scope.launch { if (!phase.isRunning) close() } else { listener.stop(); closeSoon() }
        return false
    }

    // Holding the microphone, or a key, to talk

    fun talk(event: TalkKeyGate.Event) {
        when (event) {
            TalkKeyGate.Event.BEGAN -> {
                if (talk != Talk.NONE || wakeRecorder.isRecording) return
                wasLive = listener.isOn
                openedByTalk = !isOpen
                // An open pill keeps what it shows, because this may be the answer to it.
                if (openedByTalk) { if (!open()) return } else goodbye?.cancel()
                talk = Talk.HELD
                pauseCheck?.cancel()
                runner?.hold(SPEECH)
                startListening()
            }
            TalkKeyGate.Event.CANCELLED -> if (talk == Talk.HELD) endTalk()
            TalkKeyGate.Event.ENDED -> if (talk == Talk.HELD) {
                talk = Talk.CLOSING
                talkEnd = scope.launch {
                    // Most people let go a moment before the last word is out.
                    delay(220)
                    delay(if (listener.finish()) 6000 else 1200)
                    // Otherwise the words have ended it already.
                    if (talk == Talk.CLOSING) endTalk()
                }
            }
        }
    }

    private fun endTalk() {
        talk = Talk.NONE
        talkEnd?.cancel()
        release()
        if (wasLive) return
        // What went wrong stays up to be read.
        val isQuiet = phase == Phase.Idle && hint == null
        listener.stop()
        waitForPhrase()
        if (!isQuiet) { if (!phase.isRunning) closeSoon(); return }
        if (!openedByTalk) return closeSoon()
        // Nothing to do, so the pill goes again. Words that asked for nothing are shown for a moment first.
        goodbye?.cancel()
        goodbye = scope.launch { delay(if (passing != null) 1700 else 300); if (phase == Phase.Idle && talk == Talk.NONE && !listener.isOn) close() }
    }

    // The wake phrase

    /** Listens for the phrase whenever nothing else uses the microphone. */
    private fun waitForPhrase() {
        val phrases = settings.now.wakePhrases
        if (phrases.isEmpty()) return ear.stop()
        if (ear.isOn || listener.isOn || talk != Talk.NONE || wakeRecorder.isRecording || !hasMicrophone || !hasControl || !app.getSystemService(PowerManager::class.java).isInteractive) return
        if (!ListeningService.start(app)) return
        wakeProblem = null
        hasHeardPhrase = false
        ear.start(settings.now.language, phrases)
    }

    private fun overheard(text: String, isFinal: Boolean) {
        val rest = WakePhrase.rest(text, settings.now.wakePhrases)
        if (rest != null && !hasHeardPhrase) {
            hasHeardPhrase = true
            if (!open()) { hasHeardPhrase = false; return }
        }
        if (!isFinal || !hasHeardPhrase) return
        hasHeardPhrase = false
        ear.stop()
        quietSince = SystemClock.uptimeMillis()
        // One request can be said in the same breath. More, or a correction, needs the microphone.
        if (!rest.isNullOrEmpty()) heard(rest, isDirect = true)
        if (settings.now.opening != Opening.WAITS || rest.isNullOrEmpty()) startListening() else waitForPhrase()
    }

    fun recordPhrase() {
        if (!hasMicrophone) { wakeProblem = "Allow the microphone first."; return }
        listener.stop()
        ear.stop()
        wakeProblem = null
        wakeRecorder.start(settings.now.language) { phrase, heard ->
            change { it.copy(wakePhrase = phrase, wakeHeard = heard, wakes = true) }
        }
    }

    fun cancelRecording() { wakeRecorder.cancel(); waitForPhrase() }

    // Words

    /** Typed words are meant exactly as they are. */
    fun typed(text: String) = deliver(text.trim(), isSpoken = false, isCertain = true)

    private fun speechBegan() {
        goodbye?.cancel()
        // Once it is working, somebody talking is no reason to stop. `hearing` looks at what is said.
        val runner = runner?.takeIf { spoken.isOpen && talk == Talk.NONE } ?: return
        pauseCheck?.cancel()
        runner.hold(SPEECH)
        // Noise that produces no words must not keep it waiting.
        pauseCheck = scope.launch { delay(1500); if (listener.words.isEmpty()) release() }
    }

    /** Work pauses only for words that sound like a correction, not for people talking nearby. */
    private fun hearing(text: String) {
        if (phase.isRunning && !spoken.isOpen && talk == Talk.NONE && Addressed.judge(text, isWorking = true) == Addressed.Verdict.YES) runner?.hold(SPEECH)
    }

    /** `isDirect` when the words can only have been meant for Spaceleap. */
    private fun heard(text: String, isDirect: Boolean) {
        silences = 0
        val situation = when (val now = phase) {
            // After a question, even a bare "yes" is an answer.
            is Phase.Finished -> if ("?" in now.text) VoiceIntent.Situation.ASKING else VoiceIntent.Situation.IDLE
            Phase.Idle -> VoiceIntent.Situation.IDLE
            is Phase.Working, Phase.Paused -> VoiceIntent.Situation.WORKING
            is Phase.Confirming -> VoiceIntent.Situation.CONFIRMING
            is Phase.Asking -> VoiceIntent.Situation.ASKING
        }
        val byVoice = settings.now.approvesByVoice
        when (val intent = VoiceIntent.read(text, situation, (phase as? Phase.Confirming)?.reason.orEmpty())) {
            VoiceIntent.Ignore -> if (!phase.isRunning) letPass(text) else if (situation == VoiceIntent.Situation.CONFIRMING && byVoice) hint = SAY_IT
            VoiceIntent.Stop -> { if (phase.isRunning) stop() else close(); if (talk != Talk.NONE) endTalk(); return }
            VoiceIntent.Allow -> if (byVoice) decide(true) else hint = TAP_IT
            VoiceIntent.Deny -> decide(false)
            is VoiceIntent.Say ->
                if (phase !is Phase.Confirming) consider(intent.text, isDirect)
                // Something said in the room isn't an answer. Only a clear correction takes the place of the step.
                else if (isDirect || Addressed.judge(intent.text, isWorking = true) == Addressed.Verdict.YES) { runner?.steer(intent.text); decide(false) }
                else hint = if (byVoice) SAY_IT else TAP_IT
        }
        if (talk == Talk.CLOSING) endTalk() else releaseWhenDone()
    }

    /** Passes on what was meant for Spaceleap and leaves out people talking to each other. */
    private fun consider(words: String, isDirect: Boolean) {
        // The request may still be growing. After that, words can only correct it.
        val isOpen = phase.isRunning && spoken.isOpen
        val isWorking = phase.isRunning && !spoken.isOpen
        val isAnswer = phase is Phase.Asking
        // "Open the door" is no command it knows, only something it would look for on the screen.
        val isKnown = !isDirect && plans(words).any { plan -> plan.steps.none { it.target != null } }
        val verdict = if (isDirect) Addressed.Verdict.YES else Addressed.judge(words, isWorking, settings.now.care, isKnown)
        when {
            verdict == Addressed.Verdict.NO && !(isAnswer && words.split(" ").size <= 3) -> if (!phase.isRunning) letPass(words)
            verdict == Addressed.Verdict.UNSURE && (isWorking || isOpen) && !isAnswer -> {
                // The work goes on while the model decides. Only words meant for it may change the task.
                val asked = runner
                if (isOpen) asked?.hold(MEANT)
                scope.launch {
                    // The rest of an unfinished sentence is more likely than not. While it works, a correction can be said again.
                    val isMeant = isMeant(words, spoken.text) ?: isOpen
                    if (isMeant && runner === asked && phase.isRunning) {
                        deliver(words, isSpoken = true, isCertain = false)
                        if (listener.words.isEmpty()) releaseWhenDone()
                    }
                    asked?.release(MEANT)
                }
            }
            verdict == Addressed.Verdict.UNSURE && !isAnswer -> {
                // Reading the screen and thinking start now, and acting waits for the answer.
                deliver(words, isSpoken = true, isCertain = false)
                val asked = runner ?: return
                asked.hold(MEANT)
                meantCheck = scope.launch {
                    val isMeant = isMeant(words, task = "") ?: true
                    if (runner !== asked) return@launch
                    if (isMeant) asked.release(MEANT) else withdraw(words)
                }
            }
            else -> deliver(words, isSpoken = true, isCertain = verdict == Addressed.Verdict.YES)
        }
    }

    /** Whether the model thinks the words were meant for Spaceleap. Null when it gave no answer in time. */
    private suspend fun isMeant(words: String, task: String): Boolean? {
        val question = Addressed.question(words, task, recent().takeLast(4).map { "${it.action} -> ${it.outcome.take(80)}" }, frontApp().orEmpty())
        val score = withTimeoutOrNull(6000) {
            val reply = StringBuilder()
            try { client().stream(question).collect(reply::append) } catch (_: ProviderError) { return@withTimeoutOrNull null }
            Addressed.score(reply.toString())
        }
        return score?.let { it >= settings.now.care.least }
    }

    private fun frontApp() = ControlService.instance?.frontApp?.let(apps::nameOf)

    /** Drops a request that turned out to be talk between people. Nothing had been done for it yet. */
    private fun withdraw(words: String) {
        abandon()
        spoken.clear()
        phase = Phase.Idle
        letPass(words)
        closeSoon()
    }

    /** Words that ask for nothing stay up for a moment, so it is clear they were heard. */
    private fun letPass(text: String) {
        passing = text
        scope.launch { delay(1600); if (passing == text) passing = null }
    }

    /** Thinking starts at the first pause. Acting waits until the user has probably finished, because people pause in the middle of a sentence. */
    private fun releaseWhenDone() {
        // While the microphone is held there is more to come, however long the pause.
        if (talk == Talk.HELD) return
        pauseCheck?.cancel()
        pauseCheck = scope.launch { delay(actsAt - SystemClock.uptimeMillis()); release() }
    }

    private fun release() { if (talk != Talk.HELD) runner?.release(SPEECH) }

    /** `isCertain` is false when the words may have been people talking to each other. The model then decides. */
    private fun deliver(text: String, isSpoken: Boolean, isCertain: Boolean) {
        if (text.isEmpty()) return
        hint = null
        passing = null
        question?.takeIf { phase is Phase.Asking }?.let { question = null; phase = Phase.Working("Continuing"); it.complete(text); return }
        if (!phase.isRunning) Greeting.reply(text)?.let { leaps += 1; request = ""; finish(Outcome.Done(it)); return }
        when (val next = spoken.add(SpokenTidy.withoutEnding(text), phase.isRunning)) {
            is SpokenRequest.Next.Start -> begin(next.request, isSpoken, isCertain)
            is SpokenRequest.Next.Steer -> { request = spoken.text; runner?.steer(next.change) }
        }
    }

    // Running a task

    private fun begin(task: String, isSpoken: Boolean, isCertain: Boolean) {
        val control = ControlService.instance ?: return finish(Outcome.Failed("Turn on ${Brand.NAME} in Accessibility settings first."))
        run?.cancel()
        meantCheck?.cancel()
        settleQuestions()
        goodbye?.cancel()
        request = task
        isThinking = true
        phase = Phase.Working("Looking at your screen")

        val now = settings.now
        val prompt = PromptBuilder(now.customInstructions, isHeard = !isCertain, own = ownSettings)
        val hooks = Hooks()
        val next = TaskRunner(LivePhone(control, apps), client(), prompt, RiskRules(now.blockedApps, prompt.space), hooks, recent())
        hooks.owner = next
        runner = next
        val plans = plans(task)
        // Letting go of the microphone says at once that this was all.
        if (isSpoken && talk != Talk.CLOSING) {
            next.hold(SPEECH)
            actsAt = quietSince + (now.pace.wait(task, isKnown = plans.isNotEmpty() && plans.all { it.isEasyToRedo || !it.isOpenEnded }) * 1000).toLong()
        }
        // Only speech is misheard.
        val corrected = if (isSpoken) SoundAlike.corrected(task, apps.names + SoundAlike.sites)?.let { it to plans(it) } else null
        run = scope.launch {
            val outcome = try { next.run(task, plans, corrected) } catch (error: CancellationException) { throw error } catch (error: Exception) {
                Outcome.Failed("Something went wrong: ${error.message ?: error.javaClass.simpleName}")
            }
            if (runner !== next) return@launch
            remember(outcome)
            finish(outcome)
        }
        if (!now.keepsListening && isSpoken && talk == Talk.NONE) scope.launch { listener.stop() }
    }

    /** What can be done for these words without asking the model. */
    private fun plans(task: String): List<LocalPlan> = Web.plans(task) { apps.exactName(it) != null } + listOfNotNull(Instant.plan(task, apps::exactName))

    private fun client() = HttpModelClient(settings.now.provider) { secret() }

    private suspend fun secret() = if (settings.now.connection == Connection.CHATGPT) auth.accessToken() else secrets.read(settings.now.connection.secret)

    private fun finish(outcome: Outcome) {
        meantCheck?.cancel()
        runner = null
        run = null
        takeover?.cancel()
        isThinking = false
        silences = 0
        ControlService.instance?.hidePointer()
        closeSoon()
        val text = when (outcome) {
            is Outcome.Done -> outcome.text
            is Outcome.Failed -> outcome.text
            Outcome.Overheard -> { phase = Phase.Idle; return letPass(request) }
        }
        phase = Phase.Finished(text, outcome is Outcome.Done)
        speak(text)
    }

    private fun speak(text: String) {
        if (!settings.now.speaksReplies) return
        // It would hear itself.
        val wasListening = listener.isOn
        listener.stop()
        release()
        speaker.say(text, settings.now.language) { if (wasListening && isOpen) startListening() }
    }

    /** Ends the task at once. The pill stays, for whatever comes next. */
    fun stop() {
        speaker.stop()
        pauseCheck?.cancel()
        if (!phase.isRunning) return
        remember(null)
        abandon()
        phase = Phase.Idle
        silences = 0
        ControlService.instance?.hidePointer()
        closeSoon()
    }

    private fun abandon() {
        run?.cancel()
        meantCheck?.cancel()
        runner = null
        run = null
        settleQuestions()
        takeover?.cancel()
        isThinking = false
    }

    private fun remember(outcome: Outcome?) {
        val text = when (outcome) { is Outcome.Done -> "done: ${outcome.text}"; is Outcome.Failed -> "failed: ${outcome.text}"; null -> "stopped by the user"; Outcome.Overheard -> return }
        val place = frontApp()?.let { " [in $it]" }.orEmpty()
        val steps = runner?.steps.orEmpty().ifEmpty { null }?.joinToString("; ", " [steps: ", "]").orEmpty()
        earlier.addLast(SystemClock.elapsedRealtime() to JournalEntry(request, text + place + steps))
        if (earlier.size > 12) earlier.removeFirst()
    }

    private fun recent(): List<JournalEntry> = earlier.filter { it.first > SystemClock.elapsedRealtime() - 1_800_000 }.takeLast(10).map { it.second }

    /** The user touched the screen while a task was running, so they go first. */
    fun userTouched() {
        val runner = runner ?: return
        if (phase !is Phase.Working && phase !is Phase.Paused) return
        takeover?.cancel()
        runner.pause(TOUCH)
        takeover = scope.launch { delay(1500); runner.resume(TOUCH) }
    }

    // Questions

    fun decide(isAllowed: Boolean) {
        val waiting = decision ?: return
        decision = null
        hint = null
        phase = Phase.Working(if (isAllowed) "Continuing" else "Finding another way")
        waiting.complete(isAllowed)
    }

    private fun settleQuestions() {
        decision?.complete(false); decision = null
        question?.complete(null); question = null
    }

    /** Makes sure an answer can be heard. A task started by typing or by holding the microphone leaves it off. */
    private fun listenForAnswer() { if (settings.now.opening == Opening.LISTENS && talk == Talk.NONE) startListening() }

    private inner class Hooks : RunnerHooks {
        /** Late news from a task that was replaced is ignored. */
        var owner: TaskRunner? = null
        private inline fun show(action: () -> Unit) { if (owner === runner && phase.isRunning) action() }

        override fun thinking() = show { isThinking = true; phase = Phase.Working("Thinking") }
        override fun step(text: String) = show { isThinking = false; spoken.acted(); leaps += 1; phase = Phase.Working(text) }
        override fun note(text: String) = show { phase = Phase.Working(text) }
        override fun paused(isPaused: Boolean) = show { phase = if (isPaused) Phase.Paused else Phase.Working("Looking at your screen") }
        override fun heard(text: String) = show { spoken.correct(text); request = text }
        override suspend fun own(action: OwnAction) = perform(action)

        override suspend fun confirm(reason: String): Boolean {
            val answer = CompletableDeferred<Boolean>()
            decision = answer
            phase = Phase.Confirming(reason)
            if (settings.now.approvesByVoice) listenForAnswer()
            hint = if (settings.now.approvesByVoice) "Or say “Go ahead”" else null
            speak("$reason?")
            return answer.await()
        }

        override suspend fun ask(question: String): String? {
            val answer = CompletableDeferred<String?>()
            this@Assistant.question = answer
            phase = Phase.Asking(question)
            listenForAnswer()
            speak(question)
            return answer.await()
        }
    }

    // Settings and connecting a model

    fun change(edit: (Settings) -> Settings) {
        val before = settings.now
        settings.update(edit)
        val now = settings.now
        if (now.provider != before.provider || now.connection != before.connection) testState = TestState.None
        if (now.talkKey != before.talkKey) ControlService.instance?.watchKeys()
        if (now.barPlace != before.barPlace) ControlService.instance?.placePill()
        if (now.wakePhrases != before.wakePhrases || now.language != before.language) {
            ear.stop()
            wakeProblem = null
            if (now.wakePhrases.isEmpty() && !isOpen) ListeningService.stop(app)
            waitForPhrase()
        }
        // From now on the microphone waits to be held.
        if (now.opening == Opening.WAITS && before.opening != Opening.WAITS && talk == Talk.NONE && listener.isOn) listener.stop()
    }

    fun key() = if (settings.now.connection == Connection.CHATGPT) "" else secrets.read(settings.now.connection.secret)
    fun saveKey(value: String) { if (settings.now.connection != Connection.CHATGPT) secrets.write(settings.now.connection.secret, value.trim()); testState = TestState.None }

    fun signIn() {
        if (isSigningIn) return
        isSigningIn = true
        planProblem = null
        val waiting = Intent(app, SignInService::class.java)
        app.startForegroundService(waiting)
        scope.launch {
            try { planEmail = auth.signIn(); loadModels() } catch (error: ProviderError) { planProblem = error.message } finally { isSigningIn = false; app.stopService(waiting) }
        }
    }

    fun signOut() { scope.launch { auth.signOut(); planEmail = null; planModels = emptyList() } }

    suspend fun loadModels() {
        if (planEmail == null) return
        try {
            planModels = auth.models()
            planProblem = null
            if (settings.now.chatGpt.model.isEmpty()) planModels.firstOrNull()?.let { first -> settings.update { it.copy(chatGpt = it.chatGpt.copy(model = first.id)) } }
        } catch (error: ProviderError) { planProblem = error.message; planEmail = auth.email }
    }

    fun test() {
        val config = settings.now.provider
        testState = TestState.Running
        scope.launch {
            testState = try {
                val report = ConnectionTester.find(config, green()) { secret() }
                if (settings.now.provider == config) settings.update { it.with(report.config) }
                TestState.Passed(report.milliseconds, report.seesImages)
            } catch (error: ProviderError) { TestState.Failed(error.message) }
        }
    }

    private fun green(): ByteArray = ByteArrayOutputStream().also { out ->
        Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(0, 166, 51)) }.compress(Bitmap.CompressFormat.JPEG, 80, out)
    }.toByteArray()

    private companion object {
        const val SPEECH = "speech"
        const val MEANT = "meant"
        const val TOUCH = "touch"
        const val SAY_IT = "Say “Go ahead” or “Don’t”"
        const val TAP_IT = "Tap Allow to continue"
    }
}
