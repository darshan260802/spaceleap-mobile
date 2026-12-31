package app.spaceleap.core

import java.net.URI
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object Brand {
    const val NAME = "Spaceleap"
    val spoken = NAME.lowercase()

    /** Recognisers usually hear the name as two words. */
    fun joined(text: String) = text.replace("space leap", spoken)
}

data class Point(val x: Double, val y: Double)

data class Rect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val width get() = right - left
    val height get() = bottom - top
    val center get() = Point((left + right) / 2, (top + bottom) / 2)
    val isEmpty get() = width <= 0 || height <= 0
    operator fun contains(point: Point) = point.x in left..right && point.y in top..bottom
    fun intersect(other: Rect) = Rect(max(left, other.left), max(top, other.top), min(right, other.right), min(bottom, other.bottom))
    fun grow(by: Double) = Rect(left - by, top - by, right + by, bottom + by)

    companion object { val ZERO = Rect(0.0, 0.0, 0.0, 0.0) }
}

/** Something on screen the model can refer to by id. Frames are in screen pixels. */
data class ScreenElement(
    val id: String,
    val role: String,
    val label: String,
    val frame: Rect,
    val value: String = "",
    val isEnabled: Boolean = true,
    val isFocused: Boolean = false,
    val isSecure: Boolean = false,
    /** Where a link leads. Used here only and never sent to the model. */
    val destination: String? = null,
) {
    val isTextInput get() = role in TEXT_INPUTS

    companion object { private val TEXT_INPUTS = setOf("field", "textarea", "search") }
}

/** `region` is the part of the screen the image shows. */
class ScreenImage(val jpeg: ByteArray, val width: Int, val height: Int, val region: Rect)

enum class CoordinateSpace {
    PIXELS, GRID_1000, FRACTION;

    fun extent(image: ScreenImage) = when (this) {
        PIXELS -> Point(image.width.toDouble(), image.height.toDouble())
        GRID_1000 -> Point(1000.0, 1000.0)
        FRACTION -> Point(1.0, 1.0)
    }

    /** Some models answer in fractions whatever they are asked for. A place such as 0.82,0.01 can't be anything else. */
    fun usedFor(point: Point) =
        if (point.x <= 1 && point.y <= 1 && (point.x % 1 != 0.0 || point.y % 1 != 0.0)) FRACTION else this

    fun text(point: Point): String =
        if (this == FRACTION) String.format(Locale.ROOT, "%.3f,%.3f", point.x, point.y) else "${point.x.roundToInt()},${point.y.roundToInt()}"
}

data class Snapshot(
    val appName: String,
    val appId: String,
    val title: String = "",
    val elements: List<ScreenElement> = emptyList(),
    val overview: ScreenImage? = null,
    val closeUp: ScreenImage? = null,
    /** The web page in front, when a browser is. */
    val page: String? = null,
    /** What the phone says about itself, such as the time and the battery. */
    val facts: String = "",
    /** The app forbids pictures of itself. */
    val isProtected: Boolean = false,
    val isKeyboardUp: Boolean = false,
    /** What Spaceleap has drawn over the screen. */
    val drawings: List<Drawing> = emptyList(),
) {
    val site get() = page?.let(Site::name)
    val focused get() = elements.firstOrNull { it.isFocused }
    fun element(id: String) = elements.firstOrNull { it.id == id }

    /** The smallest element under a point, which is the one a tap there would hit. */
    fun elementAt(point: Point) = elements.filter { point in it.frame }.minByOrNull { it.frame.width * it.frame.height }

    /** Whether the elements alone describe the screen well enough to work without a picture. */
    val isWellDescribed: Boolean
        get() {
            val controls = elements.filter { it.role in CONTROLS }
            val named = controls.count { it.label.isNotEmpty() }
            return named >= 6 && named * 10 >= controls.size * 8
        }

    fun screenPoint(model: Point, space: CoordinateSpace): Point? {
        val image = overview ?: return null
        val extent = space.usedFor(model).extent(image)
        if (model.x < 0 || model.y < 0 || model.x > extent.x || model.y > extent.y) return null
        return Point(image.region.left + model.x / extent.x * image.region.width, image.region.top + model.y / extent.y * image.region.height)
    }

    fun modelPoint(screen: Point, space: CoordinateSpace): Point? {
        val image = overview?.takeIf { screen in it.region } ?: return null
        val extent = space.extent(image)
        return Point((screen.x - image.region.left) / image.region.width * extent.x, (screen.y - image.region.top) / image.region.height * extent.y)
    }

    companion object { val CONTROLS = setOf("button", "link", "tab", "checkbox", "switch", "radio", "field", "search", "textarea", "item") }
}

object Site {
    /** The part of an address that identifies a site: its host without "www". */
    fun name(address: String): String? {
        val uri = runCatching { URI(address) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        return uri.host?.lowercase()?.removePrefix("www.")
    }

    /** Reads what an address bar shows, which usually leaves out "https://". Search words give null. */
    fun shown(text: String): String? {
        val plain = text.trim()
        if (plain.isEmpty() || plain.any(Char::isWhitespace)) return null
        if ("://" in plain) return plain
        val host = plain.takeWhile { it !in "/?#:" }
        val ending = host.substringAfterLast('.', "")
        return if (ending.length >= 2 && ending.all(Char::isLetter)) "https://$plain" else null
    }
}

object ImageSizer {
    private const val MAX_EDGE = 1568.0
    private const val MAX_TILES = 1568
    private const val TILE = 28.0

    /** The largest size no provider in use has to shrink again, so the model's positions map straight back to the screen. */
    fun fit(width: Int, height: Int, maxWidth: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0) return width to height
        val ratio = height.toDouble() / width
        var wide = floor(minOf(maxWidth.toDouble(), width.toDouble(), MAX_EDGE, MAX_EDGE / ratio))
        while (wide > TILE && ceil(wide / TILE) * ceil((wide * ratio) / TILE) > MAX_TILES) wide -= 4
        return wide.toInt() to max(1, (wide * ratio).roundToInt())
    }
}
