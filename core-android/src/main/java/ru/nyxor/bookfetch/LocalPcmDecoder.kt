package ru.nyxor.bookfetch

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import ru.nyxor.bookfetch.mp3.LameEncoder

/** Streaming PCM16 decoder for verified local audio. */
internal object LocalPcmDecoder {
    private const val STALL_NS = 30_000_000_000L
    data class Pcm(val rate: Int, val channels: Int)
    private fun pcm(format: MediaFormat): Pcm {
        require(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) in setOf(16000,22050,24000,32000,44100,48000))
        require(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) in 1..2)
        require(!format.containsKey(MediaFormat.KEY_PCM_ENCODING) ||
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
        return Pcm(format.getInteger(MediaFormat.KEY_SAMPLE_RATE),format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
    }

    /** Original M4B containers may also contain cover or chapter tracks.
     * Select exactly one AAC track; never decode an encrypted or ambiguous source.
     * Other input formats retain their existing single-track requirement. */
    private fun audioTrack(extractor: MediaExtractor, allowAuxiliaryTracks: Boolean): Int {
        if (extractor.drmInitData != null) throw EpubFailure("protected")
        if (!allowAuxiliaryTracks) {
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
    private fun packetDurationUs(source: File, allowAuxiliaryTracks: Boolean, check: () -> Unit): Long? {
        val scan = MediaExtractor()
        try {
            check()
            scan.setDataSource(source.absolutePath)
            val track = audioTrack(scan, allowAuxiliaryTracks)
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

    suspend fun decode(source: File, check: () -> Unit, mp3InputOnly: Boolean = false,
        prepareAacBook: ((Pcm, Long) -> Unit)? = null, report: suspend (Int?,Long) -> Unit,
        consume: suspend (Pcm,ShortArray,Int) -> Unit): Long {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(source.absolutePath)
            // Embedded Nero timelines require exactly one track even when the file is named .m4b.
            val allowAuxiliaryTracks = prepareAacBook == null && !mp3InputOnly && source.extension.equals("m4b", true)
            val track = audioTrack(extractor, allowAuxiliaryTracks)
            val input = extractor.getTrackFormat(track)
            val mime = requireNotNull(input.getString(MediaFormat.KEY_MIME))
            if (mp3InputOnly && mime != MediaFormat.MIMETYPE_AUDIO_MPEG) throw EpubFailure("audio_transcode_unsupported")
            require(mime in setOf("audio/mp4a-latm","audio/mpeg","audio/alac"))
            val sourcePcm = if (mp3InputOnly || prepareAacBook != null) {
                try { pcm(input) } catch (_: IllegalArgumentException) { throw EpubFailure("audio_transcode_unsupported") }
            } else null
            val declaredDuration = runCatching { input.getLong(MediaFormat.KEY_DURATION) }.getOrDefault(0L)
            if (prepareAacBook != null) {
                val config = input.getByteBuffer("csd-0")?.duplicate()
                if (mime != MediaFormat.MIMETYPE_AUDIO_AAC || config == null || config.remaining() < 2 ||
                    (config.get().toInt() and 255) shr 3 != 2 || declaredDuration <= 0 ||
                    listOf(MediaFormat.KEY_ENCODER_DELAY, MediaFormat.KEY_ENCODER_PADDING).any {
                        input.containsKey(it) && input.getInteger(it) != 0
                    }) throw EpubFailure("audio_transcode_unsupported")
                prepareAacBook(requireNotNull(sourcePcm), declaredDuration)
            }
            val measuredDuration = try { packetDurationUs(source, allowAuxiliaryTracks, check) }
                catch (e: CancellationException) { throw e }
                catch (e: EpubFailure) { throw e }
                catch (_: Exception) { check(); null }
            val duration = measuredDuration ?: 0L
            if (prepareAacBook != null && (duration <= 0 || kotlin.math.abs(duration - declaredDuration) >
                    1_024_000_000L / requireNotNull(sourcePcm).rate + 2))
                throw EpubFailure("audio_chapters_missing_or_invalid")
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
            var packetFrames = 0L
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
                            if (prepareAacBook != null) {
                                val expected = packetFrames * 1_000_000L / requireNotNull(sourcePcm).rate
                                if (kotlin.math.abs(extractor.sampleTime - expected) > 2)
                                    throw EpubFailure("audio_transcode_unsupported")
                                packetFrames += 1024
                            }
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
                                if (sourcePcm != null && current != sourcePcm) throw EpubFailure("audio_transcode_unsupported")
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
            if (prepareAacBook != null && framesDecoded != packetFrames)
                throw EpubFailure("audio_transcode")
            return framesDecoded * 1000L / requireNotNull(format).rate
        } finally {
            codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
            extractor.release()
        }
    }
}
