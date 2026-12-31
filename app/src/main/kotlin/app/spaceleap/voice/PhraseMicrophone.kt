package app.spaceleap.voice

import android.annotation.SuppressLint
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import app.spaceleap.core.VoiceGate
import java.io.IOException
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Something being said. `sound` is a stream for a recogniser that grows while it is spoken, and `spoken` the same without the pauses. */
class Phrase(val sound: ParcelFileDescriptor, val microphone: PhraseMicrophone.Device) {
    private var samples = FloatArray(PhraseMicrophone.RATE)
    private var size = 0

    /** Up to five seconds of it, which is as much as the voice check needs. */
    @Synchronized fun spoken(): FloatArray = samples.copyOf(size)
    val seconds: Double @Synchronized get() = size / PhraseMicrophone.RATE.toDouble()

    @Synchronized internal fun add(frame: ByteArray) {
        val more = frame.size / 2
        if (size + more > PhraseMicrophone.RATE * 5) return
        if (size + more > samples.size) samples = samples.copyOf(samples.size * 2)
        for (i in 0 until more) samples[size + i] = PhraseMicrophone.sample(frame, i) / 32768f
        size += more
    }
}

/** Listens itself, and cuts what it hears into phrases. Checking for loudness runs all the time, which costs next to nothing. */
class PhraseMicrophone(private val scope: CoroutineScope, private val longest: Double = 15.0) {
    /** A voice sounds different on each microphone, so they are told apart. */
    data class Device(val id: String, val name: String)

    /** Called on the thread that reads the microphone, so nothing here may take long. */
    interface Events {
        fun level(rms: Double) = Unit
        suspend fun began(phrase: Phrase)
        fun grew(phrase: Phrase) = Unit
        fun ended(phrase: Phrase) = Unit
    }

    @Volatile private var mustEnd = false

    /** The speaker is done, so what is being said ends now instead of after a pause. */
    fun finishPhrase() { mustEnd = true }

    /** Goes on until its coroutine is cancelled. Throws when the microphone can't be used. */
    @SuppressLint("MissingPermission") // Whoever calls this has the permission.
    suspend fun listen(events: Events) {
        val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE)
        val microphone = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        check(microphone.state == AudioRecord.STATE_INITIALIZED)
        val gate = VoiceGate(longest = longest)
        // The moment before speech is noticed belongs to it, or the first sound would be missing.
        val before = ArrayDeque<ByteArray>()
        var phrase: Phrase? = null
        var stream: Channel<ByteArray>? = null
        mustEnd = false
        try {
            microphone.startRecording()
            while (currentCoroutineContext().isActive) {
                val frame = ByteArray(FRAME * 2)
                if (microphone.read(frame, 0, frame.size) <= 0) throw IllegalStateException()
                val level = loudness(frame)
                events.level(level)
                var event = gate.hear(level, FRAME.toDouble() / RATE)
                if (mustEnd) { mustEnd = false; if (phrase != null) { gate.end(); event = VoiceGate.Event.ENDED } }
                if (event == VoiceGate.Event.BEGAN) {
                    val (reading, writing) = ParcelFileDescriptor.createPipe()
                    val parts = Channel<ByteArray>(Channel.UNLIMITED)
                    before.forEach(parts::trySend)
                    // Written on its own, so a slow recogniser never holds up the microphone.
                    scope.launch(Dispatchers.IO) { ParcelFileDescriptor.AutoCloseOutputStream(writing).use { out -> try { for (part in parts) out.write(part) } catch (_: IOException) { parts.cancel() } } }
                    stream = parts
                    phrase = Phrase(reading, device(microphone.routedDevice)).also { new -> before.takeLast(3).forEach(new::add); events.began(new) }
                }
                phrase?.let { current ->
                    stream?.trySend(frame)
                    if (level > gate.quietLevel) { current.add(frame); events.grew(current) }
                    if (event == VoiceGate.Event.ENDED) { stream?.close(); stream = null; phrase = null; events.ended(current) }
                }
                before.addLast(frame)
                if (before.size > BEFORE) before.removeFirst()
            }
        } finally {
            stream?.close()
            microphone.release()
        }
    }

    private fun loudness(frame: ByteArray): Double {
        var sum = 0.0
        for (i in 0 until frame.size / 2) { val value = sample(frame, i) / 32768.0; sum += value * value }
        return sqrt(sum / (frame.size / 2))
    }

    companion object {
        const val RATE = 16_000
        /** 20 ms. */
        private const val FRAME = 320
        /** Half a second. */
        private const val BEFORE = 25

        internal fun sample(frame: ByteArray, at: Int) = (frame[at * 2 + 1].toInt() shl 8) or (frame[at * 2].toInt() and 0xFF)

        private fun device(info: AudioDeviceInfo?) = when (info?.type) {
            null, AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_TELEPHONY -> Device("phone", "This phone")
            else -> info.productName.toString().ifBlank { "Headset" }.let { Device("${info.type}:$it", it) }
        }
    }
}
