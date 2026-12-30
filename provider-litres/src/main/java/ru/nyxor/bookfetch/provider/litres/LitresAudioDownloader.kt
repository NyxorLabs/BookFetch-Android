package ru.nyxor.bookfetch.provider.litres

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import ru.nyxor.bookfetch.*
import ru.nyxor.bookfetch.provider.BookKind
import ru.nyxor.bookfetch.provider.BookReference

/** Provider metadata only. Never place a signed link or session field in a sidecar. */
internal object LitresAudioMetadata {
    fun tags(book: BookReference?, job: ProviderDownloadRequest): AudioBookTags {
        val safe = book?.takeIf { it.providerId == "litres" && it.id == job.bookId && it.kind == BookKind.AUDIO }
        return AudioBookTags(title = safe?.title?.ifBlank { job.title } ?: job.title,
            authors = safe?.authors.orEmpty().joinToString(", "),
            narrator = safe?.narrators.orEmpty().joinToString(", "),
            source = safe?.let(FoundationLibraryProtocol::source).orEmpty())
    }

    fun path(tags: AudioBookTags, fallbackTitle: String): List<String> =
        AudioOutput.path(EpubDetails(title = tags.title,
            authors = listOf(tags.authors).filter { it.isNotBlank() }),
            fallbackTitle, "Unknown author", "Unknown title")
}

