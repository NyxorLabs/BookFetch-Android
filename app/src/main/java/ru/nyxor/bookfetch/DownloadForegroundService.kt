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
            notifications.createNotificationChannel(NotificationChannel(CHANNEL_ID,
                getString(R.string.download_notification_channel), NotificationManager.IMPORTANCE_LOW))
            val initial = notification(emptyList(), 0)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, initial)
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
                        try { notifications.notify(NOTIFICATION_ID, notification(active, pending)) }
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

    private fun notification(active: List<DownloadJobEntity>, pending: Int): Notification {
        val job = active.singleOrNull()
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).apply {
                putExtra(EXTRA_OPEN_DOWNLOADS, true)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stage = when (job?.state) {
            QueueStates.CANCELLING -> R.string.queue_cancelling
            QueueStates.PAUSING -> R.string.queue_pausing
            else -> when (job?.stage) {
                "audio_cache_check" -> R.string.audio_cache_check
                "audio_connect" -> R.string.audio_connect
                "audio_network_retry" -> R.string.audio_network_retry
                "audio_verify" -> R.string.audio_verify
                "metadata" -> R.string.epub_metadata
                "download" -> if (job?.bookId?.startsWith("AudioBook:") == true) R.string.audio_transfer else R.string.epub_transfer
                "validate" -> R.string.epub_validate
                "prepare" -> R.string.epub_prepare_stage
                "save" -> if (job?.bookId?.startsWith("AudioBook:") == true) R.string.audio_save else R.string.epub_save
                else -> R.string.download_notification_start
            }
        }
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download_notification)
            .setContentTitle(when {
                active.size > 1 -> getString(R.string.download_notification_multiple, active.size)
                else -> job?.title ?: getString(R.string.download_notification_channel)
            })
            .setContentText(if (active.size > 1) getString(R.string.queue_counts, active.size, pending)
                else getString(R.string.download_notification_status,
                    if (job?.chaptersTotal != null && job.stage == "download") getString(R.string.audio_chapters_progress, job.chaptersDone ?: 0, job.chaptersTotal)
                    else if (job?.currentChapter != null && job.chaptersTotal != null)
                        getString(R.string.audio_stage_chapter, getString(stage), job.currentChapter, job.chaptersTotal)
                    else getString(stage), pending))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_PROGRESS)
        val progress = notificationPercent(job?.bytesDownloaded ?: 0L, job?.totalBytes)
        val combined = aggregateNotificationPercent(active)
        if (active.size > 1 && combined != null) builder.setProgress(100, combined, false)
        else if (job != null && job.stage in setOf("download","audio_connect","audio_network_retry","audio_verify") && DownloadPresentation.chapterFraction(job) != null)
            builder.setProgress(100, (requireNotNull(DownloadPresentation.chapterFraction(job)) * 100).toInt(), false)
        else if (job?.stage == "download" && progress != null) builder.setProgress(100, progress, false)
        else builder.setProgress(0, 0, true)
        return builder.build()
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
        private const val CHANNEL_ID = "bookfetch_downloads"
        private const val NOTIFICATION_ID = 1001

        /** Only call from direct user actions in the visible Activity. */
        fun requestStart(context: Context, queue: DownloadQueue): Boolean = try {
            ContextCompat.startForegroundService(context,
                Intent(context, DownloadForegroundService::class.java))
            true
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

internal fun aggregateNotificationPercent(jobs: List<DownloadJobEntity>): Int? {
    if (jobs.isEmpty() || jobs.any { it.stage != "download" || (it.totalBytes ?: 0L) <= 0 }) return null
    // Double avoids overflowing long counters when summing large jobs.
    val total = jobs.sumOf { requireNotNull(it.totalBytes).toDouble() }
    val bytes = jobs.sumOf { it.bytesDownloaded.coerceIn(0L, requireNotNull(it.totalBytes)).toDouble() }
    return (bytes / total * 100).toInt().coerceIn(0, 100)
}
