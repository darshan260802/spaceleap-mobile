package app.spaceleap.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Reads replies aloud. `finished` is called on the main thread, also when speaking failed. */
class Speaker(private val context: Context, private val onMain: (() -> Unit) -> Unit) {
    private var engine: TextToSpeech? = null
    private var isReady = false
    private var waiting: (() -> Unit)? = null

    fun say(text: String, language: String, finished: () -> Unit) {
        stop()
        waiting = finished
        val voice = engine
        if (voice != null && isReady) return speak(voice, text, language)
        engine = TextToSpeech(context) { status -> onMain { isReady = status == TextToSpeech.SUCCESS; engine.let { if (isReady && it != null) speak(it, text, language) else finish() } } }
    }

    fun stop() { engine?.stop(); waiting = null }

    private fun speak(voice: TextToSpeech, text: String, language: String) {
        voice.language = if (language.isEmpty()) Locale.getDefault() else Locale.forLanguageTag(language)
        voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = onMain(::finish)
            @Deprecated("Android still calls it") override fun onError(id: String?) = onMain(::finish)
        })
        if (voice.speak(text, TextToSpeech.QUEUE_FLUSH, null, "reply") != TextToSpeech.SUCCESS) finish()
    }

    private fun finish() { waiting?.also { waiting = null }?.invoke() }
}
