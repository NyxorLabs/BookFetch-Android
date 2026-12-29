package ru.nyxor.bookfetch

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect

internal const val DOWNLOAD_CHANNEL_ID = "bookfetch_downloads"
internal const val DOWNLOAD_NOTIFICATION_ID = 1001

private fun Context.notificationStageText(job: DownloadJobEntity): String {
    val stage = when (job.state) {
        QueueStates.CANCELLING -> R.string.queue_cancelling
        QueueStates.PAUSING -> R.string.queue_pausing
        else -> when (job.stage) {
            "audio_cache_check" -> R.string.audio_cache_check
            "audio_connect" -> R.string.audio_connect
            "audio_network_retry" -> R.string.audio_network_retry
            "transfer_network_retry" -> R.string.audio_network_retry
            "metadata_network_retry" -> R.string.metadata_network_retry
            "audio_verify" -> R.string.audio_verify
            "audio_cover" -> R.string.audio_cover_stage
            "audio_metadata" -> R.string.audio_metadata_stage
            "audio_merge" -> R.string.audio_merge_stage
            "audio_merge_finalize" -> R.string.audio_merge_finalize
            "audio_merge_verify" -> R.string.audio_merge_verify
            "audio_transcode" -> job.transcodeStageLabel
            "metadata" -> R.string.epub_metadata
            "comic_resource" -> R.string.cbz_resource_stage
            "comic_archive_metadata" -> R.string.cbz_archive_metadata_stage
            "comic_archive_connect" -> R.string.cbz_archive_connect_stage
            "comic_pdf" -> R.string.comic_pdf_stage
            "comic_pdf_verify" -> R.string.comic_pdf_verify
            "download" -> when { QueueStates.usesEpisodeCache(job) -> R.string.serial_transfer; job.isAudio -> R.string.audio_transfer; job.isComic -> R.string.cbz_transfer; job.ebookFormat != null -> R.string.ebook_transfer; else -> R.string.epub_transfer }
            "validate" -> when { job.isComic -> R.string.cbz_validate; job.ebookFormat != null -> R.string.ebook_validate; else -> R.string.epub_validate }
            "prepare" -> when { QueueStates.usesEpisodeCache(job) -> R.string.serial_merge_stage; job.isComic -> R.string.cbz_prepare; job.ebookFormat == "fb2" -> R.string.fb2_extract; else -> R.string.epub_prepare_stage }
            "save" -> if (job.isAudio == true) R.string.audio_save else R.string.epub_save
            else -> R.string.download_notification_start
        }
    }
    if (job.state == QueueStates.CANCELLING || job.state == QueueStates.PAUSING) return getString(stage)
    val total = job.chapterTotalBytes
    val done = job.chapterBytes
    val percent = jobNotificationPercent(job)
    return when {
        job.stage=="comic_pdf" && job.chaptersTotal!=null -> getString(R.string.comic_pdf_pages,job.chaptersDone ?: 0,job.chaptersTotal)
        job.stage == "audio_merge" && total != null && total in 1..AudioLimits.MAX_CHAPTERS.toLong() && done != null && percent != null ->
            getString(R.string.audio_merge_progress, done.coerceIn(0L,total).toInt(),total.toInt(),percent)
        job.stage == "audio_transcode" && percent != null && job.currentChapter != null && job.chaptersTotal != null ->
            getString(if (job.isM4aChapters) R.string.audio_aac_notification else R.string.audio_transcode_notification,
                job.currentChapter,job.chaptersTotal,percent)
        job.stage == "audio_transcode" && percent != null -> getString(job.transcodeProgressLabel,percent)
        job.stage == "audio_merge_verify" && percent != null ->
            getString(R.string.audio_merge_verify_progress,percent)
        job.stage == "download" && job.chaptersTotal != null ->
            getString(if(QueueStates.usesEpisodeCache(job)) R.string.serial_notification else R.string.download_notification_audio_transfer,job.chaptersDone ?: 0,job.chaptersTotal,percent ?: 0)
        job.stage in setOf("audio_connect","audio_network_retry","audio_verify") && job.currentChapter != null && job.chaptersTotal != null ->
            getString(if(job.providerId=="litres" && job.audioQuality in setOf("zip_with_mp3","mobile_version_mp4"))
                R.string.audio_stage_file else R.string.audio_stage_chapter,getString(stage),job.currentChapter,job.chaptersTotal)
        else -> getString(stage)
    }
}

