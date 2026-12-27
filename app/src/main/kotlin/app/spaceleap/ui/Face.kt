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
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** What the face is showing. */
enum class Mood { IDLE, LISTENING, TYPING, THINKING, WORKING, PAUSED, ASKING, HAPPY, SAD }

/**
 * The app's character: a small glowing world with a moon in orbit. The eyes say what it is paying attention to and the moon says how
 * busy it is. The same artwork and timing as on the Mac.
 */
@Composable fun Face(mood: Mood, size: Dp, modifier: Modifier = Modifier, leaps: Int = 0, level: () -> Float = { 0f }) {
    val animator = remember { FaceAnimator() }
    val shown by rememberUpdatedState(mood)
    var time by remember { mutableLongStateOf(0L) }
    LaunchedEffect(leaps) { animator.leap() }
    val isStill = rememberIsStill()
    if (!isStill) LaunchedEffect(Unit) { while (true) withFrameNanos { time = it } }
    Canvas(modifier.size(size)) { draw(if (isStill) Pose.of(shown) else animator.step(shown, level().toDouble(), time / 1e9)) }
}

/** The user has turned animations off, under Accessibility or for the whole phone. */
@Composable internal fun rememberIsStill(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/** Everything the drawing depends on. Each value eases toward its target, so any mood can turn into any other. */
private data class Pose(
    val eyeOpen: Double = 1.0, val eyeSize: Double = 1.0,
    /** 1 is a happy arch, -1 a worried one. */
    val eyeArch: Double = 0.0,
    val lookX: Double = 0.0, val lookY: Double = 0.0,
    val tilt: Double = 0.0, val drop: Double = 0.0, val scale: Double = 1.0,
    /** Taller than wide above 1, squashed below it. */
    val stretch: Double = 1.0,
    /** Turns per second. */
    val moonSpeed: Double = 0.08, val moonReach: Double = 1.0,
    val smile: Double = 0.0, val glow: Double = 0.3,
    /** How much larger one eye is than the other, for a curious look. */
    val curious: Double = 0.0,
    val moonAngle: Double = 0.6,
) {
    fun eased(to: Pose, by: Double): Pose {
        fun mix(a: Double, b: Double) = a + (b - a) * by
        return Pose(mix(eyeOpen, to.eyeOpen), mix(eyeSize, to.eyeSize), mix(eyeArch, to.eyeArch), mix(lookX, to.lookX), mix(lookY, to.lookY), mix(tilt, to.tilt), mix(drop, to.drop),
            mix(scale, to.scale), stretch, mix(moonSpeed, to.moonSpeed), mix(moonReach, to.moonReach), mix(smile, to.smile), mix(glow, to.glow), mix(curious, to.curious), moonAngle)
    }

    companion object {
        fun of(mood: Mood) = when (mood) {
            Mood.IDLE -> Pose(smile = 0.35)
            Mood.LISTENING -> Pose(eyeSize = 1.16, glow = 0.5, moonSpeed = 0.14, lookY = -0.1, smile = 0.2)
            Mood.TYPING -> Pose(lookX = 0.8, lookY = 0.15, eyeOpen = 0.85, moonSpeed = 0.1)
            Mood.THINKING -> Pose(moonSpeed = 0.85, eyeOpen = 0.9, tilt = -4.0, glow = 0.45)
            Mood.WORKING -> Pose(moonSpeed = 0.45, eyeOpen = 0.62, eyeSize = 1.05, smile = 0.15, glow = 0.4)
            Mood.PAUSED -> Pose(eyeOpen = 0.42, moonSpeed = 0.02, glow = 0.12)
            Mood.ASKING -> Pose(tilt = 11.0, curious = 0.2, lookX = 0.2, lookY = -0.25, moonSpeed = 0.05, glow = 0.5)
            Mood.HAPPY -> Pose(eyeArch = 1.0, smile = 1.0, moonSpeed = 0.7, glow = 0.75, scale = 1.04)
            Mood.SAD -> Pose(eyeArch = -1.0, smile = -0.8, drop = 0.05, moonSpeed = 0.03, moonReach = 0.94, glow = 0.1, scale = 0.96)
        }
    }
}

private class FaceAnimator {
    private var pose = Pose()
    private var last = 0.0
    private var mood = Mood.IDLE
    private var since = 0.0
    private var nextBlink = 0.0
    private var glanceX = 0.0
    private var glanceY = 0.0
    private var glanceEnds = 0.0
    private var loudness = 0.0
    private var leapStart: Double? = null
    private var wantsLeap = true

    fun leap() { wantsLeap = true }

    fun step(new: Mood, level: Double, now: Double): Pose {
        val elapsed = if (last == 0.0) 0.0 else (now - last).coerceIn(0.0, 0.1)
        last = now
        if (new != mood) { mood = new; since = now }
        loudness += (level - loudness) * min(1.0, elapsed * if (level > loudness) 24 else 9)
        // Joy and disappointment pass. The result stays readable beside the face.
        val age = now - since
        val shown = if ((mood == Mood.HAPPY && age > 2.6) || (mood == Mood.SAD && age > 5)) Mood.IDLE else mood

        var target = Pose.of(shown)
        when (shown) {
            Mood.IDLE, Mood.PAUSED -> {
                if (now > glanceEnds) {
                    val isAway = Random.nextDouble() < 0.4
                    glanceX = if (isAway) Random.nextDouble(-0.6, 0.6) else 0.0
                    glanceY = if (isAway) Random.nextDouble(-0.3, 0.3) else 0.0
                    glanceEnds = now + Random.nextDouble(1.2, 3.5)
                }
                target = target.copy(lookX = target.lookX + glanceX, lookY = target.lookY + glanceY, drop = target.drop + sin(now * 1.5) * 0.012)
            }
            Mood.LISTENING -> target = target.copy(scale = target.scale + loudness * 0.09, eyeSize = target.eyeSize + loudness * 0.16, glow = target.glow + loudness * 0.6, moonReach = target.moonReach + loudness * 0.08)
            // The eyes follow the moon round.
            Mood.THINKING -> target = target.copy(lookX = cos(pose.moonAngle) * 0.85, lookY = -0.35 + sin(pose.moonAngle) * 0.4)
            Mood.WORKING -> target = target.copy(lookX = sin(now * 2.1) * 0.55)
            Mood.ASKING -> target = target.copy(tilt = target.tilt + sin(now * 1.8) * 2.5)
            Mood.HAPPY -> target = target.copy(drop = target.drop - abs(sin(age * 7)) * 0.07 * max(0.0, 1 - age / 1.2))
            Mood.SAD, Mood.TYPING -> Unit
        }
        // Quick enough to feel alive, slow enough to be seen changing.
        pose = pose.eased(target, 1 - exp(-elapsed * 11))
        pose = pose.copy(moonAngle = (pose.moonAngle + elapsed * pose.moonSpeed * 2 * PI) % (2 * PI))

        var result = pose
        if (wantsLeap) { wantsLeap = false; leapStart = now }
        leapStart?.let { result = leap((now - it) / 0.62, result); if (now - it > 0.62) leapStart = null }
        if (now > nextBlink + 0.16) nextBlink = now + Random.nextDouble(2.2, 5.5)
        if (now > nextBlink) result = result.copy(eyeOpen = result.eyeOpen * abs(1 - (now - nextBlink) / 0.08))
        return result
    }

    /** Crouch, spring up, land softly. `time` runs from 0 to 1. */
    private fun leap(time: Double, pose: Pose): Pose = when {
        time < 0.2 -> sin(time / 0.2 * PI / 2).let { crouch -> pose.copy(stretch = pose.stretch * (1 - 0.16 * crouch), drop = pose.drop + 0.035 * crouch) }
        time < 0.78 -> ((time - 0.2) / 0.58).let { flight ->
            val height = sin(flight * PI)
            pose.copy(drop = pose.drop - 0.13 * height + 0.035 * (1 - flight), stretch = pose.stretch * (1 + 0.13 * cos(flight * PI / 2)), glow = pose.glow + 0.35 * height, lookY = pose.lookY - 0.5 * height)
        }
        time < 1 -> pose.copy(stretch = pose.stretch * (1 - 0.1 * sin((time - 0.78) / 0.22 * PI)))
        else -> pose
    }
}

private val light = Color(1f, 0.93f, 0.7f)
private val body = Color(0.93f, 0.67f, 0.2f)
private val shade = Color(0.55f, 0.32f, 0.06f)
private val dusk = Color(0.17f, 0.09f, 0.03f)
private val ink = Color(0.09f, 0.05f, 0.01f)
private val moon = Color(0.92f, 0.92f, 0.92f)
private const val RING_TILT = -22.0 * PI / 180

private fun Double.f() = toFloat()

private fun DrawScope.draw(pose: Pose) {
    val side = min(size.width, size.height).toDouble()
    val centre = Offset((side / 2).f(), (side * (0.5 + pose.drop)).f())
    val radius = side * 0.325 * pose.scale

    val reach = min(radius * 1.5, side * 0.5 - abs(side * pose.drop)).f()
    if (reach > 0) drawCircle(Brush.radialGradient((radius * 0.8 / reach).f().coerceIn(0f, 0.99f) to body.copy(alpha = (0.75 * min(1.0, pose.glow)).f()), 1f to body.copy(alpha = 0f), center = centre, radius = reach), reach, centre)
    // The half of the orbit behind the world is drawn first, so the moon really passes behind it.
    orbit(pose, centre, side, isFront = false)
    scale((1 / sqrt(pose.stretch)).f(), pose.stretch.f(), centre) {
        world(centre, radius)
        translate(centre.x, centre.y) { rotate(pose.tilt.f(), Offset.Zero) { eyes(pose, radius); mouth(pose, radius) } }
    }
    orbit(pose, centre, side, isFront = true)
}

private fun DrawScope.world(centre: Offset, radius: Double) {
    val r = radius.f()
    val lit = Offset(centre.x - r * 0.42f, centre.y - r * 0.48f)
    // Lit by one sun: bright on the near side, falling into night on the far one.
    drawCircle(Brush.radialGradient(0f to light, 0.42f to body, 0.78f to shade, 1f to dusk, center = lit, radius = r * 1.72f), r, centre)
    val globe = Path().apply { addOval(androidx.compose.ui.geometry.Rect(centre, r)) }
    clipPath(globe) {
        // Bands that follow the tilt of the orbit, as on a gas giant.
        fun point(x: Double, y: Double) = Offset(centre.x + (radius * (x * cos(RING_TILT) - y * sin(RING_TILT))).f(), centre.y + (radius * (x * sin(RING_TILT) + y * cos(RING_TILT))).f())
        for ((height, width, strength) in BANDS) {
            val from = point(-1.1, height - 0.06); val over = point(0.0, height + 0.24); val to = point(1.1, height - 0.06)
            drawPath(Path().apply { moveTo(from.x, from.y); quadraticTo(over.x, over.y, to.x, to.y) }, shade.copy(alpha = strength.f()), style = Stroke((radius * width).f()))
        }
        val shine = Offset(centre.x - r * 0.4f, centre.y - r * 0.64f)
        scale(1.8f, 1f, shine) { drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.42f), Color.Transparent), shine, r * 0.27f), r * 0.27f, shine) }
    }
    // A thin line of starlight on the dark edge keeps it apart from the black behind.
    drawCircle(Brush.linearGradient(listOf(Color.Transparent, light.copy(alpha = 0.4f)), lit, Offset(centre.x + r * 0.75f, centre.y + r * 0.75f)), r * 0.98f, centre, style = Stroke(r * 0.04f))
}

