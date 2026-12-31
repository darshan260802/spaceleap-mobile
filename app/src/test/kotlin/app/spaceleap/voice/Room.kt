package app.spaceleap.voice

import android.media.AudioRecord
import android.os.Looper
import app.spaceleap.core.SoundPrint
import app.spaceleap.core.VoiceGate
import java.time.Duration
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAudioRecord

/** Stands in for a room with a microphone in it: tones for syllables, at the loudness a phone would give them, over a little noise. */
internal class Room(private val noise: Double = 35.0) {
    /** So many seconds of a tone at so many decibels. */
    class Sound(val seconds: Double, val hertz: Double = 0.0, val decibels: Double = 0.0)

    /** After the last sound it stays quiet. A `speed` of 20 plays a second in 50 ms. */
    fun play(sounds: List<Sound>, speed: Int = 20) = source(speed) { second ->
        var left = second
        sounds.firstOrNull { sound -> (left < sound.seconds).also { if (!it) left -= sound.seconds } }?.let { if (it.hertz == 0.0) 0.0 else VoiceGate.level(it.decibels) * 1.414 * sin(2 * PI * it.hertz * second) } ?: 0.0
    }

    /** Not even noise, as when Android withholds the microphone. */
    fun mute() = source(20, isMuted = true) { 0.0 }
    /** The microphone is taken away. */
    fun fail() = ShadowAudioRecord.setSourceProvider { object : ShadowAudioRecord.AudioRecordSource { override fun readInByteArray(data: ByteArray, offset: Int, size: Int, isBlocking: Boolean) = -3 } }

    private fun source(speed: Int, isMuted: Boolean = false, at: (Double) -> Double) {
        val random = Random(4)
        val hiss = if (isMuted) 0.0 else VoiceGate.level(noise) * 1.7
        // It is asked for the source at every read, and each recording starts from the beginning.
        val sources = Collections.synchronizedMap(IdentityHashMap<AudioRecord, ShadowAudioRecord.AudioRecordSource>())
        ShadowAudioRecord.setSourceProvider { microphone -> sources.getOrPut(microphone) {
            var sample = 0L
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInByteArray(data: ByteArray, offset: Int, size: Int, isBlocking: Boolean): Int {
                    Thread.sleep(size / 2 * 1000L / PhraseMicrophone.RATE / speed)
                    for (i in 0 until size / 2) {
                        val value = ((at(sample++ / PhraseMicrophone.RATE.toDouble()) + (random.nextDouble() * 2 - 1) * hiss) * 32768).toInt()
                        data[offset + i * 2] = value.toByte(); data[offset + i * 2 + 1] = (value shr 8).toByte()
                    }
                    return size
                }
            }
        } }
    }

    companion object {
        /** Two syllables, as in a phrase of two words. */
        fun phrase(first: Double = 400.0, second: Double = 900.0, decibels: Double = 60.0, pace: Double = 1.0) = listOf(Sound(0.35 * pace, first, decibels), Sound(0.4 * pace, second, decibels))
        fun pause(seconds: Double = 1.4) = listOf(Sound(seconds))

        /** Waits until something is so, and lets the main thread do its work meanwhile. */
        fun waitFor(what: String, state: () -> Any? = { "" }, isTrue: () -> Boolean) {
            val until = System.currentTimeMillis() + 20_000
            // The clock of the main thread stands still unless it is moved, and no time limit would ever pass.
            while (!isTrue()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2)); Thread.sleep(2); assertTrue("$what, ${state()}", System.currentTimeMillis() < until) }
        }
    }
}

/** Describes sound by its pitch instead of with the real model, whose native half exists on phones alone. */
internal object PitchModel : SoundModel {
    private const val HOP = 1280
    override fun print(samples: FloatArray): SoundPrint? {
        val rows = samples.size / HOP
        if (rows == 0) return null
        val loudest = (0 until rows).maxOf { row -> energy(samples, row) }
        return SoundPrint.of(FloatArray(rows * SoundPrint.SIZE).also { out ->
            for (row in 0 until rows) {
                if (energy(samples, row) < loudest * 0.05) { out[row * SoundPrint.SIZE + SoundPrint.SIZE - 1] = 1f; continue }
                for (band in 0 until SoundPrint.SIZE - 1) {
                    val turn = 2 * PI * (150 + band * 20) / PhraseMicrophone.RATE; var re = 0.0; var im = 0.0
                    for (i in 0 until HOP step 2) { val value = samples[row * HOP + i]; re += value * cos(turn * i); im += value * sin(turn * i) }
                    out[row * SoundPrint.SIZE + band] = (re * re + im * im).toFloat()
                }
            }
        }, FloatArray(SoundPrint.SIZE))
    }
    private fun energy(samples: FloatArray, row: Int): Double { var sum = 0.0; for (i in row * HOP until (row + 1) * HOP) sum += samples[i] * samples[i]; return sum }
}
