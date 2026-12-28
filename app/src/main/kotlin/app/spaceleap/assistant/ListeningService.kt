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
import app.spaceleap.core.Release
import app.spaceleap.ui.MainActivity

/** Runs for as long as Spaceleap may use the microphone. Android requires it, and its notice says so and offers a way to end it. */
class ListeningService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            Notices.STOP -> { assistant.close(); return START_NOT_STICKY }
            Notices.NO_PHRASE -> { assistant.change { it.copy(wakes = false) }; return START_NOT_STICKY }
        }
        try {
            startForeground(Notices.LISTENING, Notices.listening(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            current = this
        } catch (_: SecurityException) {
            // Android ends the whole app if a service it was promised never comes to the front, so it does, briefly and without the microphone.
            startForeground(Notices.LISTENING, Notices.listening(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            assistant.microphoneRefused()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) = stopSelf()
    override fun onDestroy() { if (current === this) current = null }

    companion object {
        private var current: ListeningService? = null
        val isRunning get() = current != null

        /** Returns false when Android doesn't allow it now, because Spaceleap isn't on the screen. */
        fun start(context: Context): Boolean {
            // One that runs may go on. Starting it again would need Android's leave again.
            current?.let { it.getSystemService(NotificationManager::class.java).notify(Notices.LISTENING, Notices.listening(it)); return true }
            return try { context.startForegroundService(Intent(context, ListeningService::class.java)); true } catch (_: IllegalStateException) { false }
        }

        fun stop(context: Context) { context.stopService(Intent(context, ListeningService::class.java)) }
    }
}

object Notices {
    const val LISTENING = 1
    const val SIGN_IN = 2
    private const val UPDATE = 3
    const val STOP = "stop"
    const val NO_PHRASE = "no-phrase"

    fun listening(context: Context): Notification {
        val assistant = context.assistant
        fun action(name: String, title: String) = Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_planet), title,
            PendingIntent.getService(context, 0, Intent(context, ListeningService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)).build()
        return if (assistant.isOpen) working(context, "${Brand.NAME} is open").addAction(action(STOP, "Stop")).build()
        else working(context, "Say “${assistant.settings.now.wakePhrase}” to open ${Brand.NAME}").addAction(action(NO_PHRASE, "Turn off")).build()
    }

    fun signIn(context: Context): Notification = working(context, "Waiting for you to sign in").build()

    fun tellAbout(context: Context, release: Release) {
        val open = PendingIntent.getActivity(context, 1, MainActivity.intent(context, "general"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notice = notice(context, "updates", "New versions", "${Brand.NAME} ${release.version} is available").setContentText("Tap to see what is new.").setContentIntent(open).setAutoCancel(true).build()
        context.getSystemService(NotificationManager::class.java).notify(UPDATE, notice)
    }

    private fun working(context: Context, text: String) = notice(context, "working", "While it is open", text).setOngoing(true).setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)

    private fun notice(context: Context, channel: String, about: String, text: String): Notification.Builder {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(channel, about, NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        return Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_planet).setContentTitle(text)
    }
}
