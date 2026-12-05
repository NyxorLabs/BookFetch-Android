package ru.nyxor.bookfetch

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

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
            "audio_verify" -> R.string.audio_verify
            "audio_cover" -> R.string.audio_cover_stage
            "audio_metadata" -> R.string.audio_metadata_stage
            "audio_merge" -> R.string.audio_merge_stage
            "audio_merge_finalize" -> R.string.audio_merge_finalize
            "audio_merge_verify" -> R.string.audio_merge_verify
            "audio_transcode" -> R.string.audio_transcode_stage
            "metadata" -> R.string.epub_metadata
            "download" -> if (job.bookId.startsWith("AudioBook:") == true) R.string.audio_transfer else R.string.epub_transfer
            "validate" -> R.string.epub_validate
            "prepare" -> R.string.epub_prepare_stage
            "save" -> if (job.bookId.startsWith("AudioBook:") == true) R.string.audio_save else R.string.epub_save
            else -> R.string.download_notification_start
        }
    }
    if (job.state == QueueStates.CANCELLING || job.state == QueueStates.PAUSING) return getString(stage)
    val total = job.chapterTotalBytes
    val done = job.chapterBytes
    val percent = jobNotificationPercent(job)
    return when {
        job.stage == "audio_merge" && total != null && total in 1..AudioExport.MAX_CHAPTERS.toLong() && done != null && percent != null ->
            getString(R.string.audio_merge_progress, done.coerceIn(0L,total).toInt(),total.toInt(),percent)
        job.stage == "audio_transcode" && percent != null && job.currentChapter != null && job.chaptersTotal != null ->
            getString(R.string.audio_transcode_notification,job.currentChapter,job.chaptersTotal,percent)
        job.stage == "audio_transcode" && percent != null -> getString(R.string.audio_transcode_progress,percent)
        job.stage == "audio_merge_verify" && percent != null ->
            getString(R.string.audio_merge_verify_progress,percent)
        job.stage == "download" && job.chaptersTotal != null ->
            getString(R.string.audio_chapters_progress,job.chaptersDone ?: 0,job.chaptersTotal)
        !DownloadPresentation.isMergeStage(job.stage) && job.currentChapter != null && job.chaptersTotal != null ->
            getString(R.string.audio_stage_chapter,getString(stage),job.currentChapter,job.chaptersTotal)
        else -> getString(stage)
    }
}

internal fun Context.downloadNotification(active: List<DownloadJobEntity>, pending: Int): Notification {
    val job = active.singleOrNull()
    val open = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java).apply {
            putExtra(DownloadForegroundService.EXTRA_OPEN_DOWNLOADS, true)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val builder = Notification.Builder(this, DOWNLOAD_CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_download_notification)
        .setContentTitle(when {
            active.size > 1 -> getString(R.string.download_notification_multiple, active.size)
            else -> job?.title ?: getString(R.string.download_notification_channel)
        })
        .setContentText(if (active.size > 1) {
            val processing = active.firstOrNull { DownloadPresentation.isMergeStage(it.stage) }
            if (processing != null) getString(R.string.download_notification_status,
                getString(R.string.download_notification_job_line, processing.title, notificationStageText(processing)),pending)
            else getString(R.string.queue_counts,active.size,pending)
        } else getString(R.string.download_notification_status,
            job?.let { notificationStageText(it) } ?: getString(R.string.download_notification_start),pending))
        .setContentIntent(open)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setCategory(Notification.CATEGORY_PROGRESS)
    if (active.size > 1) {
        val style = Notification.InboxStyle()
        active.forEach { row ->
            val stageText = notificationStageText(row)
            val percent = jobNotificationPercent(row)
            val detail = if (percent != null && !DownloadPresentation.isMergeStage(row.stage))
                getString(R.string.download_notification_percent_line,stageText,percent) else stageText
            style.addLine(getString(R.string.download_notification_job_line,row.title,detail))
        }
        style.setSummaryText(getString(R.string.queue_counts,active.size,pending))
        builder.setStyle(style)
    } else if (job != null) {
        builder.setStyle(Notification.BigTextStyle().bigText(getString(R.string.download_notification_status,
            notificationStageText(job),pending)))
    }
    val percent = if (job != null) jobNotificationPercent(job) else aggregateNotificationPercent(active)
    if (percent != null) builder.setProgress(100,percent,false)
    else builder.setProgress(0,0,true)
    return builder.build()
}