private val BANDS = listOf(Triple(-0.62, 0.16, 0.2), Triple(-0.3, 0.07, 0.14), Triple(0.3, 0.2, 0.2), Triple(0.68, 0.12, 0.24))

private fun DrawScope.eyes(pose: Pose, radius: Double) {
    for (side in listOf(-1.0, 1.0)) {
        val growth = pose.eyeSize * (1 + side * pose.curious)
        val width = radius * 0.27 * growth
        val height = max(radius * 0.07, radius * 0.56 * growth * pose.eyeOpen)
        val x = side * radius * 0.37 + pose.lookX * radius * 0.2
        val y = -radius * 0.04 + pose.lookY * radius * 0.2
        val arch = abs(pose.eyeArch).coerceAtMost(1.0)
        if (arch < 1) {
            drawRoundRect(ink.copy(alpha = (1 - arch).f()), Offset((x - width / 2).f(), (y - height / 2).f()), Size(width.f(), height.f()), CornerRadius((min(width, height) / 2).f()))
            // A glint makes the eye look wet rather than painted on.
            if (pose.eyeOpen > 0.5) drawCircle(Color.White.copy(alpha = (0.9 * (1 - arch)).f()), (width * 0.17).f(), Offset((x - width * 0.14).f(), (y - height * 0.24).f()))
        }
        if (arch > 0.02) {
            val half = radius * 0.21
            val rise = radius * 0.26 * if (pose.eyeArch > 0) 1.0 else -0.1
            val slope = if (pose.eyeArch < 0) side * radius * 0.1 else 0.0
            val path = Path().apply { moveTo((x - half).f(), (y + rise * 0.35 - slope).f()); quadraticTo(x.f(), (y - rise * 1.3).f(), (x + half).f(), (y + rise * 0.35 + slope).f()) }
            drawPath(path, ink.copy(alpha = arch.f()), style = Stroke((radius * 0.15).f(), cap = StrokeCap.Round))
        }
    }
}

