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
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import app.spaceleap.Assistant

/** The pill, floating above every app. It belongs to the accessibility service, so it needs no permission of its own. */
class PillWindow(private val service: AccessibilityService, private val assistant: Assistant, private val touchedOutside: () -> Unit) {
    private val manager = service.getSystemService(WindowManager::class.java)
    private val appearance = MutableTransitionState(false)
    private var isTyping by mutableStateOf(false)
    private var root: Root? = null
    private val params = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.BOTTOM
        // Makes room for its own keyboard. For everything else see `place`.
        fitInsetsTypes = WindowInsets.Type.ime()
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

    fun letTouchesThrough(isOn: Boolean) = flag(LayoutParams.FLAG_NOT_TOUCHABLE, isOn)

    /** Where another app's keyboard starts, or null when there is none. */
    var keyboardTop: Int? = null
        set(value) { field = value; place() }

    /** This window lies above the navigation bar and other apps' keyboards, so Android doesn't keep it clear of them. */
    private fun place() {
        val screen = manager.currentWindowMetrics
        val bar = screen.windowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom
        val keyboard = keyboardTop?.let { screen.bounds.bottom - it } ?: 0
        val lift = if (isTyping) 0 else maxOf(bar, keyboard).coerceAtMost(screen.bounds.height() / 2)
        if (lift == params.y) return
        params.y = lift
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
        view.end()
        manager.removeView(view)
    }

    private val actions = object : PillActions {
        override fun toggleListening() = if (assistant.listener.isOn) assistant.stopListening() else assistant.startListening()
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

        init {
            saved.performRestore(null)
            registry.currentState = Lifecycle.State.RESUMED
            setViewTreeLifecycleOwner(this)
            setViewTreeSavedStateRegistryOwner(this)
            addView(ComposeView(service).apply {
                setContent {
                    AnimatedVisibility(appearance, enter = slideInVertically(spring(0.78f, Spring.StiffnessMediumLow)) { it } + fadeIn(), exit = slideOutVertically { it / 2 } + fadeOut()) {
                        val state = PillState(assistant.phase, assistant.isThinking, assistant.listener.isOn, assistant.listener.words, assistant.request, assistant.hint, assistant.leaps)
                        Pill(state, { assistant.listener.level }, isTyping, ::type, actions, Modifier.padding(10.dp, 6.dp, 10.dp, 8.dp))
                    }
                    // Nothing is left over the screen, or animating, once the pill has gone.
                    LaunchedEffect(appearance.currentState, appearance.isIdle) { if (appearance.isIdle && !appearance.currentState && !appearance.targetState) post { if (!appearance.targetState) remove(this@Root) } }
                }
            })
        }

        fun end() { registry.currentState = Lifecycle.State.DESTROYED }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) { touchedOutside(); return true }
            return super.dispatchTouchEvent(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK && isTyping) { if (event.action == KeyEvent.ACTION_UP) type(false); return true }
            return super.dispatchKeyEvent(event)
        }
    }
}
