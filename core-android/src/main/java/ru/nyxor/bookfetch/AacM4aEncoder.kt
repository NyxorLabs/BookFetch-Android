package ru.nyxor.bookfetch

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.util.UUID
import kotlinx.coroutines.CancellationException

/** One continuous AAC-LC track from decoded PCM. PCM rate and channels are preserved. */
internal object AacM4aEncoder {
    private const val AAC_FRAME_SAMPLES = 1024
    private const val SOFTWARE_AAC_DELAY_FRAMES = 2 * AAC_FRAME_SAMPLES
    private const val CODEC2_AAC = "c2.android.aac.encoder"
    private val softwareAac = setOf(CODEC2_AAC, "OMX.google.aac.encoder")
    data class Timeline(val chapterStartsUs: List<Long>, val contentEndUs: Long)

    suspend fun convert(sources: List<File>, output: File, bitrate: Int, chapters: Boolean,
        report: suspend (Int, Int?, Long) -> Unit, check: () -> Unit): Timeline {
        var writer: Writer? = null
        try {
            val starts = mutableListOf(0L)
            var decodedMs = 0L
            for ((index, source) in sources.withIndex()) {
                if (index > 0) starts.add(requireNotNull(writer).contentUs(SOFTWARE_AAC_DELAY_FRAMES))
                decodedMs = LocalPcmDecoder.decode(source, check, mp3InputOnly = true,
                    report = { part, ms -> report(index, part, ms) }) { pcm, samples, _ ->
                    val stream = writer ?: open(output, pcm, bitrate, chapters, check).also { writer = it }
                    if (stream.pcm != pcm) throw EpubFailure("audio_transcode_unsupported")
                    stream.write(samples)
                }
                if (index < sources.lastIndex) report(index, 1000, decodedMs)
            }
            val stream = requireNotNull(writer)
            val timeline = Timeline(starts, stream.contentUs(if (chapters) SOFTWARE_AAC_DELAY_FRAMES else 0))
            stream.finish()
            writer = null
            stream.close()
            check()
            if (!chapters) writeContentType(output)
            report(sources.lastIndex, 1000, decodedMs)
            return timeline
        } catch (e: CancellationException) {
            throw e
        } catch (e: EpubFailure) {
            throw e
        } catch (e: Exception) {
            check()
            throw EpubFailure("audio_transcode").also { it.initCause(e) }
        } finally {
            writer?.close()
        }
    }

