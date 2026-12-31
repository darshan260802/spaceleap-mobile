package app.spaceleap.ui

import android.graphics.BlurMaskFilter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.nativePaint
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Room round the pill for the little light that spills over its edge. */
val glowRoom = 10.dp

/**
 * The pill's own edge, lit by the character while Spaceleap listens. Every sound the user makes leaves the character as light and runs along the
 * edge to the far end, and the stars it passes shine brighter. In silence a faint light rests near the character. There is no colour but the
 * character's own.
 */
@Composable fun BoxScope.Starlight(isOn: Boolean, radius: Dp, voice: VoiceTrace, level: () -> Float) {
    val strength by animateFloatAsState(if (isOn) 1f else 0f, tween(300), label = "light")
    if (strength == 0f) return
    val isStill = rememberIsStill()
    var frame by remember { mutableLongStateOf(0L) }
    DisposableEffect(voice) { voice.begin(); onDispose(voice::end) }
    LaunchedEffect(voice) { while (true) withFrameNanos { now -> voice.hear(level(), now / 1e9); frame = now } }
    Canvas(Modifier.matchParentSize()) {
        // Reading it is what draws each frame. The voice itself is no state, because nothing else has to follow it.
        frame
        draw(voice, isStill, strength, radius.toPx())
    }
}

private const val STOPS = 32

private fun DrawScope.draw(voice: VoiceTrace, isStill: Boolean, strength: Float, radius: Float) {
    val inset = 0.5.dp.toPx()
    val edge = Path().apply { addRoundRect(RoundRect(inset, inset, size.width - inset, size.height - inset, CornerRadius(min(radius, size.height / 2) - inset))) }
    /** A line whose brightness depends on how far it is from the character and on the voice there. `blur` is how far the light spreads. */
    fun light(width: Dp, blur: Dp?, brightness: (far: Float, sound: Float) -> Float) {
        val colours = List(STOPS + 1) { index ->
            val far = index / STOPS.toFloat()
            // Without movement the whole edge brightens at once.
            val shown = if (isStill) brightness(far, voice.now * (1 - 0.5f * far)) else brightness(far, voice.earlier(far)) * voice.reveal(far)
            colour(far).copy(alpha = (shown * strength).coerceIn(0f, 1f))
        }
        drawContext.canvas.drawPath(edge, Paint().apply {
            style = PaintingStyle.Stroke
            strokeWidth = width.toPx()
            shader = LinearGradientShader(Offset.Zero, Offset(size.width, 0f), colours)
            if (blur != null) nativePaint.maskFilter = BlurMaskFilter(blur.toPx(), BlurMaskFilter.Blur.NORMAL)
        })
    }
    if (voice.isHeard) {
        // Falls inward, as light through a window does, and fades before it reaches the words.
        clipPath(edge) { light(7.dp, 11.dp) { far, sound -> 0.55f * sound * (1 - 0.35f * far) } }
        light(1.5.dp, 3.5.dp) { _, sound -> 0.4f * sound }
    }
    val breath = if (isStill) 0f else 0.05f * sin(voice.age * 1.3f)
    light(1.25.dp, null) { far, sound -> ((0.5f + breath) * (1 - far).pow(1.6f)).let { rest -> rest + (0.95f - rest) * sound } }
}

/** Orange beside the character, silver further out. */
private fun colour(far: Float): Color {
    val warmth = max(0f, 1 - far / 0.42f).pow(1.3f)
    return Color(1f, 1 - 0.52f * warmth, 1 - 0.74f * warmth)
}

/** The last moments of the voice, so a sound can be seen travelling. Used only while drawing, on the main thread. */
class VoiceTrace {
    /** One value for each sixtieth of a second. */
    private val past = FloatArray(64)
    private var next = 0
    /** Follows how loud this voice usually is on this microphone. A quiet one moves the light as much as a loud one. */
    private var usual = 0.45f
    private var last = 0.0
    private var spare = 0f
    var age = 0f
        private set
    var now = 0f
        private set
    val isHeard get() = now > 0.01f || past.any { it > 0.01f }

    fun begin() { end(); age = 0f }
    fun end() { past.fill(0f); now = 0f; last = 0.0 }

    fun hear(level: Float, time: Double) {
        if (time <= last) return
        val step = if (last == 0.0) 1 / 60f else min(0.1, time - last).toFloat()
        last = time
        age += step
        // Room noise shouldn't make light.
        val sound = max(0f, level - 0.1f)
        usual = max(0.22f, if (sound > usual) usual + (sound - usual) * 0.3f else usual * 0.93f.pow(step))
        val wanted = min(1f, sound / usual)
        // Quick to rise and slower to fall, like a sound dying away.
        now += (wanted - now) * (1 - exp(-step / if (wanted > now) 0.04f else 0.18f))
        spare += step * 60
        while (spare >= 1) { past[next] = now; next = (next + 1) % past.size; spare -= 1 }
    }

    /** The voice as it was a little while ago, for a place `far` (0 to 1) from the character. The far end is over half a second away. */
    fun earlier(far: Float): Float {
        val back = far * 36
        val whole = back.toInt()
        val part = back - whole
        fun at(steps: Int) = past[(next - 1 - steps + 2 * past.size) % past.size]
        return (at(whole) * (1 - part) + at(whole + 1) * part) * (1 - 0.45f * far)
    }

    /** When listening starts the light spreads from the character. */
    fun reveal(far: Float) = ((age / 0.55f * 1.3f - far) / 0.3f).coerceIn(0f, 1f)
}
