package app.spaceleap.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.Serializable

/** Something drawn over the screen to show the user, never to act. */
sealed interface Mark {
    enum class Shape { POINT, CIRCLE, BOX }
    /** An element, or an area. The model writes areas in its own numbers, and the runner turns them into the screen's. */
    sealed interface Place { data class Element(val id: String) : Place; data class Area(val rect: Rect) : Place }

    data class Around(val shape: Shape, val place: Place, val label: String) : Mark
    /** Squares to write in, such as a game board. */
    data class Grid(val columns: Int, val rows: Int) : Mark
    data class Write(val grid: String, val cell: Int, val text: String) : Mark
    /** Takes one drawing away, or empties a square. */
    data class Erase(val name: String) : Mark
    /** A whole drawing. It takes the place of the one that is up. */
    data class Picture(val art: Artwork) : Mark

    fun summary() = when (this) { is Around -> label; is Write -> text; else -> "Drawing" }
}

/** One shape of a drawing, in the words of SVG. `matrix` places it: a, b, c, d, x, y. */
@Serializable data class SketchPart(val tag: String, val style: Map<String, String> = emptyMap(), val words: String = "", val matrix: List<Double> = listOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)) {
    fun number(name: String, standard: Double = 0.0) = style[name]?.trim()?.removeSuffix("px")?.toDoubleOrNull() ?: standard
    /** How much its transform enlarges it. */
    val scale get() = kotlin.math.sqrt(abs(matrix[0] * matrix[3] - matrix[1] * matrix[2]))
    fun placed(x: Double, y: Double) = Point(matrix[0] * x + matrix[2] * y + matrix[4], matrix[1] * x + matrix[3] * y + matrix[5])

    /** The area it covers, nearly. Null when that can't be told without drawing it. */
    val bounds: Rect?
        get() {
            val corners = when (tag) {
                "rect" -> box(number("x"), number("y"), number("x") + number("width"), number("y") + number("height"))
                "circle" -> number("r").let { r -> box(number("cx") - r, number("cy") - r, number("cx") + r, number("cy") + r) }
                "ellipse" -> box(number("cx") - number("rx"), number("cy") - number("ry"), number("cx") + number("rx"), number("cy") + number("ry"))
                "line" -> listOf(number("x1") to number("y1"), number("x2") to number("y2"))
                "polyline", "polygon" -> pairs(style["points"].orEmpty())
                // The text is taken as being about half as wide as it is high for each letter.
                "text" -> {
                    val size = number("font-size", 24.0); val wide = words.length * size * 0.55
                    val left = number("x") - when (style["text-anchor"]) { "middle" -> wide / 2; "end" -> wide; else -> 0.0 }
                    box(left, number("y") - size * 0.45, left + wide, number("y") + size * 0.45)
                }
                "path" -> style["d"].orEmpty().takeIf { path -> path.filter(Char::isLetter).all { it in "MLCQZ" } }?.let(::pairs)
                else -> null
            }?.takeIf(List<*>::isNotEmpty) ?: return null
            val placed = corners.map { (x, y) -> placed(x, y) }
            return Rect(placed.minOf(Point::x), placed.minOf(Point::y), placed.maxOf(Point::x), placed.maxOf(Point::y))
        }

    private fun box(left: Double, top: Double, right: Double, bottom: Double) = listOf(left to top, right to top, right to bottom, left to bottom)
    private fun pairs(text: String) = Regex("-?\\d*\\.?\\d+(?:e-?\\d+)?").findAll(text).map { it.value.toDouble() }.chunked(2).filter { it.size == 2 }.map { it[0] to it[1] }.toList()
}

/** A finished drawing: its shapes, where they belong and the program they came from. */
data class Artwork(val parts: List<SketchPart>, val width: Double, val height: Double,
    /** Drawn straight onto the screen instead of on a card of its own. */
    val isOnScreen: Boolean = false,
    /** Shown to the model when the user asks for a change. */
    val source: String = "")

