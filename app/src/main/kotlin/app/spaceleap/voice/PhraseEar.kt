package app.spaceleap.voice

import android.content.Context
import android.speech.SpeechRecognizer
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Listens for a phrase for as long as it takes. Words are recognised only while somebody speaks, and only by the recogniser on this phone: nothing
 * heard here ever leaves it, and nothing is kept.
 */
class PhraseEar(private val context: Context, private val scope: CoroutineScope, private val events: Events) {
    interface Events {
        fun words(text: String, isFinal: Boolean)
        fun failed(reason: String)
    }

    private var work: Job? = null
    private var recogniser: SpeechRecognizer? = null
    private var troubles = 0
    val isOn get() = work?.isActive == true

    /** With a `guard`, only the user's voice is passed on. */
    fun start(language: String, phrases: List<String>, guard: VoiceGuard? = null) {
        if (isOn) return
        if (!Recognisers.hasOnDevice(context)) return events.failed("This phone can’t recognise speech by itself, and I don’t send what I hear while waiting.")
        troubles = 0
        val tag = language.ifEmpty { Locale.getDefault().toLanguageTag() }
        work = scope.launch(Dispatchers.IO) {
            try { PhraseMicrophone(scope).listen(object : PhraseMicrophone.Events { override suspend fun began(phrase: Phrase) { withContext(Dispatchers.Main) { recognise(phrase, tag, phrases, guard) } } }) }
            catch (_: IllegalStateException) { withContext(Dispatchers.Main) { events.failed("The microphone is in use.") } }
        }
    }

    fun stop() {
        work?.cancel()
        work = null
        recogniser?.destroy()
        recogniser = null
    }

    private fun recognise(phrase: Phrase, language: String, phrases: List<String>, guard: VoiceGuard?) {
        // One at a time. Whoever talks on and on isn't calling.
        if (recogniser != null) { phrase.sound.close(); return }
        fun pass(text: String, isFinal: Boolean) {
            if (guard == null) return events.words(text, isFinal)
            // The guard answers in turn, so the last words stay last. A phrase is short, so only a clearly different voice is turned away.
            scope.launch { val isOther = guard.judge(phrase).isClearlyOther; if (isOn && !(isOther && !isFinal)) events.words(if (isOther) "" else text, isFinal) }
        }
        recogniser = Recognisers.hear(context, phrase, isOnDevice = true, language, phrases, partial = { if (isOn) pass(it, false) }) { text, error ->
            recogniser = null
            if (!isOn) return@hear
            if (error == null) { troubles = 0; pass(text, true) } else if (++troubles >= 3) { stop(); events.failed("This phone’s recogniser doesn’t let me wait for a phrase ($error).") }
        }
    }
}
