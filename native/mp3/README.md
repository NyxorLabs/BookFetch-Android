# Native MP3 verification and distribution candidate

LAME 3.100, pinned upstream source archive SHA-256:
`ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e`.
Source: https://lame.sourceforge.io/download.php
Independent hash: https://lists.buildroot.org/pipermail/buildroot/2017-October/193053.html

LAME is an LGPL library (see the exact upstream COPYING, LICENSE and source notices).
The build recipe uses the unmodified upstream archive, disables its decoder and
frontend, and links the library as a separate libmp3lame.so. The JNI bridge
links dynamically to it, not to the static archive. CI assembles an internal
APK with the native libraries and original notice assets. After successful
checks, main pushes publish the owner-approved signed phone-test package
with exact corresponding source and build references. Manual opt-in remains
available; no stable release is created. A normal Gradle build
without the optional native directory excludes these libraries.

Before distributing any APK containing the library, review the upstream
license notices, include the required license texts and copyright notices,
provide the exact corresponding source and build instructions alongside
distribution, and provide a practical means of rebuilding/replacing the
library without imposing restrictions incompatible with the LGPL. The project
does not yet have a root LICENSE file; do not assume that the repository or
third-party code is licensed for arbitrary redistribution. Review project
licensing separately.

## Reproduce

On Linux x86_64 with Java 17, C build tools, curl, FFmpeg and Android NDK
28.2.13676358 installed:

    bash native/mp3/verify.sh "$ANDROID_HOME/ndk/28.2.13676358" /tmp/bookfetch-mp3-check

The output path must not already exist. The script checks the archive hash,
builds the host JNI and four Android ABIs targeting API 26, and runs an actual
host encoding smoke test through the same JNI code. It checks MP3 codec,
sample rate, channel count, bitrate, duration, and decodes each output.
Android execution is not proven by a successful cross-build. CI additionally runs
Android instrumentation tests on an API 29 x86_64 emulator.

The bridge accepts bounded signed interleaved PCM16 buffers, mono/stereo,
16/22.05/24/32/44.1/48 kHz, CBR 64/96/128 kbps and VBR quality settings.
The internal candidate uses MediaCodec PCM16 decode and a single streaming
encoder per output, bounded output sizes, cancellation, and the final LAME
Xing/Info header. Matching PCM rate/channels are required across merged chapters;
no resampling or guaranteed gapless chapter transitions. Alpha.12.10 passed all five Android API 29 x86_64 instrumentation tests. Alpha.12.13 passed the replacement and signed-candidate checks. CI runs stage.sh after verify.sh, then passes
-PbookfetchMp3NativeDir=.../jniLibs and -PbookfetchMp3NoticeDir=.../assets.
See DISTRIBUTION.md for the source package and user rebuild procedure.
Phone-test distribution is owner-approved; general release licensing remains pending.
