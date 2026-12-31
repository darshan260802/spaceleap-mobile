package app.spaceleap.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.speech.SpeechRecognizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.spaceleap.core.CommandError
import app.spaceleap.core.SpeakerCheck
import app.spaceleap.core.VoiceFeatures
import app.spaceleap.core.VoicePrints
import app.spaceleap.core.VoiceProfile
import app.spaceleap.providers.Secrets
import java.nio.FloatBuffer
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Tells the user's voice from others. The model is CAM++ from 3D-Speaker (Apache 2.0): it turns a few seconds of speech into 192 numbers that
 * describe who is speaking, not what was said. It runs on this phone, and only the numbers are kept, sealed like a password.
 */
class VoiceGuard(private val context: Context, private val secrets: Secrets, private val strictness: () -> SpeakerCheck.Strictness) {
    private val json = Json { ignoreUnknownKeys = true }
    var profile by mutableStateOf(secrets.read(NAME).takeIf(String::isNotEmpty)?.let { runCatching { json.decodeFromString<VoiceProfile>(it) }.getOrNull() } ?: VoiceProfile()); private set
    val isTaught get() = profile.samples.isNotEmpty()

    /** One at a time, so answers come back in the order the questions were asked. */
    private val thread = Dispatchers.Default.limitedParallelism(1)
    private val environment by lazy { OrtEnvironment.getEnvironment() }
    private val model: OrtSession by lazy { environment.createSession(context.assets.open("voice/voice.onnx").use { it.readBytes() }, OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }) }

    private fun describe(samples: FloatArray): FloatArray? {
        val features = VoiceFeatures.of(samples) ?: return null
        return try {
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(features), longArrayOf(1, features.size / VoiceFeatures.BINS.toLong(), VoiceFeatures.BINS.toLong())).use { input ->
                model.run(mapOf("x" to input)).use { result -> VoicePrints.unit((result[0] as OnnxTensor).floatBuffer.let { FloatArray(it.remaining()).also(it::get) }) }
            }
            // The native half couldn't be loaded.
        } catch (_: LinkageError) { throw CommandError("The voice check doesn’t work on this phone.") }
    }

    /** Whose voice a phrase is in, as far as it was said. */
    suspend fun judge(phrase: Phrase): SpeakerCheck.Result = withContext(thread) {
        val spoken = phrase.spoken()
        val seconds = spoken.size / VoiceFeatures.RATE.toDouble()
        // Without an answer nobody is turned away: the words themselves are still judged.
        val print = try { describe(spoken) } catch (_: Exception) { null }
        profile.judge(print, seconds, phrase.microphone.id, strictness())
    }

    /** Throws in words for the user when it can't be learned from these. */
    suspend fun learn(takes: List<FloatArray>, microphone: PhraseMicrophone.Device, isOnDevice: Boolean) {
        val sample = withContext(thread) { VoiceProfile.learn(takes, microphone.id, microphone.name, System.currentTimeMillis(), ::describe) }
        keep(profile.adding(sample).copy(isOnDevice = isOnDevice))
    }

    fun forget(device: String) = keep(profile.without(device))

    private fun keep(new: VoiceProfile) {
        secrets.write(NAME, if (new.samples.isEmpty()) "" else json.encodeToString(new))
        profile = new
    }

    private companion object { const val NAME = "voice-profile" }
}

/**
 * Learns a voice from three sentences read aloud. They go to the recogniser as well, exactly the way they will when it only listens to the user, so
 * a voice that was learned is also proof that this phone's recogniser takes the sound from Spaceleap.
 */
class VoiceLearner(private val context: Context, private val scope: CoroutineScope, private val guard: VoiceGuard) {
    sealed interface State {
        data object Idle : State
        /** `isAgain` when the sentence ended before enough was heard. */
        data class Reading(val step: Int, val progress: Float = 0f, val isAgain: Boolean = false) : State
        data object Working : State
        data class Failed(val reason: String) : State
    }

