package ru.nyxor.bookfetch.mp3;

import java.io.IOException;
import java.util.Arrays;

/** Bounded PCM16 streaming encoder. A single owner must close each instance.
 * The bridge and encoder are separate shared libraries. No Android dependency. */
public final class LameEncoder implements AutoCloseable {
    public static final int MAX_FRAMES = 8192;
    private static final int MAX_OUTPUT = 2 * MAX_FRAMES + 7200;
    static { System.loadLibrary("bookfetch_lame_jni"); }

    private long handle;
    private final int channels;
    private final byte[] scratch = new byte[MAX_OUTPUT];
    private boolean finished;

    public LameEncoder(int sampleRate, int channels, int kbps) throws IOException {
        this(sampleRate,channels,kbps,-1);
    }

    public LameEncoder(int sampleRate, int channels, int kbps, int vbr) throws IOException {
        if (sampleRate != 16000 && sampleRate != 22050 && sampleRate != 24000 &&
            sampleRate != 32000 && sampleRate != 44100 && sampleRate != 48000)
            throw new IllegalArgumentException("Unsupported PCM sample rate");
        if (channels != 1 && channels != 2)
            throw new IllegalArgumentException("Unsupported channel count");
        if (vbr == -1 ? (kbps != 64 && kbps != 96 && kbps != 128) : (kbps != 0 || vbr < 0 || vbr > 9))
            throw new IllegalArgumentException("Unsupported MP3 rate control");
        this.channels = channels;
        handle = nativeOpen(sampleRate, channels, kbps, vbr);
        if (handle == 0) throw new IOException("LAME initialization failed");
    }

    /** Input length is exactly frames * channels (interleaved PCM16). */
    public synchronized byte[] encode(short[] pcm, int frames) throws IOException {
        if (handle == 0 || finished) throw new IllegalStateException("Encoder not active");
        if (pcm == null || frames < 1 || frames > MAX_FRAMES || pcm.length != frames * channels)
            throw new IllegalArgumentException("Invalid PCM buffer");
        int n = nativeEncode(handle, pcm, frames, scratch);
        if (n < 0 || n > scratch.length) {
            close();
            throw new IOException("LAME encode failed: " + n);
        }
        return Arrays.copyOf(scratch, n);
    }

    /** Flush exactly once. close() alone intentionally discards pending data. */
    public synchronized byte[] finish() throws IOException {
        if (handle == 0 || finished) throw new IllegalStateException("Encoder not active");
        finished = true;
        int n = nativeFinish(handle, scratch);
        if (n < 0 || n > scratch.length) {
            close();
            throw new IOException("LAME flush failed: " + n);
        }
        return Arrays.copyOf(scratch, n);
    }

    /** LAME's final Xing/Info frame replaces the initial placeholder, with
     * automatic ID3 disabled. Call only after finish(), before close(). */
    public synchronized byte[] finalTag() throws IOException {
        if (handle == 0 || !finished) throw new IllegalStateException("Encoder not finalized");
        int n = nativeTag(handle,scratch);
        if (n <= 0 || n > scratch.length) throw new IOException("Missing final MP3 header");
        return Arrays.copyOf(scratch,n);
    }

    @Override public synchronized void close() {
        if (handle != 0) {
            nativeClose(handle);
            handle = 0;
        }
    }

    private static native long nativeOpen(int rate, int channels, int kbps, int vbr);
    private static native int nativeEncode(long handle, short[] pcm, int frames, byte[] output);
    private static native int nativeFinish(long handle, byte[] output);
    private static native int nativeTag(long handle, byte[] output);
    private static native void nativeClose(long handle);
}
