package app.spaceleap.core

/** Decides when someone is speaking from the loudness alone. Only speech is passed on, because recognisers invent words when fed silence. */
class VoiceGate(private val pause: Double = 0.7, private val longest: Double = 15.0) {
    enum class Event { BEGAN, ENDED }

    var isOpen = false
        private set
    private var floor = 0.002
    private var loud = 0.0
    private var quiet = 0.0
    private var openFor = 0.0

    private val threshold get() = (floor * 3.5).coerceIn(0.006, 0.05)
    /** Anything below this is a pause between words. */
    val quietLevel get() = threshold * 0.6

    /** The speaker said they are done, so the phrase ends without a pause. */
    fun end() { isOpen = false; loud = 0.0 }

    /** `level` is the root mean square of the samples, from 0 to 1. */
    fun hear(level: Double, seconds: Double): Event? {
        if (isOpen) {
            openFor += seconds
            quiet = if (level < quietLevel) quiet + seconds else 0.0
            // A wake phrase and one request are over long before this, so it is a room full of noise. Its loudness becomes the new silence.
            val isNoise = openFor > longest
            if (isNoise) floor = maxOf(floor, level / 3.5)
            if (quiet < pause && !isNoise) return null
            isOpen = false
            loud = 0.0
            return Event.ENDED
        }
        if (level > threshold) loud += seconds else {
            loud = maxOf(0.0, loud - seconds)
            floor += (level - floor) * 0.05
        }
        if (loud < 0.06) return null
        isOpen = true
        quiet = 0.0
        openFor = 0.0
        return Event.BEGAN
    }
}
