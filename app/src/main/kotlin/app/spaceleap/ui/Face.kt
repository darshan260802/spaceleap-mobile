package app.spaceleap.ui

import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** What the face is showing. */
enum class Mood { IDLE, LISTENING, TYPING, THINKING, WORKING, PAUSED, ASKING, HAPPY, SAD }

/**
 * The app's character: a small glowing world with a moon in orbit. The eyes say what it is paying attention to and the moon says how
 * busy it is. The same artwork as on the Mac. How it moves is in FaceAnimator.
 */
@Composable fun Face(mood: Mood, size: Dp, modifier: Modifier = Modifier, leaps: Int = 0, pokes: Int = 0, around: () -> Surroundings = { Surroundings() }, level: () -> Float = { 0f }) {
    val animator = remember { FaceAnimator() }
    val shown by rememberUpdatedState(mood)
    val isStill = rememberIsStill()
    var pose by remember { androidx.compose.runtime.mutableStateOf(FaceAnimator.target(mood)) }
    var known by remember { mutableLongStateOf(pokes.toLong()) }
    LaunchedEffect(leaps) { animator.play(FaceAnimator.Gesture.LEAP) }
    LaunchedEffect(pokes) { if (pokes > known) animator.poke(); known = pokes.toLong() }
    LaunchedEffect(isStill) { while (true) withFrameNanos { pose = animator.step(shown, level().toDouble(), around(), it / 1e9, isStill) } }
    Canvas(modifier.size(size)) { draw(pose) }
}

/** The user has turned animations off, under Accessibility or for the whole phone. */
@Composable internal fun rememberIsStill(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

private val light = Color(1f, 0.8f, 0.7f)
private val body = Color(0.95f, 0.33f, 0.12f)
private val shade = Color(0.55f, 0.16f, 0.05f)
private val dusk = Color(0.17f, 0.05f, 0.02f)
private val ink = Color(0.09f, 0.03f, 0.01f)
private const val RING_TILT = -22.0 * PI / 180

private fun Double.f() = toFloat()

private fun DrawScope.draw(pose: Pose) {
    val side = min(size.width, size.height).toDouble()
    val centre = Offset((side / 2).f(), (side * (0.5 + pose[Part.DROP])).f())
    val radius = side * 0.325 * pose[Part.SCALE]
    val stretch = pose[Part.STRETCH]

    val reach = min(radius * 1.5, side * 0.5 - abs(side * pose[Part.DROP])).f()
    if (reach > 0) drawCircle(Brush.radialGradient((radius * 0.8 / reach).f().coerceIn(0f, 0.99f) to body.copy(alpha = (0.75 * pose[Part.GLOW].coerceIn(0.0, 1.0)).f()), 1f to body.copy(alpha = 0f), center = centre, radius = reach), reach, centre)
    // The half of the orbit behind the world is drawn first, so the moon really passes behind it.
    orbit(pose, centre, side, isFront = false)
    scale((1 / sqrt(stretch)).f(), stretch.f(), centre) {
        world(centre, radius, pose[Part.SPIN])
        translate(centre.x, centre.y) { rotate(pose[Part.TILT].f(), Offset.Zero) { eyes(pose, radius); mouth(pose, radius) } }
    }
    orbit(pose, centre, side, isFront = true)
}

private fun DrawScope.world(centre: Offset, radius: Double, spin: Double) {
    val r = radius.f()
    val lit = Offset(centre.x - r * 0.42f, centre.y - r * 0.48f)
    // Lit by one sun: bright on the near side, falling into night on the far one.
    drawCircle(Brush.radialGradient(0f to light, 0.42f to body, 0.78f to shade, 1f to dusk, center = lit, radius = r * 1.72f), r, centre)
    val globe = Path().apply { addOval(Rect(centre, r)) }
    clipPath(globe) {
        // Bands that follow the tilt of the orbit, as on a gas giant.
        fun point(x: Double, y: Double) = Offset(centre.x + (radius * (x * cos(RING_TILT) - y * sin(RING_TILT))).f(), centre.y + (radius * (x * sin(RING_TILT) + y * cos(RING_TILT))).f())
        for ((height, width, strength) in BANDS) {
            val from = point(-1.1, height - 0.06); val over = point(0.0, height + 0.24); val to = point(1.1, height - 0.06)
            drawPath(Path().apply { moveTo(from.x, from.y); quadraticTo(over.x, over.y, to.x, to.y) }, shade.copy(alpha = strength.f()), style = Stroke((radius * width).f()))
        }
        // Two storms drift past as it turns. They are slow and faint: felt rather than seen.
        for ((start, height, width) in STORMS) {
            val turn = spin + start
            if (cos(turn) <= 0) continue
            val place = point(sin(turn) * 0.86, height)
            val wide = (radius * width * max(0.25, cos(turn))).f()
            drawOval(shade.copy(alpha = (0.4 * cos(turn)).f()), Offset(place.x - wide / 2, place.y - r * 0.06f), Size(wide, r * 0.12f))
        }
        val shine = Offset(centre.x - r * 0.4f, centre.y - r * 0.64f)
        scale(1.8f, 1f, shine) { drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.42f), Color.Transparent), shine, r * 0.27f), r * 0.27f, shine) }
    }
    // A thin line of starlight on the dark edge keeps it apart from the black behind.
    drawCircle(Brush.linearGradient(listOf(Color.Transparent, light.copy(alpha = 0.4f)), lit, Offset(centre.x + r * 0.75f, centre.y + r * 0.75f)), r * 0.98f, centre, style = Stroke(r * 0.04f))
}

