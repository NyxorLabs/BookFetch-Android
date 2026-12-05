package ru.nyxor.bookfetch

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import ru.nyxor.bookfetch.mp3.LameEncoder

/** Decode only already authorized, unencrypted local audio. Encode a continuous
 * PCM stream without writing an intermediate WAV or modifying cached chapters. */
internal object Mp3Transcoder {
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
        progress: suspend (Long) -> Unit, check: () -> Unit) {
        require(!target.exists() && sources.isNotEmpty())
        var encoder: LameEncoder? = null
        var config: Pcm? = null
        var success = false
        try {
            check()
            RandomAccessFile(target,"rw").use { out ->
                fun write(data: ByteArray) {
                    check()
                    if (data.size.toLong() > limit-out.filePointer) throw EpubFailure("audio_transcode_limit")
                    out.write(data)
                }
                for ((index,source) in sources.withIndex()) {
                    progress(index*1000L)
                    decode(source,check,report = { part -> progress(index*1000L+part) }) { format, samples, frames ->
                        if (config == null) {
                            config = format
                            encoder = LameEncoder(format.rate,format.channels,encoding.kbps,encoding.vbr)
                        } else require(config == format) { "Incompatible chapter PCM format" }
                        write(requireNotNull(encoder).encode(samples,frames))
                    }
                    progress((index+1)*1000L)
                }
                val enc = requireNotNull(encoder)
                write(enc.finish())
                val tag = enc.finalTag()
                require(tag.size.toLong() <= out.length())
                out.seek(0)
                write(tag)
                out.fd.sync()
                require(out.length() in 1..limit)
            }
            success = true
        } catch (e: CancellationException) { throw e }
        catch (e: EpubFailure) { throw e }
        catch (_: LinkageError) { check(); throw EpubFailure("audio_transcode") }
        catch (_: Exception) { check(); throw EpubFailure("audio_transcode") }
        finally {
            encoder?.close()
            if (!success) target.delete()
        }
    }

    private suspend fun decode(source: File, check: () -> Unit, report: suspend (Long) -> Unit,
        consume: (Pcm,ShortArray,Int) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(source.absolutePath)
            if (extractor.drmInitData != null) throw EpubFailure("protected")
            require(extractor.trackCount == 1)
            if (extractor.getCasInfo(0) != null) throw EpubFailure("protected")
            val input = extractor.getTrackFormat(0)
            val mime = requireNotNull(input.getString(MediaFormat.KEY_MIME))
            require(mime in setOf("audio/mp4a-latm","audio/mpeg","audio/alac"))
            val duration = if (input.containsKey(MediaFormat.KEY_DURATION)) input.getLong(MediaFormat.KEY_DURATION) else 0L
            input.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(input,null,null,0)
            decoder.start()
            extractor.selectTrack(0)
            var inputEnded = false
            var outputEnded = false
            var format: Pcm? = null
            var framesDecoded = 0L
            var lastUpdate = System.nanoTime()
            var lastActivity = lastUpdate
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
                        } finally { decoder.releaseOutputBuffer(slot,false) }
                        activity = true
                    }
                }
                val now = System.nanoTime()
                if (activity) lastActivity = now
                require(now-lastActivity <= STALL_NS) { "Decoder stalled" }
                val rate = format?.rate
                if (duration > 0 && rate != null && now-lastUpdate >= 250_000_000L) {
                    report(((framesDecoded.toDouble()/rate*1_000_000/duration)*1000).toLong().coerceIn(0,999))
                    lastUpdate = now
                }
            }
            require(inputEnded && framesDecoded > 0)
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            extractor.release()
        }
    }
}