internal fun notificationChapterPercent(job: DownloadJobEntity): Int? {
    if (job.state != QueueStates.RUNNING) return null
    return when (job.stage) {
        "audio_transcode" -> job.transcodeChapterPermille?.coerceIn(0,1000)?.div(10)
        "download","audio_connect","audio_network_retry","audio_verify" ->
            if (job.currentChapter != null && job.chaptersTotal != null)
                notificationPercent(job.chapterBytes ?: 0L,job.chapterTotalBytes) else null
        else -> null
    }
}

internal data class NotificationSnapshot(val active: List<DownloadJobEntity>, val pending: Int) {
    // Includes chapter and action eligibility: publish boundaries immediately.
    val key: List<Any?> get() = listOf(pending) + active.flatMap {
        listOf(it.id,it.state,it.stage,it.currentChapter,it.transcodeStartedAtMs,it.transcodeReusedChapters,QueueStates.canPause(it))
    }
    val needsClock: Boolean get() = active.singleOrNull()?.let {
        it.state == QueueStates.RUNNING && it.stage == "audio_transcode"
    } == true
}

internal data class NotificationTiming(val elapsedMs: Long?, val etaMs: Long?)

private class NotificationClock {
    private var key: List<Any?>? = null
    private var estimator = TranscodeEtaEstimator()
    fun update(snapshot: NotificationSnapshot, now: Long): NotificationTiming? {
        val job = snapshot.active.singleOrNull()?.takeIf {
            it.state == QueueStates.RUNNING && it.stage == "audio_transcode"
        } ?: run { key = null; return null }
        val next = listOf(job.id,job.transcodeStartedAtMs,job.transcodeReusedChapters)
        if (next != key) { estimator = TranscodeEtaEstimator(); key = next }
        return NotificationTiming(DownloadPresentation.transcodeElapsedMs(job,now),estimator.update(job,now))
    }
}

/** Collect the latest Room snapshot and flush it on the next tick even if no
 * further database emission arrives. Both hosts call on Main; the ticker and
 * collector are children of the same observer and stop with the host. */
internal suspend fun observeDownloadNotifications(jobs: Flow<List<DownloadJobEntity>>,
    publish: (NotificationSnapshot,NotificationTiming?) -> Unit) = coroutineScope {
    var latest: NotificationSnapshot? = null
    var sent: NotificationSnapshot? = null
    var lastSentAt = 0L
    val clock = NotificationClock()
    fun flush(snapshot: NotificationSnapshot, now: Long) {
        publish(snapshot,clock.update(snapshot,now))
        sent = snapshot
        lastSentAt = now
    }
    val ticker = launch {
        while (isActive) {
            delay(1000)
            val snapshot = latest ?: continue
            val now = SystemClock.elapsedRealtime()
            if ((snapshot != sent || snapshot.needsClock) && now-lastSentAt >= 1000)
                flush(snapshot,now)
        }
    }
    try {
        jobs.collect { rows ->
            val snapshot = NotificationSnapshot(
                rows.filter { it.state in setOf(QueueStates.RUNNING,QueueStates.CANCELLING,QueueStates.PAUSING) },
                rows.count { it.state == QueueStates.QUEUED })
            latest = snapshot
            val now = SystemClock.elapsedRealtime()
            if (sent?.key != snapshot.key || (snapshot != sent && now-lastSentAt >= 1000)) flush(snapshot,now)
        }
    } finally { ticker.cancel() }
}

