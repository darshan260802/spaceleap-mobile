package app.spaceleap.ui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** What goes on around the character. Asked for every frame, so it can follow things without anything else being redrawn. */
class Surroundings(
    /** Where it has reason to look, from the middle of its face: 1 is far to the right or down, -1 far to the left or up. */
    val target: Pair<Double, Double>? = null,
    /** It reads a reply aloud. */
    val isTalking: Boolean = false,
    /** It draws on a canvas. */
    val isDrawing: Boolean = false,
    /** It does everything without asking. */
    val isTrusted: Boolean = false,
)

/** Everything the drawing depends on. */
class Pose {
    private val values = DoubleArray(Part.entries.size) { Part.entries[it].rest }
    operator fun get(part: Part) = values[part.ordinal]
    operator fun set(part: Part, value: Double) { values[part.ordinal] = value }
    fun copy() = Pose().also { values.copyInto(it.values) }
}

/** Each part of the pose, where it rests, how quickly it answers, in seconds, and how firmly it settles. 1 doesn't overshoot at all. */
enum class Part(val rest: Double, val response: Double = 0.0, val damping: Double = 1.0) {
    EYE_OPEN(1.0, 0.16, 0.9), EYE_SIZE(1.0, 0.24, 0.6),
    /** 1 is a happy arch, -1 a worried one. */
    EYE_ARCH(0.0, 0.22, 0.8),
    LOOK_X(0.0, 0.2, 0.78), LOOK_Y(0.0, 0.2, 0.78), TILT(0.0, 0.42, 0.52), DROP(0.0, 0.36, 0.6), SCALE(1.0, 0.34, 0.5),
    /** Turns per second. */
    MOON_SPEED(0.08, 0.7), MOON_REACH(1.0, 0.5, 0.6), SMILE(0.0, 0.28, 0.7), GLOW(0.3, 0.4),
    /** How much larger one eye is than the other, for a curious look. */
    CURIOUS(0.0, 0.3, 0.6),
    /** 1 closes the eyes softly, as in sleep. */
    LIDS(0.0, 0.5), MOUTH_OPEN(0.0, 0.09, 0.9),
    /** The tip of the tongue, out while it concentrates. */
    TONGUE(0.0, 0.3, 0.7), BLUSH(0.0, 0.5),
    /** 1 turns the moon gold: it does everything without asking. */
    GOLD_MOON(0.0, 0.5),
    /** Taller than wide above 1, squashed below it. */
    STRETCH(1.0), MOON_ANGLE(0.6),
    /** How far the world itself has turned. */
    SPIN(0.0),
}

/**
 * Decides how the character moves: what it feels, what it looks at, and the little things it does on its own.
 *
 * Three layers add up. The mood sets a pose. Springs carry the face from pose to pose, so it has weight and overshoots a little, as a living thing
 * does. Gestures, such as a leap or a nod, play on top and pass. The same movements as on the Mac.
 */
class FaceAnimator {
    enum class Gesture(val length: Double) { LEAP(0.62), NOD(0.5), GIGGLE(0.9), DIZZY(2.4), STARTLE(0.45), SHRUG(1.1), STRETCH(1.5) }

    private var pose = Pose()
    private val speeds = DoubleArray(Part.entries.size)
    private val gestures = mutableListOf<Pair<Gesture, Double>>()
    private val waiting = mutableListOf(Gesture.LEAP)
    private var last = 0.0
    private var mood = Mood.IDLE
    private var since = 0.0
    private var nextBlink = 0.0
    private var isDouble = false
    private var glance = Triple(0.0, 0.0, 0.0)
    private var nextWhim = 0.0
    private var loudness = 0.0
    /** When the user was last heard, for nodding once they pause. */
    private var heardAt = 0.0
    private var hasListened = false
    private var seen = 0.0 to 0.0
    /** When what it looks at last moved. */
    private var seenAt = 0.0
    private var livelyAt = 0.0
    private var pokes = emptyList<Double>()

    fun play(gesture: Gesture) { waiting += gesture }

    /** Once is a tickle. Four times in a row makes it dizzy. */
    fun poke() {
        pokes = pokes.filter { it > last - 3 } + last
        waiting += if (pokes.size >= 4) Gesture.DIZZY.also { pokes = emptyList() } else Gesture.GIGGLE
    }

