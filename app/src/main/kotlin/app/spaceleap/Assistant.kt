package app.spaceleap

import android.Manifest
import android.app.Application
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.icu.text.Transliterator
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
import app.spaceleap.core.Aloud
import app.spaceleap.core.Brand
import app.spaceleap.core.Consent
import app.spaceleap.core.Echo
import app.spaceleap.core.Greeting
import app.spaceleap.core.Instant
import app.spaceleap.core.Interruption
import app.spaceleap.core.JournalEntry
import app.spaceleap.core.LocalPlan
import app.spaceleap.core.MemoryAction
import app.spaceleap.core.Noughts
import app.spaceleap.core.Outcome
import app.spaceleap.core.OwnAction
import app.spaceleap.core.PersonalDetail
import app.spaceleap.core.PromptBuilder
import app.spaceleap.core.RiskRules
import app.spaceleap.core.RunnerHooks
import app.spaceleap.core.SoundAlike
import app.spaceleap.core.SpeakerCheck
import app.spaceleap.core.SpokenPieces
import app.spaceleap.core.SpokenQueue
import app.spaceleap.core.SpokenRequest
import app.spaceleap.core.SpokenTidy
import app.spaceleap.core.Stopping
import app.spaceleap.core.TalkKeyGate
import app.spaceleap.core.TaskRunner
import app.spaceleap.core.Teaching
import app.spaceleap.core.VoiceIntent
import app.spaceleap.core.WakePhrase
import app.spaceleap.core.Web
import app.spaceleap.providers.Secrets
import app.spaceleap.ui.MainActivity
import app.spaceleap.voice.Listener
import app.spaceleap.voice.NaturalVoice
import app.spaceleap.voice.PhoneVoice
import app.spaceleap.voice.Phrase
import app.spaceleap.voice.PhraseSounds
import app.spaceleap.voice.Recognisers
import app.spaceleap.voice.SoundModel
import app.spaceleap.voice.Speaker
import app.spaceleap.voice.VoiceGuard
import app.spaceleap.voice.VoiceLearner
import app.spaceleap.voice.VoicePack
import app.spaceleap.voice.WakeEar
import app.spaceleap.voice.WakeRecorder
import app.spaceleap.voice.WakeStore
import java.util.Locale
import kotlin.time.Duration.Companion.minutes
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

/** Something the microphone brought, and what became of it. Kept only while the app runs, for finding out why it did or didn't react. */
data class Heard(val words: String, val result: String)

/** Decides what every word, touch and button means right now. Lives on the main thread. */
class Assistant(private val app: Application, sounds: SoundModel = PhraseSounds(app)) {
    private val scope = MainScope()
    val settings = SettingsStore(app)
    private val secrets = Secrets(app)
    val access = ModelAccess(app, scope, settings, secrets)
    val apps = AppIndex(app)
    val updater = Updater(app, scope, settings)
    private val wakeStore = WakeStore(secrets)
    val wakeRecorder = WakeRecorder(scope, sounds, keep = wakeStore::keep)
    val guard = VoiceGuard(app, secrets) { settings.now.strictness }
    val learner = VoiceLearner(app, scope, guard)
    /** It listens to the user's voice only. */
    private val knowsVoice get() = settings.now.onlyMe && guard.isTaught
    private val stopping = Stopping()
    val memory = MemoryStore(app, scope, secrets)
    val shortcuts = Shortcuts(app, scope)
    /** Whoever fetched the natural voices wants to hear one. */
    val voicePack = VoicePack(app, scope) { change { now -> now.copy(replyVoice = now.replyVoice.ifEmpty { VoicePack.voices[1] }) } }

    // What the interface shows

    var isOpen by mutableStateOf(false); private set
    var phase by mutableStateOf<Phase>(Phase.Idle); private set
    /** When the model was asked and hasn't answered yet, by the uptime clock. */
    var thinkingSince by mutableStateOf<Long?>(null); private set
    val isThinking get() = thinkingSince != null
    /** The request being worked on. */
    var request by mutableStateOf(""); private set
    var hint by mutableStateOf<String?>(null); private set
    /** Something heard that wasn't a request. */
    var passing by mutableStateOf<String?>(null); private set
    /** The question is whether to keep personal details. */
    var asksToSave by mutableStateOf(false); private set
    /** Goes up with every step, which makes the character leap. */
    var leaps by mutableIntStateOf(0); private set
    var pokes by mutableIntStateOf(0); private set
    var hasControl by mutableStateOf(false); private set
    /** Why the wake phrase can't be waited for, in words for the user. */
    var wakeProblem by mutableStateOf<String?>(null); private set
    var lately by mutableStateOf(emptyList<Heard>()); private set
    /** What the pill says while the microphone waits to be held. */
    val talkHint get() = if (settings.now.opening == Opening.WAITS) "Hold the mic to talk" else null
    val isListening get() = listener.isOn || isCalled
    /** What the user is saying right now. The reply being read aloud may get into the microphone too, and that isn't theirs. */
    val words get() = calledWith.ifEmpty { listener.words }.takeUnless { speaker.isSpeaking && (' ' !in it.trim() || isEcho(it)) }.orEmpty()
    val level get() = if (speaker.isSpeaking) 0f else listener.level

