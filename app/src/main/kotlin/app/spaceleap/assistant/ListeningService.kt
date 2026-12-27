package app.spaceleap.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import app.spaceleap.R
import app.spaceleap.assistant
import app.spaceleap.core.Brand

/** Runs for as long as the pill is open. Android requires it for the microphone, and its notice offers another way to stop. */
class ListeningService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Notices.STOP) { assistant.close(); stopSelf(); return START_NOT_STICKY }
        try { startForeground(Notices.LISTENING, Notices.listening(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
        catch (_: SecurityException) {
            // Android ends the whole app if a service it was promised never comes to the front, so it does, briefly and without the microphone.
            startForeground(Notices.LISTENING, Notices.listening(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            assistant.microphoneRefused()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) = stopSelf()
}

object Notices {
    const val LISTENING = 1
    const val SIGN_IN = 2
    const val STOP = "stop"
    private const val CHANNEL = "working"

    fun listening(context: Context): Notification {
        val stop = PendingIntent.getService(context, 0, Intent(context, ListeningService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return notice(context, "${Brand.NAME} is open").addAction(Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_planet), "Stop", stop).build()).build()
    }

    fun signIn(context: Context): Notification = notice(context, "Waiting for you to sign in").build()

    private fun notice(context: Context, text: String): Notification.Builder {
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "While it is open", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        return Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_planet).setContentTitle(text).setOngoing(true)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
    }
}
