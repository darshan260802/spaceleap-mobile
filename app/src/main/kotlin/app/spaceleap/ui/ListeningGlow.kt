package app.spaceleap.ui

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativePaint
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** How far the hills may rise from the edge. The window needs this much room round the pill. */
val glowRoom = 14.dp

/**
 * The edge of the pill while Spaceleap listens: a thin line, from which a voice raises hills of colour. Every syllable starts at the character
 * and runs along both sides to the far end, so what is seen is what is being said. In silence only the line is left.
 */
@Composable fun BoxScope.ListeningGlow(isOn: Boolean, radius: Dp, level: () -> Float) {
    val strength by animateFloatAsState(if (isOn) 1f else 0f, tween(350), label = "glow")
    if (strength == 0f) return
    val voice = remember { VoiceTrace() }
    var time by remember { mutableFloatStateOf(0f) }
    if (!rememberIsStill()) LaunchedEffect(Unit) {
        var began = 0L
        while (true) withFrameNanos { now -> if (began == 0L) began = now; time = (now - began) / 1e9f; voice.hear(level(), time) }
    }
    Canvas(Modifier.matchParentSize()) { draw(voice, time, strength, radius.toPx()) }
}

/** The colours lie over each other, the widest hills at the back. `crests` and `drift` differ, so the skyline never repeats. */
private class Hill(val colour: Color, val reach: Float, val crests: Pair<Int, Int>, val drift: Pair<Float, Float>, val start: Float)

private val hills = listOf(
    Hill(Color(0.36f, 0.36f, 1f), 13f, 8 to 13, 0.9f to -1.5f, 0f),
    Hill(Color(0.9f, 0.16f, 0.95f), 12.5f, 10 to 17, -1.3f to 1.9f, 1.7f),
    Hill(Color(1f, 0.3f, 0.42f), 10f, 11 to 19, 1.6f to -2.2f, 3.1f),
    Hill(Color(1f, 0.72f, 0.12f), 8f, 13 to 22, -1.9f to 2.6f, 4.4f),
)

