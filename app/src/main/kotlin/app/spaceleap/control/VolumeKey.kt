package app.spaceleap.control

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import app.spaceleap.TalkKey
import app.spaceleap.core.TalkKeyGate
import app.spaceleap.core.TapCounter

/** Holding Volume down talks to Spaceleap from any app, and pressing it twice can stop a task. A short press still changes the volume, as it always did. */
class VolumeKey(context: Context, private val choice: () -> TalkKey, private val pressedTwice: () -> Unit, private val onEvent: (TalkKeyGate.Event) -> Unit) {
    private val taps = TapCounter()
    private val sound = context.getSystemService(AudioManager::class.java)
    private val clock = Handler(Looper.getMainLooper())
    private val gate = TalkKeyGate()
    private val lock = context.getSystemService(KeyguardManager::class.java)
    var isDown = false
        private set
    private val held = Runnable { taps.reset(); report(gate.held()) }

    /** Returns whether the key was for Spaceleap, so nothing else acts on it. */
    fun handle(event: KeyEvent): Boolean {
        val isPress = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !isDown
        if (isPress && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && taps.pressed(event.eventTime) == 2) pressedTwice()
        val code = choice().code
        if (code == null || event.keyCode != code) {
            if (isDown && event.action == KeyEvent.ACTION_DOWN) { clock.removeCallbacks(held); report(gate.interrupted()) }
            return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            // Android waits half a second for an answer and then acts on the press itself, so a late one is no longer ours.
            if (!isDown && SystemClock.uptimeMillis() - event.eventTime > LATE) return false
            // While it rings, during a call or on the lock screen, the key does only what the phone wants it to.
            if (!isDown && (sound.mode != AudioManager.MODE_NORMAL || lock.isKeyguardLocked)) return false
            if (!isDown) { isDown = true; gate.pressed(); clock.postDelayed(held, HOLD) }
            return true
        }
        if (isDown) {
            isDown = false
            clock.removeCallbacks(held)
            val isShort = gate.isWaiting
            report(gate.released())
            if (isShort) sound.adjustSuggestedStreamVolume(AudioManager.ADJUST_LOWER, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
        }
        // Never kept from the phone. When it was too busy to wait for our answer it acted on the press itself, and would go on changing the
        // volume until it hears that the key is up.
        return false
    }

    private fun report(event: TalkKeyGate.Event?) { if (event != null) onEvent(event) }

    private companion object {
        const val HOLD = 350L
        const val LATE = 300L
    }
}
