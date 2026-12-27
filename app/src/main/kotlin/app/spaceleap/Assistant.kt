package app.spaceleap

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.spaceleap.assistant.ListeningService
import app.spaceleap.control.AppIndex
import app.spaceleap.control.ControlService
import app.spaceleap.control.LivePhone
import app.spaceleap.core.Brand
import app.spaceleap.core.Greeting
import app.spaceleap.core.Instant
import app.spaceleap.core.JournalEntry
import app.spaceleap.core.LocalPlan
import app.spaceleap.core.Outcome
import app.spaceleap.core.Phrases
import app.spaceleap.core.PromptBuilder
import app.spaceleap.core.ProviderError
import app.spaceleap.core.RiskRules
import app.spaceleap.core.RunnerHooks
import app.spaceleap.core.SoundAlike
import app.spaceleap.core.SpokenRequest
import app.spaceleap.core.TaskRunner
import app.spaceleap.core.VoiceIntent
import app.spaceleap.core.Web
import app.spaceleap.providers.ChatGptAuth
import app.spaceleap.providers.ConnectionTester
import app.spaceleap.providers.HttpModelClient
import app.spaceleap.providers.PlanModel
import app.spaceleap.providers.Secrets
import app.spaceleap.providers.SignInService
import app.spaceleap.ui.MainActivity
import app.spaceleap.voice.Listener
import app.spaceleap.voice.Speaker
import java.io.ByteArrayOutputStream
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

    // What the interface shows

    var isOpen by mutableStateOf(false); private set
    var phase by mutableStateOf<Phase>(Phase.Idle); private set
    /** The model is being waited for, as opposed to something being done. */
    var isThinking by mutableStateOf(false); private set
    /** The request being worked on. */
    var request by mutableStateOf(""); private set
    var hint by mutableStateOf<String?>(null); private set
    /** Goes up with every step, which makes the character leap. */
    var leaps by mutableIntStateOf(0); private set
    var hasControl by mutableStateOf(false); private set
    var planEmail by mutableStateOf(auth.email); private set
    var planModels by mutableStateOf<List<PlanModel>>(emptyList()); private set
    var planProblem by mutableStateOf<String?>(null); private set
    var isSigningIn by mutableStateOf(false); private set
    var testState by mutableStateOf<TestState>(TestState.None); private set

    private var run: Job? = null
    private var runner: TaskRunner? = null
    private val spoken = SpokenRequest()
    private val earlier = ArrayDeque<Pair<Long, JournalEntry>>()
    private var decision: CompletableDeferred<Boolean>? = null
    private var question: CompletableDeferred<String?>? = null
    private var pauseCheck: Job? = null
    private var takeover: Job? = null
    private var goodbye: Job? = null
    private var silences = 0

    private val speaker = Speaker(app) { action -> scope.launch { action() } }
    val listener = Listener(app, scope, object : Listener.Events {
        override fun speechBegan() = this@Assistant.speechBegan()
        override fun heard(text: String) = this@Assistant.heard(text)
        override fun silence() = this@Assistant.silence()
        override fun failed(reason: String) { hint = reason; release(); closeSoon() }
    })

    // Opening and closing

    val hasMicrophone get() = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val isDefaultAssistant get() = app.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
    val hasModel get() = settings.now.provider.model.isNotBlank() && (settings.now.connection != Connection.CHATGPT || planEmail != null)

    fun controlChanged() { hasControl = ControlService.instance != null }

    /** The user called. Opens the pill and listens, or shows what is still missing. */
    fun summon() {
        val control = ControlService.instance
        if (control == null || !hasModel) {
            app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        goodbye?.cancel()
        hint = null
        silences = 0
        if (!phase.isRunning) phase = Phase.Idle
        if (!isOpen) leaps += 1
        isOpen = true
        control.showPill(true)
        scope.launch(Dispatchers.Default) { apps.refresh() }
        client().warmUp()
        startListening()
    }

    fun close() {
        stop()
        listener.stop()
        goodbye?.cancel()
        phase = Phase.Idle
        isOpen = false
        ControlService.instance?.showPill(false)
        app.stopService(Intent(app, ListeningService::class.java))
    }

    fun startListening() {
        if (listener.isOn) return
        speaker.stop()
        if (!hasMicrophone) { hint = "Allow the microphone in ${Brand.NAME}’s settings, or type instead."; return }
        try { app.startForegroundService(Intent(app, ListeningService::class.java)) } catch (_: IllegalStateException) { return microphoneRefused() }
        hint = null
        silences = 0
        goodbye?.cancel()
        listener.start(settings.now.language, settings.now.prefersOnDevice, listOf(Brand.NAME) + apps.names)
    }

    fun stopListening() { listener.stop(); release() }

    fun microphoneRefused() {
        listener.stop()
        hint = "Android didn’t let me listen this time. Tap the microphone to try again."
        closeSoon()
    }

    /** Closes by itself when nobody has needed it for a while. */
    private fun closeSoon() {
        goodbye?.cancel()
        goodbye = scope.launch { delay(45_000); if (!phase.isRunning) close() }
    }

    /** The microphone would only hear the keys, and the pill mustn't close under the user's fingers. */
    fun typing(isTyping: Boolean) {
        if (!isTyping) return closeSoon()
        stopListening()
        goodbye?.cancel()
    }

    private fun silence(): Boolean {
        if (phase.isRunning) { release(); return true }
        silences += 1
        if (silences < 2) return true
        // A result stays up to be read. Without one there is nothing left to show.
        if (phase is Phase.Idle && hint == null) { scope.launch { if (!phase.isRunning) close() } } else { listener.stop(); closeSoon() }
        return false
    }

    // Words

    /** Typed words are meant exactly as they are. */
    fun typed(text: String) = deliver(text.trim(), isSpoken = false)

    private fun speechBegan() {
        goodbye?.cancel()
        pauseCheck?.cancel()
        val runner = runner ?: return
        runner.hold(SPEECH)
        // Noise that produces no words must not keep it waiting.
        pauseCheck = scope.launch { delay(1500); if (listener.words.isEmpty()) release() }
    }

    private fun heard(text: String) {
        silences = 0
        val situation = when (val now = phase) {
            // After a question, even a bare "yes" is an answer.
            is Phase.Finished -> if ("?" in now.text) VoiceIntent.Situation.ASKING else VoiceIntent.Situation.IDLE
            Phase.Idle -> VoiceIntent.Situation.IDLE
            is Phase.Working, Phase.Paused -> VoiceIntent.Situation.WORKING
            is Phase.Confirming -> VoiceIntent.Situation.CONFIRMING
            is Phase.Asking -> VoiceIntent.Situation.ASKING
        }
        when (val intent = VoiceIntent.read(text, situation)) {
            VoiceIntent.Ignore -> release()
            VoiceIntent.Stop -> if (phase.isRunning) stop() else close()
            // Any voice nearby could say it, so approval takes a tap.
            VoiceIntent.Allow -> { hint = "Tap Allow to continue"; release() }
            VoiceIntent.Deny -> { decide(false); release() }
            is VoiceIntent.Say -> {
                if (phase is Phase.Confirming) { runner?.steer(intent.text); decide(false) } else deliver(intent.text, isSpoken = true)
                releaseAfterPause(text)
            }
        }
    }

    /** Thinking starts at the first pause. Acting waits a moment longer, because people pause in the middle of a sentence. */
    private fun releaseAfterPause(text: String) {
        pauseCheck?.cancel()
        pauseCheck = scope.launch { delay(if (Phrases.isUnfinished(text)) 1300 else 350); release() }
    }

    private fun release() { runner?.release(SPEECH) }

    private fun deliver(text: String, isSpoken: Boolean) {
        if (text.isEmpty()) return
        hint = null
        question?.takeIf { phase is Phase.Asking }?.let { question = null; phase = Phase.Working("Continuing"); it.complete(text); return }
        if (!phase.isRunning) Greeting.reply(text)?.let { leaps += 1; request = ""; finish(Outcome.Done(it)); return }
        when (val next = spoken.add(text, phase.isRunning)) {
            is SpokenRequest.Next.Start -> begin(next.request, isSpoken)
            is SpokenRequest.Next.Steer -> { request = spoken.text; runner?.steer(next.change) }
        }
    }

    // Running a task

    private fun begin(task: String, isSpoken: Boolean) {
        val control = ControlService.instance ?: return finish(Outcome.Failed("Turn on ${Brand.NAME} in Accessibility settings first."))
        run?.cancel()
        settleQuestions()
        goodbye?.cancel()
        request = task
        isThinking = true
        phase = Phase.Working("Looking at your screen")

        val now = settings.now
        val prompt = PromptBuilder(now.customInstructions)
        val hooks = Hooks()
        val next = TaskRunner(LivePhone(control, apps), client(), prompt, RiskRules(now.blockedApps, prompt.space), hooks, recent())
        hooks.owner = next
        runner = next
        if (isSpoken) next.hold(SPEECH)
        val plans = plans(task)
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
        if (!now.keepsListening && isSpoken) scope.launch { listener.stop() }
    }

    /** What can be done for these words without asking the model. */
    private fun plans(task: String): List<LocalPlan> = Web.plans(task) { apps.exactName(it) != null } + listOfNotNull(Instant.plan(task, apps::exactName))

    private fun client() = HttpModelClient(settings.now.provider) { secret() }

    private suspend fun secret() = if (settings.now.connection == Connection.CHATGPT) auth.accessToken() else secrets.read(settings.now.connection.secret)

    private fun finish(outcome: Outcome) {
        runner = null
        run = null
        takeover?.cancel()
        isThinking = false
        val text = when (outcome) { is Outcome.Done -> outcome.text; is Outcome.Failed -> outcome.text }
        phase = Phase.Finished(text, outcome is Outcome.Done)
        silences = 0
        closeSoon()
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
        run?.cancel()
        remember(null)
        runner = null
        run = null
        settleQuestions()
        takeover?.cancel()
        isThinking = false
        phase = Phase.Idle
        silences = 0
        closeSoon()
    }

    private fun remember(outcome: Outcome?) {
        val text = when (outcome) { is Outcome.Done -> "done: ${outcome.text}"; is Outcome.Failed -> "failed: ${outcome.text}"; null -> "stopped by the user" }
        earlier.addLast(SystemClock.elapsedRealtime() to JournalEntry(request, text))
        if (earlier.size > 12) earlier.removeFirst()
    }

    private fun recent(): List<JournalEntry> = earlier.filter { it.first > SystemClock.elapsedRealtime() - 600_000 }.takeLast(6).map { it.second }

    /** The user touched the screen while a task was running, so they go first. */
    fun userTouched() {
        val runner = runner ?: return
        if (phase !is Phase.Working && phase !is Phase.Paused) return
        takeover?.cancel()
        runner.pause(TOUCH)
        takeover = scope.launch { delay(1500.milliseconds); runner.resume(TOUCH) }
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

    private inner class Hooks : RunnerHooks {
        /** Late news from a task that was replaced is ignored. */
        var owner: TaskRunner? = null
        private inline fun show(action: () -> Unit) { if (owner === runner && phase.isRunning) action() }

        override fun thinking() = show { isThinking = true; phase = Phase.Working("Thinking") }
        override fun step(text: String) = show { isThinking = false; spoken.acted(); leaps += 1; phase = Phase.Working(text) }
        override fun note(text: String) = show { phase = Phase.Working(text) }
        override fun paused(isPaused: Boolean) = show { phase = if (isPaused) Phase.Paused else Phase.Working("Looking at your screen") }
        override fun heard(text: String) = show { spoken.correct(text); request = text }

        override suspend fun confirm(reason: String): Boolean {
            val answer = CompletableDeferred<Boolean>()
            decision = answer
            hint = null
            phase = Phase.Confirming(reason)
            speak("$reason?")
            return answer.await()
        }

        override suspend fun ask(question: String): String? {
            val answer = CompletableDeferred<String?>()
            this@Assistant.question = answer
            phase = Phase.Asking(question)
            speak(question)
            return answer.await()
        }
    }

    // Connecting a model

    fun key() = if (settings.now.connection == Connection.CHATGPT) "" else secrets.read(settings.now.connection.secret)
    fun saveKey(value: String) { if (settings.now.connection != Connection.CHATGPT) secrets.write(settings.now.connection.secret, value.trim()); testState = TestState.None }
    fun change(edit: (Settings) -> Settings) { settings.update(edit); testState = TestState.None }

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

    private companion object { const val SPEECH = "speech"; const val TOUCH = "touch" }
}
