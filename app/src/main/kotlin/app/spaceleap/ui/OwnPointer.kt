package app.spaceleap.ui

import android.accessibilityservice.AccessibilityService
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import app.spaceleap.core.Point
import app.spaceleap.core.Trail
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Spaceleap's own pointer: a small orange arrow with a moon in tow, and a short trail of stars behind it. It shows where Spaceleap taps, so the
 * user can follow what it does. It is drawn on one clear sheet over the screen, so nothing but the drawing moves.
 */
class OwnPointer(private val service: AccessibilityService, private val scope: CoroutineScope, private val isTrusted: () -> Boolean) {
    private val manager = service.getSystemService(WindowManager::class.java)
    private val unit = service.resources.displayMetrics.density * 1.15f
    private var art: Art? = null
    private var fading: Job? = null
    /** The tip of the arrow, on the screen. */
    var place: Point? = null
        private set

    /** Glides to a point and returns when it is there. The first time it comes out of `home`, where the character is. */
    suspend fun move(end: Point, home: Point, milliseconds: Long) {
        fading?.cancel()
        val start = place ?: home
        show(start)
        val x = end.x - start.x
        val y = end.y - start.y
        val length = hypot(x, y)
        if (milliseconds > 0 && length > 4 && !isStill()) {
            // A slight bend, the way a hand moves. By the clock, so a busy moment makes it skip ahead instead of taking longer.
            val bend = min(46.0 * unit, length * 0.1)
            glide(milliseconds) { t ->
                val eased = 1 - (1 - t).pow(3)
                val lift = sin(eased * PI) * bend
                Point(start.x + x * eased + y / length * lift, start.y + y * eased - x / length * lift)
            }
        }
        show(end)
        fadeLater()
    }

    /** Follows a line at an even pace, while the same line is drawn in an app. */
    suspend fun follow(line: List<Point>, milliseconds: Long) {
        if (line.isEmpty()) return
        fading?.cancel()
        glide(milliseconds) { t -> line[((line.size - 1) * t).toInt()] }
        fadeLater()
    }

    private suspend fun glide(milliseconds: Long, at: (Double) -> Point) {
        val began = SystemClock.uptimeMillis()
        while (true) {
            val t = min(1.0, (SystemClock.uptimeMillis() - began) / milliseconds.toDouble())
            show(at(t))
            if (t >= 1) return
            delay(8)
        }
    }

    fun press() { art?.press() }

    private fun fadeLater() { fading = scope.launch { delay(6000); hide() } }

    fun hide() {
        fading?.cancel()
        place = null
        val old = art ?: return
        art = null
        old.animate().alpha(0f).setDuration(200).withEndAction { manager.removeView(old) }.start()
    }

    private fun show(at: Point) {
        place = at
        val art = art ?: Art().also { art = it; manager.addView(it, Overlay.sheet("Spaceleap pointer")) }
        art.move(at)
    }

    private fun isStill() = Settings.Global.getFloat(service.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    /** The same artwork as on the Mac, measured from the tip of the arrow. */
    private inner class Art : View(service) {
        private val isStill = isStill()
        private val dp = service.resources.displayMetrics.density
        private val trail = Trail()
        private var tip = Point(0.0, 0.0)
        private val arrow = Path().apply { moveTo(1.5f * unit, 1.5f * unit); lineTo(23f * unit, 10.5f * unit); lineTo(13.4f * unit, 14f * unit); lineTo(9.6f * unit, 23.4f * unit); close() }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(23, 8, 3); style = Paint.Style.FILL_AND_STROKE; strokeWidth = 3 * unit; strokeJoin = Paint.Join.ROUND
            setShadowLayer(3 * unit, 0f, 1.5f * unit, Color.argb(110, 0, 0, 0))
        }
        private val fire = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0f, 20 * unit, 20 * unit, Color.rgb(255, 204, 179), Color.rgb(242, 84, 31), Shader.TileMode.CLAMP) }
        private val ribbon = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = Trail.WIDTH.toFloat() * dp; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val spot = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ripple = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * unit }
        private val way = Path()
        private var pressedAt = 0L

        fun move(to: Point) {
            tip = to
            if (!isStill) trail.add(Point(to.x / dp, to.y / dp), SystemClock.uptimeMillis() / 1000.0)
            invalidate()
        }

        fun press() { pressedAt = SystemClock.uptimeMillis(); invalidate() }

        override fun onDraw(canvas: Canvas) {
            val now = SystemClock.uptimeMillis()
            drawTrail(canvas, now / 1000.0)
            canvas.translate(tip.x.toFloat(), tip.y.toFloat())
            val t = (now - pressedAt) / 320f
            if (t < 1) {
                val grown = 1 - (1 - t) * (1 - t)
                ripple.color = Color.argb((242 * (1 - t)).toInt(), 250, 105, 46)
                canvas.drawCircle(3 * unit, 3 * unit, 9 * unit * (0.25f + 1.05f * grown), ripple)
            }
            canvas.drawPath(arrow, edge)
            canvas.drawPath(arrow, fire)
            val angle = if (isStill) 0.8 else now % 2400 / 2400.0 * 2 * PI
            val x = (27.5 + cos(angle) * 8.5).toFloat() * unit
            val y = (26.5 + sin(angle) * 6.5).toFloat() * unit
            spot.color = Color.argb(150, 26, 26, 26)
            canvas.drawCircle(x, y, 3.6f * unit, spot)
            spot.color = if (isTrusted()) GOLD else Color.rgb(242, 242, 242)
            canvas.drawCircle(x, y, 3 * unit, spot)
            if (!isStill || t < 1) postInvalidateOnAnimation()
        }

        private fun drawTrail(canvas: Canvas, now: Double) {
            val line = trail.line(now)
            if (line.size < 2) return
            val strength = trail.opacity(now)
            way.rewind()
            line.forEachIndexed { index, point ->
                val x = (point.x * dp).toFloat(); val y = (point.y * dp).toFloat()
                if (index == 0) way.moveTo(x, y) else way.lineTo(x, y)
            }
            ribbon.color = Color.argb((210 * strength).toInt(), 0, 0, 0)
            canvas.drawPath(way, ribbon)
            // Golden while it does everything without asking.
            val colour = if (isTrusted()) GOLD else Color.WHITE
            for (star in trail.stars(now)) {
                spot.color = colour and 0xFFFFFF or ((255 * star.opacity * strength).toInt().coerceIn(0, 255) shl 24)
                canvas.drawCircle((star.center.x * dp).toFloat(), (star.center.y * dp).toFloat(), (star.radius * dp).toFloat(), spot)
            }
        }
    }

    private companion object { val GOLD = Color.rgb(255, 201, 82) }
}
