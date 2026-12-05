package ru.nyxor.bookfetch

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.UUID
import kotlinx.coroutines.*

/** Only immutable, explicit notification actions may reach this non-exported
 * receiver. Pause never starts or reschedules a background transfer. The queue
 * rechecks the job's live state under its mutex before cancelling work. */
class DownloadNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PAUSE) return
        val id = intent.data?.lastPathSegment ?: return
        if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) return
        val queue = (context.applicationContext as? BookFetchApplication)?.downloadQueue ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { queue.pause(id) }
            catch (_: Exception) { }
            finally { pending.finish() }
        }
    }
    companion object {
        private const val ACTION_PAUSE = "ru.nyxor.bookfetch.PAUSE_DOWNLOAD"
        internal fun pauseIntent(context: Context,id: String): PendingIntent =
            PendingIntent.getBroadcast(context,0,
                Intent(context,DownloadNotificationActionReceiver::class.java)
                    .setAction(ACTION_PAUSE).setData(Uri.Builder().scheme("bookfetch")
                        .authority("download").appendPath(id).build()),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
}
