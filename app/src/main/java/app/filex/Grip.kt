package app.filex

import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.provider.DocumentsContract
import android.util.Log

/**
 * Keeps Android's permission to read what was chosen, for as long as Filex needs it. By itself, Android gives that to
 * the screen it was chosen on, and takes it back when Filex is swiped away, even in the middle of sending.
 */
class Grip : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Filex was gone in between, and what this was for with it.
        if (intent == null || flags and START_FLAG_REDELIVERY != 0) stopSelf(startId)
        // The only way that Android takes the permission back again as soon as this stops.
        return START_REDELIVER_INTENT
    }

    companion object {
        /** Only works while the screen that they were chosen on is still there. */
        fun hold(context: Context, uris: List<Uri>) {
            val (folders, files) = uris.filter { it.scheme == "content" }.partition(DocumentsContract::isTreeUri)
            for (some in files.chunked(200)) if (!start(context, some, 0) && some.size > 1) some.forEach { start(context, listOf(it), 0) }
            folders.forEach { start(context, listOf(it), Intent.FLAG_GRANT_PREFIX_URI_PERMISSION) }
        }

        private fun start(context: Context, uris: List<Uri>, more: Int) = runCatching {
            val clip = ClipData.newRawUri("", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            context.startService(Intent(context, Grip::class.java).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or more).apply { clipData = clip })
        }.onFailure { Log.i("Filex", "Android doesn't let Filex keep ${uris.size}: $it") }.isSuccess

        fun letGo(context: Context) {
            runCatching { context.stopService(Intent(context, Grip::class.java)) }
        }
    }
}