    fun step(new: Mood, level: Double, around: Surroundings, now: Double, isStill: Boolean): Pose {
        val elapsed = if (last == 0.0) 0.0 else (now - last).coerceIn(0.0, 0.1)
        last = now
        if (nextWhim == 0.0) { nextWhim = now + 9; livelyAt = now }
        if (new != mood) changed(new, now)
        loudness += (level - loudness) * min(1.0, elapsed * if (level > loudness) 24 else 9)
        // Joy and disappointment pass. The result stays readable beside the face.
        val age = now - since
        val shown = if ((mood == Mood.HAPPY && age > 2.6) || (mood == Mood.SAD && age > 5)) Mood.IDLE else mood
        around.target?.let { if (hypot(it.first - seen.first, it.second - seen.second) > 0.04) { seen = it; seenAt = now } }
        if (shown !in setOf(Mood.IDLE, Mood.PAUSED) || around.isTalking || waiting.isNotEmpty()) livelyAt = now
        val isAsleep = now - livelyAt > DROWSY

        val target = target(shown)
        if (around.isTrusted) target[Part.GOLD_MOON] = 1.0
        if (isStill) {
            // The mood is still shown, but nothing moves by itself.
            waiting.clear()
            return target
        }
        live(target, shown, around, age, now, isAsleep)

        // Small steps keep the springs steady when a frame comes late.
        var left = elapsed
        while (left > 0) {
            val dt = min(left, 1 / 120.0)
            for (part in Part.entries) if (part.response > 0) {
                val stiffness = (2 * PI / part.response).pow(2)
                val drag = 4 * PI * part.damping / part.response
                speeds[part.ordinal] += (stiffness * (target[part] - pose[part]) - drag * speeds[part.ordinal]) * dt
                pose[part] += speeds[part.ordinal] * dt
            }
            left -= dt
        }
        pose[Part.MOON_ANGLE] = (pose[Part.MOON_ANGLE] + elapsed * pose[Part.MOON_SPEED] * 2 * PI) % (2 * PI)
        pose[Part.SPIN] = (pose[Part.SPIN] + elapsed * (0.1 + pose[Part.MOON_SPEED] * 0.7)) % (2 * PI)

        val result = pose.copy()
        waiting.forEach { gestures += it to now }
        waiting.clear()
        gestures.removeAll { (gesture, start) -> now - start > gesture.length }
        for ((gesture, start) in gestures) perform(gesture, (now - start) / gesture.length, result)
        if (!isAsleep) blink(result, now)
        result[Part.SCALE] = result[Part.SCALE].coerceIn(0.8, 1.2)
        return result
    }

    private fun changed(new: Mood, now: Double) {
        // Spoken to out of nowhere, it perks up. Out of sleep it jumps.
        when (new) {
            Mood.LISTENING -> { waiting += if (now - livelyAt > DROWSY) Gesture.STARTLE else Gesture.NOD; hasListened = false }
            Mood.ASKING -> waiting += Gesture.STARTLE
            Mood.SAD -> waiting += Gesture.SHRUG
            Mood.PAUSED -> glance = Triple(0.0, 0.0, now + 1.5)
            else -> Unit
        }
        mood = new
        since = now
    }

