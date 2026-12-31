package app.spaceleap.voice

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.spaceleap.core.Script
import app.spaceleap.core.SpokenQueue
import java.util.Locale

/** Something that can read a text aloud. Everything is called on the main thread, and so is `finished`, also when speaking failed. */
interface VoiceEngine {
    fun say(text: String, language: Locale, speed: Float, finished: () -> Unit)
    fun stop()
    /** Quieter, while it isn't clear yet whether the user is cutting in. */
    fun soften(isOn: Boolean) = Unit
}

/** Reads replies aloud, one after the other, in the language they are written in. */
class Speaker(private val phone: VoiceEngine, private val natural: NaturalVoice, private val onQuiet: () -> Unit) {
    private val queue = SpokenQueue()
    private var current: VoiceEngine? = null
    private var turn = 0
    /** The text being read, and once it is over the last one, for recognising its echo. */
    var saying = ""
        private set
    var isSpeaking by mutableStateOf(false); private set
    private var endedAt = 0L
    /** The microphone may still bring the last words of it. */
    val hasJustSpoken get() = !isSpeaking && SystemClock.uptimeMillis() - endedAt < 2500

    private var language = ""
    private var speed = 1f

    /** `language` is the one the user speaks, for texts that could be either. */
    fun say(text: String, kind: SpokenQueue.Kind, language: String, speed: Float) {
        val plain = text.replace(markup, "").trim()
        if (plain.isEmpty()) return
        this.language = language
        this.speed = speed
        if (queue.add(plain, kind) == SpokenQueue.Next.NOW) read(plain)
    }

    private fun read(text: String) {
        current?.stop()
        turn += 1
        val id = turn
        saying = text
        isSpeaking = true
        val locale = languageOf(text)
        val engine = natural.takeIf { it.canSpeak(locale.language) } ?: phone
        current = engine
        engine.say(text, locale, speed) {
            if (id != turn) return@say
            isSpeaking = false
            current = null
            endedAt = SystemClock.uptimeMillis()
            queue.ended()?.let(::read) ?: onQuiet()
        }
    }

    /** Silence at once. */
    fun stop() {
        turn += 1
        queue.clear()
        current?.stop()
        current = null
        if (!isSpeaking) return
        isSpeaking = false
        endedAt = SystemClock.uptimeMillis()
        onQuiet()
    }

    fun soften(isOn: Boolean) { current?.soften(isOn) }

    /** Hindi, Gujarati and many others have letters of their own. With Latin letters it is the user's language when that uses them too, or English. */
    private fun languageOf(text: String): Locale {
        val usual = if (language.isEmpty()) Locale.getDefault() else Locale.forLanguageTag(language)
        val own = Script.of(text).language ?: return if (usual.language in ownLetters) Locale.forLanguageTag("en-IN") else usual
        // Marathi shares its letters with Hindi, and Urdu with Arabic.
        return if (usual.language == own || (own == "hi" && usual.language == "mr") || (own == "ar" && usual.language == "ur")) usual else Locale.forLanguageTag(if (own in Indian) "$own-IN" else own)
    }

    private companion object {
        val markup = Regex("[*_`#]+")
        val ownLetters = Script.entries.mapNotNull(Script::language).toSet() + setOf("mr", "ur")
        val Indian = setOf("hi", "bn", "pa", "gu", "or", "ta", "te", "kn", "ml")
    }
}

/** The voice that comes with the phone. */
class PhoneVoice(private val context: Context, private val onMain: (() -> Unit) -> Unit) : VoiceEngine {
    private var engine: TextToSpeech? = null
    private var isReady = false
    private var volume = 1f
    private var waiting: Pair<Int, () -> Unit>? = null
    private var id = 0

    override fun say(text: String, language: Locale, speed: Float, finished: () -> Unit) {
        id += 1
        val turn = id
        waiting = turn to finished
        engine?.let { if (isReady) return speak(it, text, language, speed, turn) else it.shutdown() }
        engine = TextToSpeech(context) { status -> onMain { isReady = status == TextToSpeech.SUCCESS; engine.let { if (isReady && it != null && turn == id) speak(it, text, language, speed, turn) else finish(turn) } } }
    }

    override fun stop() { id += 1; waiting = null; if (isReady) engine?.stop() }

    private fun speak(engine: TextToSpeech, text: String, language: Locale, speed: Float, turn: Int) {
        engine.language = language
        // The best one that needs no connection: what is read aloud may be private.
        engine.voices.orEmpty().filter { it.locale.language == language.language && !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .maxWithOrNull(compareBy<Voice> { it.locale.country == language.country }.thenBy(Voice::getQuality))?.let { engine.voice = it }
        engine.setSpeechRate(speed)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) = onMain { finish(id?.toIntOrNull()) }
            @Deprecated("Android still calls it") override fun onError(id: String?) = onMain { finish(id?.toIntOrNull()) }
        })
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume) }, "$turn") != TextToSpeech.SUCCESS) finish(turn)
    }

    private fun finish(turn: Int?) { waiting?.takeIf { it.first == turn }?.also { waiting = null }?.second?.invoke() }
}
