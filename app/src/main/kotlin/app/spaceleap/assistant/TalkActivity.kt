package app.spaceleap.assistant

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.service.quicksettings.TileService
import app.spaceleap.assistant
import app.spaceleap.control.ControlService

/** For every way in except the assistant gesture. It is on screen just long enough to be allowed to open the microphone. */
class TalkActivity : Activity() {
    private var isDone = false

    override fun onResume() {
        super.onResume()
        if (isDone) return
        isDone = true
        // The key may have been let go of before this came up.
        if (intent.getBooleanExtra(HELD, false)) ControlService.instance?.talkWhileHeld() else assistant.summon()
        finish()
    }

    companion object {
        private const val HELD = "held"

        /** `isHeld` for a key that is being held down to talk. */
        fun intent(context: Context, isHeld: Boolean = false): Intent =
            Intent(context, TalkActivity::class.java).putExtra(HELD, isHeld).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}

class TalkTile : TileService() {
    override fun onClick() = startActivityAndCollapse(PendingIntent.getActivity(this, 0, TalkActivity.intent(this), PendingIntent.FLAG_IMMUTABLE))
}
