package app.spaceleap.control

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import app.spaceleap.TalkKey
import app.spaceleap.assistant
import app.spaceleap.assistant.ListeningService
import app.spaceleap.assistant.TalkActivity
import app.spaceleap.core.Point
import app.spaceleap.core.TalkKeyGate
import app.spaceleap.ui.OwnPointer
import app.spaceleap.ui.PillWindow
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay

/** Android's side of reading the screen and acting on it. It does nothing by itself: requests come from `Assistant`. */
class ControlService : AccessibilityService() {
    /** When the screen last changed. */
    @Volatile var changedAt = 0L
        private set
    private val scope = MainScope()
    private var pill: PillWindow? = null
    private var pointer: OwnPointer? = null
    private var key: VolumeKey? = null
    private var touchIsOursUntil = 0L

    override fun onServiceConnected() {
        instance = this
        pill = PillWindow(this, assistant) { if (SystemClock.uptimeMillis() > touchIsOursUntil) assistant.userTouched() }
        pointer = OwnPointer(this, scope)
        key = VolumeKey(this, { assistant.settings.now.talkKey }, ::keyHeld)
        watchKeys()
        accessibilityButtonController.registerAccessibilityButtonCallback(object : AccessibilityButtonController.AccessibilityButtonCallback() {
            override fun onClicked(controller: AccessibilityButtonController) = startActivity(TalkActivity.intent(this@ControlService))
        })
        assistant.controlChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED) { if (isHomeHeld(event)) startActivity(TalkActivity.intent(this)); return }
        if (event.packageName != packageName) changedAt = SystemClock.uptimeMillis()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) keepClearOfKeyboard()
    }

    /**
     * Some phones, Samsung's among them, don't pass a held Home button on to the chosen assistant. The button itself still says that it was
     * held. Only listened to once Spaceleap is the chosen assistant, so nobody loses another one by surprise.
     */
    private fun isHomeHeld(event: AccessibilityEvent): Boolean {
        if (event.packageName != SYSTEM_UI) return false
        val name = event.source?.viewIdResourceName?.substringAfterLast('/')
        val isHome = if (name != null) name in HOME_BUTTONS else event.contentDescription?.toString().equals("Home", ignoreCase = true)
        return isHome && assistant.isDefaultAssistant
    }

    private fun keepClearOfKeyboard() {
        val pill = pill?.takeIf { it.isShown } ?: return
        val keyboard = windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        pill.keyboardTop = keyboard?.let { window -> Rect().also(window::getBoundsInScreen).top }
    }

    // Holding a volume key

    /** Android passes keys through here only while the user has chosen one. */
    fun watchKeys() {
        val filter = AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        serviceInfo = serviceInfo.apply { flags = if (assistant.settings.now.talkKey == TalkKey.OFF) flags and filter.inv() else flags or filter }
    }

    override fun onKeyEvent(event: KeyEvent) = key?.handle(event) == true

    private fun keyHeld(event: TalkKeyGate.Event) {
        // Unless it is running already, the microphone needs Spaceleap on the screen for a moment.
        if (event == TalkKeyGate.Event.BEGAN && !ListeningService.isRunning) startActivity(TalkActivity.intent(this, isHeld = true)) else assistant.talk(event)
    }

    fun talkWhileHeld() { if (key?.isDown == true) assistant.talk(TalkKeyGate.Event.BEGAN) }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        assistant.stop()
        pill?.close()
        pointer?.hide()
        scope.cancel()
        assistant.controlChanged()
        return super.onUnbind(intent)
    }

    /** The package of the app in front. */
    val frontApp: String? get() = ScreenReader.front(windows)?.root?.packageName?.toString()

    // The pill and the pointer

    fun showPill(isShown: Boolean) { pill?.isShown = isShown }
    fun startTyping() { pill?.startTyping() }
    fun placePill() { pill?.place() }

    /** Shows where Spaceleap is about to tap. Returns when the pointer is there. */
    suspend fun pointAt(place: Point) {
        val settings = assistant.settings.now
        val pointer = pointer?.takeIf { settings.showsPointer } ?: return
        pointer.move(place, home = pill?.face ?: place, settings.pointerSpeed.milliseconds)
        pointer.press()
    }

    fun hidePointer() { pointer?.hide() }

    /** Lets a touch through to what is under the pill, and doesn't take it for the user's own. */
    suspend fun withoutPill(action: suspend () -> Unit) {
        touchIsOursUntil = Long.MAX_VALUE
        pill?.letTouchesThrough(true)
        // The change has to reach the system before the touch does.
        delay(24)
        try { action() } finally {
            pill?.letTouchesThrough(false)
            touchIsOursUntil = SystemClock.uptimeMillis() + 120
        }
    }

    companion object {
        private const val SYSTEM_UI = "com.android.systemui"
        private val HOME_BUTTONS = setOf("home", "home_button")

        var instance: ControlService? = null
            private set
    }
}