private val BANDS = listOf(Triple(-0.62, 0.16, 0.2), Triple(-0.3, 0.07, 0.14), Triple(0.3, 0.2, 0.2), Triple(0.68, 0.12, 0.24))
private val STORMS = listOf(Triple(0.0, 0.52, 0.34), Triple(3.4, -0.5, 0.24))

private fun DrawScope.eyes(pose: Pose, radius: Double) {
    // One shape at a time. The eye closes first and opens again as a smile or a lid, so the two are never seen together.
    val arch = abs(pose[Part.EYE_ARCH]).coerceAtMost(1.0)
    val lids = pose[Part.LIDS].coerceIn(0.0, 1.0)
    val closed = max(arch, lids)
    for (side in listOf(-1.0, 1.0)) {
        val growth = pose[Part.EYE_SIZE] * (1 + side * pose[Part.CURIOUS])
        val width = radius * 0.27 * growth
        val x = side * radius * 0.37 + pose[Part.LOOK_X] * radius * 0.2
        val y = -radius * 0.04 + pose[Part.LOOK_Y] * radius * 0.2
        if (closed < 0.5) {
            val open = pose[Part.EYE_OPEN] * (1 - closed * 2)
            val height = max(radius * 0.09, radius * 0.56 * growth * open)
            drawRoundRect(ink, Offset((x - width / 2).f(), (y - height / 2).f()), Size(width.f(), height.f()), CornerRadius((min(width, height) / 2).f()))
            // A glint makes the eye look wet rather than painted on.
            if (open > 0.5) drawCircle(Color.White.copy(alpha = 0.9f), (width * 0.17).f(), Offset((x - width * 0.14).f(), (y - height * 0.24).f()))
            continue
        }
        // From a flat line to its full curve.
        val bend = (closed - 0.5) * 2
        val half = radius * 0.2
        val isLid = lids > arch
        val rise = radius * (if (isLid) -0.13 else if (pose[Part.EYE_ARCH] > 0) 0.26 else -0.03) * bend
        val slope = if (!isLid && pose[Part.EYE_ARCH] < 0) side * radius * 0.1 * bend else 0.0
        val path = Path().apply { moveTo((x - half).f(), (y + rise * 0.35 - slope).f()); quadraticTo(x.f(), (y - rise * 1.3).f(), (x + half).f(), (y + rise * 0.35 + slope).f()) }
        drawPath(path, ink, style = Stroke((radius * if (isLid) 0.11 else 0.15).f(), cap = StrokeCap.Round))
    }
}

