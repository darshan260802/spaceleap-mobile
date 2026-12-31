package app.spaceleap.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import app.spaceleap.core.Artwork
import app.spaceleap.core.Mark
import app.spaceleap.core.MarkLayout
import app.spaceleap.core.Rect
import app.spaceleap.core.SketchPart
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** The character's own orange, for everything it draws. */
internal val orange = Color(1f, 0.47f, 0.24f)
private val nightInk = Color(0.06f, 0.06f, 0.06f)

@Composable internal fun labelStyle(): TextStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold, color = Color.White)

/** Draws marks, boards and pictures. `now` is by the uptime clock, and everything grows in as if drawn by hand. */
internal class InkArt(private val scope: DrawScope, private val measurer: TextMeasurer, private val words: TextStyle, private val isStill: Boolean) {
    private val dp = scope.density.toDouble()
    private fun dp(value: Double) = (value * dp).toFloat()

    fun draw(item: InkItem, now: Long) {
        val age = if (isStill) 10.0 else (now - item.born) / 1000.0
        val fade = item.leaving?.let { (1 - (now - it) / Ink.LEAVING.toFloat()).coerceIn(0f, 1f) } ?: 1f
        if (fade == 0f) return
        when (val shape = item.shape) {
            is InkItem.Shape.Around -> around(item, shape.shape, age, fade)
            is InkItem.Shape.Grid -> grid(item.frame, shape, age, fade)
            is InkItem.Shape.Picture -> picture(shape.art, item.frame, age, fade)
        }
    }

    private fun grown(age: Double) = (1 - (1 - min(1.0, age / 0.45)).pow(3)).toFloat()

    // Marks around something

    private fun around(item: InkItem, shape: Mark.Shape, age: Double, fade: Float) = with(scope) {
        val screen = Rect(0.0, 0.0, size.width.toDouble(), size.height.toDouble())
        val outline = when (shape) {
            Mark.Shape.CIRCLE -> Rect(item.frame.left - 11 * dp, item.frame.top - 9 * dp, item.frame.right + 11 * dp, item.frame.bottom + 9 * dp)
            Mark.Shape.BOX -> item.frame.grow(6 * dp)
            Mark.Shape.POINT -> item.frame
        }
        val text = measurer.measure(item.label, words, constraints = Constraints(maxWidth = dp(232.0).toInt()))
        val layout = MarkLayout.place(text.size.width + 30 * dp, text.size.height + 16 * dp, outline.intersect(screen), screen, if (shape == Mark.Shape.POINT) MarkLayout.ARROW else MarkLayout.BESIDE, dp, item.avoiding)
        val grown = grown(age)
        when (shape) {
            Mark.Shape.CIRCLE -> stroke(loop(outline), grown, fade)
            Mark.Shape.BOX -> {
                val box = Path().apply { addRoundRect(RoundRect(outline.toCompose(), CornerRadius(min(dp(12.0), outline.height.toFloat() / 3)))) }
                drawPath(box, orange.copy(alpha = 0.13f * grown * fade))
                stroke(box, grown, fade)
            }
            Mark.Shape.POINT -> {
                // A gentle nudge toward the target, so the eye finds it.
                val nudge = if (!isStill && age > 0.6) sin((age - 0.6) * 4.5) * 3.5 * dp else 0.0
                val length = max(hypot(layout.end.x - layout.start.x, layout.end.y - layout.start.y), 1.0)
                translate(((layout.end.x - layout.start.x) / length * nudge).toFloat(), ((layout.end.y - layout.start.y) / length * nudge).toFloat()) {
                    val (start, end, bend) = listOf(layout.start.toOffset(), layout.end.toOffset(), layout.bend.toOffset())
                    stroke(Path().apply { moveTo(start.x, start.y); quadraticTo(bend.x, bend.y, end.x, end.y) }, grown, fade)
                    if (grown > 0.85f) head(end, bend, fade)
                }
            }
        }
        if (item.label.isEmpty()) return@with
        // The words come in just after the line.
        val shown = ((age - 0.12) / 0.2).coerceIn(0.0, 1.0).toFloat() * fade
        val box = layout.label.toCompose()
        val corner = CornerRadius(min(box.height / 2, dp(19.0)))
        drawRoundRect(nightInk.copy(alpha = 0.94f * shown), box.topLeft, box.size, corner)
        drawRoundRect(orange.copy(alpha = 0.85f * shown), box.topLeft, box.size, corner, Stroke(dp(1.25)))
        drawText(text, topLeft = Offset(box.center.x - text.size.width / 2, box.center.y - text.size.height / 2), alpha = shown)
    }

