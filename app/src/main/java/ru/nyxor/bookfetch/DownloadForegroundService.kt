package ru.nyxor.bookfetch

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

/** A user-started, non-sticky dataSync service. No automatic boot/background restart. */
class DownloadForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue get() = (application as BookFetchApplication).downloadQueue
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var worker: Job? = null
    private var observer: Job? = null
    private var lastStartId = 0
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        try {
            notifications.createNotificationChannel(NotificationChannel(DOWNLOAD_CHANNEL_ID,
                getString(R.string.download_notification_channel), NotificationManager.IMPORTANCE_LOW))
            val initial = downloadNotification(emptyList(), 0)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(DOWNLOAD_NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(DOWNLOAD_NOTIFICATION_ID, initial)
            }
        } catch (_: Exception) {
            queue.reportStartFailure()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (worker?.isActive != true) {
            // Bounded partial wake lock while actively draining; no battery
            // optimization exemption or full-screen lock is requested.
            try {
                wakeLock = getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BookFetch:Downloads").apply {
                        setReferenceCounted(false)
                        acquire(6L * 60 * 60 * 1000)
                    }
            } catch (_: Exception) { Log.w("BookFetchDownloads", "Could not acquire partial wake lock") }
            Log.i("BookFetchDownloads", "Service started; wake lock held=" + (wakeLock?.isHeld == true))
            observer = scope.launch {
                var lastUpdate = 0L
                var lastKey = ""
                queue.jobs.collect { jobs ->
                    val active = jobs.filter { it.state in setOf(QueueStates.RUNNING, QueueStates.CANCELLING, QueueStates.PAUSING) }
                    val pending = jobs.count { it.state == QueueStates.QUEUED }
                    val key = active.joinToString("|") { it.id + ":" + it.state + ":" + it.stage } + ":" + pending
                    val now = SystemClock.elapsedRealtime()
                    if (key != lastKey || now - lastUpdate >= 1000) {
                        // Permission is optional for the service itself. Android can
                        // suppress notification-drawer visibility if denied.
                        try { notifications.notify(DOWNLOAD_NOTIFICATION_ID, downloadNotification(active, pending)) }
                        catch (_: SecurityException) { }
                        lastUpdate = now
                        lastKey = key
                    }
                }
            }
            worker = scope.launch {
                try {
                    // A second explicit start while draining must not lose queued work.
                    while (isActive) {
                        val observed = lastStartId
                        withContext(Dispatchers.IO) { queue.runUntilIdle() }
                        if (observed == lastStartId) {
                            stopSelfResult(observed)
                            break
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    queue.reportStartFailure()
                    stopSelf()
                } finally {
                    observer?.cancel()
                    observer = null
                    releaseWakeLock()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
        wakeLock = null
    }

    // Android 15+ dataSync limit: stop immediately; structured queue cancellation
    // marks an unfinished running job interrupted and leaves queued jobs intact.
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w("BookFetchDownloads", "Android foreground service time limit reached")
        worker?.cancel()
        observer?.cancel()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        Log.i("BookFetchDownloads", "Service destroyed")
        scope.cancel()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_OPEN_DOWNLOADS = "ru.nyxor.bookfetch.OPEN_DOWNLOADS"

        /** Only call from direct user actions in the visible Activity. */
        fun requestStart(context: Context, queue: DownloadQueue): Boolean = try {
            if (Build.VERSION.SDK_INT >= 34) {
                val scheduled = DownloadTransferJob.request(context)
                if (!scheduled) queue.reportStartFailure()
                scheduled
            } else {
                ContextCompat.startForegroundService(context,
                    Intent(context, DownloadForegroundService::class.java))
                true
            }
        } catch (_: Exception) {
            queue.reportStartFailure()
            false
        }
    }
}

internal fun notificationPercent(bytes: Long, total: Long?): Int? {
    if (total == null || total <= 0) return null
    return (bytes.coerceIn(0L, total).toDouble() / total.toDouble() * 100).toInt().coerceIn(0, 100)
}

/** Single-job notification progress is based on the active stage, not completed download bytes. */
internal fun jobNotificationPercent(job: DownloadJobEntity): Int? {
    if (job.state != QueueStates.RUNNING) return null
    if (DownloadPresentation.isMergeStage(job.stage)) {
        return when (job.stage) {
            "audio_merge", "audio_merge_verify", "audio_transcode" -> notificationPercent(job.chapterBytes ?: 0L, job.chapterTotalBytes)
            else -> null
        }
    }
    if (job.stage in setOf("download","audio_connect","audio_network_retry","audio_verify")) {
        DownloadPresentation.chapterFraction(job)?.let { return (it*100).toInt().coerceIn(0,100) }
    }
    return if (job.stage == "download") notificationPercent(job.bytesDownloaded,job.totalBytes) else null
}

internal fun aggregateNotificationPercent(jobs: List<DownloadJobEntity>): Int? {
    if (jobs.isEmpty() || jobs.any { it.stage != "download" || (it.totalBytes ?: 0L) <= 0 }) return null
    // Double avoids overflowing long counters when summing large jobs.
    val total = jobs.sumOf { requireNotNull(it.totalBytes).toDouble() }
    val bytes = jobs.sumOf { it.bytesDownloaded.coerceIn(0L, requireNotNull(it.totalBytes)).toDouble() }
    return (bytes / total * 100).toInt().coerceIn(0, 100)
}
