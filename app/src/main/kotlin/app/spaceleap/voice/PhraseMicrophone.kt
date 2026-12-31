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
import kotlinx.coroutines.delay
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

/** The microphone couldn't be used. The message is for the user. */
class MicrophoneError(override val message: String) : IOException(message)

/** Listens itself, and cuts what it hears into phrases. Checking for loudness runs all the time, which costs next to nothing. */
class PhraseMicrophone(private val scope: CoroutineScope, private val longest: Double = 15.0) {
    /** A voice sounds different on each microphone, so they are told apart. */
    data class Device(val id: String, val name: String)

    /** Called on the thread that reads the microphone, so nothing here may take long. */
    interface Events {
        /** Every 20 ms, whether anybody speaks or not, before anything else is told about them. */
        fun sound(frame: ByteArray, rms: Double) = Unit
        suspend fun began(phrase: Phrase)
        fun grew(phrase: Phrase) = Unit
        fun ended(phrase: Phrase) = Unit
        /** Android has given nothing but perfect silence for a while, which no real microphone does. `reason` is for the user. */
        fun muted(reason: String) = Unit
    }

    @Volatile private var mustEnd = false

    /** The speaker is done, so what is being said ends now instead of after a pause. */
    fun finishPhrase() { mustEnd = true }

    /** Goes on until its coroutine is cancelled. Throws `MicrophoneError` when the microphone can't be used. */
    suspend fun listen(events: Events) {
        val microphone = open()
        val gate = VoiceGate(longest = longest)
        // The moment before speech is noticed belongs to it, or the first sound would be missing.
        val before = ArrayDeque<ByteArray>()
        var phrase: Phrase? = null
        var stream: Channel<ByteArray>? = null
        var mutedFor = 0
        mustEnd = false
        try {
            while (currentCoroutineContext().isActive) {
                val frame = ByteArray(FRAME * 2)
                if (microphone.read(frame, 0, frame.size) <= 0) throw MicrophoneError("The microphone stopped. Try again in a moment.")
                val level = loudness(frame)
                events.sound(frame, level)
                mutedFor = if (level == 0.0) mutedFor + 1 else 0
                if (mutedFor == MUTED) events.muted(whyMuted(microphone))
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

    /** Whoever used the microphone last may need a moment to let go of it, so it is tried a few times. */
    @SuppressLint("MissingPermission") // Whoever calls this has the permission.
    private suspend fun open(): AudioRecord {
        val size = maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE)
        repeat(4) { attempt ->
            if (attempt > 0) delay(250L * attempt)
            val microphone = try { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size) } catch (_: SecurityException) { throw MicrophoneError(NOT_ALLOWED) }
            if (microphone.state == AudioRecord.STATE_INITIALIZED) {
                try { microphone.startRecording() } catch (_: IllegalStateException) { }
                if (microphone.recordingState == AudioRecord.RECORDSTATE_RECORDING) return microphone
            }
            microphone.release()
        }
        throw MicrophoneError("The microphone didn’t start. Another app may be using it, or a call is going on.")
    }

    /** Not every phone can say who has the microphone, and asking mustn't replace the reason with another problem. */
    private fun whyMuted(microphone: AudioRecord) = if (runCatching { microphone.activeRecordingConfiguration?.isClientSilenced }.getOrNull() == true) "Another app is using the microphone, so Android gives me only silence. Close it and try again."
        else "Android gives me only silence. Check that “Microphone access” is on in Quick Settings, and that Spaceleap may use the microphone."

    companion object {
        /** A phrase that was already heard, for a recogniser. */
        internal fun phrase(scope: CoroutineScope, samples: FloatArray, microphone: Device): Phrase {
            val (reading, writing) = ParcelFileDescriptor.createPipe()
            val bytes = ByteArray(samples.size * 2) { at -> ((samples[at / 2] * 32768).toInt() shr (at % 2 * 8)).toByte() }
            scope.launch(Dispatchers.IO) { ParcelFileDescriptor.AutoCloseOutputStream(writing).use { out -> try { out.write(bytes) } catch (_: IOException) { } } }
            return Phrase(reading, microphone)
        }

        const val RATE = 16_000
        const val NOT_ALLOWED = "Allow the microphone for Spaceleap first."
        /** 20 ms. */
        const val FRAME = 320
        /** Half a second. */
        private const val BEFORE = 25
        /** Three seconds of nothing at all. */
        private const val MUTED = 150

        internal fun sample(frame: ByteArray, at: Int) = (frame[at * 2 + 1].toInt() shl 8) or (frame[at * 2].toInt() and 0xFF)

        private fun loudness(frame: ByteArray): Double {
            var sum = 0.0
            for (i in 0 until frame.size / 2) { val value = sample(frame, i) / 32768.0; sum += value * value }
            return sqrt(sum / (frame.size / 2))
        }

        private fun device(info: AudioDeviceInfo?) = when (info?.type) {
            null, AudioDeviceInfo.TYPE_BUILTIN_MIC, AudioDeviceInfo.TYPE_TELEPHONY -> Device("phone", "This phone")
            else -> info.productName.toString().ifBlank { "Headset" }.let { Device("${info.type}:$it", it) }
        }
    }
}

/** The last few seconds of what the microphone heard. Written by the thread that reads the microphone, and read by others. */
internal class SoundTape(seconds: Double) {
    private val samples = FloatArray((seconds * PhraseMicrophone.RATE).toInt())
    /** How much was ever heard, in samples. Places on the tape are counted the same way. */
    var length = 0L
        @Synchronized get
        @Synchronized private set

    @Synchronized fun add(frame: ByteArray) { for (i in 0 until frame.size / 2) samples[((length + i) % samples.size).toInt()] = PhraseMicrophone.sample(frame, i) / 32768f; length += frame.size / 2 }

    /** What was heard between two places. Whatever is no longer on the tape, or not yet, is left out. */
    @Synchronized fun between(from: Long, to: Long): FloatArray {
        val start = maxOf(from, length - samples.size, 0); val end = minOf(to, length)
        return FloatArray((end - start).coerceAtLeast(0).toInt()) { samples[((start + it) % samples.size).toInt()] }
    }
    fun last(seconds: Double) = between(length - (seconds * PhraseMicrophone.RATE).toLong(), length)
}