/** Complete provider-local orchestration; publishing uses the host's journal and rollback. */
internal class LitresAudioDownloader(
    private val chapters: LitresAudioChapters,
    private val storage: DownloadStorage,
    private val cache: AudioChapterCache,
    mp3Native: Boolean
) : ProviderTransfer {
    constructor(account: FoundationAccount, storage: DownloadStorage, cache: AudioChapterCache, mp3Native: Boolean) :
        this(LitresAudioChapters(account, cache), storage, cache, mp3Native)
    private val processing = LitresAudioProcessing(cache,mp3Native)
    private val validator = LitresAudioFileTransfer(cache)
    private val artworkHttp = OkHttpClient.Builder().followRedirects(false)
        .followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(15,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS)
        .callTimeout(30,TimeUnit.SECONDS).build()

    private suspend fun artwork(raw: String?, target: File): File? = coroutineScope {
        val ctx = currentCoroutineContext()
        val url = raw?.let(FoundationLibraryProtocol::cover) ?: return@coroutineScope null
        val call = artworkHttp.newCall(Request.Builder().url(url)
            .header("Accept","image/jpeg,image/png,image/webp")
            .header("Accept-Encoding","identity").build())
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        var keep = false
        try {
            keep = call.execute().use { response ->
                if (response.code != 200 ||
                    !response.header("Content-Encoding","identity").equals("identity",true)) return@use false
                val body = response.body ?: return@use false
                if (body.contentType()?.toString()?.substringBefore(';') !in
                    setOf("image/jpeg","image/png","image/webp","application/octet-stream") ||
                    body.contentLength() > AudioCover.MAX_BYTES) return@use false
                val bytes = ByteArrayOutputStream()
                body.byteStream().use { input ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        ctx.ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (bytes.size().toLong() + n > AudioCover.MAX_BYTES) return@use false
                        bytes.write(buffer,0,n)
                    }
                }
                AudioCover.jpeg(bytes.toByteArray(),target) { ctx.ensureActive() }
            }
            if (keep) target else null
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { ctx.ensureActive(); null }
        finally { watcher.cancel(); if (!keep) target.delete() }
    }

    override suspend fun download(job: ProviderDownloadRequest, folder: String?,
        progress: suspend (EpubProgress) -> Unit): SavedEpub = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        if (job.providerId != "litres" || job.bookKind != BookKind.AUDIO) throw EpubFailure("unavailable")
        if (!job.exportAuthorized) throw EpubFailure("consent")
        if (!storage.hasAccess(folder)) throw EpubFailure("folder")
        val staged = chapters.stage(job,progress)
        val count = staged.files.size
        if (job.audioQuality == FoundationAudioExport.ZIP_VARIANT) {
            val archive = staged.files.singleOrNull()?.takeIf { it.name == "01.zip" }
                ?: throw EpubFailure("audio_invalid")
            val tags = LitresAudioMetadata.tags(staged.book,job)
            if (job.audioOutput?.mp3ToAacBookMode == AudioSaveMode.M4B) {
                progress(EpubProgress("audio_verify", staged.bytes))
                return@withContext processing.withProcessedZip(job, staged, progress) { result, _ ->
                    progress(EpubProgress("save", staged.bytes))
                    storage.saveAudioFolder(folder, LitresAudioMetadata.path(tags, job.title),
                        result.files, merged = true, jobId = job.id) { ctx.ensureActive() }
                }
            }
            // Publish the original validated archive unchanged.
            progress(EpubProgress("save",staged.bytes,chaptersDone=count,chaptersTotal=count))
            return@withContext storage.saveAudioZip(folder,tags.title,archive,jobId=job.id) { ctx.ensureActive() }
        }
        val directory = cache.partialFile(job.id).parentFile ?: throw EpubFailure("audio_cache")
        val taggedDir = File(directory,"tagged")
        val mergeDir = File(directory,"merged")
        val metadata = File(directory,"metadata.json")
        val coverTarget = File(directory,"cover.jpg")
        try {
            val originalM4b = job.audioQuality == FoundationAudioExport.M4B_VARIANT &&
                job.mergeAudio && job.audioContainer == "m4b"
            val processed = if (originalM4b) {
                val source = staged.files.singleOrNull() ?: throw EpubFailure("audio_invalid")
                if (source.name != "01.m4b" || !job.mergeAudio || job.audioContainer != "m4b")
                    throw EpubFailure("audio_invalid")
                ProcessedAudio(listOf(source), merged = true)
            } else processing.process(job,staged,progress)
            val tags = LitresAudioMetadata.tags(staged.book,job)
            progress(EpubProgress("audio_cover",staged.bytes,chaptersDone=count,chaptersTotal=count))
            val cover = artwork(staged.book?.coverUrl ?: job.coverUrl,coverTarget)
            ctx.ensureActive()
            AudioMetadata.write(tags,metadata)
            if (originalM4b || job.audioOutput?.target?.aacBitrateBps != null) {
                // Preserve the verified MP4 container. Publish metadata and artwork as sidecars.
                ctx.ensureActive()
                progress(EpubProgress("save",staged.bytes,chaptersDone=count,chaptersTotal=count))
                return@withContext storage.saveAudioFolder(folder,LitresAudioMetadata.path(tags,job.title),
                    processed.files,cover,metadata,merged=processed.merged,jobId=job.id,
                    chapterTitles=processed.chapterTitles) { ctx.ensureActive() }
            }
            if (!taggedDir.mkdir()) throw EpubFailure("audio_metadata")
            val tagData = AudioMetadata.tags(tags)
            val jpeg = cover?.takeIf { it.length() in 4..AudioTags.MAX_ARTWORK.toLong() }
                ?.readBytes()?.takeIf(AudioTags::supportsArtwork)
            val skipped = linkedMapOf<String,Pair<Int,Int>>()
            val mode = AudioSaveMode.fromStored(job.mergeAudio,job.audioContainer)
            val outputCount = if (job.audioOutput?.splitId3 == true) processed.files.size else count
            val outputs = processed.files.mapIndexed { i, source ->
                ctx.ensureActive()
                val target = File(taggedDir,source.name)
                progress(EpubProgress("audio_metadata",staged.bytes,chaptersDone=outputCount,
                    chaptersTotal=outputCount,currentChapter=i+1))
                val fields = AudioTags.fields(tagData,if (processed.merged) tags.title
                    else processed.chapterTitles.getOrNull(i) ?: source.nameWithoutExtension,i+1,processed.files.size)
                    .copy(audiobookContainer = processed.merged && mode == AudioSaveMode.M4B)
                fun record(reason: String) {
                    val old = skipped[reason]
                    skipped[reason] = ((old?.first ?: 0)+1) to (old?.second ?: i+1)
                }
                fun attempt(image: ByteArray?): String? {
                    var reason = "structure"
                    val written = try {
                        AudioTags.write(source,target,fields.copy(artwork=image),
                            onUnsupported = { reason = it }) { ctx.ensureActive() }
                    } catch (e: CancellationException) { throw e }
                    catch (_: IOException) { throw EpubFailure("audio_metadata") }
                    if (!written) return reason
                    return try {
                        // This source currently exports MP3 only.
                        validator.verifyMp3(target) { ctx.ensureActive() }
                        null
                    } catch (e: CancellationException) { throw e }
                    catch (e: EpubFailure) {
                        if (e.code == "protected") "validation_protected" else "validation"
                    }
                }
                var failure = attempt(jpeg)
                var coverSkipped = cover != null && jpeg == null
                if (failure != null && jpeg != null) {
                    if (target.exists() && !target.delete()) throw EpubFailure("audio_metadata")
                    failure = attempt(null)
                    coverSkipped = true
                }
                if (failure == null) {
                    if (coverSkipped) record("cover_skipped")
                    target
                } else {
                    target.delete()
                    record(failure)
                    source
                }
            }
            ctx.ensureActive()
            progress(EpubProgress("save",staged.bytes,chaptersDone=outputCount,chaptersTotal=outputCount))
            val warning = if (skipped.isEmpty()) null else AudioTagDiagnostics.encode(outputs.size,skipped)
            storage.saveAudioFolder(folder,LitresAudioMetadata.path(tags,job.title),
                outputs,cover,metadata,merged=processed.merged,jobId=job.id,chapterTitles=processed.chapterTitles,
                warning=if (processed.mergeSkipped) "audio_merge_skipped|" + warning.orEmpty() else warning
            ) { ctx.ensureActive() }
        } finally {
            taggedDir.deleteRecursively()
            mergeDir.deleteRecursively()
            metadata.delete()
            coverTarget.delete()
        }
    }
}
