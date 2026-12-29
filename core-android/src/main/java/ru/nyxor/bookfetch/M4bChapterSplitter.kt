package ru.nyxor.bookfetch

import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import ru.nyxor.bookfetch.mp3.LameEncoder

/** Split one continuous decode. A boundary belongs to the next chapter, even inside a PCM buffer. */
internal object M4bChapterSplitter {
    suspend fun split(source: File, encoding: Mp3Encoding, directory: File,
        progress: suspend (EpubProgress) -> Unit, validate: (File, () -> Unit) -> Unit,
        check: () -> Unit): ProcessedAudio {
        val markers = AudioTags.neroChapters(source, check)
        val outputs = markers.indices.map { File(directory, AudioOutput.chapterName(it + 1, markers.size, "mp3")) }
        val scratch = File(directory, "encoding.mp3")
        var starts = emptyList<Long>()
        var frame = 0L
        var index = 0
        var encoder: LameEncoder? = null
        var stream: RandomAccessFile? = null
        fun close() {
            try { encoder?.close() } finally { stream?.close() }
            encoder = null
            stream = null
        }
        fun finish() {
            check()
            val active = encoder ?: throw EpubFailure("audio_chapters_missing_or_invalid")
            val file = requireNotNull(stream)
            file.write(active.finish())
            val header = active.finalTag() // Xing/Info includes this chapter's own delay and padding.
            require(header.size <= file.length())
            file.seek(0)
            file.write(header)
            close()
            val fields = AudioTags.fields(JSONObject(), markers[index].title, index + 1, outputs.size)
            if (!AudioTags.write(scratch, outputs[index], fields, check = check) || !scratch.delete())
                throw EpubFailure("audio_metadata")
            validate(outputs[index], check)
            check()
            index++
        }
        if (!directory.mkdir()) throw EpubFailure("audio_metadata")
        var complete = false
        try {
            LocalPcmDecoder.decode(source, check, prepareAacBook = { pcm, durationUs ->
                starts = markers.map {
                    if (it.startUs >= durationUs || it.startUs > (Long.MAX_VALUE - 500000) / pcm.rate)
                        throw EpubFailure("audio_chapters_missing_or_invalid")
                    (it.startUs * pcm.rate + 500000) / 1000000
                }
                if (starts.zipWithNext().any { (a, b) -> a >= b })
                    throw EpubFailure("audio_chapters_missing_or_invalid")
            }, report = { part, ms ->
                progress(EpubProgress("audio_transcode", source.length(), chaptersDone = index,
                    chaptersTotal = outputs.size, currentChapter = index + 1,
                    chapterBytes = part?.toLong() ?: 0L, chapterTotalBytes = 1000, transcodeAudioMs = ms))
            }) { pcm, data, frames ->
                var offset = 0
                while (offset < frames) {
                    check()
                    if (encoder == null) {
                        stream = RandomAccessFile(scratch, "rw")
                        encoder = LameEncoder(pcm.rate, pcm.channels, encoding.kbps, encoding.vbr)
                    }
                    val end = starts.getOrNull(index + 1) ?: Long.MAX_VALUE
                    val take = minOf((frames - offset).toLong(), end - frame).toInt()
                    val block = if (take == frames) data else
                        data.copyOfRange(offset * pcm.channels, (offset + take) * pcm.channels)
                    requireNotNull(stream).write(requireNotNull(encoder).encode(block, take))
                    frame += take
                    offset += take
                    if (frame == end) finish()
                }
            }
            if (index != markers.lastIndex) throw EpubFailure("audio_chapters_missing_or_invalid")
            finish()
            complete = true
            return ProcessedAudio(outputs, chapterTitles = markers.map { it.title })
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (e: LinkageError) { throw EpubFailure("audio_transcode").also { it.initCause(e) } }
        catch (e: Exception) { check(); throw EpubFailure("audio_transcode").also { it.initCause(e) } }
        finally {
            try { close() } finally { if (!complete) directory.deleteRecursively() }
        }
    }
}
