package ru.nyxor.bookfetch

import android.os.SystemClock
import java.io.File
import java.io.IOException
import org.json.JSONObject
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Processing of verified local audio, independent of provider credentials and transport.
 * Output selection uses the same immutable job profile parameters for every source.
 * The caller owns the temporary merged directory and publication lifecycle.
 */
data class ProcessedAudio(
    val files: List<File>,
    val merged: Boolean = false,
    val mergeSkipped: Boolean = false,
    val proof: AudioMerge.Proof? = null,
    val chapterTitles: List<String> = emptyList()
)

class AudioProfileProcessor(private val cache: AudioChapterCache, private val mp3Native: Boolean) {
    /** Explicit single-book operation. A normal M4A input can itself be one chapter.
     * The MP4 structure, Nero table and AAC-LC track are checked independently of the name. */
    suspend fun splitNeroChapters(source: File, selection: AudioSelection, directory: File,
        progress: suspend (EpubProgress) -> Unit, validateMp3: (File, () -> Unit) -> Unit): ProcessedAudio =
        splitBook(source, EmbeddedChapterSplitter.Table.NERO, selection, directory, progress, validateMp3)

    /** Add book metadata during the single tagging pass, before finalizing the M4A content type. */
    suspend fun splitNeroChapters(source: File, selection: AudioSelection, directory: File,
        tags: AudioTags.Fields, progress: suspend (EpubProgress) -> Unit,
        validateMp3: (File, () -> Unit) -> Unit): ProcessedAudio =
        splitBook(source, EmbeddedChapterSplitter.Table.NERO, selection, directory, progress, validateMp3, tags)

    /** Opt in only for a verified single MP3 book. An ordinary MP3 input may itself be one chapter. */
    suspend fun splitId3Chapters(source: File, selection: AudioSelection, directory: File,
        progress: suspend (EpubProgress) -> Unit, validateMp3: (File, () -> Unit) -> Unit): ProcessedAudio =
        splitBook(source, EmbeddedChapterSplitter.Table.ID3, selection, directory, progress, validateMp3)

    private suspend fun splitBook(source: File, table: EmbeddedChapterSplitter.Table, selection: AudioSelection,
        directory: File, progress: suspend (EpubProgress) -> Unit,
        validateMp3: (File, () -> Unit) -> Unit, tags: AudioTags.Fields? = null): ProcessedAudio {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        val mp3Output = mp3Native && selection.supportedMode == AudioSaveMode.MP3_CHAPTERS
        if ((!mp3Output && selection.m4aChapterBitrate == null) ||
            (selection.splitNero && table != EmbeddedChapterSplitter.Table.NERO) ||
            (selection.splitId3 && table != EmbeddedChapterSplitter.Table.ID3))
            throw EpubFailure("audio_transcode_unsupported")
        return EmbeddedChapterSplitter.split(source, table, selection, directory, progress, validateMp3, tags) { ctx.ensureActive() }
    }

    /** Entry point for an immutable output selection. Existing callers can still use the mode overload. */
    suspend fun process(jobId: String, owner: String, files: List<File>, keys: List<String>,
        selection: AudioSelection, mergeDir: File, progress: suspend (EpubProgress) -> Unit,
        validateMp3: (File, () -> Unit) -> Unit): ProcessedAudio =
        process(jobId, owner, files, keys, emptyList(), selection, mergeDir, progress, validateMp3)

