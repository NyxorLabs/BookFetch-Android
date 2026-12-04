package ru.nyxor.bookfetch

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

internal const val DOWNLOAD_CHANNEL_ID = "bookfetch_downloads"
internal const val DOWNLOAD_NOTIFICATION_ID = 1001

internal fun Context.downloadNotification(active: List<DownloadJobEntity>, pending: Int): Notification {
    val job = active.singleOrNull()
    val open = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java).apply {
            putExtra(DownloadForegroundService.EXTRA_OPEN_DOWNLOADS, true)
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
            "audio_cover" -> R.string.audio_cover_stage
            "audio_metadata" -> R.string.audio_metadata_stage
            "metadata" -> R.string.epub_metadata
            "download" -> if (job?.bookId?.startsWith("AudioBook:") == true) R.string.audio_transfer else R.string.epub_transfer
            "validate" -> R.string.epub_validate
            "prepare" -> R.string.epub_prepare_stage
            "save" -> if (job?.bookId?.startsWith("AudioBook:") == true) R.string.audio_save else R.string.epub_save
            else -> R.string.download_notification_start
        }
    }
    val builder = Notification.Builder(this, DOWNLOAD_CHANNEL_ID)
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

