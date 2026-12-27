package app.spaceleap.providers

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import app.spaceleap.assistant.Notices

/** Keeps the app awake while the browser is in front, so the sign-in reply can reach it. */
class SignInService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(Notices.SIGN_IN, Notices.signIn(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) = stopSelf()
}
