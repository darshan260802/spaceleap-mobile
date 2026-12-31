package app.spaceleap.core

/**
 * Decides when someone is speaking from the loudness alone.
 *
 * Loudness is compared with the room, never with a fixed level. Android gives this kind of recording no automatic gain, so ordinary speech at arm's
 * length arrives at a quarter of a percent of full scale, and a fixed level that suits one distance is deaf at another.
 */
class VoiceGate(private val pause: Double = 0.7, private val longest: Double = 15.0) {
    enum class Event { BEGAN, ENDED }

    var isOpen = false
        private set
    /** Averages over a tenth of a second for the last three seconds. Speech always leaves gaps, so the smallest of them is the room. */
    private val past = ArrayDeque<Double>()
    private var sum = 0.0
    private var summed = 0
    private var room = 0.0003
    private var loud = 0.0
    private var quiet = 0.0
    private var openFor = 0.0
    private var peak = 0.0

    private val threshold get() = (room * 3).coerceIn(QUIETEST, 0.05)
    /** Anything below this is a pause between words. What is far below the speaker's own voice is one too, whatever the room does. */
    val quietLevel get() = maxOf(threshold * 0.8, peak * 0.06)

    /** The speaker said they are done, so the phrase ends without a pause. */
    fun end() { isOpen = false; loud = 0.0; peak = 0.0 }

    /** `level` is the root mean square of the samples, from 0 to 1. Called for every 20 milliseconds. */
    fun hear(level: Double, seconds: Double): Event? {
        sum += level
        if (++summed == 5) {
            past.addLast(sum / summed)
            if (past.size > 30) past.removeFirst()
            sum = 0.0
            summed = 0
            room = past.min()
        }
        if (isOpen) {
            openFor += seconds
            peak = maxOf(peak * 0.997, level)
            // A single flicker in a noisy room doesn't start the pause anew.
            quiet = if (level < quietLevel) quiet + seconds else maxOf(0.0, quiet - 3 * seconds)
            if (quiet < pause && openFor < longest) return null
            end()
            return Event.ENDED
        }
        loud = if (level > threshold) loud + seconds else maxOf(0.0, loud - seconds)
        // It has to know the room before it can tell a voice from it.
        if (loud < 0.06 || past.size < 3) return null
        isOpen = true
        quiet = 0.0
        openFor = 0.0
        peak = level
        return Event.BEGAN
    }

    companion object {
        /** About 49 dB, a hushed voice. A quiet room is well below it. */
        private const val QUIETEST = 0.0007
        /** What a sound of so many decibels measures on a phone (Android's compatibility rules, 5.4.2: 90 dB is 2500 of 32768). */
        fun level(decibels: Double) = 2500 / 32768.0 * Math.pow(10.0, (decibels - 90) / 20)
    }
}
