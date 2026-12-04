package ru.nyxor.bookfetch

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

/** Android 14+ system-managed, user-initiated transfer. The same persistent
 * queue and cache are used by the legacy foreground service. */
@RequiresApi(34)
class DownloadTransferJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val queue get() = (application as BookFetchApplication).downloadQueue
    private var running: Session? = null
    private class Session(val params: JobParameters) {
        val reschedule = AtomicBoolean(false)
        var worker: Job? = null
    }

    override fun onStartJob(params: JobParameters): Boolean {
        // The queue's runner mutex also serializes a previous stopping session.
        running?.worker?.cancel()
        val notifications = getSystemService(NotificationManager::class.java)
        try {
            notifications.createNotificationChannel(NotificationChannel(DOWNLOAD_CHANNEL_ID,
                getString(R.string.download_notification_channel), NotificationManager.IMPORTANCE_LOW))
            setNotification(params, DOWNLOAD_NOTIFICATION_ID, downloadNotification(emptyList(), 0),
                JOB_END_NOTIFICATION_POLICY_REMOVE)
        } catch (_: Exception) {
            queue.reportStartFailure()
            return false
        }
        val session = Session(params)
        running = session
        Log.i("BookFetchDownloads", "UIDT started")
        // Dispatch after returning from onStartJob; keep the main thread responsive.
        session.worker = scope.launch(start = CoroutineStart.DEFAULT) {
            val connectivity = getSystemService(ConnectivityManager::class.java)
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { Log.d("BookFetchDownloads", "Default network available") }
                override fun onLost(network: Network) { Log.d("BookFetchDownloads", "Default network lost") }
                override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                    Log.i("BookFetchDownloads", "Default network blocked=" + blocked)
                }
            }
            val registered = runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess
            val observer = launch {
                var last = 0L
                var key = ""
                queue.jobs.collect { jobs ->
                    val active = jobs.filter { it.state in setOf(QueueStates.RUNNING, QueueStates.CANCELLING, QueueStates.PAUSING) }
                    val pending = jobs.count { it.state == QueueStates.QUEUED }
                    val next = active.joinToString("|") { it.id + ":" + it.state + ":" + it.stage } + ":" + pending
                    val now = SystemClock.elapsedRealtime()
                    if (next != key || now - last >= 1000) {
                        runCatching { notifications.notify(DOWNLOAD_NOTIFICATION_ID,downloadNotification(active,pending)) }
                        key = next
                        last = now
                    }
                }
            }
            try {
                while (isActive) {
                    val generation = requests.get()
                    withContext(Dispatchers.IO) {
                        queue.runUntilIdle(requeueOnCancellation = { session.reschedule.get() })
                    }
                    if (generation == requests.get()) break
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { queue.reportStartFailure() }
            finally {
                observer.cancel()
                if (registered) runCatching { connectivity.unregisterNetworkCallback(callback) }
                if (running === session) {
                    running = null
                    // onStopJob already tells JobScheduler whether it should retry.
                    // Never call jobFinished for a stopped session.
                    jobFinished(params, false)
                    Log.i("BookFetchDownloads", "UIDT finished")
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        val session = running ?: return false
        if (session.params !== params && session.params.jobId != params.jobId) return false
        val reason = params.stopReason
        val retry = reason != JobParameters.STOP_REASON_CANCELLED_BY_APP &&
            reason != JobParameters.STOP_REASON_USER
        Log.i("BookFetchDownloads", "UIDT stopped; reason=" + reason + "; reschedule=" + retry)
        session.reschedule.set(retry)
        running = null
        session.worker?.cancel()
        return retry
    }

    override fun onDestroy() {
        running = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        internal const val JOB_ID = 17001
        private val requests = AtomicLong(0)

        /** Called only by the visible activity after explicit enqueue/resume/start. */
        fun request(context: Context): Boolean {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            requests.incrementAndGet()
            // The same job drains the whole queue. Never replace an active job.
            if (scheduler.getPendingJob(JOB_ID) != null) return true
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, DownloadTransferJob::class.java))
                .setUserInitiated(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build()
            return scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS
        }
    }
}