    /** Explicit chapter names correspond one-to-one with the ordered, verified source files. */
    suspend fun process(jobId: String, owner: String, files: List<File>, keys: List<String>,
        chapterTitles: List<String>, selection: AudioSelection, mergeDir: File,
        progress: suspend (EpubProgress) -> Unit, validateMp3: (File, () -> Unit) -> Unit): ProcessedAudio {
        if (selection.splitNero) {
            if (files.size != 1 || keys.size != 1) throw EpubFailure("audio_transcode_unsupported")
            return splitNeroChapters(files.single(), selection, mergeDir, progress, validateMp3)
        }
        selection.supportedMode?.let { mode ->
            return process(jobId, owner, files, keys, mode, selection.encoding, mergeDir, progress, validateMp3)
        }
        val target = selection.target
        val bitrate = target.aacBitrateBps
        val book = target.container == AudioContainer.M4B
        val validInputs = if (book) {
            files.size in 2..AudioTags.MAX_EMBEDDED_CHAPTERS && chapterTitles.size == files.size &&
                chapterTitles.none { it.isBlank() }
        } else target.container == AudioContainer.M4A && files.size == 1
        if (bitrate == null || files.size != keys.size || !validInputs)
            throw EpubFailure("audio_transcode_unsupported")

        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        if (target.layout == AudioLayout.CHAPTERS) {
            // A chapter request must never fall through to whole-book conversion.
            val source = files.single()
            return when {
                source.extension.equals("mp3", true) ->
                    splitId3Chapters(source, selection, mergeDir, progress, validateMp3)
                source.extension.equals("m4b", true) ->
                    splitNeroChapters(source, selection, mergeDir, progress, validateMp3)
                else -> throw EpubFailure("audio_transcode_unsupported")
            }
        }
        val received = TransferBytes.sum(files.map { it.length() })
        if (!mergeDir.mkdir()) throw EpubFailure("audio_metadata")
        val staging = File(mergeDir, "01.m4a")
        val output = if (book) File(mergeDir, "01.m4b") else staging
        val started = SystemClock.elapsedRealtime()
        try {
            val timeline = AacM4aEncoder.convert(files, staging, bitrate, chapters = book,
                report = { index, part, decodedMs ->
                    progress(EpubProgress("audio_transcode", received, chaptersDone = files.size,
                        chaptersTotal = files.size, currentChapter = index + 1,
                        chapterBytes = index * 1000L + (part ?: 0), chapterTotalBytes = files.size * 1000L,
                        transcodeChapterPermille = part, transcodeStartedAtMs = started, transcodeAudioMs = decodedMs))
                }) { ctx.ensureActive() }
            if (book) {
                val markers = AudioTags.chapterMarkers(timeline.chapterStartsUs, chapterTitles, timeline.contentEndUs)
                    ?: throw EpubFailure("audio_metadata")
                val fields = AudioTags.fields(JSONObject(), "", 1, 1)
                    .copy(audiobookContainer = true, chapters = markers)
                try {
                    progress(EpubProgress("audio_metadata", received, chaptersDone = files.size, chaptersTotal = files.size))
                    if (!AudioTags.write(staging, output, fields) { ctx.ensureActive() } || !staging.delete())
                        throw EpubFailure("audio_metadata")
                    AacM4aEncoder.writeContentType(output)
                } catch (e: IOException) {
                    if (e is EpubFailure) throw e
                    throw EpubFailure("audio_metadata").also { it.initCause(e) }
                }
            }
            ctx.ensureActive()
            return ProcessedAudio(listOf(output), merged = target.layout == AudioLayout.BOOK)
        } catch (e: Throwable) {
            output.delete()
            staging.delete()
            mergeDir.delete()
            throw e
        }
    }