private fun Context.withPending(text: String, pending: Int): String =
    if (pending > 0) getString(R.string.download_notification_status,text,pending) else text

/** Both single-job notification views own their progress bars. Never add
 * native builder progress on top of them. */
internal fun notificationHasChapterProgress(job: DownloadJobEntity): Boolean =
    job.state == QueueStates.RUNNING &&
        job.stage in setOf("audio_transcode","download","audio_connect","audio_network_retry","audio_verify") &&
        job.currentChapter != null && job.chaptersTotal != null

private fun RemoteViews.bindCompactProgress(job: DownloadJobEntity) {
    val part = notificationChapterPercent(job)
    val overall = jobNotificationPercent(job)
    setViewVisibility(R.id.notify_chapter_bar,if (notificationHasChapterProgress(job)) View.VISIBLE else View.GONE)
    setProgressBar(R.id.notify_chapter_bar,100,part ?: 0,part == null)
    setProgressBar(R.id.notify_overall_bar,100,overall ?: 0,overall == null)
}

/** Keep the collapsed layout below Android's smallest supported height.
 * The expanded version uses system text appearances and two real progress bars. */
internal fun Context.transcodeNotificationView(job: DownloadJobEntity, pending: Int,
    timing: NotificationTiming?, expanded: Boolean): RemoteViews {
    val overall = jobNotificationPercent(job)
    val part = notificationChapterPercent(job)
    val chapter = job.currentChapter
    val count = job.chaptersTotal
    val encoding = Mp3Encoding.fromStored(job.audioEncoding)?.let {
        if (it.vbr < 0) getString(R.string.audio_cbr_value,it.kbps)
        else getString(R.string.audio_vbr_value,it.vbr)
    }
    val stage = notificationStageText(job)
    if (!expanded) return RemoteViews(packageName,R.layout.notification_transcode_compact).apply {
        setTextViewText(R.id.notify_title,job.title)
        setTextViewText(R.id.notify_stage,stage)
        bindCompactProgress(job)
    }
    return RemoteViews(packageName,R.layout.notification_transcode_expanded).apply {
        setTextViewText(R.id.notify_title,job.title)
        val mode = getString(job.transcodeStageLabel)
        setTextViewText(R.id.notify_stage,if (encoding != null) "$mode · $encoding" else mode)
        val chapterLabel = if (chapter != null && count != null) {
            getString(R.string.download_notification_chapter,chapter,count) +
                (part?.let { " · $it%" } ?: "")
        } else getString(R.string.audio_transcode_cache_check)
        setTextViewText(R.id.notify_chapter,chapterLabel)
        setViewVisibility(R.id.notify_chapter_bar,if (notificationHasChapterProgress(job)) View.VISIBLE else View.GONE)
        setProgressBar(R.id.notify_chapter_bar,100,part ?: 0,part == null)
        setTextViewText(R.id.notify_overall,overall?.let { getString(R.string.download_notification_overall,it) }
            ?: getString(job.transcodeStageLabel))
        setProgressBar(R.id.notify_overall_bar,100,overall ?: 0,overall == null)
        val elapsed = timing?.elapsedMs?.let {
            getString(R.string.audio_transcode_elapsed,DownloadPresentation.processingTime(it))
        }
        setTextViewText(R.id.notify_elapsed,elapsed.orEmpty())
        setViewVisibility(R.id.notify_elapsed,if (elapsed == null) View.GONE else View.VISIBLE)
        val eta = timing?.etaMs
        setTextViewText(R.id.notify_eta,when {
            overall == 100 -> getString(R.string.download_notification_finishing)
            eta != null && eta > 0 -> getString(R.string.audio_transcode_eta,DownloadPresentation.processingTime(eta))
            else -> getString(R.string.audio_transcode_eta_calculating)
        })
        setTextViewText(R.id.notify_pending,if (pending > 0) getString(R.string.download_notification_queued,pending) else "")
        setViewVisibility(R.id.notify_pending,if (pending > 0) View.VISIBLE else View.GONE)
    }
}

