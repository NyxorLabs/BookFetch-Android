package ru.nyxor.bookfetch

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.File
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException

/** One MP3 to one AAC-LC track. PCM stays in the source's rate and channel configuration. */
internal object AacM4aEncoder {
    suspend fun convert(source: File, output: File, bitrate: Int,
        report: suspend (Int?, Long) -> Unit, check: () -> Unit) {
        var muxer: MediaMuxer? = null
        var encoder: MediaCodec? = null
        try {
            val mp4 = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mp4
            var writer: Writer? = null
            val decodedMs = LocalPcmDecoder.decode(source, check, mp3InputOnly = true, report = report) { pcm, samples, _ ->
                val stream = writer ?: run {
                    val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, pcm.rate, pcm.channels)
                    format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                    val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
                        ?: throw EpubFailure("audio_transcode_unsupported")
                    Log.i("BookFetchAAC", "encoder=$name rate=${pcm.rate} channels=${pcm.channels} bitrate=$bitrate")
                    val codec = MediaCodec.createByCodecName(name)
                    encoder = codec
                    val caps = codec.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_AUDIO_AAC).audioCapabilities
                        ?: throw EpubFailure("audio_transcode_unsupported")
                    if (!caps.bitrateRange.contains(bitrate)) throw EpubFailure("audio_transcode_unsupported")
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    codec.start()
                    Writer(codec, mp4, pcm, check).also { writer = it }
                }
                stream.write(samples)
            }
            requireNotNull(writer).finish()
            mp4.stop()
            report(1000, decodedMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: EpubFailure) {
            throw e
        } catch (e: Exception) {
            check()
            throw EpubFailure("audio_transcode").also { it.initCause(e) }
        } finally {
            encoder?.let { runCatching { it.release() } }
            muxer?.release()
        }
    }

    private class Writer(val codec: MediaCodec, val muxer: MediaMuxer, val pcm: LocalPcmDecoder.Pcm,
        val check: () -> Unit) {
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

        fun write(samples: ShortArray) {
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

        fun finish() {
            // The Android software AAC-LC wrappers can acknowledge EOS without returning the
            // delayed end of the signal. Push the final partial unit and two units of lookahead
            // through the filter bank before EOS. Leave other codecs to their normal EOS drain.
            if (codec.name == "c2.android.aac.encoder" || codec.name == "OMX.google.aac.encoder") {
                val unit = 1024
                val padding = ((unit - frames % unit) % unit).toInt() + 2 * unit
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
