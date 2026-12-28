package app.spaceleap.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.spaceleap.core.VoiceGate
import java.io.IOException
import java.util.Locale
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Listens for a phrase for as long as it takes. Checking for loudness runs all the time, which costs next to nothing. Words are recognised only
 * while somebody speaks, and only by the recogniser on this phone: nothing heard here ever leaves it, and nothing is kept.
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

    fun start(language: String, phrases: List<String>) {
        if (isOn) return
        if (!Recognisers.hasOnDevice(context)) return events.failed("This phone can’t recognise speech by itself, and I don’t send what I hear while waiting.")
        troubles = 0
        val tag = language.ifEmpty { Locale.getDefault().toLanguageTag() }
        work = scope.launch(Dispatchers.IO) {
            try { listen { sound -> withContext(Dispatchers.Main) { recognise(sound, tag, phrases) } } }
            catch (_: IllegalStateException) { withContext(Dispatchers.Main) { events.failed("The microphone is in use.") } }
        }
    }

    fun stop() {
        work?.cancel()
        work = null
        recogniser?.destroy()
        recogniser = null
    }

    /** Cuts what the microphone hears into phrases. Each is handed over as a stream that grows while it is spoken. */
    @SuppressLint("MissingPermission") // `Assistant` starts this only with the permission.
    private suspend fun listen(onPhrase: suspend (ParcelFileDescriptor) -> Unit) {
        val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE)
        val microphone = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        check(microphone.state == AudioRecord.STATE_INITIALIZED)
        val gate = VoiceGate()
        // The moment before speech is noticed belongs to it, or the first sound would be missing.
        val before = ArrayDeque<ByteArray>()
        var phrase: Channel<ByteArray>? = null
        try {
            microphone.startRecording()
            while (currentCoroutineContext().isActive) {
                val frame = ByteArray(FRAME * 2)
                if (microphone.read(frame, 0, frame.size) <= 0) throw IllegalStateException()
                val event = gate.hear(loudness(frame), FRAME.toDouble() / RATE)
                if (event == VoiceGate.Event.BEGAN) phrase = Channel<ByteArray>(Channel.UNLIMITED).also { new ->
                    before.forEach(new::trySend)
                    val (reading, writing) = ParcelFileDescriptor.createPipe()
                    // Written on its own, so a slow recogniser never holds up the microphone.
                    scope.launch(Dispatchers.IO) { ParcelFileDescriptor.AutoCloseOutputStream(writing).use { out -> try { for (part in new) out.write(part) } catch (_: IOException) { new.cancel() } } }
                    onPhrase(reading)
                }
                phrase?.trySend(frame)
                if (event == VoiceGate.Event.ENDED) { phrase?.close(); phrase = null }
                before.addLast(frame)
                if (before.size > BEFORE) before.removeFirst()
            }
        } finally {
            phrase?.close()
            microphone.release()
        }
    }

    private fun recognise(sound: ParcelFileDescriptor, language: String, phrases: List<String>) {
        // One at a time. Whoever talks on and on isn't calling.
        val current = if (recogniser == null) Recognisers.create(context, isOnDevice = true) else null
        if (current == null) { sound.close(); return }
        recogniser = current
        fun end() { if (recogniser === current) recogniser = null; current.destroy(); runCatching { sound.close() } }
        current.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(results: Bundle?) { results.text().takeIf(String::isNotBlank)?.let { if (isOn) events.words(it, false) } }
            override fun onResults(results: Bundle?) { end(); troubles = 0; if (isOn) events.words(results.text(), true) }
            override fun onError(error: Int) {
                end()
                if (!isOn) return
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) events.words("", true)
                else if (++troubles >= 3) { stop(); events.failed("This phone’s recogniser doesn’t let me wait for a phrase ($error).") }
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        current.startListening(Recognisers.request(context, language, phrases).apply {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, sound)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
        })
    }

    private fun loudness(frame: ByteArray): Double {
        var sum = 0.0
        for (at in frame.indices step 2) { val sample = ((frame[at + 1].toInt() shl 8) or (frame[at].toInt() and 0xFF)) / 32768.0; sum += sample * sample }
        return sqrt(sum / (frame.size / 2))
    }

    private companion object {
        const val RATE = 16_000
        /** 20 ms. */
        const val FRAME = 320
        /** Half a second. */
        const val BEFORE = 25
    }
}