/** Use the same compact/expanded layout as conversion. Transfer progress
 * has no conversion ETA: show only the measurements actually available. */
internal fun Context.transferNotificationView(job: DownloadJobEntity,pending: Int,expanded: Boolean): RemoteViews {
    val overall=jobNotificationPercent(job)
    val part=notificationChapterPercent(job)
    val chapter=job.currentChapter
    val count=job.chaptersTotal
    val stage=notificationStageText(job)
    if (!expanded) return RemoteViews(packageName,R.layout.notification_transcode_compact).apply {
        setTextViewText(R.id.notify_title,job.title)
        setTextViewText(R.id.notify_stage,stage)
        bindCompactProgress(job)
    }
    val chapterVisible=notificationHasChapterProgress(job)
    return RemoteViews(packageName,R.layout.notification_transcode_expanded).apply {
        setTextViewText(R.id.notify_title,job.title)
        setTextViewText(R.id.notify_stage,stage)
        val label=if(chapterVisible) getString(
            when {
                QueueStates.usesEpisodeCache(job) -> R.string.download_notification_episode
                job.providerId=="litres" && job.audioQuality in setOf("zip_with_mp3","mobile_version_mp4") -> R.string.download_notification_file
                else -> R.string.download_notification_chapter
            },
            chapter,count)+(part?.let { " · $it%" } ?: "") else ""
        setTextViewText(R.id.notify_chapter,label)
        setViewVisibility(R.id.notify_chapter,if(chapterVisible) View.VISIBLE else View.GONE)
        setViewVisibility(R.id.notify_chapter_bar,if(chapterVisible) View.VISIBLE else View.GONE)
        setProgressBar(R.id.notify_chapter_bar,100,part ?: 0,part == null)
        setTextViewText(R.id.notify_overall,overall?.let { getString(R.string.download_notification_overall,it) } ?: "")
        setViewVisibility(R.id.notify_overall,if(overall==null) View.GONE else View.VISIBLE)
        setProgressBar(R.id.notify_overall_bar,100,overall ?: 0,overall == null)
        setViewVisibility(R.id.notify_elapsed,View.GONE)
        setViewVisibility(R.id.notify_eta,View.GONE)
        setTextViewText(R.id.notify_pending,if(pending>0) getString(R.string.download_notification_queued,pending) else "")
        setViewVisibility(R.id.notify_pending,if(pending>0) View.VISIBLE else View.GONE)
    }
}

