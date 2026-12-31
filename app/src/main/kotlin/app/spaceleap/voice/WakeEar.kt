package app.spaceleap.voice

import app.spaceleap.core.CommandError
import app.spaceleap.core.WakeProfile
import app.spaceleap.core.WakeSound
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Waits for the phrase for as long as it takes. It is recognised by its sound, on this phone, so no speech recogniser is involved, nothing heard here
 * ever leaves the phone, and nothing is kept.
 */
class WakeEar(private val scope: CoroutineScope, private val sounds: SoundModel, private val events: Events) {
    interface Events {
        /** The phrase was said just now. */
        fun called()
        /** Whoever said it has finished. When they said more than the phrase, `more` holds it, beginning with the phrase and nothing before it. */
        fun finished(more: Phrase?)
        /** `isForGood` when trying again later is of no use. */
        fun failed(reason: String, isForGood: Boolean)
    }

    private var work: Job? = null
    val isOn get() = work?.isActive == true
    /** One look at a time, in order. */
    private val thread: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)

    /** With a `guard`, only the user's voice counts. */
    fun start(profile: WakeProfile, guard: VoiceGuard?) {
        if (isOn) return
        work = scope.launch(Dispatchers.IO) {
            // Everything belongs to this wait and ends with it, so a late answer never reaches the next one.
            try { coroutineScope { PhraseMicrophone(scope).listen(Watch(this, profile, guard)) } }
            catch (error: MicrophoneError) { withContext(Dispatchers.Main) { stop(); events.failed(error.message, isForGood = false) } }
        }
    }

    fun stop() { work?.cancel(); work = null }

    private inner class Watch(private val wait: CoroutineScope, private val profile: WakeProfile, private val guard: VoiceGuard?) : PhraseMicrophone.Events {
        /** Long enough for the longest phrase the microphone gives. */
        private val tape = SoundTape(18.0)
        private var current: Phrase? = null
        private var lookedAt = 0L
        private val looks = AtomicInteger()
        /** What the user called with. Null until then. */
        @Volatile private var called: Phrase? = null
        /** Where the call begins on the tape. What was said before it is nobody's business. */
        @Volatile private var calledFrom = 0L
        /** Speech heard after that. */
        @Volatile private var after = 0

        override fun sound(frame: ByteArray, rms: Double) {
            tape.add(frame)
            val phrase = current ?: return
            if (called == null && tape.length - lookedAt >= WakeSound.EVERY * PhraseMicrophone.RATE && looks.get() < 2) look(phrase)
        }

        override suspend fun began(phrase: Phrase) {
            // Waiting needs no recogniser, so nothing reads this.
            phrase.sound.close()
            current = phrase
            lookedAt = tape.length
        }
        override fun grew(phrase: Phrase) { if (called === phrase) after += 1 }

        override fun ended(phrase: Phrase) {
            current = null
            if (called == null) look(phrase)
            val end = tape.length
            wait.launch(thread) {
                if (called !== phrase) return@launch
                // A breath or the end of the last word is no request.
                val more = if (after * PhraseMicrophone.FRAME > 0.35 * PhraseMicrophone.RATE) PhraseMicrophone.phrase(scope, tape.between(calledFrom, end), phrase.microphone) else null
                withContext(Dispatchers.Main) { events.finished(more) }
            }
        }

        private fun look(phrase: Phrase) {
            lookedAt = tape.length
            val heard = tape.last(WakeSound.SPAN)
            val from = tape.length - ((profile.seconds + WakeSound.EVERY + 0.3) * PhraseMicrophone.RATE).toLong()
            looks.incrementAndGet()
            wait.launch(thread) {
                try {
                    if (called != null || sounds.print(heard)?.let(profile::isIn) != true) return@launch
                    // A phrase is short, so only a clearly different voice is turned away.
                    if (guard?.judge(phrase)?.isClearlyOther == true) return@launch
                    calledFrom = from
                    called = phrase
                    withContext(Dispatchers.Main) { events.called() }
                } catch (error: CommandError) { withContext(Dispatchers.Main) { stop(); events.failed(error.message, isForGood = true) }
                } finally { looks.decrementAndGet() }
            }
        }
    }
}
