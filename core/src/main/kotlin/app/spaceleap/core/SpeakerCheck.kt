package app.spaceleap.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.Serializable

/**
 * Whether a voice is the user's. Measured on 29 speakers of LibriSpeech in separate recordings, balanced: with two seconds of speech nobody was
 * mistaken, with one second 3.5% of the user's phrases were turned away and 0.3% of the others' let in.
 */
object SpeakerCheck {
    /** `UNCLEAR` when too little was said to tell. */
    enum class Verdict { UNCLEAR, USER, SURE, STRANGER }

    /** `isDoubtful` is close to the user's voice, but not close enough to act on. */
    data class Result(val verdict: Verdict, val isDoubtful: Boolean = false) {
        val isClearlyOther get() = verdict == Verdict.STRANGER && !isDoubtful
        val isUser get() = verdict == Verdict.USER || verdict == Verdict.SURE
    }

    /** How alike a voice must be. A cold, another room or sitting further away make a voice less like itself. `slack` is for a voice learned on this microphone. */
    enum class Strictness(internal val slack: Double, internal val ease: Double) { RELAXED(0.34, 0.12), BALANCED(0.26, 0.06), STRICT(0.18, 0.0) }

    /** Seconds of speech, and the least likeness accepted for it. Short words carry little of a voice. */
    private val limits = listOf(0.4 to 0.3, 0.5 to 0.34, 0.8 to 0.42, 1.0 to 0.44, 1.5 to 0.46, 2.0 to 0.48, 3.0 to 0.5)
    /** How much less alike a short phrase is to the learned voice than one of two seconds. */
    private val shortness = listOf(0.4 to 0.32, 0.5 to 0.28, 0.8 to 0.17, 1.0 to 0.12, 1.5 to 0.06, 2.0 to 0.0, 3.0 to -0.03)
    private const val DOUBT = 0.08

    /**
     * `own` is how alike the user's own sentences were on this microphone, or null for one the voice wasn't learned on. A headset colours every voice
     * the same way, so a limit that hangs from the user's own likeness works on each.
     */
    fun judge(likeness: Double, seconds: Double, own: Double?, strictness: Strictness): Result {
        if (seconds < limits[0].first) return Result(Verdict.UNCLEAR)
        val limit = if (own == null) at(seconds, limits) - strictness.ease else max(at(seconds, limits) - 0.12, own - strictness.slack - at(seconds, shortness))
        return when {
            likeness < limit -> Result(Verdict.STRANGER, isDoubtful = likeness >= limit - DOUBT)
            likeness >= limit + DOUBT && seconds >= 0.8 -> Result(Verdict.SURE)
            else -> Result(Verdict.USER)
        }
    }

    /** Between two entries, a value in proportion. Beyond the ends, the last one. */
    private fun at(seconds: Double, table: List<Pair<Double, Double>>): Double {
        val next = table.indexOfFirst { it.first >= seconds }
        if (next < 0) return table.last().second
        if (next == 0) return table[0].second
        val (from, low) = table[next - 1]; val (to, high) = table[next]
        return low + (high - low) * (seconds - from) / (to - from)
    }
}

/**
 * Decides whether a "stop" is obeyed when only the user's voice should count.
 *
 * One short word says too little about a voice, and a shouted one sounds unlike the calm voice that was learned. Going on against somebody's will is
 * far worse than stopping once too often, so only a voice that is clearly somebody else's is turned away, and only the first time.
 */
class Stopping {
    private var refused: Long? = null

    /** `isEcho` when it may be the reply being read aloud that said it. `at` is in milliseconds. */
    fun counts(text: String, voice: SpeakerCheck.Result, isEcho: Boolean = false, at: Long): Boolean {
        val isInsisting = VoiceIntent.stopWords(text) >= 2 || refused?.let { at - it <= REACH } == true
        val isObeyed = voice.isUser || isInsisting || (!voice.isClearlyOther && !isEcho)
        refused = if (isObeyed) null else at
        return isObeyed
    }

    private companion object { const val REACH = 12_000L }
}

/** What is remembered about the user's voice: numbers only, never a recording. One sample for each microphone, because a voice sounds different on each. */
@Serializable data class VoiceProfile(val samples: List<Sample> = emptyList(),
    /** Which recogniser took the sound when the voice was learned: the phone's own, or Google's. */
    val isOnDevice: Boolean = true) {
    /** `own` is how alike the user's own sentences were. */
    @Serializable data class Sample(val device: String, val name: String, val print: List<Float>, val own: Double, val created: Long)

    /** A new sample takes the place of the one from the same microphone. */
    fun adding(sample: Sample) = copy(samples = samples.filter { it.device != sample.device } + sample)
    fun without(device: String) = copy(samples = samples.filter { it.device != device })

    /** `print` describes who spoke for `seconds` on `device`. Null when there was too little sound to describe. */
    fun judge(print: FloatArray?, seconds: Double, device: String, strictness: SpeakerCheck.Strictness): SpeakerCheck.Result {
        if (print == null || samples.isEmpty()) return SpeakerCheck.Result(SpeakerCheck.Verdict.UNCLEAR)
        val known = samples.firstOrNull { it.device == device }
        // On a microphone it hasn't been taught on, the closest of the others has to do.
        val likeness = (if (known != null) listOf(known) else samples).maxOf { VoicePrints.likeness(it.print.toFloatArray(), print) }
        return SpeakerCheck.judge(likeness, seconds, known?.own, strictness)
    }

    companion object {
        /**
         * Learns from sentences read aloud. `describe` turns samples into a print. Throws in words for the user when they were too short or didn't
         * sound like one person.
         */
        fun learn(takes: List<FloatArray>, device: String, name: String, now: Long, describe: (FloatArray) -> FloatArray?): Sample {
            val prints = takes.map { describe(it) ?: throw CommandError("I couldn’t hear enough. Please try again.") }
            // Each sentence, two seconds at a time, against the other sentences. That is what listening will be like.
            val alike = takes.flatMapIndexed { index, take ->
                val others = VoicePrints.sum(prints.filterIndexed { other, _ -> other != index })
                val span = 2 * VoiceFeatures.RATE
                (0..max(0, take.size - span) step VoiceFeatures.RATE * 3 / 4).mapNotNull { start -> describe(take.copyOfRange(start, minOf(take.size, start + span)))?.let { VoicePrints.likeness(it, others) } }
            }
            val least = prints.indices.flatMap { one -> (one + 1 until prints.size).map { VoicePrints.likeness(prints[one], prints[it]) } }.min()
            // Otherwise there was noise, or somebody else speaking.
            if (alike.isEmpty() || least < 0.45) throw CommandError("That didn’t sound the same each time. Please try again somewhere quieter.")
            return Sample(device, name, VoicePrints.sum(prints).toList(), alike.average(), now)
        }
    }
}