    /** A line with a dark edge, so it can be seen on any page. */
    private fun stroke(path: Path, grown: Float, fade: Float, width: Float = dp(3.5), colour: Color = orange) = with(scope) {
        val line = if (grown < 1) part(path, grown) else path
        drawPath(line, nightInk.copy(alpha = 0.6f * fade), style = Stroke(width + dp(3.0), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(line, colour.copy(alpha = colour.alpha * fade), style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }

    private fun part(path: Path, share: Float): Path {
        val drawn = Path()
        val measure = PathMeasure().apply { setPath(path, false) }
        measure.getSegment(0f, measure.length * share, drawn, true)
        return drawn
    }

    private fun head(at: Offset, from: Offset, fade: Float) {
        val angle = atan2((at.y - from.y).toDouble(), (at.x - from.x).toDouble())
        fun wing(turn: Double) = Offset(at.x - (cos(angle + turn) * 14 * dp).toFloat(), at.y - (sin(angle + turn) * 14 * dp).toFloat())
        val (one, other) = wing(0.52) to wing(-0.52)
        stroke(Path().apply { moveTo(one.x, one.y); lineTo(at.x, at.y); lineTo(other.x, other.y) }, 1f, fade)
    }

    /** Once round and a little further, not quite closed, the way a pen does it. */
    private fun loop(rect: Rect) = Path().apply {
        val steps = 72
        for (step in 0..steps) {
            val turn = step / steps.toDouble()
            val angle = -2.2 + turn * 2 * PI * 1.06
            val off = 1 + 0.035 * (turn - 0.5)
            val x = (rect.center.x + cos(angle) * rect.width / 2 * off).toFloat(); val y = (rect.center.y + sin(angle) * rect.height / 2 * off).toFloat()
            if (step == 0) moveTo(x, y) else lineTo(x, y)
        }
    }

    // Boards

    private fun grid(frame: Rect, grid: InkItem.Shape.Grid, age: Double, fade: Float) = with(scope) {
        val grown = grown(age)
        val area = frame.toCompose()
        card(area.inflate(dp(14.0)), dp(24.0), 0.86f * grown * fade)
        val wide = area.width / grid.columns; val tall = area.height / grid.rows
        val lines = (1 until grid.columns).map { Offset(area.left + it * wide, area.top) to Offset(area.left + it * wide, area.bottom) } + (1 until grid.rows).map { Offset(area.left, area.top + it * tall) to Offset(area.right, area.top + it * tall) }
        for ((from, to) in lines) drawLine(Color.White.copy(alpha = 0.34f * fade), from, from + (to - from) * grown, dp(2.5), StrokeCap.Round)
        for ((number, text) in grid.cells) {
            val middle = Offset(area.left + ((number - 1) % grid.columns + 0.5f) * wide, area.top + ((number - 1) / grid.columns + 0.5f) * tall)
            val half = min(wide, tall) * 0.27f
            val width = max(dp(5.0), half * 0.17f)
            when (text.uppercase()) {
                "X" -> for (way in listOf(1, -1)) drawLine(orange.copy(alpha = fade), Offset(middle.x - half * way, middle.y - half), Offset(middle.x + half * way, middle.y + half), width, StrokeCap.Round)
                "O" -> drawCircle(Color.White.copy(alpha = fade), half, middle, style = Stroke(width))
                else -> {
                    val size = (min(wide, tall) * if (text.length < 3) 0.42f else 0.2f)
                    val written = measurer.measure(text, words.copy(fontSize = size.toSp(), lineHeight = (size * 1.2f).toSp(), color = orange), maxLines = 2, constraints = Constraints(maxWidth = (wide * 0.92f).toInt()))
                    drawText(written, topLeft = Offset(middle.x - written.size.width / 2, middle.y - written.size.height / 2), alpha = fade)
                }
            }
        }
    }

    private fun card(area: androidx.compose.ui.geometry.Rect, radius: Float, strength: Float) = with(scope) {
        drawRoundRect(nightInk.copy(alpha = strength), area.topLeft, area.size, CornerRadius(radius))
        drawRoundRect(Color.White.copy(alpha = 0.13f * strength), area.topLeft, area.size, CornerRadius(radius), Stroke(dp(1.0)))
    }

    // Pictures

    /** A drawing on its own dark card, so it looks the same over any page, or straight on the screen. Its shapes follow each other in quickly. */
    private fun picture(art: Artwork, frame: Rect, age: Double, fade: Float) = with(scope) {
        val area = frame.toCompose()
        val shapes: DrawScope.() -> Unit = {
            translate(area.left, area.top) {
                scale(area.width / art.width.toFloat(), area.height / art.height.toFloat(), Offset.Zero) {
                    art.parts.forEachIndexed { index, part ->
                        val shown = ((age - 0.65 * index / art.parts.size) / 0.4).coerceIn(0.0, 1.0)
                        if (shown > 0) shape(part, art.isOnScreen, (1 - (1 - shown).pow(3)).toFloat(), fade)
                    }
                }
            }
        }
        if (art.isOnScreen) return@with shapes()
        val whole = area.inflate(dp(10.0))
        card(whole, dp(24.0), 0.95f * min(1.0, age / 0.25).toFloat() * fade)
        clipPath(Path().apply { addRoundRect(RoundRect(whole, CornerRadius(dp(24.0)))) }, block = shapes)
    }

    private fun DrawScope.shape(part: SketchPart, isOnScreen: Boolean, grown: Float, fade: Float) {
        val opacity = part.number("opacity", 1.0).toFloat().coerceIn(0f, 1f) * fade
        val fill = Paints.colour(part.style["fill"] ?: if (part.tag == "text") "white" else "none")
        val stroke = Paints.colour(part.style["stroke"] ?: "none")
        val width = part.number("stroke-width", 1.0).toFloat()
        val (a, b, c, d) = part.matrix
        val place = Matrix().apply { this[0, 0] = a.toFloat(); this[0, 1] = b.toFloat(); this[1, 0] = c.toFloat(); this[1, 1] = d.toFloat(); this[3, 0] = part.matrix[4].toFloat(); this[3, 1] = part.matrix[5].toFloat() }
        withTransform({ transform(place) }) {
            if (part.tag == "text") return@withTransform text(part, fill ?: Color.White, isOnScreen, opacity * grown)
            val path = Paints.path(part) ?: return@withTransform
            if (fill != null) drawPath(path, fill, alpha = opacity * grown)
            if (stroke == null || width <= 0) return@withTransform
            val line = if (grown < 1) part(path, grown) else path
            // Without a card behind it, a dark edge keeps a line visible on white pages.
            if (isOnScreen && fill == null) drawPath(line, nightInk, 0.6f * stroke.alpha * opacity, Stroke(width + dp(3.0) / part.scale.toFloat().coerceAtLeast(0.01f), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(line, stroke, opacity, Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }

    private fun DrawScope.text(part: SketchPart, colour: Color, isOnScreen: Boolean, opacity: Float) {
        val size = part.number("font-size", 24.0).toFloat()
        val style = words.copy(fontSize = size.toSp(), lineHeight = (size * 1.2f).toSp(), color = colour, shadow = if (isOnScreen) Shadow(nightInk, blurRadius = dp(3.0)) else null)
        val written = measurer.measure(part.words, style, softWrap = false)
        val left = part.number("x").toFloat() - when (part.style["text-anchor"]) { "middle" -> written.size.width / 2f; "end" -> written.size.width.toFloat(); else -> 0f }
        val top = part.number("y").toFloat() - if (part.style["dominant-baseline"] == "middle") written.size.height / 2f else written.firstBaseline
        drawText(written, topLeft = Offset(left, top), alpha = opacity)
    }
}

/** Reads the colours and shapes of SVG. */
internal object Paints {
    private val names = mapOf("black" to 0x000000, "white" to 0xFFFFFF, "orange" to 0xFF783D, "red" to 0xEF4444, "green" to 0x22C55E, "blue" to 0x3B82F6, "yellow" to 0xFACC15, "purple" to 0xA855F7, "violet" to 0x8B5CF6, "indigo" to 0x6366F1,
        "pink" to 0xF9A8D4, "brown" to 0x92400E, "gold" to 0xFFD700, "gray" to 0x808080, "grey" to 0x808080, "silver" to 0xC0C0C0, "lightgray" to 0xD3D3D3, "lightgrey" to 0xD3D3D3, "darkgray" to 0x555555, "darkgrey" to 0x555555, "cyan" to 0x22D3EE,
        "aqua" to 0x22D3EE, "teal" to 0x14B8A6, "lime" to 0x84CC16, "magenta" to 0xD946EF, "navy" to 0x1E3A8A, "skyblue" to 0x87CEEB, "lightblue" to 0xADD8E6, "darkblue" to 0x1E40AF, "lightgreen" to 0x90EE90, "darkgreen" to 0x166534,
        "maroon" to 0x7F1D1D, "olive" to 0x808000, "beige" to 0xF5F5DC, "tan" to 0xD2B48C, "coral" to 0xFF7F50, "salmon" to 0xFA8072, "crimson" to 0xDC143C, "turquoise" to 0x40E0D0, "khaki" to 0xF0E68C, "ivory" to 0xFFFFF0)

    /** Null for "none". Something that can't be read is drawn in Spaceleap's own orange rather than left out. */
    fun colour(text: String): Color? {
        val plain = text.trim().lowercase()
        if (plain.isEmpty() || plain == "none" || plain == "transparent") return null
        names[plain]?.let { return Color(0xFF000000 or it.toLong()) }
        if (plain.startsWith("#")) {
            val digits = plain.drop(1).let { if (it.length in 3..4) it.map { digit -> "$digit$digit" }.joinToString("") else it }
            val value = digits.toLongOrNull(16)
            if (value != null && digits.length == 6) return Color(0xFF000000 or value)
            if (value != null && digits.length == 8) return Color((value and 0xFF shl 24) or (value shr 8))
        }
        val parts = Regex("-?[\\d.]+%?").findAll(plain).map(MatchResult::value).toList()
        fun number(index: Int, whole: Float) = parts[index].let { if (it.endsWith("%")) it.dropLast(1).toFloat() / 100 else it.toFloat() / whole }.coerceIn(0f, 1f)
        if (parts.size < 3) return orange
        val alpha = if (parts.size > 3) number(3, 1f) else 1f
        return when {
            plain.startsWith("rgb") -> Color(number(0, 255f), number(1, 255f), number(2, 255f), alpha)
            plain.startsWith("hsl") -> Color.hsl((parts[0].toFloat() % 360 + 360) % 360, number(1, 100f), number(2, 100f), alpha)
            else -> orange
        }
    }

    fun path(part: SketchPart): Path? {
        fun n(name: String) = part.number(name).toFloat()
        val path = Path()
        when (part.tag) {
            "rect" -> path.addRoundRect(RoundRect(n("x"), n("y"), n("x") + n("width"), n("y") + n("height"), CornerRadius(n("rx"))))
            "circle" -> path.addOval(androidx.compose.ui.geometry.Rect(Offset(n("cx"), n("cy")), n("r")))
            "ellipse" -> path.addOval(androidx.compose.ui.geometry.Rect(Offset(n("cx") - n("rx"), n("cy") - n("ry")), Size(n("rx") * 2, n("ry") * 2)))
            "line" -> { path.moveTo(n("x1"), n("y1")); path.lineTo(n("x2"), n("y2")) }
            "polyline", "polygon" -> {
                val numbers = Regex("-?\\d*\\.?\\d+(?:e-?\\d+)?").findAll(part.style["points"].orEmpty()).map { it.value.toFloat() }.toList()
                numbers.chunked(2).filter { it.size == 2 }.forEachIndexed { index, (x, y) -> if (index == 0) path.moveTo(x, y) else path.lineTo(x, y) }
                if (part.tag == "polygon") path.close()
            }
            // Written by a model, so it may be wrong. Everything else is still drawn.
            "path" -> runCatching { PathParser().parsePathString(part.style["d"].orEmpty()).toPath(path) }.getOrElse { return null }
            else -> return null
        }
        if (part.style["fill-rule"] == "evenodd") path.fillType = PathFillType.EvenOdd
        return path
    }
}
