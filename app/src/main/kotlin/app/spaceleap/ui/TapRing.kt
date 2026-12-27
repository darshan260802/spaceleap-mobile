package app.spaceleap.ui

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.animation.DecelerateInterpolator
import androidx.core.animation.doOnEnd
import app.spaceleap.core.Point

/** A small ring where Spaceleap taps, so the user can follow what it does. */
class TapRing(private val service: AccessibilityService) {
    private val manager = service.getSystemService(WindowManager::class.java)
    private val side = (72 * service.resources.displayMetrics.density).toInt()
    private var current: View? = null

    fun show(at: Point) {
        close()
        val view = Ring()
        current = view
        manager.addView(view, LayoutParams(side, side, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            fitInsetsTypes = 0
            layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            x = at.x.toInt() - side / 2
            y = at.y.toInt() - side / 2
        })
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 420
            interpolator = DecelerateInterpolator()
            addUpdateListener { view.progress = it.animatedValue as Float; view.invalidate() }
            doOnEnd { if (current === view) close() }
        }.start()
    }

    fun close() { current?.let { current = null; manager.removeView(it) } }

    private inner class Ring : View(service) {
        var progress = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val middle = width / 2f
            paint.style = Paint.Style.FILL
            paint.color = Color.argb((110 * (1 - progress)).toInt(), 237, 171, 51)
            canvas.drawCircle(middle, middle, middle * 0.4f * (1 - progress * 0.4f), paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = middle * 0.09f
            // White with a dark edge shows on any background.
            for ((colour, extra) in listOf(Color.BLACK to paint.strokeWidth, Color.WHITE to 0f)) {
                paint.color = colour
                paint.alpha = ((if (extra > 0) 70 else 255) * (1 - progress)).toInt()
                canvas.drawCircle(middle, middle, middle * (0.35f + 0.5f * progress) + extra, paint)
            }
        }
    }
}