    private var run: Job? = null
    private var runner: TaskRunner? = null
    private val spoken = SpokenRequest()
    private val pieces = SpokenPieces()
    private val earlier = ArrayDeque<Pair<Long, JournalEntry>>()
    private var decision: CompletableDeferred<Boolean>? = null
    /** The step loosens one of Spaceleap's own protections, so it stays a question whatever else is allowed. */
    private var isOwnStep = false
    private var question: CompletableDeferred<String?>? = null
    private var pauseCheck: Job? = null
    /** Asks whether what was heard was meant for Spaceleap. */
    private var meantCheck: Job? = null
    private var meantCount = 0
    private var takeover: Job? = null
    private var goodbye: Job? = null
    private var telling: Job? = null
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

    /** The wake phrase was said, and whoever said it is still speaking or being understood. */
    private var isCalled by mutableStateOf(false)
    /** The request that was said in the same breath, as far as it is understood. */
    private var calledWith by mutableStateOf("")
    private var calling: Job? = null
    /** This phone's own recogniser didn't take sound from Spaceleap, so the other one is asked. */
    private var skipsOnDevice = false

    // Reading aloud
    private val latinLetters by lazy { Transliterator.getInstance("Any-Latin; Latin-ASCII") }
    private fun latin(text: String): String = latinLetters.transliterate(text)
    private val phoneVoice = PhoneVoice(app) { action -> scope.launch { action() } }
    private val naturalVoice = NaturalVoice(scope, voicePack, phoneVoice) { settings.now.replyVoice }
    val speaker = Speaker(phoneVoice, naturalVoice, ::wentQuiet)
    private val aloud = Aloud()
    private val interruption = Interruption(::latin)
    private var afterKey: String? = null
    private var resumesListening = false
    /** A "stop" silenced the reply before the phrase was even over. It is not meant for anything else. */
    private var silencedAt = 0L

    val listener = Listener(app, scope, object : Listener.Events {
        override fun speechBegan() = this@Assistant.speechBegan()
        override fun hearing(text: String) = this@Assistant.hearing(text)
        override fun heard(text: String, quietSince: Long, voice: SpeakerCheck.Result?) { this@Assistant.quietSince = quietSince; this@Assistant.heard(text, voice) }
        override fun hesitated() { silences = 0; actsAt = maxOf(actsAt, SystemClock.uptimeMillis() + 1500); if (talk == Talk.CLOSING) endTalk() else releaseWhenDone() }
        override fun silence() = this@Assistant.silence()
        override fun failed(reason: String) { talk = Talk.NONE; hint = reason; release(); closeSoon() }
    })
    private val ear = WakeEar(scope, sounds, object : WakeEar.Events {
        override fun called() = this@Assistant.called()
        override fun finished(more: Phrase?) = this@Assistant.finishedCalling(more)
        override fun failed(reason: String, isForGood: Boolean) {
            wakeProblem = reason
            // A call or another app has the microphone for now. Android wouldn't let the service start again from the background, so it stays.
            if (isForGood) ListeningService.stop(app) else scope.launch { delay(20_000); waitForPhrase() }
        }
    })

