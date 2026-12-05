package ru.nyxor.bookfetch.mp3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.RandomAccessFile;

public final class EncoderSmoke {
    private static void mustReject(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Invalid input accepted");
        } catch (IllegalArgumentException | IllegalStateException expected) { }
    }

    private static void encode(Path path, int rate, int channels, int kbps, int vbr) throws Exception {
        try (LameEncoder encoder = new LameEncoder(rate, channels, kbps, vbr);
             RandomAccessFile out = new RandomAccessFile(path.toFile(),"rw")) {
            int frame = 0;
            while (frame < 2 * rate) {
                int n = Math.min(1151, 2 * rate - frame);
                short[] pcm = new short[n * channels];
                for (int i = 0; i < n; i++) {
                    pcm[i * channels] = (short)(8000 * Math.sin((frame+i) * 2 * Math.PI * 440/rate));
                    if (channels == 2) pcm[i*channels+1] = (short)(6000 * Math.sin((frame+i)*2*Math.PI*660/rate));
                }
                out.write(encoder.encode(pcm, n));
                frame += n;
            }
            mustReject(() -> {
                try { encoder.encode(new short[1], 0); }
                catch (java.io.IOException e) { throw new AssertionError(e); }
            });
            out.write(encoder.finish());
            byte[] tag = encoder.finalTag();
            if (tag.length > out.length()) throw new AssertionError("Invalid tag length");
            out.seek(0);
            out.write(tag);
            mustReject(() -> {
                try { encoder.finish(); }
                catch (java.io.IOException e) { throw new AssertionError(e); }
            });
            encoder.close();
            mustReject(() -> {
                try { encoder.encode(new short[channels], 1); }
                catch (java.io.IOException e) { throw new AssertionError(e); }
            });
        }
        if (Files.size(path) < 1000) throw new AssertionError("Empty MP3");
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        mustReject(() -> {
            try (LameEncoder ignored = new LameEncoder(12345, 2, 64)) { }
            catch (java.io.IOException e) { throw new AssertionError(e); }
        });
        encode(dir.resolve("mono-22050-64.mp3"),22050,1,64,-1);
        encode(dir.resolve("stereo-44100-128.mp3"),44100,2,128,-1);
        encode(dir.resolve("stereo-44100-vbr4.mp3"),44100,2,0,4);
    }
}
