#!/usr/bin/env bash
set -Eeuo pipefail
trap 'rc=$?; echo "::error::Replacement verification failed at line $LINENO (exit $rc)" >&2; exit "$rc"' ERR
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
WORK="$(realpath "${1:?verified native work directory}")"
DEST="$WORK/replacement"
mkdir "$DEST"
BIN="$ANDROID_HOME/ndk/28.2.13676358/toolchains/llvm/prebuilt/linux-x86_64/bin"
TOOLS="$ANDROID_HOME/build-tools/35.0.0"
APP="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
TEST="$ROOT/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
# Re-link the actual tested upstream objects with a harmless distinct symbol.
# This proves replacement rather than merely copying the original binary.
printf 'int bookfetch_replacement_probe(void) { return 1211; }\n' > "$DEST/probe.c"
"$BIN/x86_64-linux-android26-clang" -shared -fPIC \
    -Wl,--no-undefined -Wl,-soname,libmp3lame.so -Wl,-z,max-page-size=16384 \
    -Wl,--whole-archive "$WORK/build-x86_64/libmp3lame/.libs/libmp3lame.a" \
    -Wl,--no-whole-archive "$DEST/probe.c" -lm -o "$DEST/libmp3lame.so"
"$BIN/llvm-nm" --defined-only --dynamic "$DEST/libmp3lame.so" > "$DEST/symbols.txt"
grep -F 'bookfetch_replacement_probe' "$DEST/symbols.txt"
if cmp -s "$DEST/libmp3lame.so" "$WORK/jniLibs/x86_64/libmp3lame.so"; then
    echo "Replacement was not distinct" >&2
    exit 1
fi
"$BIN/llvm-readelf" --dynamic "$DEST/libmp3lame.so" | tee "$DEST/dynamic.txt"
grep -F 'Library soname: [libmp3lame.so]' "$DEST/dynamic.txt"
python3 "$ROOT/native/mp3/repack_apk.py" "$APP" "$DEST/libmp3lame.so" x86_64 "$DEST/unsigned.apk"
echo "Aligning replacement APK"
"$TOOLS/zipalign" -P 16 -f 4 "$DEST/unsigned.apk" "$DEST/aligned.apk"
test -s "$DEST/aligned.apk"
echo "Alignment completed"
# CI explicitly sets the same ephemeral debug key for both Gradle APKs.
# Never use the production distribution signing key for this demonstration.
DEBUG_KEY="${BOOKFETCH_CI_DEBUG_KEYSTORE:?Explicit CI debug keystore required}"
if [[ ! -s "$DEBUG_KEY" ]]; then
    echo "::error::CI debug keystore missing at $DEBUG_KEY" >&2
    exit 1
fi
echo "Signing replacement with the same CI debug certificate"
"$TOOLS/apksigner" sign --ks "$DEBUG_KEY" --ks-key-alias androiddebugkey \
    --ks-pass pass:android --key-pass pass:android --out "$DEST/app-replacement.apk" "$DEST/aligned.apk"
echo "Verifying replacement APK alignment and all three certificates"
"$TOOLS/zipalign" -c -P 16 4 "$DEST/app-replacement.apk"
for item in "$APP" "$TEST" "$DEST/app-replacement.apk"; do
    "$TOOLS/apksigner" verify --print-certs "$item" | grep '^Signer #1 certificate SHA-256 digest:' >> "$DEST/signatures.txt"
done
cat "$DEST/signatures.txt"
test "$(sort -u "$DEST/signatures.txt" | wc -l)" -eq 1
python3 - "$APP" "$DEST/app-replacement.apk" "$DEST/libmp3lame.so" <<'PY'
import re,sys,zipfile
from pathlib import Path
with zipfile.ZipFile(sys.argv[1]) as old, zipfile.ZipFile(sys.argv[2]) as new:
    target='lib/x86_64/libmp3lame.so'
    assert new.read(target)==Path(sys.argv[3]).read_bytes()
    assert new.read(target)!=old.read(target)
    def contents(z):
        return {name for name in z.namelist()
                if not re.fullmatch(r'META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC)|SIG-[^/]+)', name, re.I)}
    assert contents(old)==contents(new)
    for name in contents(old)-{target}:
        assert old.read(name)==new.read(name), name
PY
rm "$DEST/unsigned.apk" "$DEST/aligned.apk"
echo "Replacement library, package contents, 16 KiB alignment and debug signature verified."
