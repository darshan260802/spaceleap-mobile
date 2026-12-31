package app.spaceleap.ui

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.Region
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import app.spaceleap.Assistant
import app.spaceleap.Phase
import app.spaceleap.core.Point
import app.spaceleap.core.TalkKeyGate

/**
 * The pill, floating above every app.
 *
 * Its window keeps one size, large enough for the longest answer, and the pill grows inside it. Android moves and resizes a window in a step of its
 * own, a little after the drawing, so a window that followed the pill would make it tremble. Touches beside the pill go to the app underneath.
 */
class PillWindow(private val service: AccessibilityService, private val assistant: Assistant, private val pointer: () -> Point?, private val touchedOutside: () -> Unit) {
    private val manager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private fun px(dp: Float) = (dp * density).toInt()
    /** The height with a single line in it. Its place is measured by that line, so a long answer doesn't count as moving. */
    private val lineHeight = px((pillHeight + glowRoom * 2).value)
    private val appearance = MutableTransitionState(false)
    private var isTyping by mutableStateOf(false)
    /** The user is carrying it to another place. */
    private var isLifted by mutableStateOf(false)
    /** It hangs from its first line, in the upper half of the screen. */
    private var isHigh by mutableStateOf(false)
    private var root: Root? = null
    /** Where the pill is in its window. */
    private var shape = android.graphics.Rect()
    private val params = LayoutParams(LayoutParams.MATCH_PARENT, px(ROOM), LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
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
        val inset = px(pillHeight.value / 2)
        Point((corner[0] + shape.left + inset).toDouble(), (corner[1] + shape.top + inset).toDouble())
    }

    /** What it covers, on the screen, so nothing is drawn under it. */
    val area: app.spaceleap.core.Rect? get() = root?.let { root ->
        val corner = IntArray(2).also(root::getLocationOnScreen)
        app.spaceleap.core.Rect((corner[0] + shape.left).toDouble(), (corner[1] + shape.top).toDouble(), (corner[0] + shape.right).toDouble(), (corner[1] + shape.bottom).toDouble())
    }

    fun startTyping() = type(true)
    fun letTouchesThrough(isOn: Boolean) = flag(LayoutParams.FLAG_NOT_TOUCHABLE, isOn)
    /** The screen has to be on to be read, and nobody touches it while a task runs. */
    fun keepAwake(isOn: Boolean) = flag(LayoutParams.FLAG_KEEP_SCREEN_ON, isOn)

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
        isHigh = middle != null && middle < height / 2
        val lift = when {
            isHigh -> (middle!! - lineHeight / 2).coerceAtLeast(bars.top - px(glowRoom.value))
            isTyping -> 0
            else -> {
                val keyboard = keyboardTop?.let { screen.bounds.bottom - it } ?: 0
                val chosen = middle?.let { height - it - lineHeight / 2 } ?: 0
                maxOf(bars.bottom, keyboard, chosen).coerceAtMost(height / 2)
            }
        }
        // Android pushes a window back that would stick out of the screen.
        move(if (isHigh) Gravity.TOP else Gravity.BOTTOM, lift, minOf(px(ROOM), height - lift))
    }

    private fun move(gravity: Int, y: Int, height: Int = params.height) {
        if (gravity == params.gravity && y == params.y && height == params.height) return
        params.gravity = gravity
        params.y = y
        params.height = height
        root?.let { manager.updateViewLayout(it, params) }
    }

    /** Only the pill takes touches, and not the clear room around it. */
    private fun shaped(bounds: androidx.compose.ui.geometry.Rect) {
        val new = android.graphics.Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
        if (new == shape) return
        shape = new
        root?.rootSurfaceControl?.setTouchableRegion(Region(new))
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
        shape = android.graphics.Rect()
        view.end()
        manager.removeView(view)
    }

    // Carrying it. A long press picks it up, and tapping it twice puts it back.

    private fun lift() {
        isLifted = true
        // While it is carried the window is no larger than the pill, so it can go everywhere on the screen.
        move(params.gravity, params.y, shape.height() + px(glowRoom.value * 2))
        root?.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** `from` is where the window was when it was picked up, and `by` how far the finger has gone down the screen since. */
    private fun carry(from: Int, by: Int) {
        val limit = manager.currentWindowMetrics.bounds.height() - params.height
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
        override fun decideSaving(isAllowed: Boolean) = assistant.decideSaving(isAllowed)
        override fun trust(isOn: Boolean) {
            root?.performHapticFeedback(if (isOn) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.CONTEXT_CLICK)
            assistant.trust(isOn)
        }
        override fun explainTrust() = assistant.explainTrust()
        override fun poke() { root?.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); assistant.poke() }
        override fun send(text: String) = assistant.typed(text)
    }

    /** Where the character has reason to look, from -1 to 1. */
    private fun surroundings(): Surroundings {
        val target = pointer()?.let { place -> face?.let { face ->
            val x = place.x - face.x; val y = place.y - face.y
            val far = kotlin.math.hypot(x, y).coerceAtLeast(1.0)
            (minOf(1.0, far / (160 * density)) / far).let { pull -> x * pull to y * pull }
        } }
        val step = (assistant.phase as? Phase.Working)?.step
        return Surroundings(target, assistant.speaker.isSpeaking, isDrawing = step?.startsWith("Drawing in") == true, isTrusted = assistant.allowsEverything)
    }

    @Composable private fun Content(view: () -> Root?) {
        Box(Modifier.fillMaxSize(), contentAlignment = if (isHigh) Alignment.TopCenter else Alignment.BottomCenter) {
            AnimatedVisibility(appearance, enter = slideInVertically(spring(0.78f, Spring.StiffnessMediumLow)) { if (isHigh) -it else it } + fadeIn(), exit = slideOutVertically { if (isHigh) -it / 2 else it / 2 } + fadeOut()) {
                val state = PillState(assistant.phase, assistant.isThinking, assistant.thinkingSince, assistant.isListening, assistant.words, assistant.request, assistant.hint, assistant.passing, assistant.talkHint,
                    assistant.asksToSave, assistant.allowsEverything, assistant.settings.now.allowsEverything, assistant.leaps, assistant.pokes)
                val size by animateFloatAsState(if (isLifted) 1.025f else 1f, spring(0.6f, Spring.StiffnessMedium), label = "lift")
                // Pressing Allow just as the pill grows must not press what was there a moment ago, so touches follow its drawn edge.
                Pill(state, { assistant.level }, ::surroundings, isTyping, ::type, actions,Modifier.padding(glowRoom).onGloballyPositioned { shaped(it.boundsInRoot()) }.graphicsLayer { scaleX = size; scaleY = size }.then(carrying))
            }
        }
        // Nothing is left over the screen, or animating, once the pill has gone.
        LaunchedEffect(appearance.currentState, appearance.isIdle) { if (appearance.isIdle && !appearance.currentState && !appearance.targetState) view()?.let { it.post { if (!appearance.targetState) remove(it) } } }
    }

    private inner class Root : Overlay(service, { Content { this@PillWindow.root } }) {
        /** How far down the screen the finger is. */
        var finger = 0f
            private set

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

    private companion object {
        /** Room for the longest answer, in dp. */
        const val ROOM = 400f
    }
}
