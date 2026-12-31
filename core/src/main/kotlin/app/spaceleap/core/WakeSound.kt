package app.spaceleap.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

/** How a stretch of sound sounds: a row of numbers for every 80 ms. Rows of like sounds point the same way. */
class SoundPrint(private val values: FloatArray) {
    val rows get() = values.size / SIZE

    /** 0 for the same sound, about 1 for unrelated ones. */
    internal fun distance(row: Int, other: SoundPrint, otherRow: Int): Double {
        var sum = 0.0
        for (i in 0 until SIZE) sum += values[row * SIZE + i] * other.values[otherRow * SIZE + i]
        return 1 - sum
    }

    internal fun encoded(): String = Base64.getEncoder().encodeToString(ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asFloatBuffer().put(values) }.array())

    companion object {
        const val SIZE = 96

        internal fun decoded(text: String) = SoundPrint(ByteBuffer.wrap(Base64.getDecoder().decode(text)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { FloatArray(it.remaining()).also(it::get) })

        /** `raw` comes from the model. What all sounds share is taken out, which leaves what tells them apart. */
        fun of(raw: FloatArray, common: FloatArray): SoundPrint {
            val out = FloatArray(raw.size)
            for (row in 0 until raw.size / SIZE) {
                var length = 0.0
                for (i in 0 until SIZE) { val value = raw[row * SIZE + i] - common[i]; out[row * SIZE + i] = value; length += value * value }
                length = sqrt(length).coerceAtLeast(1e-9)
                for (i in 0 until SIZE) out[row * SIZE + i] = (out[row * SIZE + i] / length).toFloat()
            }
            return SoundPrint(out)
        }

        /** The same loudness for a whisper and a shout, in the units the model was trained on. */
        fun levelled(samples: FloatArray): FloatArray {
            val frame = 320
            val levels = DoubleArray(samples.size / frame) { at -> var sum = 0.0; for (i in at * frame until (at + 1) * frame) sum += samples[i] * samples[i]; sum / frame }
            if (levels.isEmpty()) return samples
            val loud = levels.sorted().let { sorted -> sorted.drop((sorted.size - 1) * 7 / 10) }.average()
            val gain = (0.06 * 32768 / sqrt(loud.coerceAtLeast(1e-12))).toFloat()
            return FloatArray(samples.size) { samples[it] * gain }
        }
    }
}

/**
 * The user's wake phrase as sound. Nothing is written down as words, so it works for any language and any name, and without a speech recogniser.
 * Of the Mac app's kind of phrase it needs three examples.
 */
@Serializable class WakeProfile(private val takes: List<String>,
    /** How different the examples were from each other. */
    private val spread: Double) {
    private val prints by lazy { takes.map(SoundPrint::decoded) }
    /**
     * Measured with 1,818 recordings of 387 people and an hour of other speech: 97 of 100 are found, and it opens wrongly once in five hours of talk.
     * A wider limit finds one or two more, but then acts on what it overhears far more often.
     */
    private val limit get() = (spread + 0.10).coerceIn(0.24, 0.32)

    /** How long the phrase takes, at the slowest of the examples. */
    val seconds get() = prints.maxOf { (it.rows - 1) * 0.08 + 0.775 } - WakeSound.BEFORE - WakeSound.AFTER

    /** Whether the phrase was said somewhere in `heard`. Two of the three examples have to agree. */
    fun isIn(heard: SoundPrint) = distance(heard) < limit
    internal fun distance(heard: SoundPrint) = prints.map { WakeSound.distance(it, heard) }.sorted()[1]
}

object WakeSound {
    /** Seconds of sound that are looked at together, and how often. */
    const val SPAN = 2.4
    const val EVERY = 0.32
    /** What belongs to an example besides the phrase: the quiet before it, and a breath after it. */
    const val BEFORE = 0.5
    const val AFTER = 0.12

    /** The best fit of the whole example anywhere in `heard`, which may be said up to twice as fast or slower. */
    internal fun distance(example: SoundPrint, heard: SoundPrint): Double {
        val n = heard.rows
        if (n == 0 || example.rows == 0) return 1.0
        var row = DoubleArray(n) { example.distance(0, heard, it) }
        for (i in 1 until example.rows) {
            val before = row
            row = DoubleArray(n) { j ->
                var least = before[j]
                if (j > 0) least = minOf(least, before[j - 1])
                if (j > 1) least = minOf(least, before[j - 2])
                least + example.distance(i, heard, j)
            }
        }
        return row.min() / example.rows
    }
}

/** Collects examples until three of them sound like the same phrase. One that went wrong, even the first, is outvoted by the others. */
class WakeTeacher {
    /** `example` holds the phrase, and `around` the same with more of the sound before and after it. */
    class Take(val example: SoundPrint, val around: SoundPrint)

    sealed interface Answer {
        /** So many examples agree now. */
        data class Counted(val count: Int) : Answer
        /** It didn't sound like the ones before. */
        data object Different : Answer
        data class Learned(val profile: WakeProfile) : Answer
    }

    private val takes = mutableListOf<Take>()
    private var count = 0

    fun offer(take: Take): Answer {
        takes += take
        if (takes.size > 6) takes.removeFirst()
        val group = largestGroup()
        val isNews = group.size > count
        count = group.size
        if (group.size >= NEEDED) return Answer.Learned(profile(group.take(NEEDED)))
        return if (isNews) Answer.Counted(count) else Answer.Different
    }

    /** The most examples that all agree with each other. There are never more than six, so all of them can be tried. */
    private fun largestGroup(): List<Take> = (1 until (1 shl takes.size)).map { mask -> takes.filterIndexed { index, _ -> mask shr index and 1 == 1 } }
        .filter { it.size <= NEEDED && pairs(it).all { (a, b) -> apart(a, b) < SAME } }.maxWith(compareBy<List<Take>> { it.size }.thenBy { group -> group.sumOf(takes::indexOf) })

    private fun profile(group: List<Take>) = WakeProfile(group.map { it.example.encoded() }, pairs(group).map { (a, b) -> apart(a, b) }.average())
    private fun pairs(group: List<Take>) = group.indices.flatMap { a -> (a + 1 until group.size).map { group[a] to group[it] } }
    private fun apart(a: Take, b: Take) = (WakeSound.distance(a.example, b.around) + WakeSound.distance(b.example, a.around)) / 2

    companion object {
        const val NEEDED = 3
        /** How far apart two examples of one phrase may be. */
        private const val SAME = 0.42
    }
}
