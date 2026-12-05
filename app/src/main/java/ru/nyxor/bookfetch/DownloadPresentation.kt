package ru.nyxor.bookfetch

import org.json.JSONObject
import ru.nyxor.bookfetch.provider.YandexCatalogProvider

internal object DownloadPresentation {
    fun cover(provider: String, raw: String?): String? =
        if (provider == "yandex" && raw != null) YandexCatalogProvider.publicCover(raw) else null

    fun sourceCover(root: JSONObject): String? {
        val resource = root.optJSONObject("book") ?: root.optJSONObject("audiobook") ?: root
        val artwork = resource.optJSONObject("cover") ?: return null
        return listOf("large", "medium", "small", "url").firstNotNullOfOrNull {
            cover("yandex", artwork.opt(it) as? String)
        }
    }

    fun isMergeStage(stage: String?): Boolean =
        stage in setOf("audio_merge","audio_merge_finalize","audio_merge_verify","audio_transcode")

    /** Processing counters are independent of downloaded bytes. */
    fun mergeFraction(job: DownloadJobEntity): Float? {
        if (job.stage !in setOf("audio_merge","audio_merge_verify","audio_transcode")) return null
        val total = job.chapterTotalBytes?.takeIf { it > 0 } ?: return null
        return ((job.chapterBytes ?: 0L).coerceIn(0L,total).toDouble()/total).toFloat()
    }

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
        if (transcodeChapterFraction(job) == null || elapsedMs < 10_000 || newlyProcessed < 0.02f) return null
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