    suspend fun process(jobId: String, owner: String, files: List<File>, keys: List<String>,
        mode: AudioSaveMode, encoding: Mp3Encoding?, mergeDir: File,
        progress: suspend (EpubProgress) -> Unit, validateMp3: (File, () -> Unit) -> Unit): ProcessedAudio {
        val ctx = currentCoroutineContext()
        require(files.isNotEmpty() && files.size == keys.size)
        val count = files.size
        val received = TransferBytes.sum(files.map { it.length() })
        ctx.ensureActive()
        if (mode == AudioSaveMode.CHAPTERS) return ProcessedAudio(files)
        if (!mode.transcodes) {
            progress(EpubProgress("audio_merge", received, chaptersDone = count, chaptersTotal = count,
                chapterBytes = 0, chapterTotalBytes = count.toLong()))
            // The common lossless merger accepts AAC only. Never label MP3 as MP4.
            if (files.any { it.extension != "m4a" }) return ProcessedAudio(files, mergeSkipped = true)
            if (!mergeDir.mkdir()) throw EpubFailure("audio_metadata")
            val combined = File(mergeDir,"01.m4a")
            val proof = AudioMerge.combine(files,combined,progress = { stage, done, total ->
                progress(EpubProgress(stage,received,chaptersDone=count,chaptersTotal=count,
                    chapterBytes=done,chapterTotalBytes=total))
            }) { ctx.ensureActive() }
            return if (proof == null) ProcessedAudio(files, mergeSkipped = true)
                else ProcessedAudio(listOf(combined),merged = true,proof = proof)
        }
        if (!mp3Native || encoding == null) throw EpubFailure("audio_transcode")
        if (mode == AudioSaveMode.MP3_CHAPTERS && files.singleOrNull()?.extension.equals("m4b", true))
            return splitNeroChapters(files.single(), AudioSelection(mode, encoding), mergeDir, progress, validateMp3)
        val groups = if (mode.merge) listOf(files) else files.map { listOf(it) }
        val groupKeys = if (mode.merge) listOf(keys) else keys.map { listOf(it) }
        val names = groups.indices.map { AudioOutput.chapterName(it+1,groups.size,"mp3") }
        val units = count * 1000L
        val started = SystemClock.elapsedRealtime()
        progress(EpubProgress("audio_transcode",received,chaptersDone=count,chaptersTotal=count,
            chapterBytes=0,chapterTotalBytes=units,transcodeStartedAtMs=started))
        val checkpointKeys = groups.mapIndexed { i, group ->
            cache.transcodeIdentity(jobId,owner,mode,encoding,count,i,group,groupKeys[i]) { ctx.ensureActive() }
        }
        val ready = arrayOfNulls<File>(groups.size)
        var encodedBytes = 0L
        var reused = 0
        for (i in groups.indices) {
            ctx.ensureActive()
            val hit = cache.loadTranscoded(jobId,names[i],checkpointKeys[i],Long.MAX_VALUE) { ctx.ensureActive() } ?: continue
            ready[i] = hit
            encodedBytes = TransferBytes.add(encodedBytes,hit.length())
            reused += groups[i].size
        }
        var processed = reused * 1000L
        val encodeStarted = SystemClock.elapsedRealtime()
        suspend fun report(chapter: Int?, part: Int?, decodedMs: Long?, done: Long) {
            progress(EpubProgress("audio_transcode",received,chaptersDone=count,chaptersTotal=count,
                chapterBytes=done,chapterTotalBytes=units,currentChapter=chapter,
                transcodeChapterPermille=part,transcodeStartedAtMs=encodeStarted,
                transcodeAudioMs=decodedMs,transcodeReusedChapters=reused))
        }
        report(null,null,null,processed)
        for (i in groups.indices) {
            if (ready[i] != null) continue
            ctx.ensureActive()
            val group = groups[i]
            val limit = Long.MAX_VALUE-encodedBytes
            if (limit <= 0) throw EpubFailure("audio_transcode_limit")
            val temp = cache.transcodeTemporary(jobId,names[i])
            var decodedMs = 0L
            try {
                Mp3Transcoder.convert(group,temp,encoding,limit,progress = { part ->
                    decodedMs = part.decodedMs
                    val done = part.unitsDone.coerceAtMost(group.size*1000L-1)
                    report(if (mode.merge) part.chapterIndex+1 else i+1,
                        if (part.unitsDone == group.size*1000L) 999 else part.permille,
                        part.decodedMs,processed+done)
                }) { ctx.ensureActive() }
                validateMp3(temp) { ctx.ensureActive() }
                val target = cache.commitTranscoded(jobId,names[i],checkpointKeys[i],temp,limit) { ctx.ensureActive() }
                ready[i] = target
                processed += group.size*1000L
                encodedBytes = TransferBytes.add(encodedBytes,target.length())
                report(if (mode.merge) count else i+1,1000,decodedMs,processed)
            } finally { temp.delete() }
        }
        if (reused == count) report(count,1000,null,units)
        return ProcessedAudio(ready.map { requireNotNull(it) },merged = mode.merge)
    }
}
