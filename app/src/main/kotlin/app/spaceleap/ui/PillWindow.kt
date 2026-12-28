package app.spaceleap.ui

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.spaceleap.Assistant
import app.spaceleap.core.Point
import app.spaceleap.core.TalkKeyGate

/** The pill, floating above every app. It belongs to the accessibility service, so it needs no permission of its own. */
class PillWindow(private val service: AccessibilityService, private val assistant: Assistant, private val touchedOutside: () -> Unit) {
    private val manager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    /** The height with a single line in it. Its place is measured by that line, so a long answer doesn't count as moving. */
    private val lineHeight = ((pillHeight + glowRoom * 2).value * density).toInt()
    private val appearance = MutableTransitionState(false)
    private var isTyping by mutableStateOf(false)
    /** The user is carrying it to another place. */
    private var isLifted by mutableStateOf(false)
    private var root: Root? = null
    private val params = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.BOTTOM
        // Makes room for its own keyboard. For everything else see `place`.
        fitInsetsTypes = WindowInsets.Type.ime()
        layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        title = "Spaceleap"
    }

    var isShown: Boolean
        get() = appearance.targetState
        set(value) {
            if (value) place()
            if (value && root == null) root = Root().also { manager.addView(it, params) }
            if (value && !appearance.targetState) root?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            if (!value) type(false)
            appearance.targetState = value
        }

    /** The middle of the character, on the screen. */
    val face: Point? get() = root?.let { root ->
        val corner = IntArray(2).also(root::getLocationOnScreen)
        val inset = (glowRoom + pillHeight / 2).value * density
        Point((corner[0] + inset).toDouble(), (corner[1] + inset).toDouble())
    }

    fun startTyping() = type(true)
    fun letTouchesThrough(isOn: Boolean) = flag(LayoutParams.FLAG_NOT_TOUCHABLE, isOn)

    /** Where another app's keyboard starts, or null when there is none. */
    var keyboardTop: Int? = null
        set(value) { field = value; place() }

    /**
     * Puts it where the user wants it, or at the bottom. This window lies above the system bars and other apps' keyboards, so Android doesn't
     * keep it clear of them. In the upper half it hangs from its first line, so a long answer always grows toward the middle.
     */
    fun place() {
        if (isLifted) return
        val screen = manager.currentWindowMetrics
        val height = screen.bounds.height()
        val bars = screen.windowInsets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val middle = assistant.settings.now.barPlace?.let { (it * height).toInt() }
        val room = (glowRoom.value * density).toInt()
        val isHigh = middle != null && middle < height / 2
        val lift = when {
            isHigh -> (middle - lineHeight / 2).coerceAtLeast(bars.top - room)
            isTyping -> 0
            else -> {
                val keyboard = keyboardTop?.let { screen.bounds.bottom - it } ?: 0
                val chosen = middle?.let { height - it - lineHeight / 2 } ?: 0
                maxOf(bars.bottom, keyboard, chosen).coerceAtMost(height / 2)
            }
        }
        move(if (isHigh) Gravity.TOP else Gravity.BOTTOM, lift)
    }

    private fun move(gravity: Int, y: Int) {
        if (gravity == params.gravity && y == params.y) return
        params.gravity = gravity
        params.y = y
        root?.let { manager.updateViewLayout(it, params) }
    }

    fun close() { root?.let(::remove) }

    private fun type(value: Boolean) {
        if (value == isTyping) return
        isTyping = value
        place()
        flag(LayoutParams.FLAG_NOT_FOCUSABLE, !value)
        // The app underneath gets the keyboard back before anything is typed into it.
        assistant.typing(value)
    }

    private fun flag(flag: Int, isOn: Boolean) {
        val flags = if (isOn) params.flags or flag else params.flags and flag.inv()
        if (flags == params.flags) return
        params.flags = flags
        root?.let { manager.updateViewLayout(it, params) }
    }

    private fun remove(view: Root) {
        if (root !== view) return
        root = null
        isLifted = false
        view.end()
        manager.removeView(view)
    }

    // Carrying it. A long press picks it up, and tapping it twice puts it back.

    private fun lift() {
        isLifted = true
        root?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** `from` is where the window was when it was picked up, and `by` how far the finger has gone down the screen since. */
    private fun carry(from: Int, by: Int) {
        val limit = manager.currentWindowMetrics.bounds.height() - lineHeight
        move(params.gravity, (if (params.gravity == Gravity.TOP) from + by else from - by).coerceIn(0, limit))
    }

    private fun drop() {
        val height = manager.currentWindowMetrics.bounds.height()
        val middle = params.y + lineHeight / 2
        isLifted = false
        keep((if (params.gravity == Gravity.TOP) middle else height - middle) / height.toFloat())
    }

    private fun keep(middle: Float?) {
        assistant.change { it.copy(barPlace = middle) }
        // Saved or not, it must end up where it may stand.
        place()
    }

    private val carrying = Modifier.pointerInput(Unit) {
        var lastTap = 0L
        // Buttons and text fields take their own touches, so only the rest of the pill gets here.
        awaitEachGesture {
            val down = awaitFirstDown()
            if (awaitLongPressOrCancellation(down.id) == null) {
                val isTap = currentEvent.changes.all { !it.pressed && !it.isConsumed }
                if (isTap && down.uptimeMillis - lastTap < viewConfiguration.doubleTapTimeoutMillis) { lastTap = 0; keep(null) } else lastTap = if (isTap) currentEvent.changes.first().uptimeMillis else 0
                return@awaitEachGesture
            }
            // The window moves under the finger, so distances are measured on the screen.
            val finger = root?.finger ?: return@awaitEachGesture
            val from = params.y
            lift()
            try { drag(down.id) { change -> change.consume(); root?.let { carry(from, (it.finger - finger).toInt()) } } } finally { drop() }
        }
    }

    private val actions = object : PillActions {
        override fun tapMicrophone() = assistant.tapMicrophone()
        override fun holdMicrophone() {
            root?.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            assistant.talk(TalkKeyGate.Event.BEGAN)
        }
        override fun stop() = assistant.stop()
        override fun close() = assistant.close()
        override fun decide(isAllowed: Boolean) = assistant.decide(isAllowed)
        override fun send(text: String) = assistant.typed(text)
    }

    @SuppressLint("ViewConstructor")
    private inner class Root : FrameLayout(service), LifecycleOwner, SavedStateRegistryOwner {
        private val registry = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry get() = saved.savedStateRegistry
        /** How far down the screen the finger is. */
        var finger = 0f
            private set

        init {
            saved.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
            setViewTreeLifecycleOwner(this)
            setViewTreeSavedStateRegistryOwner(this)
            addView(ComposeView(service).apply {
                setContent {
                    AnimatedVisibility(appearance, enter = slideInVertically(spring(0.78f, Spring.StiffnessMediumLow)) { it } + fadeIn(), exit = slideOutVertically { it / 2 } + fadeOut()) {
                        val state = PillState(assistant.phase, assistant.isThinking, assistant.listener.isOn, assistant.listener.words, assistant.request, assistant.hint, assistant.passing, assistant.talkHint, assistant.leaps)
                        val size by animateFloatAsState(if (isLifted) 1.025f else 1f, spring(0.6f, Spring.StiffnessMedium), label = "lift")
                        Pill(state, { assistant.listener.level }, isTyping, ::type, actions, Modifier.padding(glowRoom).graphicsLayer { scaleX = size; scaleY = size }.then(carrying))
                    }
                    // Nothing is left over the screen, or animating, once the pill has gone.
                    LaunchedEffect(appearance.currentState, appearance.isIdle) { if (appearance.isIdle && !appearance.currentState && !appearance.targetState) post { if (!appearance.targetState) remove(this@Root) } }
                }
            })
        }

        fun end() { registry.currentState = Lifecycle.State.DESTROYED }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) { touchedOutside(); return true }
            finger = event.rawY
            val isDone = super.dispatchTouchEvent(event)
            // Watched here, because the button that was held may have moved or gone by now.
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) assistant.talk(TalkKeyGate.Event.ENDED)
            return isDone
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && isTyping) { if (event.action == KeyEvent.ACTION_UP) type(false); return true }
            return super.dispatchKeyEvent(event)
        }
    }
}
