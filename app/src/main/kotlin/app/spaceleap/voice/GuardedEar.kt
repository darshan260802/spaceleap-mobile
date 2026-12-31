package app.spaceleap.voice

import android.content.Context
import android.os.SystemClock
import android.speech.SpeechRecognizer
import app.spaceleap.core.SpeakerCheck
import kotlin.math.log10
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Listens through Spaceleap's own microphone, so every phrase can be compared with the user's voice while the recogniser writes it down. Phrases are
 * recognised one after the other, and none gets lost while an earlier one is still being worked on. Lives on the main thread.
 */
class GuardedEar(private val context: Context, private val scope: CoroutineScope, private val guard: VoiceGuard, private val events: Events) {
    interface Events {
        fun level(value: Float)
        fun speechBegan()
        /** The words so far. Never those of a voice that is clearly somebody else's. */
        fun hearing(text: String)
        fun phrase(text: String, quietSince: Long, voice: SpeakerCheck.Result)
        /** Nobody spoke for a while. Returns whether to go on listening. */
        fun silence(): Boolean
        fun failed(reason: String)
    }

    private class Waiting(val phrase: Phrase) { var quietSince = 0L }

    private val microphone = PhraseMicrophone(scope, longest = 45.0)
    private val waiting = ArrayDeque<Waiting>()
    private var current: Waiting? = null
    private var recogniser: SpeechRecognizer? = null
    private var work: Job? = null
    private var clock: Job? = null
    private var troubles = 0
    private var heardAt = 0L
    private var language = ""
    private var names = emptyList<String>()
    private var isOnDevice = true
    private val isOn get() = work?.isActive == true

    fun start(language: String, names: List<String>) {
        this.language = language
        this.names = names
        isOnDevice = guard.profile.isOnDevice
        heardAt = SystemClock.uptimeMillis()
        work = scope.launch(Dispatchers.IO) {
            try {
                microphone.listen(object : PhraseMicrophone.Events {
                    private var count = 0
                    override fun sound(frame: ByteArray, rms: Double) { if (++count % 2 == 0) { val shown = ((20 * log10(rms + 1e-6) + 62) / 38).toFloat().coerceIn(0f, 1f); scope.launch { if (isOn) events.level(shown) } } }
                    override suspend fun began(phrase: Phrase) { withContext(Dispatchers.Main) { if (isOn) { events.speechBegan(); waiting += Waiting(phrase); next() } else phrase.sound.close() } }
                    // The gate waits 0.7 seconds to be sure.
                    override fun ended(phrase: Phrase) { val since = SystemClock.uptimeMillis() - 700; scope.launch { (listOfNotNull(current) + waiting).firstOrNull { it.phrase === phrase }?.quietSince = since } }
                })
            } catch (error: MicrophoneError) { withContext(Dispatchers.Main) { fail(error.message) } }
        }
        clock = scope.launch {
            while (isActive) {
                delay(500)
                if (current != null || SystemClock.uptimeMillis() - heardAt < SILENCE) continue
                heardAt = SystemClock.uptimeMillis()
                if (!events.silence()) return@launch
            }
        }
    }

    fun stop() {
        work?.cancel()
        work = null
        clock?.cancel()
        recogniser?.destroy()
        recogniser = null
        (waiting + listOfNotNull(current)).forEach { runCatching { it.phrase.sound.close() } }
        waiting.clear()
        current = null
    }

    /** The user is done, so there is no need to wait for a pause. Returns whether words are on their way. */
    fun finish(): Boolean { microphone.finishPhrase(); return current != null }

    private fun fail(reason: String) { stop(); events.failed(reason) }

    private fun next() {
        if (current != null || !isOn) return
        val turn = waiting.removeFirstOrNull() ?: return
        current = turn
        recogniser = Recognisers.hear(context, turn.phrase, isOnDevice, language, names, partial = { text -> scope.launch { if (!guard.judge(turn.phrase).isClearlyOther && current === turn) events.hearing(text) } }) { text, error ->
            recogniser = null
            if (current !== turn) return@hear
            when (error) {
                null -> troubles = 0
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> return@hear fail("Your language isn’t available for speech on this phone.")
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> return@hear fail("I need the microphone. Allow it in Spaceleap’s settings.")
                else -> if (++troubles >= 3) return@hear fail("The recogniser didn’t take your words ($error). Turn off “Only listen to me” under Voice if this goes on.")
            }
            scope.launch {
                val voice = guard.judge(turn.phrase)
                if (current !== turn) return@launch
                current = null
                heardAt = SystemClock.uptimeMillis()
                events.phrase(text, if (turn.quietSince == 0L) heardAt else turn.quietSince, voice)
                next()
            }
        }
        if (recogniser == null) fail("This phone has no speech recogniser. Install “Speech Recognition & Synthesis” by Google.")
    }

    private companion object { const val SILENCE = 6000L }
}