internal fun Context.downloadNotification(active: List<DownloadJobEntity>, pending: Int,
    timing: NotificationTiming? = null): Notification {
    val job = active.singleOrNull()
    val open = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java).apply {
            putExtra(DownloadForegroundService.EXTRA_OPEN_DOWNLOADS, true)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val stage = job?.let { notificationStageText(it) } ?: getString(R.string.download_notification_start)
    val builder = Notification.Builder(this, DOWNLOAD_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_download_notification)
        .setContentTitle(when {
            active.size > 1 -> getString(R.string.download_notification_multiple, active.size)
            else -> job?.title ?: getString(R.string.download_notification_channel)
        })
        .setContentText(if(active.size>1) {
            if(pending>0) getString(R.string.download_notification_queued,pending)
            else getString(R.string.download_notification_details)
        } else withPending(stage,pending))
        .setContentIntent(open)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setCategory(Notification.CATEGORY_PROGRESS)
    // The single-job RemoteViews already render chapter and overall progress.
    // Native progress is retained only for the aggregate/starting notification.
    if (job == null) {
        val percent = aggregateNotificationPercent(active)
        if (percent != null) builder.setProgress(100,percent,false)
        else builder.setProgress(0,0,true)
    }
    if (active.size > 1) {
        val style = Notification.InboxStyle()
        active.forEach { row ->
            val stageText = notificationStageText(row)
            val rowPercent = jobNotificationPercent(row)
            val detail = if (rowPercent != null && !DownloadPresentation.isMergeStage(row.stage) &&
                !(row.stage == "download" && row.chaptersTotal != null))
                getString(R.string.download_notification_percent_line,stageText,rowPercent) else stageText
            style.addLine(getString(R.string.download_notification_job_line,row.title,detail))
        }
        if(pending>0) style.setSummaryText(getString(R.string.download_notification_queued,pending))
        builder.setStyle(style)
    } else if (job != null) {
        if (job.state == QueueStates.RUNNING && job.stage == "audio_transcode") {
            builder.setCustomContentView(transcodeNotificationView(job,pending,timing,false))
                .setCustomBigContentView(transcodeNotificationView(job,pending,timing,true))
                .setStyle(Notification.DecoratedCustomViewStyle())
        } else {
            builder.setCustomContentView(transferNotificationView(job,pending,false))
                .setCustomBigContentView(transferNotificationView(job,pending,true))
                .setStyle(Notification.DecoratedCustomViewStyle())
        }
        if (job.state == QueueStates.RUNNING && QueueStates.canPause(job)) {
            val pause = DownloadNotificationActionReceiver.pauseIntent(this,job.id)
            builder.addAction(Notification.Action.Builder(null,getString(R.string.queue_pause),pause).build())
        }
    }
    return builder.build()
}


// Terminal notices are independent of the service/UIDT progress notification.
internal const val DOWNLOAD_FAILURE_CHANNEL_ID = "bookfetch_download_failures"
internal const val DOWNLOAD_FAILURE_NOTIFICATION_ID = 1002

internal fun Context.downloadFailureIntent(id: String): Intent =
    Intent(this, MainActivity::class.java).apply {
        data=Uri.Builder().scheme("bookfetch").authority("downloads").appendPath(id).build()
        putExtra(DownloadForegroundService.EXTRA_OPEN_DOWNLOADS,true)
        putExtra(DownloadForegroundService.EXTRA_DOWNLOAD_JOB_ID,id)
        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

internal fun Context.downloadFailureNotification(job: DownloadJobEntity): Notification {
    require(job.state==QueueStates.FAILED)
    val open=PendingIntent.getActivity(this,0,downloadFailureIntent(job.id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val message=getString(when(job.errorCode) {
        "folder" -> R.string.epub_folder
        "storage_full" -> R.string.storage_full
        "publication_uncertain" -> R.string.queue_publication_uncertain
        else -> R.string.queue_failure_open_details
    })
    return Notification.Builder(this,DOWNLOAD_FAILURE_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_download_notification)
        .setContentTitle(getString(R.string.queue_failed))
        .setContentText(job.title)
        .setStyle(Notification.BigTextStyle().bigText(job.title+"\n"+message))
        .setContentIntent(open)
        .setAutoCancel(true)
        .setOnlyAlertOnce(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setCategory(Notification.CATEGORY_ERROR)
        .build()
}

internal fun Context.publishDownloadFailure(job: DownloadJobEntity) {
    if(Build.VERSION.SDK_INT>=33 && ContextCompat.checkSelfPermission(this,
            Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) return
    val manager=getSystemService(NotificationManager::class.java)
    if(!manager.areNotificationsEnabled()) return
    manager.createNotificationChannel(NotificationChannel(DOWNLOAD_FAILURE_CHANNEL_ID,
        getString(R.string.queue_failure_channel),NotificationManager.IMPORTANCE_DEFAULT))
    manager.notify(job.id,DOWNLOAD_FAILURE_NOTIFICATION_ID,downloadFailureNotification(job))
}

internal fun Context.clearDownloadFailure(id: String) {
    getSystemService(NotificationManager::class.java).cancel(id,DOWNLOAD_FAILURE_NOTIFICATION_ID)
}