private fun DrawScope.mouth(pose: Pose, radius: Double) {
    val strength = min(1.0, abs(pose.smile) * 1.6)
    if (strength <= 0.05) return
    val x = pose.lookX * radius * 0.12
    val y = radius * 0.46 + pose.lookY * radius * 0.08
    val half = radius * (0.12 + 0.1 * abs(pose.smile))
    val path = Path().apply { moveTo((x - half).f(), y.f()); quadraticTo(x.f(), (y + radius * 0.26 * pose.smile).f(), (x + half).f(), y.f()) }
    drawPath(path, ink.copy(alpha = strength.f()), style = Stroke((radius * 0.095).f(), cap = StrokeCap.Round))
}

private fun DrawScope.orbit(pose: Pose, centre: Offset, side: Double, isFront: Boolean) {
    // Wide enough to clear the eyes: the near side passes under the chin.
    val wide = side * 0.435 * pose.moonReach
    val tall = side * 0.27
    fun point(angle: Double): Offset {
        val x = cos(angle) * wide; val y = sin(angle) * tall
        return Offset(centre.x + (x * cos(RING_TILT) - y * sin(RING_TILT)).f(), centre.y + (x * sin(RING_TILT) + y * cos(RING_TILT)).f())
    }
    // A trail fades out behind the moon and grows longer with speed.
    val length = min(2.4, 0.5 + pose.moonSpeed * 2.4)
    val pieces = 22
    for (index in 0 until pieces) {
        val from = pose.moonAngle - length * (index + 1) / pieces
        val to = pose.moonAngle - length * index / pieces
        if ((sin((from + to) / 2) >= 0) == isFront) drawLine(moon.copy(alpha = (0.7 * (1 - index.toDouble() / pieces)).f()), point(from), point(to), (side * 0.032).f())
    }
    if ((sin(pose.moonAngle) >= 0) != isFront) return
    // Slightly larger when nearer.
    val near = (side * (0.055 + 0.012 * sin(pose.moonAngle))).f()
    val place = point(pose.moonAngle)
    drawCircle(Brush.radialGradient(listOf(Color.White, moon, Color(0.5f, 0.5f, 0.5f)), Offset(place.x - near * 0.4f, place.y - near * 0.4f), near * 2.1f), near, place)
}
