package app.filex

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Keeps a transfer going while the app is out of sight or the screen is off, and shows it. */
class TransferService : Service() {
    data class Note(val title: String, val text: String, val percent: Int)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var showing: Job? = null
    private var awake: PowerManager.WakeLock? = null
    private var latest = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latest = startId
        if (intent?.action == CANCEL) onCancel()
        startForeground(ID, build(note.value ?: Note("Filex", "Finishing", 100)), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (awake == null) {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "filex:transfer")
                .apply { acquire(3 * 60 * 60 * 1000L) }
        }
        if (showing == null) showing = scope.launch {
            note.collect {
                if (it == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    // Stays when another transfer has just begun.
                    stopSelf(latest)
                } else {
                    manager(this@TransferService).notify(ID, build(it))
                    delay(500)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        awake?.takeIf { it.isHeld }?.release()
        awake = null
    }

    private fun build(n: Note): Notification {
        val cancel = PendingIntent.getService(this, 1, Intent(this, TransferService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)
        return base(this, n.title, n.text).setOngoing(true).setProgress(100, n.percent, false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_filex), "Cancel", cancel).build())
            .build()
    }

    companion object {
        /** What to show, or null when nothing is going on. */
        val note = MutableStateFlow<Note?>(null)
        var onCancel: () -> Unit = {}

        private const val CANCEL = "app.filex.CANCEL"
        private const val CHANNEL = "transfers"
        private const val ID = 1
        private const val ID_ENDED = 2

        fun start(context: Context) {
            // Android refuses when the app is already out of sight. The transfer then goes on without it.
            runCatching { context.startForegroundService(Intent(context, TransferService::class.java)) }
                .onFailure { Log.w("Filex", "no background service", it) }
        }

        /** Says how a transfer ended when nobody was looking. */
        @SuppressLint("MissingPermission", "NotificationPermission") // Android drops it when notifications are off.
        fun tell(context: Context, title: String, text: String) =
            manager(context).notify(ID_ENDED, base(context, title, text).setAutoCancel(true).build())

        private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java).apply {
            if (getNotificationChannel(CHANNEL) == null) {
                createNotificationChannel(NotificationChannel(CHANNEL, "Transfers", NotificationManager.IMPORTANCE_LOW))
            }
        }

        private fun base(context: Context, title: String, text: String): Notification.Builder {
            manager(context)
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_filex).setContentTitle(title)
                .setContentText(text).setContentIntent(open).setOnlyAlertOnce(true)
        }
    }
}