private fun DrawScope.draw(voice: VoiceTrace, time: Float, strength: Float, radius: Float) {
    val inset = 0.75.dp.toPx()
    val box = Rect(inset, inset, size.width - inset, size.height - inset)
    val corner = min(radius - inset, box.height / 2)
    val line = Path().apply { addRoundRect(RoundRect(box, CornerRadius(corner))) }
    val canvas = drawContext.canvas
    if (voice.now > 0.01f || voice.earlier(1f) > 0.01f) {
        val edge = Edge(box, corner)
        val room = glowRoom.toPx()
        val whole = Rect(-room, -room, size.width + room, size.height + room)
        canvas.saveLayer(whole, Paint().apply { alpha = strength })
        for (hill in hills) {
            val band = edge.band { place, far ->
                val turn = 2 * PI.toFloat() * place
                val shape = 0.6f * sin(hill.crests.first * turn + hill.drift.first * time + hill.start) + 0.4f * sin(hill.crests.second * turn + hill.drift.second * time + hill.start * 2)
                // Only the upper part stands out, which leaves separate slim hills with long, flat feet.
                val hump = max(0f, shape + 0.3f) / 1.3f
                hill.reach.dp.toPx() * voice.earlier(far) * hump * hump
            }
            // Where two lie over each other they add up to a brighter colour, as light does.
            drawPath(band, hill.colour, blendMode = BlendMode.Screen)
        }
        // Full strength at the line, fading outward, so the tops are soft and nothing has a hard rim.
        canvas.saveLayer(whole, Paint().apply { blendMode = BlendMode.DstIn })
        canvas.drawPath(line, Paint().apply {
            style = PaintingStyle.Stroke
            strokeWidth = 15.dp.toPx()
            nativePaint.maskFilter = BlurMaskFilter(4.5.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
        })
        canvas.restore()
        canvas.restore()
    }
    drawPath(line, Color.White, alpha = strength * (0.62f + 0.33f * voice.now), style = Stroke(1.5.dp.toPx()))
}

/** The last moments of the voice, so a sound can be seen travelling. */
private class VoiceTrace {
    private val past = FloatArray(64)
    private var next = 0
    /** Follows how loud this voice usually is on this microphone. A quiet one moves the light as much as a loud one. */
    private var usual = 0.45f
    private var last = 0f
    var now = 0f
        private set

    fun hear(level: Float, time: Float) {
        if (time <= last) return
        val step = min(0.1f, time - last)
        last = time
        // Room noise shouldn't make waves.
        val sound = max(0f, level - 0.1f)
        usual = max(0.22f, if (sound > usual) usual + (sound - usual) * 0.3f else usual * 0.93f.pow(step))
        val wanted = min(1f, sound / usual)
        // Quick to rise and slower to fall, like a sound dying away.
        now += (wanted - now) * (1 - exp(-step / if (wanted > now) 0.035f else 0.16f))
        past[next] = now
        next = (next + 1) % past.size
    }

    /** The voice as it was a little while ago, for a place `far` (0 to 1) from the character. */
    fun earlier(far: Float): Float {
        val back = far.coerceIn(0f, 1f) * 30
        val whole = back.toInt()
        val part = back - whole
        fun at(frames: Int) = past[(next - 1 - frames + 2 * past.size) % past.size]
        // It loses a little strength on the way.
        return (at(whole) * (1 - part) + at(whole + 1) * part) * (1 - 0.3f * far)
    }
}

/** The outline of the pill, walked in even steps. */
private class Edge(private val box: Rect, private val radius: Float) {
    private class Spot(val point: Offset, val out: Offset, val place: Float, val far: Float)

    private val spots: List<Spot>

    init {
        val across = box.width - 2 * radius
        val down = max(0f, box.height - 2 * radius)
        val corner = PI.toFloat() / 2 * radius
        val whole = 2 * (across + down) + 4 * corner
        spots = List(COUNT) { index -> val place = index / COUNT.toFloat(); at(whole * place, across, down, corner).let { (point, out) -> Spot(point, out, place, (point.x - box.left) / box.width) } }
    }

    /** Clockwise from the top left corner's end. */
    private fun at(distance: Float, across: Float, down: Float, corner: Float): Pair<Offset, Offset> {
        fun arc(x: Float, y: Float, from: Double, along: Float): Pair<Offset, Offset> {
            val angle = from + along / radius
            val out = Offset(cos(angle).toFloat(), sin(angle).toFloat())
            return Offset(x, y) + out * radius to out
        }
        var d = distance
        if (d < across) return Offset(box.left + radius + d, box.top) to Offset(0f, -1f); d -= across
        if (d < corner) return arc(box.right - radius, box.top + radius, -PI / 2, d); d -= corner
        if (d < down) return Offset(box.right, box.top + radius + d) to Offset(1f, 0f); d -= down
        if (d < corner) return arc(box.right - radius, box.bottom - radius, 0.0, d); d -= corner
        if (d < across) return Offset(box.right - radius - d, box.bottom) to Offset(0f, 1f); d -= across
        if (d < corner) return arc(box.left + radius, box.bottom - radius, PI / 2, d); d -= corner
        if (d < down) return Offset(box.left, box.bottom - radius - d) to Offset(-1f, 0f); d -= down
        return arc(box.left + radius, box.top + radius, PI, min(d, corner))
    }

    /** The area between the edge and a skyline that stands `lift` out from it. */
    fun band(lift: (place: Float, far: Float) -> Float) = Path().apply {
        fillType = PathFillType.EvenOdd
        val moved = spots.map { it.point + it.out * lift(it.place, it.far) }
        // Curves through the midpoints have no corners.
        ((moved.last() + moved.first()) / 2f).let { moveTo(it.x, it.y) }
        moved.forEachIndexed { index, point -> ((point + moved[(index + 1) % moved.size]) / 2f).let { quadraticTo(point.x, point.y, it.x, it.y) } }
        close()
        addRoundRect(RoundRect(box, CornerRadius(radius)))
    }

    private companion object { const val COUNT = 260 }
}
