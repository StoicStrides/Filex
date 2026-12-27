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
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Keeps Filex going while it's out of sight: during a transfer, and for as long as the person wants
 * their computers to be able to reach the phone.
 */
class LinkService : Service() {
    data class Note(val title: String, val text: String, val percent: Int)
    data class Standby(val text: String, val connected: Boolean)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var showing: Job? = null
    private var awake: PowerManager.WakeLock? = null
    private var awakeSince = 0L
    private var latest = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latest = startId
        if (intent?.action == CANCEL) onCancel()
        // Without an intent, Android is bringing the service back after it had to make room.
        if (intent == null) (application as FilexApp).engine.onWokenUp()
        try {
            startForeground(ID, build(note.value, standby.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            up = true
        } catch (e: IllegalStateException) {
            Log.w("Filex", "not allowed to stay", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (showing == null) showing = scope.launch {
            combine(note, standby) { n, s -> n to s }.distinctUntilChanged().conflate().collect { (n, s) ->
                stayAwake(n != null)
                if (n == null && s == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    // Stays when another transfer has just begun.
                    stopSelf(latest)
                } else {
                    manager(this@LinkService).notify(ID, build(n, s))
                    delay(500)
                }
            }
        }
        return if (standby.value != null) START_STICKY else START_NOT_STICKY
    }

    /** Only while files are moving. A phone that's merely waiting is free to sleep. */
    private fun stayAwake(on: Boolean) {
        val now = SystemClock.elapsedRealtime()
        // Android wants to know for how long, so that takes another go now and then while something still moves.
        if (on && awake != null && now - awakeSince < AWAKE_MS / 3 || !on && awake == null) return
        awake?.takeIf { it.isHeld }?.release()
        awakeSince = now
        awake = if (!on) null else getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "filex:transfer").apply { acquire(AWAKE_MS) }
    }

    override fun onDestroy() {
        up = false
        scope.cancel()
        stayAwake(false)
    }

    private fun build(n: Note?, s: Standby?): Notification {
        if (n == null) return base(this, s?.text ?: "Finishing", null, WAITING).setOngoing(true).setShowWhen(false).apply {
            if (s?.connected == true) {
                val send = PendingIntent.getActivity(
                    this@LinkService, 2, Intent(this@LinkService, SendClipboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE,
                )
                addAction(Notification.Action.Builder(Icon.createWithResource(this@LinkService, R.drawable.ic_clip), "Send clipboard", send).build())
            }
        }.build()
        val cancel = PendingIntent.getService(this, 1, Intent(this, LinkService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)
        return base(this, n.title, n.text, MOVING).setOngoing(true).setProgress(100, n.percent, false)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_filex), "Cancel", cancel).build())
            .build()
    }

    companion object {
        /** What to show, or null when nothing is going on. */
        val note = MutableStateFlow<Note?>(null)

        /** What to show while waiting for computers, or null when Filex shouldn't be. */
        val standby = MutableStateFlow<Standby?>(null)
        var onCancel: () -> Unit = {}
        /** Whether it's there. */
        var up = false
            private set

        private const val AWAKE_MS = 60 * 60 * 1000L
        private const val CANCEL = "app.filex.CANCEL"
        private const val MOVING = "transfers"
        private const val WAITING = "waiting"
        private const val ASKING = "asking"
        private const val ID = 1
        private const val ID_ENDED = 2
        private const val ID_ASKED = 3

        fun start(context: Context) {
            // Android refuses when the app is already out of sight. The transfer then goes on without it.
            runCatching { context.startForegroundService(Intent(context, LinkService::class.java)) }
                .onFailure { Log.w("Filex", "no background service", it) }
        }

        /** Says how a transfer ended when nobody was looking. */
        @SuppressLint("MissingPermission", "NotificationPermission") // Android drops it when notifications are off.
        fun tell(context: Context, title: String, text: String, asks: Boolean = false) =
            manager(context).notify(if (asks) ID_ASKED else ID_ENDED, base(context, title, text, if (asks) ASKING else MOVING).setOnlyAlertOnce(!asks).setAutoCancel(true).build())

        /** The question is on the screen now. */
        fun seen(context: Context) = manager(context).cancel(ID_ASKED)

        private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java).apply {
            if (getNotificationChannel(WAITING) == null) {
                createNotificationChannel(NotificationChannel(MOVING, "Transfers", NotificationManager.IMPORTANCE_LOW))
                // Two kinds, so that this one can be hidden without losing the other.
                createNotificationChannel(
                    NotificationChannel(WAITING, "Staying connected", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
                )
            }
            if (getNotificationChannel(ASKING) == null) {
                createNotificationChannel(NotificationChannel(ASKING, "Files from far away", NotificationManager.IMPORTANCE_DEFAULT))
            }
        }

        private fun base(context: Context, title: String, text: String?, channel: String): Notification.Builder {
            manager(context)
            val open = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
            )
            return Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_filex).setContentTitle(title)
                .setContentText(text).setContentIntent(open).setOnlyAlertOnce(true)
        }
    }
}
