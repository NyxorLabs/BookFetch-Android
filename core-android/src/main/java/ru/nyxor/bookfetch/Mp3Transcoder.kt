package ru.nyxor.bookfetch

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import ru.nyxor.bookfetch.mp3.LameEncoder

data class Mp3Progress(val chapterIndex: Int, val permille: Int?, val decodedMs: Long) {
    val unitsDone: Long get() = chapterIndex * 1000L + (permille ?: 0)
}

/** A missing duration is unknown, not zero percent. Only EOS and successful finalization may report 1000. */
fun mp3ChapterPermille(decodedUs: Long, durationUs: Long): Int? =
    if (durationUs <= 0) null else (decodedUs.coerceAtLeast(0).toDouble() / durationUs * 1000).toInt().coerceIn(0,999)

/** Estimate the audio timeline from actual consecutive packet timestamps.
 * Ignore unreliable timelines rather than displaying a misleading percent. */
class Mp3PacketTimeline {
    private var first = -1L
    private var last = -1L
    private var delta = 0L
    private var valid = true
    fun add(timeUs: Long): Boolean {
        if (!valid || timeUs < 0 || (last >= 0 && (timeUs <= last || timeUs-last > 1_000_000L))) {
            valid = false
            return false
        }
        if (first < 0) first = timeUs else delta = timeUs-last
        last = timeUs
        return true
    }
    fun durationUs(): Long? =
        if (valid && first >= 0 && delta > 0 && last-first <= Long.MAX_VALUE-delta)
            last-first+delta else null
}

/** Decode only already authorized, unencrypted local audio. Encode a continuous
 * PCM stream without writing an intermediate WAV or modifying cached chapters. */