    /** Breathing, looking around and reacting. Changes the pose that is aimed for. */
    private fun live(pose: Pose, shown: Mood, around: Surroundings, age: Double, now: Double, isAsleep: Boolean) {
        fun add(part: Part, value: Double) { pose[part] += value }
        // Always a breath. It is what tells a creature from a picture of one.
        val breath = sin(now * if (isAsleep) 1.1 else 1.9)
        add(Part.SCALE, breath * if (isAsleep) 0.022 else 0.012)
        add(Part.DROP, breath * 0.008)
        // The head follows the eyes a little.
        fun look(strength: Double) { add(Part.LOOK_X, seen.first * strength); add(Part.LOOK_Y, seen.second * strength); add(Part.TILT, seen.first * strength * 4) }
        when (shown) {
            Mood.IDLE, Mood.PAUSED -> {
                if (isAsleep) {
                    for ((part, value) in listOf(Part.LIDS to 1.0, Part.EYE_OPEN to 0.1, Part.TILT to 7.0, Part.MOON_SPEED to 0.025, Part.GLOW to 0.12, Part.SMILE to 0.25)) pose[part] = value
                    return add(Part.DROP, 0.03)
                }
                // Something that moves holds its eye for a while.
                if (around.target != null && now - seenAt < 2.2) look(0.95) else {
                    if (now > glance.third) {
                        val isAway = Random.nextDouble() < 0.45
                        glance = Triple(if (isAway) Random.nextDouble(-0.7, 0.7) else 0.0, if (isAway) Random.nextDouble(-0.35, 0.3) else 0.0, now + Random.nextDouble(1.1, 3.2))
                    }
                    add(Part.LOOK_X, glance.first); add(Part.LOOK_Y, glance.second); add(Part.TILT, glance.first * 3)
                }
                if (now > nextWhim) { nextWhim = now + Random.nextDouble(11.0, 22.0); waiting += if (Random.nextBoolean()) Gesture.STRETCH else Gesture.LEAP }
            }
            Mood.LISTENING -> {
                add(Part.SCALE, loudness * 0.09); add(Part.EYE_SIZE, loudness * 0.14); add(Part.GLOW, loudness * 0.6); add(Part.MOON_REACH, loudness * 0.08)
                // It leans in toward whoever speaks, and is all ears.
                add(Part.TILT, 5 * min(1.0, loudness * 3) * sin(now * 0.9))
                if (loudness > 0.16) { heardAt = now; hasListened = true }
                // A nod once the user pauses says: got that.
                if (hasListened && now - heardAt > 0.45) { hasListened = false; waiting += Gesture.NOD }
            }
            Mood.THINKING -> {
                // The eyes follow the moon round.
                pose[Part.LOOK_X] = cos(this.pose[Part.MOON_ANGLE]) * 0.85
                pose[Part.LOOK_Y] = -0.35 + sin(this.pose[Part.MOON_ANGLE]) * 0.4
                // A long thought changes sides now and then, narrows the eyes and hums.
                if (age > 6) {
                    val side = sin(now * 0.55)
                    pose[Part.TILT] = 9 * side; pose[Part.EYE_OPEN] = 0.78 + 0.14 * sin(now * 0.8); pose[Part.CURIOUS] = 0.16 * side; pose[Part.SMILE] = 0.12 * sin(now * 1.7)
                }
            }
            Mood.WORKING -> {
                // It watches its own hand.
                if (around.target != null) look(0.95) else pose[Part.LOOK_X] = sin(now * 2.1) * 0.55
                if (around.isDrawing) { pose[Part.TONGUE] = 1.0; pose[Part.SMILE] = 0.4; pose[Part.EYE_OPEN] = 0.74; add(Part.TILT, 5.0) }
            }
            Mood.ASKING -> add(Part.TILT, sin(now * 1.8) * 2.5)
            Mood.HAPPY -> { add(Part.DROP, -abs(sin(age * 7)) * 0.07 * max(0.0, 1 - age / 1.2)); add(Part.TILT, sin(age * 9) * 6 * max(0.0, 1 - age / 1.4)) }
            // Following the letters as they come.
            Mood.TYPING -> add(Part.LOOK_X, 0.12 * sin(now * 3.1))
            Mood.SAD -> Unit
        }
        // Two uneven rhythms look like syllables. One would look like chewing.
        if (around.isTalking) pose[Part.MOUTH_OPEN] = max(0.0, 0.45 + 0.4 * sin(now * 17) + 0.3 * sin(now * 27.3))
    }

    private fun blink(pose: Pose, now: Double) {
        val length = 0.15
        if (nextBlink == 0.0) nextBlink = now + 1.5
        if (now > nextBlink + length) {
            // Now and then twice in a row.
            isDouble = !isDouble && Random.nextDouble() < 0.18
            nextBlink = now + if (isDouble) 0.09 else Random.nextDouble(1.9, 5.2)
        }
        if (now > nextBlink) pose[Part.EYE_OPEN] *= abs(1 - (now - nextBlink) / (length / 2))
    }

