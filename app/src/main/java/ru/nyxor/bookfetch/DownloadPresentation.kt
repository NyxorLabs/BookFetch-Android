package ru.nyxor.bookfetch

internal object DownloadPresentation {
    fun isMergeStage(stage: String?): Boolean =
        stage in setOf("audio_merge","audio_merge_finalize","audio_merge_verify","audio_transcode")

    /** Processing counters are independent of downloaded bytes. */
    fun mergeFraction(job: DownloadJobEntity): Float? {
        if (job.stage !in setOf("audio_merge","audio_merge_verify","audio_transcode")) return null
        val total = job.chapterTotalBytes?.takeIf { it > 0 } ?: return null
        return ((job.chapterBytes ?: 0L).coerceIn(0L,total).toDouble()/total).toFloat()
    }

    /** Current phase only: previously downloaded bytes never measure saving,
     * metadata preparation or finalization. A null value means indeterminate. */
    fun activeFraction(job: DownloadJobEntity): Float? {
        if(job.state!=QueueStates.RUNNING) return null
        return when(job.stage) {
            "audio_merge","audio_merge_verify","audio_transcode" -> mergeFraction(job)
            "comic_pdf" -> chapterFraction(job)
            "download","audio_connect","audio_network_retry","audio_verify" ->
                chapterFraction(job) ?: if(job.stage=="download") byteFraction(job) else null
            else -> null
        }
    }

    private fun byteFraction(job: DownloadJobEntity): Float? {
        val total=job.totalBytes?.takeIf { it>0 } ?: return null
        return (job.bytesDownloaded.coerceIn(0L,total).toDouble()/total).toFloat()
    }

    fun retainedFraction(job: DownloadJobEntity): Float? =
        if(job.state in setOf(QueueStates.PAUSED,QueueStates.QUEUED,QueueStates.INTERRUPTED,QueueStates.FAILED))
            chapterFraction(job) ?: byteFraction(job) else null

    fun transcodeChapterFraction(job: DownloadJobEntity): Float? =
        if (job.stage == "audio_transcode") job.transcodeChapterPermille?.coerceIn(0,1000)?.div(1000f) else null

    fun transcodeElapsedMs(job: DownloadJobEntity, nowMs: Long): Long? =
        if (job.stage == "audio_transcode") job.transcodeStartedAtMs?.takeIf { it in 0..nowMs }?.let { nowMs-it } else null

    /** Chapter-weighted approximation, not an audio-duration or speed guarantee. */
    fun transcodeEtaMs(job: DownloadJobEntity, elapsedMs: Long): Long? {
        val fraction = mergeFraction(job) ?: return null
        val count = job.chaptersTotal?.takeIf { it > 0 } ?: return null
        val reused = (job.transcodeReusedChapters ?: 0).coerceIn(0,count).toFloat()/count
        val newlyProcessed = fraction-reused
        // A few permille units of a chapter suffice for an initial rough
        // estimate; do not require a fixed percentage of the entire book.
        if (transcodeChapterFraction(job) == null || elapsedMs < 5_000 || newlyProcessed*count*1000 < 5) return null
        return (elapsedMs.toDouble() * (1-fraction) / newlyProcessed).toLong().coerceAtLeast(0)
    }

    fun processingTime(ms: Long): String {
        val seconds = ms.coerceAtLeast(0)/1000
        return String.format(java.util.Locale.ROOT,"%02d:%02d:%02d",seconds/3600,seconds/60%60,seconds%60)
    }

    /** Fraction of chapters, not an estimate of the book's byte size. */
    fun chapterFraction(job: DownloadJobEntity): Float? {
        if (isMergeStage(job.stage)) return null
        val total = job.chaptersTotal?.takeIf { it > 0 } ?: return null
        val done = (job.chaptersDone ?: 0).coerceIn(0, total)
        val part = if (done == total) 0.0 else {
            val size = job.chapterTotalBytes?.takeIf { it > 0 }
            if (size != null) (job.chapterBytes ?: 0L).coerceIn(0L,size).toDouble() / size else 0.0
        }
        return ((done + part) / total).toFloat().coerceIn(0f,1f)
    }
}

/** UI-independent ETA smoothing. Input is actual processing progress, not the
 * wall-clock animation. Recreate for each conversion attempt/cache baseline. */
internal class TranscodeEtaEstimator {
    private var lastProgress: Long? = null
    private var lastProgressAt = 0L
    private var lastEstimateAt: Long? = null
    private var estimateMs: Double? = null
    private var lastCalculationAt: Long? = null

