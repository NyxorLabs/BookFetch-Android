#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
WORK="$(realpath "${1:?verified native work directory}")"
HASH=ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e
echo "$HASH  $WORK/lame-3.100.tar.gz" | sha256sum --check
COMMIT="$(git -C "$ROOT" rev-parse HEAD)"
VERSION="${2:-$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)"$/\1/p' "$ROOT/app/build.gradle.kts")}"
test -n "$VERSION"
SOURCE_URL="https://github.com/NyxorLabs/BookFetch-Android/releases/tag/v$VERSION"
if [[ "$VERSION" == *-rc.* || "$VERSION" == *-alpha.* || "$VERSION" == *-beta.* ]]; then
    SOURCE_URL="https://github.com/NyxorLabs/BookFetch-Android/tree/$COMMIT"
    if [[ -n "${GITHUB_RUN_ID:-}" ]]; then
        SOURCE_URL="https://github.com/NyxorLabs/BookFetch-Android/actions/runs/$GITHUB_RUN_ID"
    fi
fi
for abi in arm64-v8a armeabi-v7a x86_64 x86; do
    mkdir -p "$WORK/jniLibs/$abi"
    for lib in libmp3lame.so libbookfetch_lame_jni.so; do
        test -s "$WORK/$abi/$lib"
        cp "$WORK/$abi/$lib" "$WORK/jniLibs/$abi/$lib"
    done
done
NOTICE="$WORK/assets/licenses/lame"
SOURCE="$WORK/corresponding-source"
mkdir -p "$NOTICE" "$SOURCE"
# Extract exact notices from the same verified archive, rather than a different
# release or an edited copy. The archive retains all per-file notices.
for file in COPYING LICENSE; do
    test -s "$WORK/source/$file"
    cp "$WORK/source/$file" "$NOTICE/$file"
done
for file in README AUTHORS; do
    if [[ -f "$WORK/source/$file" ]]; then cp "$WORK/source/$file" "$NOTICE/$file"; fi
done
cat > "$NOTICE/SOURCE.txt" <<EOF
BookFetch uses the unmodified LAME 3.100 MP3 encoder (libmp3lame.so).
Upstream: https://lame.sourceforge.io/
Project: https://github.com/NyxorLabs/BookFetch-Android
Build source commit: $COMMIT
Upstream archive SHA-256: $HASH
Corresponding source and notices: $SOURCE_URL
Candidate CI artifact: LAME-3.100-corresponding-source
Build and replacement instructions:
https://github.com/NyxorLabs/BookFetch-Android/blob/$COMMIT/native/mp3/DISTRIBUTION.md
EOF
cp "$WORK/lame-3.100.tar.gz" "$SOURCE/"
cp "$NOTICE/"* "$SOURCE/"
cp "$ROOT/native/mp3/verify.sh" "$ROOT/native/mp3/stage.sh" \
    "$ROOT/native/mp3/lame_jni.c" "$ROOT/native/mp3/DISTRIBUTION.md" "$SOURCE/"
cp "$ROOT/core-android/src/main/java/ru/nyxor/bookfetch/mp3/LameEncoder.java" "$SOURCE/"
# Include the exact checked-in application/build sources, without worktree
# files, credentials, build outputs or signing material.
git -C "$ROOT" archive --format=tar.gz --prefix=BookFetch-Android/ HEAD > "$SOURCE/BookFetch-Android-source.tar.gz"
cp "$ROOT/native/mp3/repack_apk.py" "$ROOT/native/mp3/verify-replacement.sh" "$SOURCE/"
cp "$ROOT/LICENSE" "$SOURCE/BOOKFETCH-LICENSE.txt"
cp "$ROOT/NOTICE.md" "$SOURCE/BOOKFETCH-NOTICE.md"
cp "$ROOT/THIRD_PARTY_LICENSES.md" "$SOURCE/"
cp "$ROOT/app/src/main/assets/licenses/yandex-book-api.txt" "$SOURCE/"
python3 "$ROOT/native/mp3/release_notices.py" stage "$WORK" "$VERSION" "$COMMIT"
(cd "$SOURCE"; sha256sum lame-3.100.tar.gz BookFetch-Android-source.tar.gz > SHA256SUMS)