    /** `time` runs from 0 to 1. */
    private fun perform(gesture: Gesture, time: Double, pose: Pose) {
        val fade = sin(min(1.0, time) * PI)
        fun add(part: Part, value: Double) { pose[part] += value }
        fun stretch(by: Double) { pose[Part.STRETCH] *= 1 + by }
        when (gesture) {
            // Crouch, spring up, land softly.
            Gesture.LEAP -> when {
                time < 0.2 -> sin(time / 0.2 * PI / 2).let { stretch(-0.16 * it); add(Part.DROP, 0.035 * it) }
                time < 0.78 -> ((time - 0.2) / 0.58).let { flight ->
                    add(Part.DROP, 0.035 * (1 - flight) - 0.13 * sin(flight * PI)); stretch(0.13 * cos(flight * PI / 2)); add(Part.GLOW, 0.35 * sin(flight * PI)); add(Part.LOOK_Y, -0.5 * sin(flight * PI))
                }
                time < 1 -> stretch(-0.1 * sin((time - 0.78) / 0.22 * PI))
            }
            Gesture.NOD -> { add(Part.DROP, 0.05 * fade); add(Part.LOOK_Y, 0.5 * fade); stretch(-0.05 * fade) }
            Gesture.GIGGLE -> {
                pose[Part.EYE_ARCH] = max(pose[Part.EYE_ARCH], min(1.0, fade * 2.2)); pose[Part.SMILE] = max(pose[Part.SMILE], fade); pose[Part.BLUSH] = max(pose[Part.BLUSH], fade)
                add(Part.TILT, sin(time * 34) * 7 * (1 - time)); stretch(sin(time * 34) * 0.07 * (1 - time))
            }
            Gesture.DIZZY -> {
                val much = min(1.0, (1 - time) * 1.6)
                pose[Part.LOOK_X] = cos(time * 26) * 0.95 * much; pose[Part.LOOK_Y] = sin(time * 26) * 0.7 * much
                add(Part.TILT, sin(time * 15) * 15 * much); add(Part.CURIOUS, 0.25 * much); pose[Part.MOUTH_OPEN] = max(pose[Part.MOUTH_OPEN], 0.45 * much); add(Part.MOON_REACH, 0.05 * sin(time * 40) * much)
            }
            Gesture.STARTLE -> { pose[Part.EYE_SIZE] *= 1 + 0.2 * fade; add(Part.DROP, -0.055 * fade); stretch(0.08 * fade); pose[Part.LIDS] *= 1 - fade }
            Gesture.SHRUG -> { add(Part.TILT, sin(time * 4 * PI) * 8 * (1 - time)); add(Part.DROP, 0.02 * fade) }
            // Up on its toes, eyes shut with pleasure, and back.
            Gesture.STRETCH -> { stretch(0.09 * fade); add(Part.DROP, -0.03 * fade); pose[Part.LIDS] = max(pose[Part.LIDS], min(1.0, fade * 1.6)); add(Part.TILT, sin(time * 2 * PI) * 6) }
        }
    }

    companion object {
        /** Seconds without anything happening until it dozes off. */
        private const val DROWSY = 40.0

        fun target(mood: Mood) = Pose().apply {
            fun put(vararg parts: Pair<Part, Double>) = parts.forEach { (part, value) -> set(part, value) }
            when (mood) {
                Mood.IDLE -> put(Part.SMILE to 0.4)
                Mood.LISTENING -> put(Part.EYE_SIZE to 1.16, Part.GLOW to 0.5, Part.MOON_SPEED to 0.14, Part.LOOK_Y to -0.1, Part.SMILE to 0.3)
                Mood.TYPING -> put(Part.LOOK_X to 0.75, Part.LOOK_Y to 0.15, Part.EYE_OPEN to 0.88, Part.MOON_SPEED to 0.1, Part.SMILE to 0.2)
                Mood.THINKING -> put(Part.MOON_SPEED to 0.85, Part.EYE_OPEN to 0.9, Part.TILT to -4.0, Part.GLOW to 0.45)
                Mood.WORKING -> put(Part.MOON_SPEED to 0.45, Part.EYE_OPEN to 0.68, Part.EYE_SIZE to 1.05, Part.SMILE to 0.2, Part.GLOW to 0.4)
                Mood.PAUSED -> put(Part.EYE_OPEN to 0.42, Part.MOON_SPEED to 0.02, Part.GLOW to 0.12)
                Mood.ASKING -> put(Part.TILT to 11.0, Part.CURIOUS to 0.2, Part.LOOK_X to 0.2, Part.LOOK_Y to -0.25, Part.MOON_SPEED to 0.05, Part.GLOW to 0.5)
                Mood.HAPPY -> put(Part.EYE_ARCH to 1.0, Part.SMILE to 1.0, Part.MOON_SPEED to 0.7, Part.GLOW to 0.75, Part.SCALE to 1.05, Part.BLUSH to 0.8)
                Mood.SAD -> put(Part.EYE_ARCH to -1.0, Part.SMILE to -0.8, Part.DROP to 0.05, Part.MOON_SPEED to 0.03, Part.MOON_REACH to 0.94, Part.GLOW to 0.1, Part.SCALE to 0.95, Part.TILT to -6.0)
            }
        }
    }
}
