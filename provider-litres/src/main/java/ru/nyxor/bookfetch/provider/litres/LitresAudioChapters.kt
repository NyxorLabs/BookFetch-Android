package ru.nyxor.bookfetch.provider.litres

import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import ru.nyxor.bookfetch.AudioChapterCache
import ru.nyxor.bookfetch.AudioLimits
import ru.nyxor.bookfetch.AudioOutput
import ru.nyxor.bookfetch.AudioProfiles
import ru.nyxor.bookfetch.AudioSaveMode
import ru.nyxor.bookfetch.AudioTags
import ru.nyxor.bookfetch.EpubFailure
import ru.nyxor.bookfetch.EpubProgress
import ru.nyxor.bookfetch.Mp3Encoding
import ru.nyxor.bookfetch.ProviderDownloadRequest
import ru.nyxor.bookfetch.retryAudioNetwork
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookReference
import ru.nyxor.bookfetch.provider.CatalogFailure

/** Stable private cache identities. Signed URLs and session secrets are excluded. */
internal object LitresAudioCacheIdentity {
    private fun hash(vararg fields: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        fields.forEach {
            val bytes = it.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
            digest.update(bytes)
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    fun owner(accountId: Long, bookId: String): String {
        require(accountId > 0)
        return hash("litres-audio-owner-v1", accountId.toString(), FoundationEbookExport.requireId(bookId))
    }

    fun chapter(owner: String, chapter: FoundationAudioChapter, name: String): String =
        hash("litres-audio-chapter-v1", owner, chapter.id, chapter.position.toString(),
            chapter.filename, chapter.bytes.toString(), name)
}

internal data class LitresStagedAudio(
    val files: List<File>,
    val keys: List<String>,
    val owner: String,
    val bytes: Long,
    val book: BookReference? = null
)

internal fun interface LitresAudioResolver {
    fun resolve(bookId: String, chapterId: String?, variant: String?): FoundationAudioResult
}

internal fun interface LitresChapterFetcher {
    suspend fun fetch(jobId: String, bookId: String, chapter: FoundationAudioChapter,
        grant: FoundationAudioResult, name: String, identity: String,
        progress: suspend (Long, Long) -> Unit): File
}

/** Source-local staging. The publication and shared profile processing layer
 * consumes only fully verified chapters, in the original manifest order.
 */
internal class LitresAudioChapters(
    private val cache: AudioChapterCache,
    private val resolver: LitresAudioResolver,
    private val fetcher: LitresChapterFetcher
) {
    constructor(account: FoundationAccount, cache: AudioChapterCache) :
        this(cache, LitresAudioResolver { id, chapter, variant -> account.audioExport(id, chapter, variant) },
            LitresChapterFetcher(LitresAudioFileTransfer(cache)::fetch))

    private fun resolve(bookId: String, chapterId: String?, variant: String?): FoundationAudioResult =
        try { resolver.resolve(bookId, chapterId, variant) }
        catch (e: CatalogFailure) { throw EpubFailure(e.code) }

    suspend fun stage(job: ProviderDownloadRequest, progress: suspend (EpubProgress) -> Unit): LitresStagedAudio =
        withContext(Dispatchers.IO) {
            val ctx = currentCoroutineContext()
            if (job.providerId != "litres" || job.bookKind != BookKind.AUDIO)
                throw EpubFailure("unavailable")
            if (!job.exportAuthorized) throw EpubFailure("consent")
            progress(EpubProgress("metadata", job.bytesDownloaded,
                chaptersDone = job.chaptersDone, chaptersTotal = job.chaptersTotal))
            // Old queue records used max/min. Preserve their unique-group behavior.
            val variant = job.audioQuality?.takeUnless { it in setOf("max", "min") }
            if (variant != null && variant !in FoundationAudioExport.variantIds) throw EpubFailure("audio_manifest")
            val plan = retryAudioNetwork { resolve(job.bookId, null, variant) }
            val chapters = plan.chapters
            val output = job.audioOutput
            val splitAac = output?.m4aChapterBitrate != null
            if (output?.splitId3 == true) {
                val validOutput = if (splitAac)
                    output.target in AudioProfiles.m4aChapterTargets && job.audioContainer == "m4a" && job.audioEncoding == null
                else job.audioContainer == "mp3" && job.audioEncoding == output.encoding.stored
                if (!AudioProfiles.isLitresMp3(job.providerId, variant) ||
                    chapters.singleOrNull()?.mime != "audio/mpeg" || job.mergeAudio || !validOutput)
                    throw EpubFailure("audio_transcode_unsupported")
            }
            val aacMode = output?.mp3ToAacBookMode
            val zip = variant == FoundationAudioExport.ZIP_VARIANT
            if (aacMode != null && !zip) {
                val count = if (aacMode == AudioSaveMode.M4A) 1..1 else 2..AudioTags.MAX_EMBEDDED_CHAPTERS
                if (!AudioProfiles.isLitresMp3(job.providerId, variant) ||
                    chapters.size !in count || chapters.any { it.mime != "audio/mpeg" })
                    throw EpubFailure("audio_transcode_unsupported")
            }
            if (chapters.size !in 1..AudioLimits.MAX_CHAPTERS) throw EpubFailure("audio_limit")
            // Establish the representable cumulative length before adding partial progress.
            try { ru.nyxor.bookfetch.TransferBytes.sum(chapters.map { it.bytes }) }
            catch (_: IllegalArgumentException) { throw EpubFailure("audio_invalid") }
            val owner = LitresAudioCacheIdentity.owner(plan.session.accountId, job.bookId)
            val m4b = variant == FoundationAudioExport.M4B_VARIANT
            if (splitAac && output?.splitId3 != true && (!m4b || job.audioContainer != "m4a"))
                throw EpubFailure("audio_manifest")
            val m4bOutputValid = when (job.audioContainer) {
                "m4a" -> splitAac && !job.mergeAudio && job.audioEncoding == null
                "m4b" -> job.mergeAudio && job.audioEncoding == null
                "mp3" -> if (job.mergeAudio) Mp3Encoding.fromStored(job.audioEncoding) != null
                    else job.audioOutput?.let {
                        it.supportedMode == AudioSaveMode.MP3_CHAPTERS && it.encoding.stored == job.audioEncoding
                    } == true
                else -> false
            }
            if (m4b && (chapters.size != 1 || chapters.single().mime != "audio/m4b" || !m4bOutputValid))
                throw EpubFailure("audio_manifest")
            if (zip) {
                val validOutput = if (aacMode == AudioSaveMode.M4B)
                    job.mergeAudio && job.audioContainer == "m4b" && job.audioEncoding == null
                else !job.mergeAudio && job.audioContainer == null && job.audioEncoding == null && aacMode == null
                if (chapters.singleOrNull()?.mime != "application/zip" || !validOutput)
                    throw EpubFailure("audio_manifest")
            }
            if (!m4b && !zip && chapters.any { it.mime != "audio/mpeg" }) throw EpubFailure("audio_manifest")
            val names = when {
                zip -> listOf("01.zip")
                m4b -> listOf("01.m4b")
                else -> chapters.mapIndexed { i, _ -> AudioOutput.chapterName(i+1, chapters.size, "mp3") }
            }
            val keys = chapters.mapIndexed { i, chapter -> LitresAudioCacheIdentity.chapter(owner,chapter,names[i]) }
            cache.prepare(job.id, owner, chapters.size)
            val verified = arrayOfNulls<File>(chapters.size)
            var received = 0L
            var completed = 0
            // A fresh official export grant is required even for a completed cache hit.
            // A changed account or manifest invalidates this staging attempt.
            for ((i, chapter) in chapters.withIndex()) {
                ctx.ensureActive()
                fun grant(): FoundationAudioResult {
                    val result = resolve(job.bookId, chapter.id, variant)
                    if (result.session.accountId != plan.session.accountId ||
                        result.session.appId != plan.session.appId ||
                        result.chapters != chapters || result.url == null)
                        throw EpubFailure("audio_link")
                    return result
                }
                fun partialBytes(): Long = cache.loadPartial(job.id,names[i],keys[i])
                    ?.takeIf { it.total == chapter.bytes }?.bytes ?: 0L
                val file = retryAudioNetwork(onRetry = {
                    val retained = partialBytes()
                    progress(EpubProgress("audio_network_retry", received+retained,
                        chaptersDone = completed, chaptersTotal = chapters.size, currentChapter = i+1,
                        chapterBytes = retained, chapterTotalBytes = chapter.bytes))
                }) {
                    ctx.ensureActive()
                    val current = grant()
                    val cached = cache.load(job.id, names[i], keys[i]) { ctx.ensureActive() }
                    if (cached != null && LitresAudioFileTransfer.acceptsVerifiedLength(chapter,cached.length())) cached
                    else {
                        val retained = partialBytes()
                        progress(EpubProgress("audio_connect", received+retained, chaptersDone = completed,
                            chaptersTotal = chapters.size, currentChapter = i+1,
                            chapterBytes = retained, chapterTotalBytes = chapter.bytes))
                        fetcher.fetch(job.id,job.bookId,chapter,current,names[i],keys[i]) { done, total ->
                            if (!LitresAudioFileTransfer.acceptsVerifiedLength(chapter,total) ||
                                done !in 0..total || total > Long.MAX_VALUE-received)
                                throw EpubFailure("audio_invalid")
                            progress(EpubProgress("download", received+done,
                                chaptersDone = completed, chaptersTotal = chapters.size,
                                currentChapter = i+1, chapterBytes = done, chapterTotalBytes = total))
                        }
                    }
                }
                val actual = file.length()
                if (!file.isFile || !LitresAudioFileTransfer.acceptsVerifiedLength(chapter,actual) ||
                    actual > Long.MAX_VALUE-received)
                    throw EpubFailure("audio_invalid")
                verified[i] = file
                received += actual
                completed++
                progress(EpubProgress("download", received, chaptersDone = completed, chaptersTotal = chapters.size))
            }
            LitresStagedAudio(verified.map { requireNotNull(it) }, keys, owner, received, plan.book)
        }
}
