# Native MP3 feasibility stage

LAME 3.100, pinned upstream source archive SHA-256:
`ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e`.
Source: https://lame.sourceforge.io/download.php
Independent hash: https://lists.buildroot.org/pipermail/buildroot/2017-October/193053.html

LAME is an LGPL library (see the exact upstream COPYING, LICENSE and source notices).
The build recipe uses the unmodified upstream archive, disables its decoder and
frontend, and links the library as a separate libmp3lame.so. The JNI bridge
links dynamically to it, not to the static archive. No native binary is
included in the APK at this stage. No library or encoder artifact is
published by this workflow; only build and test output is logged.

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
Android execution is not proven by a successful cross-build.

The bridge accepts bounded signed interleaved PCM16 buffers, mono/stereo,
16/22.05/24/32/44.1/48 kHz, initial CBR choices 64/96/128 kbps. It is not
called by the application yet. Streaming MediaCodec decode, cancellation,
output size limits, metadata, device validation and the UI are separate
integration work. VBR and gapless metadata are not yet implemented.