private fun DrawScope.mouth(pose: Pose, radius: Double) {
    val x = pose[Part.LOOK_X] * radius * 0.12
    val y = radius * 0.46 + pose[Part.LOOK_Y] * radius * 0.08
    val blush = pose[Part.BLUSH].coerceIn(0.0, 1.0)
    if (blush > 0.02) for (side in listOf(-1.0, 1.0)) {
        val cheek = Offset((side * radius * 0.6 + x).f(), (radius * 0.285).f())
        scale(1.7f, 1f, cheek) { drawCircle(Brush.radialGradient(listOf(light.copy(alpha = (0.75 * blush).f()), light.copy(alpha = 0f)), cheek, (radius * 0.13).f()), (radius * 0.13).f(), cheek) }
    }
    val smile = pose[Part.SMILE]
    val open = pose[Part.MOUTH_OPEN].coerceAtMost(1.0)
    if (open > 0.06) {
        val wide = radius * (0.17 + 0.1 * open + 0.1 * max(0.0, smile)); val tall = radius * 0.34 * open
        return drawOval(ink, Offset((x - wide / 2).f(), (y - tall * 0.3).f()), Size(wide.f(), tall.f()))
    }
    val strength = min(1.0, abs(smile) * 1.6)
    if (strength <= 0.05) return
    val half = radius * (0.12 + 0.1 * min(1.0, abs(smile)))
    val tongue = pose[Part.TONGUE].coerceAtMost(1.0)
    if (tongue > 0.05) drawRoundRect(light, Offset((x + half * 0.15).f(), (y + radius * 0.02).f()), Size((radius * 0.15).f(), (radius * 0.17 * tongue).f()), CornerRadius((radius * 0.07).f()))
    val path = Path().apply { moveTo((x - half).f(), y.f()); quadraticTo(x.f(), (y + radius * 0.26 * smile).f(), (x + half).f(), y.f()) }
    drawPath(path, ink.copy(alpha = strength.f()), style = Stroke((radius * 0.095).f(), cap = StrokeCap.Round))
}

private fun DrawScope.orbit(pose: Pose, centre: Offset, side: Double, isFront: Boolean) {
    // Wide enough to clear the eyes: the near side passes under the chin.
    val wide = side * 0.435 * pose[Part.MOON_REACH]
    val tall = side * 0.27
    val angle = pose[Part.MOON_ANGLE]
    val metal = pose[Part.GOLD_MOON].coerceIn(0.0, 1.0)
    val moon = Color((0.92 + 0.08 * metal).f(), (0.92 - 0.13 * metal).f(), (0.92 - 0.6 * metal).f())
    fun point(angle: Double): Offset {
        val x = cos(angle) * wide; val y = sin(angle) * tall
        return Offset(centre.x + (x * cos(RING_TILT) - y * sin(RING_TILT)).f(), centre.y + (x * sin(RING_TILT) + y * cos(RING_TILT)).f())
    }
    // A trail fades out behind the moon and grows longer with speed.
    val length = min(2.4, 0.5 + pose[Part.MOON_SPEED] * 2.4)
    val pieces = 22
    for (index in 0 until pieces) {
        val from = angle - length * (index + 1) / pieces
        val to = angle - length * index / pieces
        if ((sin((from + to) / 2) >= 0) == isFront) drawLine(moon.copy(alpha = (0.7 * (1 - index.toDouble() / pieces)).f()), point(from), point(to), (side * 0.032).f())
    }
    if ((sin(angle) >= 0) != isFront) return
    // Slightly larger when nearer.
    val near = (side * (0.055 + 0.012 * sin(angle))).f()
    val place = point(angle)
    drawCircle(Brush.radialGradient(listOf(Color.White, moon, Color(0.5f, 0.5f, 0.5f)), Offset(place.x - near * 0.4f, place.y - near * 0.4f), near * 2.1f), near, place)
}
