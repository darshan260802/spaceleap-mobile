package app.spaceleap.core

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max

/** The dark ribbon behind Spaceleap's own pointer, with small stars in it. It follows the way that was moved and is gone soon after. Seconds and dp. */
class Trail {
    class Star(val center: Point, val radius: Double, val opacity: Double)
    private class Spot(val point: Point, val time: Double, val way: Double)

    private val spots = ArrayDeque<Spot>()

    /** `time` never goes back. A jump is filled in, so the ribbon is whole at every pointer speed. */
    fun add(point: Point, time: Double) {
        while (spots.isNotEmpty() && time - spots.first().time >= LIFE) spots.removeFirst()
        val last = spots.lastOrNull() ?: run { spots += Spot(point, time, 0.0); return }
        val length = hypot(point.x - last.point.x, point.y - last.point.y)
        // Resting on the spot is not moving.
        if (length < 1) return
        val parts = max(1, ceil(length / STEP).toInt())
        for (part in 1..parts) (part / parts.toDouble()).let { t -> spots += Spot(Point(last.point.x + (point.x - last.point.x) * t, last.point.y + (point.y - last.point.y) * t), time, last.way + length * t) }
    }

    fun clear() = spots.clear()
    fun isGone(time: Double) = spots.none { time - it.time < LIFE }

    /** The way that can still be seen, oldest first. */
    fun line(time: Double): List<Point> = spots.filter { time - it.time < LIFE }.map(Spot::point)

    /** How visible the whole of it is. It fades once the pointer rests, while its old end is drawn in. */
    fun opacity(time: Double) = spots.lastOrNull()?.let { minOf(1.0, strength(it, time) * 1.6) } ?: 0.0

    /** They stay where they were left, inside the ribbon, and fade with it. */
    fun stars(time: Double): List<Star> {
        val alive = spots.filter { time - it.time < LIFE }
        return (1 until alive.size).mapNotNull { index ->
            val number = (alive[index].way / STAR_GAP).toInt()
            if (number <= (alive[index - 1].way / STAR_GAP).toInt()) return@mapNotNull null
            val from = alive[index - 1].point; val to = alive[minOf(alive.size - 1, index + 1)].point
            val length = max(0.001, hypot(to.x - from.x, to.y - from.y))
            val radius = 0.9 + 0.8 * chance(number, 2)
            val off = (chance(number, 1) * 2 - 1) * (WIDTH / 2 - radius) * 0.6
            Star(Point(alive[index].point.x - (to.y - from.y) / length * off, alive[index].point.y + (to.x - from.x) / length * off), radius, strength(alive[index], time))
        }
    }

    private fun strength(spot: Spot, time: Double) = (1 - (time - spot.time) / LIFE).coerceIn(0.0, 1.0)

    companion object {
        /** Seconds until a part of it has faded. */
        const val LIFE = 0.5
        /** Across, the same from one end to the other. */
        const val WIDTH = 12.0
        private const val STEP = 5.0
        private const val STAR_GAP = 11.0

        /** The same for the same star every time, from 0 to 1. */
        private fun chance(number: Int, salt: Int) = kotlin.random.Random(number * 31 + salt).nextDouble()
    }
}
