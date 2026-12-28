package app.spaceleap.ui

import android.accessibilityservice.AccessibilityService
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Shader
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import app.spaceleap.core.Point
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

/** Spaceleap's own pointer: a small golden arrow with a moon in tow. It shows where Spaceleap taps, so the user can follow what it does. */
class OwnPointer(private val service: AccessibilityService, private val scope: CoroutineScope) {
    private val manager = service.getSystemService(WindowManager::class.java)
    private val unit = service.resources.displayMetrics.density * 1.15f
    private val margin = 12 * unit
    private var art: Art? = null
    private var place: Point? = null
    private var fading: Job? = null
    private val params = LayoutParams((58 * unit).toInt(), (58 * unit).toInt(), LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        fitInsetsTypes = 0
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        title = "Spaceleap pointer"
    }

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
            val began = SystemClock.uptimeMillis()
            while (true) {
                val t = min(1.0, (SystemClock.uptimeMillis() - began) / milliseconds.toDouble())
                val eased = 1 - (1 - t).pow(3)
                val lift = sin(eased * PI) * bend
                show(Point(start.x + x * eased + y / length * lift, start.y + y * eased - x / length * lift))
                if (t >= 1) break
                delay(8)
            }
        }
        show(end)
        fading = scope.launch { delay(6000); hide() }
    }

    fun press() { art?.press() }

    fun hide() {
        fading?.cancel()
        place = null
        val old = art ?: return
        art = null
        old.animate().alpha(0f).setDuration(200).withEndAction { manager.removeView(old) }.start()
    }

    private fun show(at: Point) {
        place = at
        params.x = (at.x - margin).toInt()
        params.y = (at.y - margin).toInt()
        val art = art
        if (art == null) this.art = Art().also { manager.addView(it, params) } else manager.updateViewLayout(art, params)
    }

    private fun isStill() = Settings.Global.getFloat(service.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

    /** The same artwork as on the Mac, measured from the tip of the arrow. */
    private inner class Art : View(service) {
        private val isStill = isStill()
        private val arrow = Path().apply { moveTo(1.5f * unit, 1.5f * unit); lineTo(23f * unit, 10.5f * unit); lineTo(13.4f * unit, 14f * unit); lineTo(9.6f * unit, 23.4f * unit); close() }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(23, 13, 3); style = Paint.Style.FILL_AND_STROKE; strokeWidth = 3 * unit; strokeJoin = Paint.Join.ROUND
            setShadowLayer(3 * unit, 0f, 1.5f * unit, Color.argb(110, 0, 0, 0))
        }
        private val gold = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = LinearGradient(0f, 0f, 20 * unit, 20 * unit, Color.rgb(255, 237, 178), Color.rgb(237, 171, 51), Shader.TileMode.CLAMP) }
        private val moon = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ripple = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private var pressedAt = 0L

        fun press() { pressedAt = SystemClock.uptimeMillis(); invalidate() }

        override fun onDraw(canvas: Canvas) {
            val now = SystemClock.uptimeMillis()
            canvas.translate(margin, margin)
            val t = (now - pressedAt) / 320f
            if (t < 1) {
                val grown = 1 - (1 - t) * (1 - t)
                ripple.color = Color.argb((242 * (1 - t)).toInt(), 250, 194, 69)
                ripple.strokeWidth = 2 * unit
                canvas.drawCircle(3 * unit, 3 * unit, 9 * unit * (0.25f + 1.05f * grown), ripple)
            }
            canvas.drawPath(arrow, edge)
            canvas.drawPath(arrow, gold)
            val angle = if (isStill) 0.8 else now % 2400 / 2400.0 * 2 * PI
            val x = (27.5 + cos(angle) * 8.5).toFloat() * unit
            val y = (26.5 + sin(angle) * 6.5).toFloat() * unit
            moon.color = Color.argb(150, 26, 26, 26)
            canvas.drawCircle(x, y, 3.6f * unit, moon)
            moon.color = Color.rgb(242, 242, 242)
            canvas.drawCircle(x, y, 3 * unit, moon)
            if (!isStill || t < 1) postInvalidateOnAnimation()
        }
    }
}
