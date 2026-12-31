package app.spaceleap.core

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Turns the few points a model gives into the way a brush is moved on an app's own canvas. */
object Strokes {
    /** A smooth line through all the points, in steps of about `step`. */
    fun smooth(points: List<Point>, step: Double = 8.0): List<Point> {
        if (points.size < 3) return line(points, step)
        val path = mutableListOf(points[0])
        for (index in 0 until points.size - 1) {
            val a = points[max(index - 1, 0)]; val b = points[index]; val c = points[index + 1]; val d = points[min(index + 2, points.size - 1)]
            val count = max(1, (hypot(c.x - b.x, c.y - b.y) / step).toInt())
            for (part in 1..count) {
                val t = part / count.toDouble(); val t2 = t * t; val t3 = t2 * t
                fun at(a: Double, b: Double, c: Double, d: Double) = 0.5 * (2 * b + (c - a) * t + (2 * a - 5 * b + 4 * c - d) * t2 + (3 * b - a - 3 * c + d) * t3)
                path += Point(at(a.x, b.x, c.x, d.x), at(a.y, b.y, c.y, d.y))
            }
        }
        return path
    }

    /** Straight from point to point. Corners stay corners. */
    private fun line(points: List<Point>, step: Double): List<Point> {
        val path = points.take(1).toMutableList()
        for ((from, to) in points.zipWithNext()) {
            val count = max(1, (hypot(to.x - from.x, to.y - from.y) / step).toInt())
            for (part in 1..count) path += Point(from.x + (to.x - from.x) * part / count, from.y + (to.y - from.y) * part / count)
        }
        return path
    }

    /** Fills an area by moving to and fro across it, `gap` apart. An area with arms or holes in its rows takes several strokes. */
    fun shade(corners: List<Point>, gap: Double, step: Double = 24.0): List<List<Point>> {
        if (corners.size < 3) return emptyList()
        val top = corners.minOf { it.y }; val bottom = corners.maxOf { it.y }
        // However fine the model wants it, a large area must not take minutes.
        val apart = maxOf(gap, 2.0, (bottom - top) / 250)
        val strokes = mutableListOf<MutableList<Point>>()
        var open = emptyList<Int>()
        var isBack = false
        var y = top + min(apart, bottom - top) / 2
        while (y <= bottom) {
            val crossings = corners.indices.mapNotNull { index ->
                val a = corners[index]; val b = corners[(index + 1) % corners.size]
                if ((a.y <= y) != (b.y <= y)) a.x + (y - a.y) / (b.y - a.y) * (b.x - a.x) else null
            }.sorted()
            val rows = crossings.chunked(2).filter { it.size == 2 }.map { (from, to) ->
                val inset = min(apart / 2, (to - from) / 2)
                listOf(Point(from + inset, y), Point(to - inset, y)).let { if (isBack) it.reversed() else it }
            }
            if (rows.size == open.size && rows.indices.all { row -> strokes[open[row]].last().let { hypot(rows[row][0].x - it.x, rows[row][0].y - it.y) } < apart * 4 }) rows.forEachIndexed { row, ends -> strokes[open[row]] += ends }
            else { open = rows.indices.map { strokes.size + it }; rows.forEach { strokes += it.toMutableList() } }
            isBack = !isBack
            y += apart
        }
        return strokes.map { line(it, step) }
    }
}