    fun open(output: File, pcm: LocalPcmDecoder.Pcm, bitrate: Int, chaptered: Boolean,
        check: () -> Unit): Writer {
        val mp4 = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var encoder: MediaCodec? = null
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, pcm.rate, pcm.channels)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            // Chapter positions depend on the encoder's PCM priming. Use the Android
            // software AAC-LC family with known priming for chaptered output.
            val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val name = if (chaptered) codecs.codecInfos.firstOrNull {
                it.isEncoder && it.name in softwareAac &&
                    it.getCapabilitiesForType(MediaFormat.MIMETYPE_AUDIO_AAC).isFormatSupported(format)
            }?.name else codecs.findEncoderForFormat(format)
            if (name == null) throw EpubFailure("audio_transcode_unsupported")
            Log.i("BookFetchAAC", "encoder=$name rate=${pcm.rate} channels=${pcm.channels} bitrate=$bitrate")
            val codec = MediaCodec.createByCodecName(name)
            encoder = codec
            val caps = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_AUDIO_AAC).audioCapabilities
                ?: throw EpubFailure("audio_transcode_unsupported")
            if (!caps.bitrateRange.contains(bitrate)) throw EpubFailure("audio_transcode_unsupported")
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            return Writer(codec, mp4, pcm, chaptered, check)
        } catch (e: Throwable) {
            runCatching { encoder?.release() }
            runCatching { mp4.release() }
            throw e
        }
    }

    /** Android 10 MediaStore scans .m4a as audio/mpeg on publication. Its scanner
     * prefers the XMP content type for the same top-level media type. Append the
     * ISO BMFF XMP UUID box so the existing sample offsets stay valid. */
    fun writeContentType(output: File) {
        val xmp = """<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
            <rdf:Description xmlns:dc="http://purl.org/dc/elements/1.1/" dc:format="audio/mp4"/>
            </rdf:RDF>""".trimIndent().toByteArray(Charsets.UTF_8)
        val uuid = UUID.fromString("be7acfcb-97a9-42e8-9c71-999491e3afac")
        RandomAccessFile(output, "rw").use { file ->
            file.seek(file.length())
            file.writeInt(24 + xmp.size)
            file.writeBytes("uuid")
            file.writeLong(uuid.mostSignificantBits)
            file.writeLong(uuid.leastSignificantBits)
            file.write(xmp)
        }
    }

    class Writer(private val codec: MediaCodec, private val muxer: MediaMuxer, val pcm: LocalPcmDecoder.Pcm,
        private val chaptered: Boolean, private val check: () -> Unit) : PcmWriter {
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        private var frames = 0L
        private var firstPacketUs: Long? = null
        private var ended = false
        private var inputEnded = false
        private var lastActivity = System.nanoTime()

        private fun checkProgress() {
            check()
            if (System.nanoTime() - lastActivity > 30_000_000_000L) throw EpubFailure("audio_transcode")
        }

        // Drain output while waiting for input space so a full encoder cannot deadlock the decoder.
        private fun inputSlot(): Int {
            while (true) {
                checkProgress()
                drain(0)
                val slot = codec.dequeueInputBuffer(10_000)
                if (slot >= 0) return slot
            }
        }

        override fun write(samples: ShortArray) {
            var offset = 0
            while (offset < samples.size) {
                val slot = inputSlot()
                val buffer = requireNotNull(codec.getInputBuffer(slot))
                buffer.clear()
                val count = minOf((samples.size - offset) / pcm.channels,
                    buffer.remaining() / (2 * pcm.channels)) * pcm.channels
                require(count > 0)
                buffer.order(ByteOrder.nativeOrder()).asShortBuffer().put(samples, offset, count)
                codec.queueInputBuffer(slot, 0, count * 2, frames * 1_000_000L / pcm.rate, 0)
                offset += count
                frames += count / pcm.channels
                lastActivity = System.nanoTime()
            }
        }

        fun contentUs(delayFrames: Int) = (frames + delayFrames) * 1_000_000L / pcm.rate

        override fun finish() {
            // Push two units of lookahead before EOS to drain the software encoder's delay.
            // Codec2 on Android 11 drops the last partial unit on this chaptered input.
            // Complete that unit explicitly; OMX already emits its final partial unit.
            if (codec.name in softwareAac) {
                val alignment = if (chaptered && codec.name == CODEC2_AAC)
                    ((AAC_FRAME_SAMPLES - frames % AAC_FRAME_SAMPLES) % AAC_FRAME_SAMPLES).toInt()
                else 0
                val padding = SOFTWARE_AAC_DELAY_FRAMES + alignment
                Log.i("BookFetchAAC", "inputFrames=$frames flushFrames=$padding")
                write(ShortArray(padding * pcm.channels))
            }
            val slot = inputSlot()
            codec.queueInputBuffer(slot, 0, 0, frames * 1_000_000L / pcm.rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputEnded = true
            while (!ended) {
                checkProgress()
                drain(10_000)
            }
            require(firstPacketUs != null)
            muxer.stop()
        }

        override fun close() {
            runCatching { codec.release() }
            muxer.release()
        }

        private fun drain(timeoutUs: Long) {
            val slot = codec.dequeueOutputBuffer(info, timeoutUs)
            when {
                slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    require(track < 0)
                    val format = codec.outputFormat
                    val config = requireNotNull(format.getByteBuffer("csd-0")).duplicate()
                    require(format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC &&
                        format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == pcm.rate &&
                        format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == pcm.channels &&
                        (config.get().toInt() and 0xff) ushr 3 == MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    track = muxer.addTrack(format)
                    muxer.start()
                }
                slot >= 0 -> try {
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        require(track >= 0)
                        val origin = firstPacketUs ?: info.presentationTimeUs.also { firstPacketUs = it }
                        info.presentationTimeUs -= origin
                        muxer.writeSampleData(track, requireNotNull(codec.getOutputBuffer(slot)), info)
                    }
                    ended = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    require(!ended || inputEnded)
                } finally {
                    codec.releaseOutputBuffer(slot, false)
                }
                else -> return
            }
            lastActivity = System.nanoTime()
        }
    }
}
