package ru.nyxor.bookfetch

import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import ru.nyxor.bookfetch.mp3.LameEncoder

internal interface PcmWriter : java.io.Closeable {
    fun write(samples: ShortArray)
    fun finish()
}

/** Split one continuous decode. A boundary belongs to the next chapter, even inside a PCM buffer. */
internal object EmbeddedChapterSplitter {
    enum class Table { NERO, ID3 }

    suspend fun split(source: File, table: Table, selection: AudioSelection, directory: File,
        progress: suspend (EpubProgress) -> Unit, validateMp3: (File, () -> Unit) -> Unit,
        tags: AudioTags.Fields?, check: () -> Unit): ProcessedAudio {
        val bitrate = selection.target.aacBitrateBps
        val extension = when {
            selection.target == AudioSaveMode.MP3_CHAPTERS.target -> "mp3"
            selection.target.layout == AudioLayout.CHAPTERS && bitrate != null -> "m4a"
            else -> throw EpubFailure("audio_transcode_unsupported")
        }
        val id3 = if (table == Table.ID3) Id3Chapters.read(source, check) else null
        val markers = id3?.markers ?: AudioTags.neroChapters(source, check)
        val outputs = markers.indices.map { File(directory, AudioOutput.chapterName(it + 1, markers.size, extension)) }
        val scratch = File(directory, "encoding.$extension")
        var starts = emptyList<Long>()
        var frame = 0L
        var index = 0
        var writer: PcmWriter? = null
        suspend fun finish() {
            check()
            val active = writer ?: throw EpubFailure("audio_chapters_missing_or_invalid")
            writer = null
            active.use { it.finish() }
            val fields = tags?.copy(title = markers[index].title, track = index + 1, count = outputs.size)
                ?: AudioTags.fields(JSONObject(), markers[index].title, index + 1, outputs.size)
            if (!AudioTags.write(scratch, outputs[index], fields, check = check) || !scratch.delete())
                throw EpubFailure("audio_metadata")
            if (bitrate == null) validateMp3(outputs[index], check)
            else AacM4aEncoder.writeContentType(outputs[index])
            index++
            if (bitrate != null) progress(EpubProgress("audio_metadata", source.length(),
                chaptersDone = index, chaptersTotal = outputs.size))
            check()
        }
        var sampleRate = 0
        fun prepare(pcm: LocalPcmDecoder.Pcm, durationUs: Long) {
            sampleRate = pcm.rate
            starts = markers.map {
                if (it.startUs >= durationUs || it.startUs > (Long.MAX_VALUE - 500000) / pcm.rate)
                    throw EpubFailure("audio_chapters_missing_or_invalid")
                (it.startUs * pcm.rate + 500000) / 1000000
            }
            if (starts.zipWithNext().any { (a, b) -> a >= b })
                throw EpubFailure("audio_chapters_missing_or_invalid")
        }
        if (!directory.mkdir()) throw EpubFailure("audio_metadata")
        var complete = false
        try {
            LocalPcmDecoder.decode(source, check, mp3InputOnly = id3 != null,
                prepareAacBook = if (id3 == null) ::prepare else null, report = { part, ms ->
                progress(EpubProgress("audio_transcode", source.length(), chaptersDone = index,
                    chaptersTotal = outputs.size, currentChapter = index + 1,
                    chapterBytes = part?.toLong() ?: 0L, chapterTotalBytes = 1000, transcodeAudioMs = ms))
            }) { pcm, data, frames ->
                if (id3 != null && starts.isEmpty()) prepare(pcm, id3.endMs * 1000)
                var offset = 0
                while (offset < frames) {
                    check()
                    if (writer == null) {
                        writer = if (bitrate == null) Mp3Writer(scratch, pcm, selection.encoding)
                        else AacM4aEncoder.open(scratch, pcm, bitrate, chaptered = true, check = check)
                    }
                    val end = starts.getOrNull(index + 1) ?: Long.MAX_VALUE
                    val take = minOf((frames - offset).toLong(), end - frame).toInt()
                    val block = if (take == frames) data else
                        data.copyOfRange(offset * pcm.channels, (offset + take) * pcm.channels)
                    requireNotNull(writer).write(block)
                    frame += take
                    offset += take
                    if (frame == end) finish()
                }
            }
            // ID3 millisecond timestamps describe playable PCM. MediaCodec already receives
            // the extractor's gapless metadata. Never trim a second time or cut off the tail.
            if (index != markers.lastIndex || (id3 != null &&
                    kotlin.math.abs(frame * 1000 - id3.endMs * sampleRate) > sampleRate))
                throw EpubFailure("audio_chapters_missing_or_invalid")
            finish()
            complete = true
            return ProcessedAudio(outputs, chapterTitles = markers.map { it.title })
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (e: LinkageError) { throw EpubFailure("audio_transcode").also { it.initCause(e) } }
        catch (e: Exception) { check(); throw EpubFailure("audio_transcode").also { it.initCause(e) } }
        finally {
            try { writer?.close() } finally { if (!complete) directory.deleteRecursively() }
        }
    }

    private class Mp3Writer(scratch: File, private val pcm: LocalPcmDecoder.Pcm, encoding: Mp3Encoding) : PcmWriter {
        private val file = RandomAccessFile(scratch, "rw")
        private val encoder = try {
            LameEncoder(pcm.rate, pcm.channels, encoding.kbps, encoding.vbr)
        } catch (e: Throwable) {
            file.close()
            throw e
        }

        override fun write(samples: ShortArray) {
            file.write(encoder.encode(samples, samples.size / pcm.channels))
        }

        override fun finish() {
            file.write(encoder.finish())
            val header = encoder.finalTag() // Xing/Info includes this chapter's own delay and padding.
            require(header.size <= file.length())
            file.seek(0)
            file.write(header)
        }

        override fun close() {
            try { encoder.close() } finally { file.close() }
        }
    }
}
