package app.spaceleap.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.SpeechRecognizer.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
        /** A finished phrase. */
        fun heard(text: String)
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
    private var restart: Job? = null

    fun start(language: String, prefersOnDevice: Boolean, names: List<String>) {
        if (isOn) return
        this.language = language.ifEmpty { Locale.getDefault().toLanguageTag() }
        this.names = names
        isOnDevice = prefersOnDevice && Recognisers.hasOnDevice(context)
        hasSwitched = false
        troubles = 0
        isOn = true
        listen()
    }

    fun stop() {
        isOn = false
        restart?.cancel()
        words = ""
        level = 0f
        recogniser?.destroy()
        recogniser = null
    }

    private fun listen(after: Long = 0) {
        restart?.cancel()
        restart = scope.launch {
            delay(after)
            if (!isOn) return@launch
            val current = recogniser ?: Recognisers.create(context, isOnDevice)?.also { recogniser = it; it.setRecognitionListener(Receiver(it)) }
            if (current == null) { if (!switch()) fail("This phone has no speech recogniser. Install “Speech Recognition & Synthesis” by Google."); return@launch }
            current.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, ArrayList(names.take(100)))
            })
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

    /** Belongs to one recogniser. Late calls from one that was replaced are ignored. */
    private inner class Receiver(private val owner: SpeechRecognizer) : RecognitionListener {
        private val isCurrent get() = isOn && recogniser === owner

        override fun onBeginningOfSpeech() { if (isCurrent) events.speechBegan() }
        override fun onRmsChanged(rmsdB: Float) { if (isCurrent) level = ((rmsdB + 2) / 12).coerceIn(0f, 1f) }
        override fun onPartialResults(results: Bundle?) { if (isCurrent) results.text().takeIf(String::isNotBlank)?.let { words = it } }

        override fun onResults(results: Bundle?) {
            if (!isCurrent) return
            // Some recognisers leave the final result empty when the last partial one was already right.
            val text = results.text().ifBlank { words }
            words = ""
            level = 0f
            troubles = 0
            if (text.isBlank()) { if (events.silence()) listen() } else { events.heard(text); if (isCurrent) listen() }
        }

        override fun onError(error: Int) {
            if (!isCurrent) return
            // What was heard so far still counts when the recogniser gives up on the ending.
            val heard = words
            words = ""
            level = 0f
            when (error) {
                ERROR_NO_MATCH, ERROR_SPEECH_TIMEOUT -> {
                    if (heard.isNotBlank()) { events.heard(heard); if (isCurrent) listen() } else if (events.silence()) listen()
                }
                ERROR_INSUFFICIENT_PERMISSIONS -> fail("I need the microphone. Allow it in Spaceleap’s settings.")
                ERROR_LANGUAGE_NOT_SUPPORTED, ERROR_LANGUAGE_UNAVAILABLE -> if (!switch()) fail("Your language isn’t available for speech on this phone.")
                ERROR_NETWORK, ERROR_NETWORK_TIMEOUT -> if (!switch()) fail("Speech needs a connection right now.")
                else -> {
                    // Busy, or its service went away. A fresh one usually works.
                    owner.destroy()
                    recogniser = null
                    if (++troubles <= 3) listen(after = 250L * troubles) else if (!switch()) fail("Speech recognition isn’t working right now ($error).")
                }
            }
        }

        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() { level = 0f }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
        private fun Bundle?.text() = this?.getStringArrayList(RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
    }
}
