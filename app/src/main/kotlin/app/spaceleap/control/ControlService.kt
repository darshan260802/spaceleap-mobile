package app.spaceleap.control

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import app.spaceleap.assistant
import app.spaceleap.assistant.TalkActivity
import app.spaceleap.core.Point
import app.spaceleap.ui.PillWindow
import app.spaceleap.ui.TapRing

/** Android's side of reading the screen and acting on it. It does nothing by itself: requests come from `Assistant`. */
class ControlService : AccessibilityService() {
    /** When the screen last changed. */
    @Volatile var changedAt = 0L
        private set
    private var pill: PillWindow? = null
    private var ring: TapRing? = null
    private var touchIsOursUntil = 0L

    override fun onServiceConnected() {
        instance = this
        pill = PillWindow(this, assistant) { if (SystemClock.uptimeMillis() > touchIsOursUntil) assistant.userTouched() }
        ring = TapRing(this)
        accessibilityButtonController.registerAccessibilityButtonCallback(object : AccessibilityButtonController.AccessibilityButtonCallback() {
            override fun onClicked(controller: AccessibilityButtonController) = startActivity(TalkActivity.intent(this@ControlService))
        })
        assistant.controlChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName != packageName) changedAt = SystemClock.uptimeMillis()
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        assistant.stop()
        pill?.close()
        ring?.close()
        assistant.controlChanged()
        return super.onUnbind(intent)
    }

    fun showPill(isShown: Boolean) { pill?.isShown = isShown }
    fun showTap(at: Point) = ring?.show(at) ?: Unit

    /** Lets a touch through to what is under the pill, and doesn't take it for the user's own. */
    suspend fun withoutPill(action: suspend () -> Unit) {
        touchIsOursUntil = Long.MAX_VALUE
        pill?.letTouchesThrough(true)
        // The change has to reach the system before the touch does.
        kotlinx.coroutines.delay(24)
        try { action() } finally {
            pill?.letTouchesThrough(false)
            touchIsOursUntil = SystemClock.uptimeMillis() + 120
        }
    }

    companion object {
        var instance: ControlService? = null
            private set
    }
}
