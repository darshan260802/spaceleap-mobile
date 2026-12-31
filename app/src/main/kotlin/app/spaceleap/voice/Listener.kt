package app.spaceleap.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.SpeechRecognizer.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.spaceleap.core.SpeakerCheck
import app.spaceleap.core.SpokenTidy
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Listens phrase after phrase until told to stop. Android's recogniser hears one phrase at a time, so a new one starts after each.
 * Everything here runs on the main thread, as the recogniser requires.
 */
class Listener(private val context: Context, private val scope: CoroutineScope, private val events: Events) {
    interface Events {
        fun speechBegan()
        /** The words so far, while they are being said. */
        fun hearing(text: String)
        /** A finished phrase. `quietSince` is when the speaker stopped, by the uptime clock. `voice` is null when nobody checks whose it is. */
        fun heard(text: String, quietSince: Long, voice: SpeakerCheck.Result?)
        /** Only "umm". Whoever says that is still thinking. */
        fun hesitated()
        /** Nobody spoke for a while. Returns whether to go on listening. */
        fun silence(): Boolean
        fun failed(reason: String)
    }

    var isOn by mutableStateOf(false)
        private set
    /** What is being said right now. */
    var words by mutableStateOf("")
        private set
    /** Loudness, 0 to 1. */
    var level by mutableFloatStateOf(0f)
        private set

    private var recogniser: SpeechRecognizer? = null
    private var isOnDevice = false
    private var hasSwitched = false
    private var language = ""
    private var names: List<String> = emptyList()
    private var troubles = 0
    private var quietSince = 0L
    private var restart: Job? = null

    private var guarded: GuardedEar? = null

    /** With a `guard`, each phrase comes with whose voice it is in. */
    fun start(language: String, prefersOnDevice: Boolean, names: List<String>, guard: VoiceGuard? = null) {
        if (isOn) return
        this.language = language.ifEmpty { Locale.getDefault().toLanguageTag() }
        this.names = names
        if (guard != null) {
            isOn = true
            guarded = GuardedEar(context, scope, guard, Whose()).also { it.start(this.language, names) }
            return
        }
        isOnDevice = prefersOnDevice && Recognisers.hasOnDevice(context)
        hasSwitched = false
        troubles = 0
        isOn = true
        listen()
    }

    fun stop() {
        isOn = false
        guarded?.also { guarded = null }?.stop()
        restart?.cancel()
        words = ""
        level = 0f
        recogniser?.destroy()
        recogniser = null
    }

    /** The user is done, so there is no need to wait for a pause. Returns whether words are on their way. */
    fun finish(): Boolean {
        guarded?.let { return it.finish() }
        quietSince = SystemClock.uptimeMillis()
        recogniser?.stopListening()
        return words.isNotEmpty()
    }

    private fun listen(after: Long = 0) {
        restart?.cancel()
        restart = scope.launch {
            delay(after)
            if (!isOn) return@launch
            val current = recogniser ?: Recognisers.create(context, isOnDevice)?.also { recogniser = it; it.setRecognitionListener(Receiver(it)) }
            if (current == null) { if (!switch()) fail("This phone has no speech recogniser. Install “Speech Recognition & Synthesis” by Google."); return@launch }
            quietSince = 0
            current.startListening(Recognisers.request(context, language, names))
        }
    }

    /** Once per start, tries the other kind of recogniser: on this phone, or Google's. */
    private fun switch(): Boolean {
        if (hasSwitched || (!isOnDevice && !Recognisers.hasOnDevice(context))) return false
        hasSwitched = true
        isOnDevice = !isOnDevice
        recogniser?.destroy()
        recogniser = null
        listen()
        return true
    }

    private fun fail(reason: String) { stop(); events.failed(reason) }

    private inner class Whose : GuardedEar.Events {
        override fun level(value: Float) { if (isOn) level = value }
        override fun speechBegan() { if (isOn) events.speechBegan() }
        override fun hearing(text: String) { if (isOn && text != words) { words = text; events.hearing(text) } }
        override fun phrase(text: String, quietSince: Long, voice: SpeakerCheck.Result) {
            if (!isOn) return
            val tidy = SpokenTidy.tidy(text)
            words = ""
            if (tidy.isNotBlank()) events.heard(tidy, quietSince, voice) else if (text.isNotBlank() && !voice.isClearlyOther) events.hesitated()
        }
        override fun silence() = isOn && events.silence()
        override fun failed(reason: String) = fail(reason)
    }

    /** Belongs to one recogniser. Late calls from one that was replaced are ignored. */
    private inner class Receiver(private val owner: SpeechRecognizer) : RecognitionListener {
        private val isCurrent get() = isOn && recogniser === owner

        override fun onBeginningOfSpeech() { if (isCurrent) events.speechBegan() }
        override fun onRmsChanged(rmsdB: Float) { if (isCurrent) level = ((rmsdB + 2) / 12).coerceIn(0f, 1f) }
        override fun onPartialResults(results: Bundle?) {
            val text = results.text()
            if (isCurrent && text.isNotBlank() && text != words) { words = text; events.hearing(text) }
        }
        override fun onEndOfSpeech() { if (isCurrent) { level = 0f; if (quietSince == 0L) quietSince = SystemClock.uptimeMillis() } }

        override fun onResults(results: Bundle?) {
            if (!isCurrent) return
            troubles = 0
            // Some recognisers leave the final result empty when the last partial one was already right.
            phrase(results.text().ifBlank { words })
        }

        override fun onError(error: Int) {
            if (!isCurrent) return
            when (error) {
                // What was heard so far still counts when the recogniser gives up on the ending.
                ERROR_NO_MATCH, ERROR_SPEECH_TIMEOUT -> phrase(words)
                ERROR_INSUFFICIENT_PERMISSIONS -> fail("I need the microphone. Allow it in Spaceleap’s settings.")
                ERROR_LANGUAGE_NOT_SUPPORTED, ERROR_LANGUAGE_UNAVAILABLE -> if (!switch()) fail("Your language isn’t available for speech on this phone.")
                ERROR_NETWORK, ERROR_NETWORK_TIMEOUT -> if (!switch()) fail("Speech needs a connection right now.")
                else -> {
                    // Busy, or its service went away. A fresh one usually works.
                    owner.destroy()
                    recogniser = null
                    words = ""
                    level = 0f
                    if (++troubles <= 3) listen(after = 250L * troubles) else if (!switch()) fail("Speech recognition isn’t working right now ($error).")
                }
            }
        }

        private fun phrase(said: String) {
            val since = if (quietSince == 0L) SystemClock.uptimeMillis() else quietSince
            val text = SpokenTidy.tidy(said)
            words = ""
            level = 0f
            when {
                text.isNotBlank() -> events.heard(text, since, voice = null)
                said.isNotBlank() -> events.hesitated()
                !events.silence() -> return
            }
            // Whatever those words led to may have ended it.
            if (isCurrent) listen()
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }
}

internal fun Bundle?.text() = this?.getStringArrayList(RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
