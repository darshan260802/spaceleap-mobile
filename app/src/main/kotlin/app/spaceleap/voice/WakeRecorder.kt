package app.spaceleap.voice

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.spaceleap.core.CommandError
import app.spaceleap.core.SoundPrint
import app.spaceleap.core.WakeProfile
import app.spaceleap.core.WakeSound
import app.spaceleap.core.WakeTeacher
import kotlin.math.log10
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Learns the wake phrase from three examples of its sound. It listens the same way waiting for the phrase does, so what was learned here is also
 * recognised there. Whatever it hears, or doesn't, it says so. Lives on the main thread.
 */
class WakeRecorder(private val scope: CoroutineScope, private val sounds: SoundModel, private val patience: Long = 20_000, private val keep: (WakeProfile) -> Unit) {
    sealed interface State {
        data object Idle : State
        /** `count` examples are in. `level` is how loud it is right now, from 0 to 1, and `note` what to do next or what went wrong with the last one. */
        data class Recording(val phrase: String, val count: Int = 0, val level: Float = 0f, val isHearing: Boolean = false, val note: String = "Say it now, the way you normally would.") : State
        data class Saved(val phrase: String) : State
        data class Failed(val reason: String) : State
    }

    var state by mutableStateOf<State>(State.Idle); private set
    val isRecording get() = state is State.Recording
    /** Everything that belongs to one recording. It ends as a whole, so nothing late from one reaches the next. */
    private var session: CoroutineScope? = null
    private var limit: Job? = null
    private val thread = Dispatchers.Default.limitedParallelism(1)
    /** How often somebody spoke since the last example that counted. */
    private var attempts = 0

    fun start(phrase: String, onDone: (phrase: String) -> Unit) {
        end()
        attempts = 0
        state = State.Recording(phrase)
        waitForNext()
        val session = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job])).also { session = it }
        session.launch(Dispatchers.IO) {
            try { PhraseMicrophone(session).listen(Take(session, phrase, onDone)) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { withContext(Dispatchers.Main) { fail(error.message ?: "The microphone didn’t work.") } }
        }
    }

    /** `reason` is shown to the user. Without one they stopped it themselves. */
    fun cancel(reason: String? = null) {
        if (!isRecording) return
        end()
        state = if (reason == null) State.Idle else State.Failed(reason)
    }

    private fun end() { session?.cancel(); limit?.cancel() }
    private fun fail(reason: String) { if (isRecording) { end(); state = State.Failed(reason) } }
    private fun update(change: (State.Recording) -> State.Recording) { (state as? State.Recording)?.let { state = change(it) } }

    private fun waitForNext() {
        limit?.cancel()
        attempts = 0
        limit = scope.launch {
            delay(patience)
            fail(if (attempts == 0) "I didn’t hear anyone speak. Hold the phone a little closer, make sure nothing covers its lower edge, and try again."
                else "I heard you, but couldn’t get three recordings that sound alike. Try again somewhere quieter, or choose a phrase with two or three clear words.")
        }
    }

    private inner class Take(private val scope: CoroutineScope, private val phrase: String, private val onDone: (String) -> Unit) : PhraseMicrophone.Events {
        private val tape = SoundTape(LONGEST + 2.0)
        private val teacher = WakeTeacher()
        private var from = 0L
        private var to = 0L
        private var frames = 0
        private fun samples(seconds: Double) = (seconds * PhraseMicrophone.RATE).toLong()

        override fun sound(frame: ByteArray, rms: Double) {
            tape.add(frame)
            // From a hushed voice to a loud one.
            if (++frames % 3 == 0) ((20 * log10(rms + 1e-7) + 66) / 40).toFloat().coerceIn(0f, 1f).let { shown -> scope.launch { update { it.copy(level = shown) } } }
        }

        override suspend fun began(phrase: Phrase) {
            // Nothing is written down as words here.
            phrase.sound.close()
            from = tape.length - 4 * PhraseMicrophone.FRAME
            to = tape.length
            scope.launch { update { it.copy(isHearing = true, note = "I hear you…") } }
        }

        override fun grew(phrase: Phrase) { to = tape.length }

        override fun ended(phrase: Phrase) {
            val seconds = (to - from) / PhraseMicrophone.RATE.toDouble()
            if (seconds < SHORTEST) return again("That was very short. Say the whole phrase.")
            if (seconds > LONGEST) return again("That was longer than a phrase. Say only “${this.phrase}”, then pause.")
            val start = from - samples(WakeSound.BEFORE)
            val example = tape.between(start, maxOf(to + samples(WakeSound.AFTER), start + samples(0.8)))
            val around = tape.between(from - samples(0.6), tape.length)
            scope.launch(thread) {
                try {
                    val take = WakeTeacher.Take(describe(example) ?: return@launch again("I couldn’t make that out. Say it once more."), describe(around) ?: return@launch again("I couldn’t make that out. Say it once more."))
                    when (val answer = teacher.offer(take)) {
                        is WakeTeacher.Answer.Counted -> withContext(Dispatchers.Main) { if (isRecording) { update { it.copy(count = answer.count, isHearing = false, note = "Got it. Say it again.") }; waitForNext() } }
                        WakeTeacher.Answer.Different -> again("That sounded different from before. Say it the same way again.")
                        is WakeTeacher.Answer.Learned -> withContext(Dispatchers.Main) {
                            if (!isRecording) return@withContext
                            keep(answer.profile)
                            end()
                            state = State.Saved(this@Take.phrase)
                            onDone(this@Take.phrase)
                        }
                    }
                } catch (error: CancellationException) { throw error
                } catch (error: Exception) { withContext(Dispatchers.Main) { fail(if (error is CommandError) error.message else "Saving the phrase didn’t work (${error.message ?: error.javaClass.simpleName}).") } }
            }
        }

        override fun muted(reason: String) { scope.launch { fail(reason) } }

        private fun describe(samples: FloatArray): SoundPrint? = sounds.print(samples)?.takeIf { it.rows > 0 }

        private fun again(note: String) { scope.launch { attempts += 1; update { it.copy(isHearing = false, note = note) } } }
    }

    companion object {
        const val NEEDED = WakeTeacher.NEEDED
        /** Seconds a phrase may last. */
        private const val SHORTEST = 0.3
        private const val LONGEST = 2.2
    }
}