    /** Animate the last forecast using monotonic elapsed time, not a second
     * independent speed estimate. Never display zero before actual completion. */
    private fun countdown(nowMs: Long): Long? {
        val anchor = lastEstimateAt ?: return null
        val estimate = estimateMs ?: return null
        val remaining = estimate-(nowMs-anchor).coerceAtLeast(0L)
        return remaining.takeIf { it >= 1000.0 }?.toLong()
    }

    fun update(job: DownloadJobEntity, nowMs: Long): Long? {
        val elapsed = DownloadPresentation.transcodeElapsedMs(job,nowMs) ?: return null
        val total = job.chapterTotalBytes?.takeIf { it > 0 } ?: return null
        val done = (job.chapterBytes ?: 0L).coerceIn(0,total)
        // The initial checkpoint scan does not yet know the restored baseline.
        if (job.transcodeReusedChapters == null) return null
        if (done == total) return 0L
        if (lastProgress == null || done != lastProgress) {
            lastProgress = done
            lastProgressAt = nowMs
        }
        // Never keep counting down a stale prediction while no work advances.
        if (nowMs-lastProgressAt >= 20_000L) {
            estimateMs = null
            lastEstimateAt = null
            lastCalculationAt = null
            return null
        }
        val previousAt = lastEstimateAt
        val calculatedAt = lastCalculationAt
        if (elapsed < 5_000L || (calculatedAt != null && nowMs-calculatedAt < 5_000L))
            return countdown(nowMs)
        lastCalculationAt = nowMs
        val raw = DownloadPresentation.transcodeEtaMs(job,elapsed) ?: return countdown(nowMs)
        val previous = estimateMs
        val next = if (previous == null || previousAt == null) raw.toDouble() else {
            // Advance the previous estimate by elapsed time, then gently
            // correct it toward the cumulative measured processing rate.
            val predicted = (previous-(nowMs-previousAt)).coerceAtLeast(1_000.0)
            val bound = maxOf(5_000.0,predicted*0.10)
            predicted + ((raw-predicted)*0.20).coerceIn(-bound,bound)
        }
        estimateMs = next.coerceAtLeast(1_000.0)
        lastEstimateAt = nowMs
        return countdown(nowMs)
    }
}

/** A short-window estimate from observed byte counters. Multi-part transfers
 * use only the current part; a change of part, attempt, stage, or a counter
 * rollback invalidates the sample. It is not a measured network line rate. */
internal data class TransferTimingSample(val bytesPerSecond: Long,val remainingMs: Long?,val currentPart: Boolean)

internal class TransferRateEstimator {
    private data class Counter(val jobId: String,val part: Int?,val multipart: Boolean,
        val bytes: Long,val total: Long?)
    private var anchor: Counter?=null
    private var anchorAt=0L
    private var estimate: TransferTimingSample?=null

    fun update(job: DownloadJobEntity,nowMs: Long): TransferTimingSample? {
        val multipart=job.chaptersTotal!=null
        val current=if(job.state!=QueueStates.RUNNING || job.stage!="download") null
            else if(multipart) {
                val part=job.currentChapter
                val bytes=job.chapterBytes
                if(part==null || bytes==null) null else Counter(job.id,part,true,bytes,job.chapterTotalBytes)
            } else Counter(job.id,null,false,job.bytesDownloaded,job.totalBytes)
        val previous=anchor
        if(current==null || current.bytes<0) {
            anchor=null;estimate=null;return null
        }
        if(previous==null || previous.jobId!=current.jobId || previous.part!=current.part ||
            previous.multipart!=current.multipart || previous.total!=current.total ||
            current.bytes<previous.bytes || nowMs<anchorAt) {
            anchor=current;anchorAt=nowMs;estimate=null;return null
        }
        val elapsed=nowMs-anchorAt
        if(elapsed<2000L) return estimate
        val delta=current.bytes-previous.bytes
        anchor=current;anchorAt=nowMs
        if(delta<=0) { estimate=null;return null }
        val rate=delta.toDouble()*1000/elapsed
        val remaining=current.total?.takeIf { it>current.bytes }?.let {
            ((it-current.bytes).toDouble()*1000/rate).toLong().takeIf { ms -> ms>=1000 }
        }
        estimate=TransferTimingSample(rate.toLong().coerceAtLeast(1L),remaining,current.multipart)
        return estimate
    }
}