    var state by mutableStateOf<State>(State.Idle); private set
    val isRecording get() = state is State.Reading || state == State.Working
    private var work: Job? = null
    private var limit: Job? = null
    private var recogniser: SpeechRecognizer? = null
    private val takes = mutableListOf<FloatArray>()
    /** What was read of the current sentence before a pause. */
    private var part = FloatArray(0)
    private fun share() = (part.size / (NEEDED * PhraseMicrophone.RATE)).toFloat()
    private var isOnDevice = true
    private var hasSwitched = false
    /** The recogniser wrote down at least one of the sentences. */
    private var isUnderstood = false

    fun start(language: String, prefersOnDevice: Boolean, onDone: () -> Unit) {
        cancel()
        takes.clear()
        part = FloatArray(0)
        isOnDevice = prefersOnDevice && Recognisers.hasOnDevice(context)
        hasSwitched = false
        isUnderstood = false
        state = State.Reading(0)
        waitForMore()
        val microphone = PhraseMicrophone(scope)
        val tag = language.ifEmpty { Locale.getDefault().toLanguageTag() }
        work = scope.launch(Dispatchers.IO) {
            try {
                microphone.listen(object : PhraseMicrophone.Events {
                    private var before = 0f
                    override suspend fun began(phrase: Phrase) { withContext(Dispatchers.Main) { recognise(phrase, tag) } }
                    override fun grew(phrase: Phrase) {
                        val more = (phrase.seconds / NEEDED).toFloat()
                        if (more - before in 0f..0.05f) return
                        before = more
                        scope.launch { (state as? State.Reading)?.let { state = it.copy(progress = (share() + more).coerceAtMost(1f)) } }
                    }
                    override fun ended(phrase: Phrase) { before = 0f; scope.launch { read(phrase, onDone) } }
                    override fun muted(reason: String) { scope.launch { if (isRecording) fail(reason) } }
                })
            } catch (error: MicrophoneError) { withContext(Dispatchers.Main) { fail(error.message) } }
        }
    }

    fun cancel() { end(); state = State.Idle }

    private fun end() {
        work?.cancel()
        limit?.cancel()
        recogniser?.destroy()
        recogniser = null
    }

    private fun fail(reason: String) { end(); state = State.Failed(reason) }

    private fun waitForMore() {
        limit?.cancel()
        limit = scope.launch { delay(30_000); fail("I couldn’t hear you. Try again somewhere quieter, a little closer to the phone.") }
    }

    private fun recognise(phrase: Phrase, language: String) {
        if (recogniser != null) { phrase.sound.close(); return }
        recogniser = Recognisers.hear(context, phrase, isOnDevice, language, emptyList(), partial = { isUnderstood = true }) { text, _ ->
            recogniser = null
            if (text.isNotBlank()) isUnderstood = true
            // The other kind of recogniser may take the sound where this one didn't.
            else if (!isUnderstood && !hasSwitched) { hasSwitched = true; if (isOnDevice || Recognisers.hasOnDevice(context)) isOnDevice = !isOnDevice }
        }
    }

    private suspend fun read(phrase: Phrase, onDone: () -> Unit) {
        val reading = state as? State.Reading ?: return
        waitForMore()
        // Whoever pauses in the middle goes on from there.
        part += phrase.spoken()
        if (part.size < NEEDED * PhraseMicrophone.RATE) { state = State.Reading(reading.step, share(), isAgain = true); return }
        takes += part
        part = FloatArray(0)
        if (takes.size < SENTENCES.size) { state = State.Reading(takes.size); return }
        work?.cancel()
        limit?.cancel()
        state = State.Working
        repeat(50) { if (!isUnderstood && recogniser != null) delay(100) }
        if (!isUnderstood) return fail("This phone’s speech recogniser doesn’t take sound from me, so I can’t tell voices apart here.")
        try {
            guard.learn(takes.toList(), phrase.microphone, isOnDevice)
            end()
            state = State.Idle
            onDone()
        } catch (error: CommandError) { fail(error.message) } catch (error: Exception) { fail("The voice check didn’t work on this phone (${error.message}).") }
    }

    companion object {
        val SENTENCES = listOf(
            "Open my calendar and tell me what’s happening this afternoon.",
            "Search for a quiet place to work, then play the third song on the list.",
            "Reply that I’ll be there at half past five, and move the meeting to Friday.",
        )
        /** Seconds of speech from each. */
        private const val NEEDED = 2.6
    }
}
