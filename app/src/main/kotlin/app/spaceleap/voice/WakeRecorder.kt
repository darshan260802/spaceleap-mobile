package app.spaceleap.voice

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.spaceleap.core.WakePhrase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Records the wake phrase three times and remembers how the recogniser writes it, so an accent or a made-up name works. It listens exactly the
 * way waiting for the phrase does, so a phrase that was recorded is also proof that this phone can be woken by it.
 */
class WakeRecorder(context: Context, private val scope: CoroutineScope) {
    sealed interface State {
        data object Idle : State
        data class Listening(val heard: List<String>) : State
        data class Failed(val reason: String) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set
    private var onDone: (phrase: String, heard: List<String>) -> Unit = { _, _ -> }
    private var limit: Job? = null
    private val ear = PhraseEar(context, scope, object : PhraseEar.Events {
        override fun words(text: String, isFinal: Boolean) { if (isFinal) heard(text.trim(' ', '.', ',', '!', '?')) }
        override fun failed(reason: String) = fail(reason)
    })

    val isRecording get() = state is State.Listening

    fun start(language: String, onDone: (phrase: String, heard: List<String>) -> Unit) {
        this.onDone = onDone
        state = State.Listening(emptyList())
        waitForNext()
        ear.start(language, emptyList())
    }

    fun cancel() {
        limit?.cancel()
        ear.stop()
        if (isRecording) state = State.Idle
    }

    private fun heard(text: String) {
        val before = (state as? State.Listening)?.heard ?: return
        if (text.isEmpty()) return
        WakePhrase.problem(text)?.let { return fail(it) }
        val all = before + text
        if (all.size < NEEDED) { state = State.Listening(all); return waitForNext() }
        cancel()
        // The way it was heard most often is the one shown.
        onDone(all.groupBy(String::lowercase).maxBy { it.value.size }.value.first(), all.distinct())
    }

    private fun waitForNext() {
        limit?.cancel()
        limit = scope.launch { delay(15_000); fail("I couldn’t make out a phrase. Try again somewhere quieter, a little closer to the phone.") }
    }

    private fun fail(reason: String) {
        limit?.cancel()
        ear.stop()
        state = State.Failed(reason)
    }

    companion object { const val NEEDED = 3 }
}