/** A drawing that is already up, for telling the model about it. The model can't see drawings in its pictures. */
data class Drawing(
    /** "g1" for a grid, "s1" for a picture, "d1" for anything else. */
    val id: String,
    val kind: String,
    val frame: Rect,
    val label: String = "",
    val columns: Int = 0,
    val rows: Int = 0,
    /** What has been written in a grid's squares. They are numbered from 1, left to right and then down. */
    val cells: Map<Int, String> = emptyMap(),
    val source: String = "",
) {
    fun cell(number: Int): Rect? {
        if (number !in 1..columns * rows) return null
        val wide = frame.width / columns; val tall = frame.height / rows
        val left = frame.left + (number - 1) % columns * wide; val top = frame.top + (number - 1) / columns * tall
        return Rect(left, top, left + wide, top + tall)
    }

    internal fun describe(): String {
        val text = "$id $kind" + if (label.isEmpty()) "" else " \"$label\""
        if (columns == 0) return text
        // Written out as rows, which small models read far better than a list of numbers.
        return "$text, ${columns}x$rows. A number is an empty square:\n" + (0 until rows).joinToString("\n") { row -> "   " + (1..columns).joinToString(" ") { column -> (row * columns + column).let { cells[it] ?: "$it" } } }
    }
}

/** Where a label and its arrow go. */
data class MarkLayout(val label: Rect, val start: Point, val end: Point,
    /** Pulls the arrow into a slight curve, like one drawn by hand. */
    val bend: Point) {
    fun moved(x: Double, y: Double): MarkLayout {
        fun Point.by() = Point(this.x + x, this.y + y)
        return MarkLayout(Rect(label.left + x, label.top + y, label.right + x, label.bottom + y), start.by(), end.by(), bend.by())
    }

    companion object {
        /** Room for an arrow, or just enough to sit beside something circled. In dp. */
        const val ARROW = 64.0
        const val BESIDE = 14.0
        private val around = listOf(0.55 to 1.0, -0.55 to 1.0, 0.55 to -1.0, -0.55 to -1.0, 1.0 to 0.25, -1.0 to 0.25, 0.0 to 1.0, 0.0 to -1.0)
        private val beside = listOf(0.0 to 1.0, 0.0 to -1.0, 1.0 to 0.0, -1.0 to 0.0, 0.6 to 1.0, -0.6 to 1.0, 0.6 to -1.0, -0.6 to -1.0)

        /** Tries the places around the target and takes the one that covers the least. All sizes share one unit, and `dp` is how many of it a dp has. */
        fun place(width: Double, height: Double, target: Rect, area: Rect, reach: Double, dp: Double, avoiding: List<Rect> = emptyList()): MarkLayout {
            val bounds = area.grow(-10 * dp)
            fun rect(way: Pair<Double, Double>): Rect {
                val x = target.center.x + way.first * (target.width / 2 + reach * dp + width / 2 * abs(way.first))
                val y = target.center.y + way.second * (target.height / 2 + reach * dp * 0.8 + height / 2)
                return Rect(x - width / 2, y - height / 2, x + width / 2, y + height / 2)
            }
            fun cost(rect: Rect): Double {
                fun covered(other: Rect) = rect.intersect(other).let { if (it.isEmpty) 0.0 else it.width * it.height }
                return (width * height - covered(bounds)) * 4 + covered(target.grow(10 * dp)) * 6 + avoiding.sumOf(::covered)
            }
            // Beside something circled, straight below or above reads best.
            val best = (if (reach < 40) beside else around).map(::rect).minBy(::cost)
            val left = min(max(best.left, bounds.left), max(bounds.left, bounds.right - width))
            val top = min(max(best.top, bounds.top), max(bounds.top, bounds.bottom - height))
            val label = Rect(left, top, left + width, top + height)
            val start = edge(label, target.center, 5 * dp)
            val end = edge(target, start, 7 * dp)
            val side = if (label.center.x < target.center.x) -0.18 else 0.18
            return MarkLayout(label, start, end, Point((start.x + end.x) / 2 + (end.y - start.y) * side, (start.y + end.y) / 2 + (start.x - end.x) * side))
        }

        /** The point where a line from the middle of `rect` toward `point` leaves it, moved out by `gap`. */
        private fun edge(rect: Rect, point: Point, gap: Double): Point {
            val dx = point.x - rect.center.x; val dy = point.y - rect.center.y
            val length = max(hypot(dx, dy), 0.001)
            val scale = minOf(if (abs(dx) < 0.001) 1.0 else rect.width / 2 / abs(dx), if (abs(dy) < 0.001) 1.0 else rect.height / 2 / abs(dy), 1.0)
            return Point(rect.center.x + dx * scale + dx / length * gap, rect.center.y + dy * scale + dy / length * gap)
        }
    }
}