object VoicePrints {
    /** 1 for the same voice, around 0 for unrelated ones. */
    fun likeness(a: FloatArray, b: FloatArray): Double { var sum = 0.0; for (i in a.indices) sum += a[i] * b[i]; return sum }

    fun unit(values: FloatArray): FloatArray { val length = sqrt(likeness(values, values)).toFloat(); return if (length > 0) FloatArray(values.size) { values[it] / length } else values }

    internal fun sum(prints: List<FloatArray>) = unit(FloatArray(prints[0].size) { place -> prints.sumOf { it[place].toDouble() }.toFloat() })
}

/** Log mel energies computed the way Kaldi does, because that is what the voice model was trained on. */
object VoiceFeatures {
    const val RATE = 16_000
    const val BINS = 80
    private const val FRAME = 400
    private const val STEP = 160
    private const val SIZE = 512
    private val window = DoubleArray(FRAME) { (0.5 - 0.5 * cos(2 * PI * it / (FRAME - 1))).pow(0.85) }
    private class Filter(val start: Int, val weights: DoubleArray)
    private val filters: List<Filter>

    init {
        fun mel(hertz: Double) = 1127 * ln(1 + hertz / 700)
        val low = mel(20.0); val gap = (mel(8000.0) - low) / (BINS + 1)
        filters = List(BINS) { bin ->
            val left = low + bin * gap; val centre = left + gap; val right = centre + gap
            val inside = (0 until SIZE / 2).filter { mel(it * RATE / SIZE.toDouble()).let { here -> here > left && here < right } }
            Filter(inside.firstOrNull() ?: 0, DoubleArray(inside.size) { mel(inside[it] * RATE / SIZE.toDouble()).let { here -> if (here <= centre) (here - left) / gap else (right - here) / gap } })
        }
    }

    /** 80 values for every 10 ms, one row after the other. Null when there is too little sound to judge a voice. */
    fun of(samples: FloatArray): FloatArray? {
        val frames = if (samples.size < FRAME) 0 else 1 + (samples.size - FRAME) / STEP
        if (frames < 30) return null
        val values = Array(frames) { index -> frame(samples, index * STEP) }
        // Removing the average takes out the microphone and the room, leaving the voice.
        val means = DoubleArray(BINS) { bin -> values.sumOf { it[bin] } / frames }
        return FloatArray(frames * BINS) { (values[it / BINS][it % BINS] - means[it % BINS]).toFloat() }
    }

    private fun frame(samples: FloatArray, start: Int): DoubleArray {
        var mean = 0.0
        for (i in 0 until FRAME) mean += samples[start + i]
        mean /= FRAME
        val real = DoubleArray(SIZE); val imaginary = DoubleArray(SIZE)
        for (i in 0 until FRAME) { val here = samples[start + i] - mean; val before = samples[start + max(0, i - 1)] - mean; real[i] = (here - 0.97 * before) * window[i] }
        transform(real, imaginary)
        return DoubleArray(BINS) { bin ->
            var sum = 0.0
            filters[bin].let { filter -> for (i in filter.weights.indices) { val at = filter.start + i; sum += (real[at] * real[at] + imaginary[at] * imaginary[at]) * filter.weights[i] } }
            ln(max(sum, 1.19e-7))
        }
    }

    /** The fast Fourier transform, in place. */
    private fun transform(real: DoubleArray, imaginary: DoubleArray) {
        var j = 0
        for (i in 1 until SIZE) {
            var bit = SIZE shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) { real[i] = real[j].also { real[j] = real[i] } }
        }
        var length = 2
        while (length <= SIZE) {
            val angle = -2 * PI / length
            for (k in 0 until length / 2) {
                val c = cos(angle * k); val s = sin(angle * k)
                for (i in k until SIZE step length) {
                    val o = i + length / 2
                    val re = real[o] * c - imaginary[o] * s; val im = real[o] * s + imaginary[o] * c
                    real[o] = real[i] - re; imaginary[o] = imaginary[i] - im
                    real[i] += re; imaginary[i] += im
                }
            }
            length *= 2
        }
    }
}
