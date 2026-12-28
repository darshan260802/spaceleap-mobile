package app.spaceleap.control

import android.app.KeyguardManager
import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import app.spaceleap.TalkKey
import app.spaceleap.core.TalkKeyGate

/** Holding a volume key talks to Spaceleap from any app. A short press still changes the volume, as it always did. */
class VolumeKey(context: Context, private val choice: () -> TalkKey, private val onEvent: (TalkKeyGate.Event) -> Unit) {
    private val sound = context.getSystemService(AudioManager::class.java)
    private val clock = Handler(Looper.getMainLooper())
    private val gate = TalkKeyGate()
    private val lock = context.getSystemService(KeyguardManager::class.java)
    var isDown = false
        private set
    private val held = Runnable { report(gate.held()) }

    /** Returns whether the key was for Spaceleap, so nothing else gets it. */
    fun handle(event: KeyEvent): Boolean {
        val code = choice().code
        if (code == null || event.keyCode != code) {
            if (isDown && event.action == KeyEvent.ACTION_DOWN) { clock.removeCallbacks(held); report(gate.interrupted()) }
            return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            // While it rings, during a call or on the lock screen, the key does only what the phone wants it to.
            if (!isDown && (sound.mode != AudioManager.MODE_NORMAL || lock.isKeyguardLocked)) return false
            if (!isDown) { isDown = true; gate.pressed(); clock.postDelayed(held, HOLD) }
            return true
        }
        if (!isDown) return false
        isDown = false
        clock.removeCallbacks(held)
        val isShort = gate.isWaiting
        report(gate.released())
        if (isShort) sound.adjustSuggestedStreamVolume(if (code == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
        return true
    }

    private fun report(event: TalkKeyGate.Event?) { if (event != null) onEvent(event) }

    private companion object { const val HOLD = 350L }
}
