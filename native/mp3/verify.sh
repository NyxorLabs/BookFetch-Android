#!/usr/bin/env bash
set -euo pipefail

# Development-only feasibility test; no files are placed in app/src or APKs.
# Arguments: pinned Android NDK directory and a dedicated, nonexistent work directory.
NDK="$(realpath "${1:?NDK directory}")"
WORK="${2:?new work directory}"
[[ ! -e "$WORK" ]] || { echo "Refusing to overwrite work directory" >&2; exit 1; }
mkdir -p "$WORK"
WORK="$(realpath "$WORK")"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
test -x "$BIN/llvm-readelf"
: "${JAVA_HOME:?Java 17 is required}"

ARCHIVE="$WORK/lame-3.100.tar.gz"
HASH=ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e
download() {
    curl --fail --location --silent --show-error --retry 2 --connect-timeout 15 --max-time 180 \
        --output "$ARCHIVE" "$1" &&
    echo "$HASH  $ARCHIVE" | sha256sum --check
}
if [[ -n "${BOOKFETCH_LAME_ARCHIVE:-}" ]]; then
    cp -- "$BOOKFETCH_LAME_ARCHIVE" "$ARCHIVE"
    echo "$HASH  $ARCHIVE" | sha256sum --check
else
    download 'https://downloads.sourceforge.net/project/lame/lame/3.100/lame-3.100.tar.gz' ||
        download 'https://deb.debian.org/debian/pool/main/l/lame/lame_3.100.orig.tar.gz'
fi
mkdir "$WORK/source"
tar -xzf "$ARCHIVE" -C "$WORK/source" --strip-components=1
SRC="$WORK/source"
test -f "$SRC/COPYING"
test -f "$SRC/include/lame.h"

build_one() {
    local abi="$1" cc="$2" ar="$3" ranlib="$4" nm="$5" strip="$6" host="$7"
    local build="$WORK/build-$abi" dest="$WORK/$abi"
    mkdir "$build" "$dest"
    local -a config=() link_flags=() jni_flags=()
    if [[ -n "$host" ]]; then
        config+=(--host="$host" --build=x86_64-pc-linux-gnu)
        link_flags+=(-Wl,-z,max-page-size=16384)
    else
        jni_flags+=("-I$JAVA_HOME/include" "-I$JAVA_HOME/include/linux" '-Wl,-rpath,$ORIGIN')
    fi
    (
        cd "$build"
        CC="$cc" AR="$ar" RANLIB="$ranlib" NM="$nm" STRIP="$strip" \
            CFLAGS="-O2 -fPIC" "$SRC/configure" "${config[@]}" \
            --disable-frontend --disable-decoder --disable-shared --enable-static --with-pic
        make -j2 -C libmp3lame
    )
    test -f "$build/libmp3lame/.libs/libmp3lame.a"
    "$cc" -shared -Wl,--no-undefined -Wl,-soname,libmp3lame.so "${link_flags[@]}" \
        -Wl,--whole-archive "$build/libmp3lame/.libs/libmp3lame.a" -Wl,--no-whole-archive \
        -lm -o "$dest/libmp3lame.so"
    "$cc" -std=c99 -O2 -fPIC -shared -Wall -Wextra -Werror \
        -I"$SRC/include" "${jni_flags[@]}" "${link_flags[@]}" \
        -Wl,--no-undefined -Wl,-soname,libbookfetch_lame_jni.so \
        "$ROOT/lame_jni.c" -L"$dest" -lmp3lame -o "$dest/libbookfetch_lame_jni.so"
    "$BIN/llvm-readelf" --file-header "$dest/libmp3lame.so"
    "$BIN/llvm-readelf" --file-header "$dest/libbookfetch_lame_jni.so"
    "$BIN/llvm-readelf" --dynamic "$dest/libbookfetch_lame_jni.so" > "$dest/dynamic.txt"
    grep -F 'Shared library: [libmp3lame.so]' "$dest/dynamic.txt"
    "$BIN/llvm-nm" --defined-only --dynamic "$dest/libbookfetch_lame_jni.so" > "$dest/symbols.txt"
    for method in nativeOpen nativeEncode nativeFinish nativeTag nativeClose; do
        grep -F "Java_ru_nyxor_bookfetch_mp3_LameEncoder_$method" "$dest/symbols.txt"
    done
}

build_one host "$(command -v cc)" "$(command -v ar)" "$(command -v ranlib)" "$(command -v nm)" "$(command -v strip)" ""
mkdir "$WORK/classes"
javac --release 17 -d "$WORK/classes" "$ROOT/../../core-android/src/main/java/ru/nyxor/bookfetch/mp3/LameEncoder.java" "$ROOT/java/ru/nyxor/bookfetch/mp3/EncoderSmoke.java"
java -Djava.library.path="$WORK/host" -cp "$WORK/classes" ru.nyxor.bookfetch.mp3.EncoderSmoke "$WORK"
python3 - "$WORK" <<'PY'
import json, pathlib, subprocess, sys
root = pathlib.Path(sys.argv[1])
for name, rate, channels, kbps in [
    ('mono-22050-64.mp3', 22050, 1, 64),
    ('stereo-44100-128.mp3', 44100, 2, 128),
    ('stereo-44100-vbr4.mp3', 44100, 2, None),
]:
    p = root / name
    data = json.loads(subprocess.check_output([
        'ffprobe', '-v', 'error', '-select_streams', 'a:0',
        '-show_streams', '-show_format', '-of', 'json', str(p)
    ]))
    stream = data['streams'][0]
    assert stream['codec_name'] == 'mp3', stream
    assert int(stream['sample_rate']) == rate, stream
    assert stream['channels'] == channels, stream
    if kbps is not None:
        assert abs(int(stream['bit_rate']) - kbps * 1000) <= 1000, stream
    else:
        assert b'Xing' in p.read_bytes()[:4096], 'Missing Xing header'
    assert 1.9 <= float(data['format']['duration']) <= 2.2, data
    pcm = subprocess.check_output(['ffmpeg','-v','error','-xerror','-i',str(p),
                                  '-f','s16le','-acodec','pcm_s16le','-'])
    assert len(pcm) >= int(1.9 * rate * channels * 2)
    assert any(pcm), 'Decoded audio is silent'
    print(name, 'PASS', rate, channels, kbps)
PY

for spec in \
    'arm64-v8a:aarch64-linux-android:aarch64-linux-android' \
    'armeabi-v7a:armv7a-linux-androideabi:arm-linux-androideabi' \
    'x86_64:x86_64-linux-android:x86_64-linux-android' \
    'x86:i686-linux-android:i686-linux-android'; do
    IFS=: read -r abi target host <<< "$spec"
    build_one "$abi" "$BIN/${target}26-clang" "$BIN/llvm-ar" "$BIN/llvm-ranlib" \
        "$BIN/llvm-nm" "$BIN/llvm-strip" "$host"
done
echo 'Native MP3 host smoke and Android cross-builds passed (not device execution).'