object Mp3Transcoder {
    private const val STALL_NS = 30_000_000_000L
    private data class Pcm(val rate: Int, val channels: Int)
    private fun pcm(format: MediaFormat): Pcm {
        require(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) in setOf(16000,22050,24000,32000,44100,48000))
        require(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) in 1..2)
        require(!format.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
        return Pcm(format.getInteger(MediaFormat.KEY_SAMPLE_RATE),format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
    }

    suspend fun convert(sources: List<File>, target: File, encoding: Mp3Encoding, limit: Long,
        progress: suspend (Mp3Progress) -> Unit, check: () -> Unit) {
        require(!target.exists() && sources.isNotEmpty())
        var encoder: LameEncoder? = null
        var config: Pcm? = null
        var success = false
        var lastDecodedMs = 0L
        try {
            check()
            RandomAccessFile(target,"rw").use { out ->
                fun write(data: ByteArray) {
                    check()
                    if (data.size.toLong() > limit-out.filePointer) throw EpubFailure("audio_transcode_limit")
                    out.write(data)
                }
                for ((index,source) in sources.withIndex()) {
                    Log.i("BookFetchAudio", "MP3 chapter ${index+1}/${sources.size} start; sourceBytes=${source.length()}")
                    progress(Mp3Progress(index,null,0))
                    lastDecodedMs = decode(source,check,report = { part, decodedMs ->
                        progress(Mp3Progress(index,part,decodedMs))
                    }) { format, samples, frames ->
                        if (config == null) {
                            config = format
                            encoder = LameEncoder(format.rate,format.channels,encoding.kbps,encoding.vbr)
                        } else require(config == format) { "Incompatible chapter PCM format" }
                        write(requireNotNull(encoder).encode(samples,frames))
                    }
                    Log.i("BookFetchAudio", "MP3 chapter ${index+1}/${sources.size} decodedMs=$lastDecodedMs; outputBytes=${out.length()}")
                    if (index < sources.lastIndex) progress(Mp3Progress(index,1000,lastDecodedMs))
                }
                val enc = requireNotNull(encoder)
                Log.i("BookFetchAudio", "MP3 finalizing output")
                write(enc.finish())
                val tag = enc.finalTag()
                require(tag.size.toLong() <= out.length())
                out.seek(0)
                write(tag)
                out.fd.sync()
                require(out.length() in 1..limit)
            }
            progress(Mp3Progress(sources.lastIndex,1000,lastDecodedMs))
            Log.i("BookFetchAudio", "MP3 output finalized; bytes=${target.length()}")
            success = true
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (e: LinkageError) { check(); Log.e("BookFetchAudio", "MP3 native failure: " + e.javaClass.simpleName); throw EpubFailure("audio_transcode") }
        catch (e: Exception) { check(); Log.e("BookFetchAudio", "MP3 conversion failure: " + e.javaClass.simpleName); throw EpubFailure("audio_transcode") }
        finally {
            encoder?.close()
            if (!success) target.delete()
        }
    }

    /** Original M4B containers may also contain cover or chapter tracks.
     * Select exactly one AAC track; never decode an encrypted or ambiguous source.
     * Other input formats retain their existing single-track requirement. */
    private fun audioTrack(extractor: MediaExtractor, source: File): Int {
        if (extractor.drmInitData != null) throw EpubFailure("protected")
        val m4b = source.extension.equals("m4b", ignoreCase = true)
        if (!m4b) {
            require(extractor.trackCount == 1)
            if (extractor.getCasInfo(0) != null) throw EpubFailure("protected")
            return 0
        }
        val candidates = (0 until extractor.trackCount).filter { track ->
            if (extractor.getCasInfo(track) != null) throw EpubFailure("protected")
            extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        val track = candidates.singleOrNull() ?: throw EpubFailure("audio_transcode")
        require(extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME) == "audio/mp4a-latm")
        return track
    }

    /** Walk packet timestamps without decoding or buffering the entire source.
     * Use a separate extractor so the actual decode always begins at the start. */
    private fun packetDurationUs(source: File, check: () -> Unit): Long? {
        val scan = MediaExtractor()
        try {
            check()
            scan.setDataSource(source.absolutePath)
            val track = audioTrack(scan, source)
            scan.selectTrack(track)
            val timeline = Mp3PacketTimeline()
            var packets = 0
            while (scan.sampleTrackIndex >= 0) {
                check()
                if (scan.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0)
                    throw EpubFailure("protected")
                if (++packets > 10_000_000 || !timeline.add(scan.sampleTime)) return null
                if (!scan.advance()) break
            }
            return timeline.durationUs()
        } finally { scan.release() }
    }

    private suspend fun decode(source: File, check: () -> Unit, report: suspend (Int?,Long) -> Unit,
        consume: (Pcm,ShortArray,Int) -> Unit): Long {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(source.absolutePath)
            val track = audioTrack(extractor, source)
            val input = extractor.getTrackFormat(track)
            val mime = requireNotNull(input.getString(MediaFormat.KEY_MIME))
            require(mime in setOf("audio/mp4a-latm","audio/mpeg","audio/alac"))
            val declaredDuration = runCatching { input.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
            val measuredDuration = try { packetDurationUs(source,check) }
                catch (e: CancellationException) { throw e }
                catch (e: EpubFailure) { throw e }
                catch (_: Exception) { check(); null }
            val duration = measuredDuration ?: 0L
            Log.i("BookFetchAudio", "MP3 decoder input: mime=$mime declaredUs=$declaredDuration packetTimelineUs=$measuredDuration")
            input.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(input,null,null,0)
            decoder.start()
            extractor.selectTrack(track)
            var inputEnded = false
            var outputEnded = false
            var format: Pcm? = null
            var framesDecoded = 0L
            var lastActivity = System.nanoTime()
            var lastUpdate = 0L
            var lastLog = lastActivity
            var lastPermille: Int? = null
            val info = MediaCodec.BufferInfo()
            while (!outputEnded) {
                check()
                var activity = false
                if (!inputEnded) {
                    val slot = decoder.dequeueInputBuffer(10_000)
                    if (slot >= 0) {
                        val buffer = requireNotNull(decoder.getInputBuffer(slot))
                        buffer.clear()
                        val size = extractor.readSampleData(buffer,0)
                        if (size < 0) {
                            decoder.queueInputBuffer(slot,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                            Log.i("BookFetchAudio", "MP3 input EOS queued; frames=$framesDecoded")
                        } else {
                            if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0)
                                throw EpubFailure("protected")
                            require(size in 1..buffer.capacity() && extractor.sampleTime >= 0)
                            decoder.queueInputBuffer(slot,0,size,extractor.sampleTime,0)
                            extractor.advance()
                        }
                        activity = true
                    }
                }
                val slot = decoder.dequeueOutputBuffer(info,10_000)
                when {
                    slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val next = pcm(decoder.outputFormat)
                        require(format == null || format == next || framesDecoded == 0L)
                        format = next
                        activity = true
                    }
                    slot >= 0 -> {
                        try {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val current = format ?: pcm(decoder.outputFormat).also { format = it }
                                val buffer = requireNotNull(decoder.getOutputBuffer(slot)).duplicate().order(ByteOrder.nativeOrder())
                                require(info.offset >= 0 && info.size <= buffer.capacity()-info.offset &&
                                    info.size % (current.channels*2) == 0)
                                buffer.limit(info.offset+info.size)
                                buffer.position(info.offset)
                                val shorts = buffer.slice().order(ByteOrder.nativeOrder()).asShortBuffer()
                                while (shorts.hasRemaining()) {
                                    check()
                                    val frames = minOf(LameEncoder.MAX_FRAMES,shorts.remaining()/current.channels)
                                    require(frames > 0)
                                    val data = ShortArray(frames*current.channels)
                                    shorts.get(data)
                                    consume(current,data,frames)
                                    framesDecoded += frames
                                }
                            }
                            outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            if (outputEnded) Log.i("BookFetchAudio", "MP3 output EOS; frames=$framesDecoded")
                        } finally { decoder.releaseOutputBuffer(slot,false) }
                        activity = true
                    }
                }
                val now = System.nanoTime()
                if (activity) lastActivity = now
                if (now-lastActivity > STALL_NS) {
                    Log.e("BookFetchAudio", "MP3 decoder stalled; frames=$framesDecoded inputEnded=$inputEnded")
                    throw EpubFailure("audio_transcode")
                }
                val rate = format?.rate
                val decodedUs = if (rate != null) framesDecoded * 1_000_000L / rate else 0L
                val part = mp3ChapterPermille(decodedUs,duration)
                // Report even without duration metadata: decoded audio time is real work.
                // Force the first positive fraction so fast chapters also have intermediate progress.
                if (lastUpdate == 0L || now-lastUpdate >= 500_000_000L ||
                    (part != null && part > 0 && (lastPermille ?: 0) == 0)) {
                    report(part,decodedUs/1000)
                    lastUpdate = now
                    lastPermille = part
                }
                if (now-lastLog >= 5_000_000_000L) {
                    Log.i("BookFetchAudio", "MP3 heartbeat: decodedMs=${decodedUs/1000} frames=$framesDecoded permille=$part inputEnded=$inputEnded")
                    lastLog = now
                }
            }
            require(inputEnded && framesDecoded > 0)
            return framesDecoded * 1000L / requireNotNull(format).rate
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            extractor.release()
        }
    }
}