    init {
        // Nobody calls it with the screen off, and listening then would only use the battery.
        app.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { if (intent.action == Intent.ACTION_SCREEN_OFF) ear.stop() else waitForPhrase() }
        }, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT); addAction(Intent.ACTION_SCREEN_ON) })
        memory.prepare()
    }

    // Opening and closing

    val hasMicrophone get() = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val isDefaultAssistant get() = app.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)

    fun controlChanged() {
        hasControl = ControlService.instance != null
        waitForPhrase()
    }

    /** The user called. Opens the pill, and listens unless they chose otherwise. Shows what is still missing when something is. */
    fun summon() {
        if (!open()) return
        speaker.stop()
        aloud.isMicOff = settings.now.opening == Opening.TYPES
        when (settings.now.opening) {
            Opening.LISTENS -> startListening()
            Opening.WAITS -> closeSoon()
            Opening.TYPES -> ControlService.instance?.startTyping()
        }
    }

    private fun open(): Boolean {
        if (wakeRecorder.isRecording || learner.isRecording) cancelRecording("Recording stopped, because the bar was opened.")
        val control = ControlService.instance
        if (control == null || !access.hasModel) {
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
        access.client().warmUp()
        if (settings.now.speaksReplies) naturalVoice.prepare()
        updater.checkDaily()
        return true
    }

    fun close() {
        stop()
        listener.stop()
        goodbye?.cancel()
        talk = Talk.NONE
        // Doing everything without asking is meant for this time only.
        trusts = null
        interruption.clear()
        endCalling()
        afterKey = null
        hint = null
        phase = Phase.Idle
        isOpen = false
        ControlService.instance?.run { showPill(false); ink?.clear() }
        if (settings.now.wakePhrases.isEmpty()) ListeningService.stop(app)
        waitForPhrase()
    }

    fun startListening() {
        if (listener.isOn) return
        ear.stop()
        endCalling()
        if (!hasMicrophone) { hint = "Allow the microphone in ${Brand.NAME}’s settings, or type instead."; return }
        if (!ListeningService.start(app)) return microphoneRefused()
        hint = null
        silences = 0
        goodbye?.cancel()
        aloud.isMicOff = false
        // Whoever holds the microphone is meant, so nobody's voice is checked then.
        listener.start(settings.now.language, settings.now.prefersOnDevice, listOf(Brand.NAME) + apps.names, guard.takeIf { knowsVoice && talk == Talk.NONE })
    }

    fun stopListening() {
        resumesListening = false
        listener.stop()
        endCalling()
        release()
        waitForPhrase()
        if (!phase.isRunning) closeSoon()
    }

    /** A tap on the microphone. When it is meant to be held, the tap says so. */
    fun tapMicrophone() {
        when {
            isListening -> { stopListening(); aloud.isMicOff = true }
            settings.now.opening == Opening.WAITS -> { tell("Keep holding it while you talk"); closeSoon() }
            else -> { speaker.stop(); startListening() }
        }
    }

    fun microphoneRefused() {
        listener.stop()
        ear.stop()
        if (!isOpen) { if (settings.now.wakes) wakeProblem = "Open ${Brand.NAME} once, and I’ll listen for your phrase again. Android asks for that after a restart."; return }
        hint = "Android didn’t let me listen this time. Tap the microphone to try again."
        closeSoon()
    }

    /** Closes by itself when nobody has needed it for a while. A game or a drawing would go with it, so those keep it open. */
    private fun closeSoon() {
        goodbye?.cancel()
        goodbye = scope.launch {
            delay(45_000)
            while (ControlService.instance?.ink?.hasLasting == true) delay(5000)
            if (!phase.isRunning && talk == Talk.NONE && !speaker.isSpeaking) close()
        }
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
        if (speaker.isSpeaking) return true
        if (phase.isRunning) { release(); return true }
        silences += 1
        if (silences < 2) return true
        // A result stays up to be read. Without one there is nothing left to show.
        if (phase is Phase.Idle && hint == null && ControlService.instance?.ink?.hasLasting != true) scope.launch { if (!phase.isRunning) close() } else { listener.stop(); closeSoon() }
        return false
    }

    /** Says something short in the bar and takes it back after a moment. */
    private fun tell(text: String) {
        hint = text
        telling?.cancel()
        telling = scope.launch { delay(3500); if (hint == text) hint = null }
    }

    /** The user tapped the character. */
    fun poke() {
        pokes += 1
        if (phase == Phase.Idle) tell(POKED[(pokes - 1) % POKED.size])
        if (!phase.isRunning) closeSoon()
    }

    // Holding the microphone, or a key, to talk

    fun talk(event: TalkKeyGate.Event) {
        when (event) {
            TalkKeyGate.Event.BEGAN -> {
                if (talk != Talk.NONE || wakeRecorder.isRecording || learner.isRecording) return
                speaker.stop()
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
        afterKey?.let { afterKey = null; speak(it) }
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
        if (ear.isOn || listener.isOn || calling != null || talk != Talk.NONE || wakeRecorder.isRecording || learner.isRecording || !hasMicrophone || !hasControl || !app.getSystemService(PowerManager::class.java).isInteractive) return
        val profile = wakeStore.profile ?: run { wakeProblem = "Record your phrase again. It couldn’t be read."; return }
        if (!ListeningService.start(app)) return
        wakeProblem = null
        ear.start(profile, guard.takeIf { knowsVoice })
    }

    /** The phrase was said. The bar opens at once, while the speaker may still go on. */
    private fun called() {
        if (!open()) { ear.stop(); scope.launch { delay(3000); waitForPhrase() }; return }
        speaker.stop()
        aloud.isMicOff = false
        isCalled = true
    }

    /** One request can be said in the same breath. More, or a correction, needs the microphone. */
    private fun finishedCalling(more: Phrase?) {
        ear.stop()
        // The bar was closed or used in another way meanwhile.
        if (!isCalled) { more?.sound?.close(); return waitForPhrase() }
        quietSince = SystemClock.uptimeMillis()
        if (more == null) return startListening()
        val isOnDevice = settings.now.prefersOnDevice && !skipsOnDevice && Recognisers.hasOnDevice(app)
        val done = CompletableDeferred<String>()
        val recogniser = Recognisers.hear(app, more, isOnDevice, settings.now.language.ifEmpty { Locale.getDefault().toLanguageTag() }, listOf(settings.now.wakePhrase) + apps.names,
            partial = { calledWith = WakePhrase.after(it, names) }) { text, _ -> done.complete(text) }
        calling = scope.launch {
            val text = try { if (recogniser == null) "" else withTimeoutOrNull(7000) { done.await() }.orEmpty() } finally { if (!done.isCompleted) recogniser?.destroy() }
            // It gave nothing for words that were clearly there, so the next time the other recogniser is asked.
            if (text.isBlank() && isOnDevice) skipsOnDevice = true
            val request = WakePhrase.after(text, names)
            calling = null
            endCalling()
            if (request.isNotEmpty()) act(request, isDirect = true)
            if (settings.now.opening != Opening.WAITS || request.isEmpty()) startListening() else waitForPhrase()
            if (request.isEmpty()) tell("I’m here. Say that once more")
        }
    }

    private fun endCalling() {
        calling?.cancel()
        calling = null
        isCalled = false
        calledWith = ""
    }

    /** Learns the sound of `phrase` from three examples. */
    fun recordPhrase(phrase: String) {
        wakeProblem = null
        if (!hasMicrophone) return
        // Only one of them can have the microphone.
        speaker.stop()
        listener.stop()
        ear.stop()
        if (learner.isRecording) learner.cancel()
        wakeRecorder.start(phrase) {
            change { it.copy(wakePhrase = phrase, wakeIsTaught = true, wakes = true) }
            // The words may be the same as before, and only the sound is new.
            ear.stop()
            waitForPhrase()
        }
    }

    /** `reason` is shown when it wasn't the user who stopped it. */
    fun cancelRecording(reason: String? = null) { wakeRecorder.cancel(reason); if (learner.isRecording) learner.cancel(); waitForPhrase() }

    // The user's voice

    fun learnVoice() {
        listener.stop()
        ear.stop()
        wakeRecorder.cancel()
        // Whoever teaches it their voice wants only that one to count.
        learner.start(settings.now.language, settings.now.prefersOnDevice) { change { it.copy(onlyMe = true) }; waitForPhrase() }
    }

    fun forgetVoice(device: String) {
        guard.forget(device)
        if (!guard.isTaught) change { it.copy(onlyMe = false) }
    }

    // Reading aloud, and being talked over

    private fun speak(text: String, kind: SpokenQueue.Kind = SpokenQueue.Kind.REPLY) {
        val now = settings.now
        when (aloud.answer(now.speaksReplies, now.speaksWhenOff, isHeld = talk != Talk.NONE)) {
            Aloud.Answer.NEVER -> return
            Aloud.Answer.AFTER_KEY -> { if (kind == SpokenQueue.Kind.REPLY) afterKey = text; return }
            Aloud.Answer.NOW -> Unit
        }
        if (!now.hearsOverReplies && listener.isOn) { resumesListening = true; listener.stop(); release() }
        speaker.say(text, kind, now.language, now.replySpeed)
    }

    private fun wentQuiet() {
        interruption.clear()
        if (resumesListening) { resumesListening = false; if (isOpen) startListening() }
        if (!phase.isRunning) closeSoon()
    }

    /** Lets the user hear the chosen voice. */
    fun previewVoice() { if (speaker.isSpeaking) speaker.stop() else speaker.say("Hi! This is how I sound. Where to next?", SpokenQueue.Kind.REPLY, settings.now.language, settings.now.replySpeed) }

    private fun isEcho(text: String) = Echo.isEcho(text, speaker.saying, ::latin)

    /** A phrase that came in while a reply was being read. It may be the reply itself, talk in the room, or the user cutting in. */
    private fun heardOverReply(text: String) {
        speaker.soften(false)
        val reply = speaker.saying
        val own = Echo.without(reply, text, ::latin)
        val step = (phase as? Phase.Confirming)?.reason.orEmpty()
        when (interruption.judge(text, reply, situation, step, settings.now.care, isKnown(own), memory.isEnglish(own))) {
            Interruption.Answer.NO -> Unit
            Interruption.Answer.YES -> cutIn(interruption.take(own, SystemClock.uptimeMillis()))
            Interruption.Answer.ASK -> {
                val piece = interruption.keep(own, SystemClock.uptimeMillis())
                scope.launch {
                    val isMeant = isMeant(own, if (phase.isRunning) spoken.text else "", aloud = reply) == true
                    if (isMeant && interruption.holds(piece)) cutIn(interruption.take(at = SystemClock.uptimeMillis())) else interruption.drop(piece)
                }
            }
        }
    }

    private fun cutIn(words: String) {
        val saidStop = Echo.saysStop(speaker.saying)
        silencedAt = SystemClock.uptimeMillis()
        speaker.stop()
        // The reply had the word in it, so it may have been the reply that was heard.
        if (saidStop && phase.isRunning && VoiceIntent.isStop(words, names)) return tell("Say “Stop” again to end the task")
        act(words, isDirect = true)
    }

    // Words

    /** What Spaceleap answers to, besides its own name. */
    private val names get() = settings.now.wakePhrases

    /** Typed words are meant exactly as they are. */
    fun typed(text: String) = deliver(text.trim(), isSpoken = false, isCertain = true)

    private fun speechBegan() {
        goodbye?.cancel()
        // Once it is working, somebody talking is no reason to stop. `hearing` looks at what is said.
        val runner = runner?.takeIf { spoken.isOpen && talk == Talk.NONE && !speaker.isSpeaking } ?: return
        pauseCheck?.cancel()
        runner.hold(SPEECH)
        // Noise that produces no words must not keep it waiting.
        pauseCheck = scope.launch { delay(1500); if (listener.words.isEmpty()) release() }
    }

    /** Work pauses only for words that sound like a correction, not for people talking nearby. */
    private fun hearing(text: String) {
        if (talk != Talk.NONE) return
        if (speaker.isSpeaking) {
            if (isEcho(text)) return
            if (VoiceIntent.isStop(text, names) && !Echo.saysStop(speaker.saying)) { silencedAt = SystemClock.uptimeMillis(); speaker.stop() } else if (' ' in text) speaker.soften(true)
            return
        }
        if (phase.isRunning && !spoken.isOpen && (VoiceIntent.isStop(text, names) || Addressed.judge(text, isWorking = true, names = names) == Addressed.Verdict.YES)) runner?.hold(SPEECH)
    }

    private val situation get() = when (val now = phase) {
        // After a question, even a bare "yes" is an answer.
        is Phase.Finished -> if ("?" in now.text) VoiceIntent.Situation.ASKING else VoiceIntent.Situation.IDLE
        Phase.Idle -> VoiceIntent.Situation.IDLE
        is Phase.Working, Phase.Paused -> VoiceIntent.Situation.WORKING
        is Phase.Confirming -> VoiceIntent.Situation.CONFIRMING
        is Phase.Asking -> VoiceIntent.Situation.ASKING
    }

    /** `voice` is null when nobody checks whose it is. */
    private fun heard(text: String, voice: SpeakerCheck.Result?) {
        val isDirect = talk != Talk.NONE
        if (voice != null && !isDirect && !isAccepted(text, voice)) return releaseWhenDone()
        silences = 0
        when {
            isDirect -> act(text, isDirect = true)
            speaker.isSpeaking -> { heardOverReply(text); releaseWhenDone() }
            // The end of a reply reaches the microphone a moment after it was read.
            speaker.hasJustSpoken -> if (isEcho(text)) releaseWhenDone() else act(Echo.without(speaker.saying, text, ::latin), isDirect = false)
            else -> act(text, isDirect = false)
        }
    }

    /** Whether the words may count while it only listens to the user. Somebody else's change nothing, except a "stop" that is insisted on. */
    private fun isAccepted(text: String, voice: SpeakerCheck.Result): Boolean {
        val isBusy = phase.isRunning || speaker.isSpeaking
        if (VoiceIntent.isStop(text, names) && isBusy) {
            if (stopping.counts(text, voice, isEcho = speaker.isSpeaking && Echo.saysStop(speaker.saying), at = SystemClock.uptimeMillis())) return true
            note(text, OTHER)
            tell("Was that you? Say “Stop” again")
            // A shout can sound like somebody else. Nothing more is done until the user has had time to say it again.
            runner?.let { asked -> asked.hold(STOP); scope.launch { delay(5000); asked.release(STOP) } }
            return false
        }
        if (voice.verdict != SpeakerCheck.Verdict.STRANGER) return true
        note(text, OTHER)
        if (voice.isDoubtful && Addressed.judge(text, phase.isRunning, settings.now.care, isKnown(text), names = names) == Addressed.Verdict.YES) tell("Was that you? Say it again")
        return false
    }

    /** `isDirect` when the words can only have been meant for Spaceleap. */
    private fun act(text: String, isDirect: Boolean) {
        val confirming = phase as? Phase.Confirming
        val byVoice = settings.now.approvesByVoice
        val read = VoiceIntent.read(text, situation, confirming?.reason.orEmpty())
        when (val intent = if (read is VoiceIntent.Say && VoiceIntent.isStop(text, names)) VoiceIntent.Stop else read) {
            VoiceIntent.Ignore -> if (!phase.isRunning) letPass(text) else if (confirming != null && byVoice) hint = SAY_IT
            VoiceIntent.Stop -> { stopFor(text); if (talk != Talk.NONE) endTalk(); return }
            VoiceIntent.Allow -> if (byVoice) decide(true) else hint = TAP_IT
            VoiceIntent.Deny -> decide(false)
            is VoiceIntent.Say -> if (confirming != null) consent(intent.text, confirming.reason, isDirect) else consider(intent.text, isDirect)
        }
        if (talk == Talk.CLOSING) endTalk() else releaseWhenDone()
    }

    /** Somebody said "stop". While something is going on it ends that, and otherwise the bar goes. */
    private fun stopFor(words: String) {
        note(words, "Stopped")
        val wasReading = SystemClock.uptimeMillis() - silencedAt < 4000
        when {
            phase.isRunning -> { stop(); tell("I heard “${words.take(24)}”, so I stopped") }
            wasReading -> closeSoon()
            else -> close()
        }
    }

    /** Anything but a plain yes or no in answer to a question. The model reads what was meant, in whatever words and language. */
    private fun consent(words: String, step: String, isDirect: Boolean) {
        val asked = decision ?: return
        val byVoice = settings.now.approvesByVoice
        val isClear = isDirect || Addressed.judge(words, isWorking = true, settings.now.care, names = names) == Addressed.Verdict.YES
        fun askAgain() { hint = if (byVoice) SAY_IT else TAP_IT }
        fun change() { runner?.steer(words); decide(false) }
        scope.launch {
            val meant = access.consent(words, step, request)
            // Only for the question it was said to.
            if (decision !== asked) return@launch
            when (meant) {
                Consent.ALLOW -> if (byVoice) decide(true) else hint = TAP_IT
                Consent.DENY -> decide(false)
                Consent.CHANGE -> change()
                Consent.OTHER -> askAgain()
                // Without an answer, only a clear correction takes the place of the step.
                null -> if (isClear) change() else askAgain()
            }
        }
    }

    /** "Open the door" is no command it knows, only something it would look for on the screen. */
    private fun isKnown(words: String) = plans(words).any { plan -> plan.steps.none { it.hasTarget } }

    /** Passes on what was meant for Spaceleap and leaves out people talking to each other. */
    private fun consider(words: String, isDirect: Boolean) {
        // Only its name was called.
        if (WakePhrase.isAlone(words, names)) { leaps += 1; return }
        // The request may still be growing. After that, words can only correct it.
        val isOpen = phase.isRunning && spoken.isOpen
        val isWorking = phase.isRunning && !spoken.isOpen
        val isAnswer = phase is Phase.Asking
        val verdict = if (isDirect) Addressed.Verdict.YES else Addressed.judge(words, isWorking, settings.now.care, isKnown(words), memory.isEnglish(words), names)
        when {
            verdict == Addressed.Verdict.NO && !(isAnswer && words.split(" ").size <= 3) -> if (!phase.isRunning) letPass(words) else note(words, PASSED)
            isAnswer -> deliver(words, isSpoken = true, isCertain = verdict == Addressed.Verdict.YES)
            isOpen -> {
                // Parts are added in the order they were said, however long it takes to tell whether each was meant.
                val piece = pieces.add(words)
                if (verdict == Addressed.Verdict.YES) return passOn(pieces.settle(piece, isMeant = true))
                ask(words) { isMeant ->
                    // The rest of an unfinished sentence is more likely than not.
                    passOn(pieces.settle(piece, isMeant ?: true))
                }
            }
            // The work goes on while the model decides. Only words meant for it may change the task, and they can be said again.
            verdict == Addressed.Verdict.UNSURE && isWorking -> ask(words, waits = false) { isMeant -> if (isMeant == true) deliver(words, isSpoken = true, isCertain = false) else note(words, PASSED) }
            verdict == Addressed.Verdict.UNSURE -> {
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
            else -> deliver(words, isSpoken = true, isCertain = true)
        }
    }

    /** Asks the model whether words were meant for the running task. `waits` holds the next step until it has answered. */
    private fun ask(words: String, waits: Boolean = true, then: (Boolean?) -> Unit) {
        val asked = runner
        meantCount += 1
        val reason = "$MEANT-$meantCount"
        if (waits) asked?.hold(reason)
        scope.launch {
            val isMeant = isMeant(words, spoken.text)
            if (runner === asked && phase.isRunning) { then(isMeant); if (listener.words.isEmpty()) releaseWhenDone() }
            asked?.release(reason)
        }
    }

    private fun passOn(parts: List<SpokenPieces.Piece>) { for (part in parts) if (part.isMeant == true) deliver(part.text, isSpoken = true, isCertain = false) else note(part.text, PASSED) }

    /** Whether the model thinks the words were meant for Spaceleap. Null when it gave no answer in time. */
    private suspend fun isMeant(words: String, task: String, aloud: String = ""): Boolean? =
        access.meantScore(words, task, recent().takeLast(4).map { "${it.action} -> ${it.outcome.take(80)}" }, frontApp().orEmpty(), aloud, names.firstOrNull().orEmpty())?.let { it >= settings.now.care.least }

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
        note(text, PASSED)
        passing = text
        scope.launch { delay(1600); if (passing == text) passing = null }
    }

    private fun note(words: String, result: String) { lately = (listOf(Heard(words, result)) + lately).take(12) }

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
        if (isSpoken) note(text, "Taken as a request")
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
        pieces.clear()
        speaker.stop()
        goodbye?.cancel()
        request = task
        thinkingSince = SystemClock.uptimeMillis()
        phase = Phase.Working("Looking at your screen")
        control.keepAwake(true)
        // Arrows from before have done their job. A board or a picture stays, because this may be about it.
        control.ink?.clearPassing()

        val now = settings.now
        val prompt = PromptBuilder(now.customInstructions, isHeard = !isCertain, own = ownSettings, isSpoken = now.speaksReplies, remembers = now.remembers)
        val hooks = Hooks()
        val next = TaskRunner(LivePhone(control, apps), access.client(), prompt, RiskRules(now.blockedApps, prompt.space), hooks, recent(), thinkingLimit = now.thinkingLimit.takeIf { it > 0 }?.minutes)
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
            // The task is done either way, so a slip in here changes nothing about its result.
            try { learn(next, outcome) } catch (error: CancellationException) { throw error } catch (_: Exception) { }
            if (runner !== next) return@launch
            remember(outcome)
            finish(outcome)
        }
        if (!now.keepsListening && isSpoken && talk == Talk.NONE) scope.launch { listener.stop() }
    }

    /** What can be done for these words without asking the model. The user's own way of doing something always goes first, and the model follows it. */
    private fun plans(task: String): List<LocalPlan> = if (settings.now.remembers && memory.hasWay(task)) emptyList() else
        listOfNotNull(Noughts.plan(task, ControlService.instance?.ink?.drawings.orEmpty())) + Web.plans(task) { apps.exactName(it) != null } +
            listOfNotNull(Instant.plan(task, apps::exactName)) + if (settings.now.learnsTasks) shortcuts.plans(task) else emptyList()

    /** What this task taught: how the user wants it done, and whether it can be repeated without the model. */
    private suspend fun learn(runner: TaskRunner, outcome: Outcome) {
        val now = settings.now
        val isDone = outcome is Outcome.Done
        // A shortcut that no longer works is forgotten, so the next time teaches it anew.
        runner.lessonId?.let { if (runner.hasThought) shortcuts.forget(it) }
        if (outcome is Outcome.Done && now.learnsTasks && runner.hasThought) {
            val lesson = runner.lesson(outcome.text)
            if (lesson != null) shortcuts.add(lesson)
            shortcuts.note = if (lesson == null) runner.trailIssue else null
        }
        if (!now.remembers || outcome == Outcome.Overheard) return
        memory.finished(runner.request, isDone, runner.used)
        if (isDone && !runner.hasLearned) Teaching.steps(runner.guidance)?.let { memory.perform(MemoryAction.Learn(runner.request, it)) }
    }

    private fun finish(outcome: Outcome) {
        ended()
        silences = 0
        closeSoon()
        val text = when (outcome) {
            is Outcome.Done -> outcome.text
            is Outcome.Failed -> outcome.text
            Outcome.Overheard -> { phase = Phase.Idle; return letPass(request) }
        }
        phase = Phase.Finished(text, outcome is Outcome.Done)
        speak(text)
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
        closeSoon()
    }

    /** Volume down, twice. It also ends doing everything without asking. */
    fun stopByKey() {
        trusts = null
        if (!phase.isRunning) return speaker.stop()
        stop()
        tell("Stopped")
    }

    private fun abandon() {
        run?.cancel()
        settleQuestions()
        ended()
    }

    private fun ended() {
        meantCheck?.cancel()
        runner = null
        run = null
        takeover?.cancel()
        pieces.clear()
        thinkingSince = null
        ControlService.instance?.run { hidePointer(); keepAwake(false) }
    }

    private fun remember(outcome: Outcome?) {
        val text = when (outcome) { is Outcome.Done -> "done: ${outcome.text}"; is Outcome.Failed -> "failed: ${outcome.text}"; null -> "stopped by the user"; Outcome.Overheard -> return }
        val place = frontApp()?.let { " [in $it]" }.orEmpty()
        val steps = runner?.steps.orEmpty().ifEmpty { null }?.joinToString("; ", " [steps: ", "]").orEmpty()
        earlier.addLast(System.currentTimeMillis() to JournalEntry(request, text + place + steps))
        if (earlier.size > 12) earlier.removeFirst()
    }

    private fun known() = earlier.filter { it.first > System.currentTimeMillis() - 1_800_000 }.takeLast(10)
    private fun recent(): List<JournalEntry> = known().map { it.second }

    fun forgetEverything() {
        memory.forgetEverything()
        shortcuts.forgetAll()
        earlier.clear()
    }

    /** The user touched the screen while a task was running, so they go first. */
    fun userTouched() {
        val runner = runner ?: return
        if (phase !is Phase.Working && phase !is Phase.Paused) return
        takeover?.cancel()
        runner.pause(TOUCH)
        takeover = scope.launch { delay(1500); runner.resume(TOUCH) }
    }

    // Questions

    /** What the user chose with the shield, until the bar closes. Null leaves it to the settings. No request can change it. */
    private var trusts by mutableStateOf<Boolean?>(null)
    /** It does everything without asking. Blocked apps, passwords and its own protections stay out of it. */
    val allowsEverything get() = trusts ?: settings.now.allowsEverything

    fun trust(isOn: Boolean) {
        trusts = isOn
        if (isOn && phase is Phase.Confirming && !isOwnStep) decide(true)
        tell(if (isOn) "I won’t ask until you close me" else "I’ll ask first again")
        if (!phase.isRunning) closeSoon()
    }

    fun explainTrust() = tell("Hold the shield to allow everything")

    fun decide(isAllowed: Boolean) {
        val waiting = decision ?: return
        decision = null
        hint = null
        phase = Phase.Working(if (isAllowed) "Continuing" else "Finding another way")
        waiting.complete(isAllowed)
    }

    fun decideSaving(isAllowed: Boolean) = typed(if (isAllowed) "Yes" else "No")

    private fun settleQuestions() {
        decision?.complete(false); decision = null
        question?.complete(null); question = null
        asksToSave = false
    }

    /** Makes sure an answer can be heard. A task started by typing or by holding the microphone leaves it off. */
    private fun listenForAnswer() { if (settings.now.opening == Opening.LISTENS && talk == Talk.NONE && !aloud.isMicOff) startListening() }

    private inner class Hooks : RunnerHooks {
        /** Late news from a task that was replaced is ignored. */
        var owner: TaskRunner? = null
        private inline fun show(action: () -> Unit) { if (owner === runner && phase.isRunning) action() }

        override fun thinking() = show { if (thinkingSince == null) thinkingSince = SystemClock.uptimeMillis(); phase = Phase.Working("Thinking") }
        override fun step(text: String) = show { thinkingSince = null; spoken.acted(); leaps += 1; phase = Phase.Working(text) }
        override fun note(text: String) = show { thinkingSince = null; phase = Phase.Working(text); speak(text, SpokenQueue.Kind.UPDATE) }
        override fun paused(isPaused: Boolean) = show { phase = if (isPaused) Phase.Paused else Phase.Working("Looking at your screen") }
        override fun heard(text: String) = show { spoken.correct(text); request = text }
        override suspend fun own(action: OwnAction) = perform(action)

        override suspend fun confirm(reason: String) = allowsEverything || mayI(reason, isOwn = false)
        override suspend fun confirmOwn(reason: String) = mayI(reason, isOwn = true)

        private suspend fun mayI(reason: String, isOwn: Boolean): Boolean {
            val answer = CompletableDeferred<Boolean>()
            decision = answer
            isOwnStep = isOwn
            thinkingSince = null
            phase = Phase.Confirming(reason)
            if (settings.now.approvesByVoice) listenForAnswer()
            hint = if (settings.now.approvesByVoice) "Or say “Go ahead”" else null
            speak("$reason?")
            return answer.await()
        }

        override suspend fun ask(question: String): String? {
            val answer = CompletableDeferred<String?>()
            this@Assistant.question = answer
            thinkingSince = null
            phase = Phase.Asking(question)
            listenForAnswer()
            speak(question)
            return answer.await()
        }

        // The memory

        override suspend fun memorize(action: MemoryAction) = if (settings.now.remembers) memory.perform(action) else "the memory is switched off"
        override suspend fun save(question: String, details: List<PersonalDetail>): Boolean {
            if (!settings.now.remembers) return false
            asksToSave = true
            val isYes = try { ask(question)?.let(PersonalDetail::isYes) == true } finally { asksToSave = false }
            if (isYes) memory.save(details)
            return isYes
        }
        override suspend fun recall() = memory.savedDetails()
        override suspend fun notes(task: String) = memory.notes(task, recent = known().firstOrNull()?.first ?: Long.MAX_VALUE)
        override suspend fun search(words: String) = memory.search(words)
    }

    // Settings

    fun change(edit: (Settings) -> Settings) {
        val before = settings.now
        settings.update(edit)
        val now = settings.now
        if (now.provider != before.provider || now.connection != before.connection) access.changed()
        if (now.talkKey != before.talkKey || now.stopsWithKey != before.stopsWithKey) ControlService.instance?.watchKeys()
        if (now.barPlace != before.barPlace) ControlService.instance?.placePill()
        if (now.allowsEverything != before.allowsEverything) trusts = null
        if (now.replyVoice != before.replyVoice || now.replySpeed != before.replySpeed) speaker.stop()
        if (now.onlyMe != before.onlyMe) {
            // It listens in another way from now on.
            ear.stop()
            if (listener.isOn && talk == Talk.NONE) { listener.stop(); startListening() } else waitForPhrase()
        }
        if (now.wakePhrases != before.wakePhrases || now.language != before.language) {
            ear.stop()
            wakeProblem = null
            if (now.wakePhrases.isEmpty() && !isOpen) ListeningService.stop(app)
            waitForPhrase()
        }
        // From now on the microphone waits to be held.
        if (now.opening == Opening.WAITS && before.opening != Opening.WAITS && talk == Talk.NONE && listener.isOn) listener.stop()
    }

    private companion object {
        const val SPEECH = "speech"
        const val MEANT = "meant"
        const val TOUCH = "touch"
        const val SAY_IT = "Say “Go ahead” or “Don’t”"
        const val TAP_IT = "Tap Allow to continue"
        const val PASSED = "Not taken as meant for me"
        const val OTHER = "Didn’t sound like you"
        const val STOP = "stop"
        val POKED = listOf("Hi! Where to?", "That tickles!", "I’m all yours", "Again? Fine by me")
    }
}
