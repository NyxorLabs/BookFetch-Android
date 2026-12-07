#!/usr/bin/env bash
# Runs only in the dedicated ephemeral QA CI checkout.
set -euo pipefail
out="${1:?output directory}"
mkdir -p "$out"
out="$(realpath "$out")"
test -z "$(git status --porcelain)"
mode="${2:-switch}"
case "$mode" in switch|media) ;; *) exit 2 ;; esac
export BOOKFETCH_PHYSICAL_QA_MODE="$mode"
base=ae61e2c406f36a9b7245a109a24e3a75d0dcf177
git cat-file -e "$base^{commit}"
# The actual application and tests must still equal the accepted candidate.
git diff --exit-code "$base" HEAD -- app provider-api provider-yandex core core-android settings.gradle.kts build.gradle.kts gradle.properties native/mp3 scripts/verify_empty_providers.py
git rev-parse HEAD > "$out/packaging-commit.txt"
printf '%s\n' "$base" > "$out/source-commit.txt"
umask 077
key="$(mktemp -d)/qa.jks"
trap 'rm -f "$key"; rmdir "$(dirname "$key")"' EXIT
keytool -genkeypair -noprompt -storetype JKS -keystore "$key" \
  -storepass android -keypass android -alias androiddebugkey \
  -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=BookFetch Isolated QA'
export BOOKFETCH_CI_DEBUG_KEYSTORE="$key"
unset BOOKFETCH_SIGNING_FILE BOOKFETCH_STORE_PASSWORD BOOKFETCH_KEY_ALIAS BOOKFETCH_KEY_PASSWORD
args=()
providers=(yandex empty)
if [[ "$mode" == media ]]; then
  root="$RUNNER_TEMP/bookfetch-qa-native"
  fixture="$RUNNER_TEMP/bookfetch-qa-media-fixtures"
  bash native/mp3/verify.sh "$ANDROID_HOME/ndk/28.2.13676358" "$root"
  bash native/mp3/stage.sh "$root"
  gradle --no-daemon :app:dependencies --configuration releaseRuntimeClasspath > "$root/corresponding-source/release-runtime-dependencies.txt"
  python3 native/mp3/release_notices.py graph "$root/corresponding-source/release-runtime-dependencies.txt"
  bash native/mp3/test-fixtures.sh "$fixture"
  args=(-PbookfetchMp3NativeDir="$root/jniLibs" -PbookfetchMp3NoticeDir="$root/assets" -PbookfetchTestFixtureDir="$fixture")
  providers=(yandex)
  cp -a "$root/corresponding-source" "$out/"
fi
# Resolve the exact pinned SDK AAR first; no APK is installed or uploaded here.
gradle --no-daemon -PbookfetchProviders=yandex :app:processDebugMainManifest
mapfile -t aars < <(find "$HOME/.gradle/caches/modules-2/files-2.1/com.yandex.android/authsdk/3.1.3" -name '*.aar' -type f)
test "${#aars[@]}" = 1
overlay=app/src/debug/AndroidManifest.xml
python3 scripts/prepare_physical_qa.py prepare "${aars[0]}" app/build.gradle.kts "$overlay"
sha256sum "${aars[0]}" | awk '{print $1}' > "$out/authsdk-aar.sha256"
cp "$overlay" "$out/yandex-debug-overlay.xml"
git diff -- app/build.gradle.kts > "$out/qa-gradle.patch"
analyzer="$(command -v apkanalyzer || true)"
if [[ -z "$analyzer" ]]; then
  analyzer="$ANDROID_HOME/cmdline-tools/latest/bin/apkanalyzer"
fi
test -x "$analyzer"
signer="$ANDROID_HOME/build-tools/35.0.0/apksigner"
for provider in "${providers[@]}"; do
  if [[ "$provider" == empty ]]; then
    mv "$(dirname "$overlay")/empty-manifest.xml.tmp" "$overlay"
    cp "$overlay" "$out/empty-debug-overlay.xml"
  fi
  gradle --no-daemon -PbookfetchProviders="$provider" "${args[@]}" :app:assembleDebug :app:assembleDebugAndroidTest
  gradle --no-daemon -PbookfetchProviders="$provider" :app:dependencies --configuration debugRuntimeClasspath > "$out/$provider-dependencies.txt"
  cp app/build/outputs/apk/debug/app-debug.apk "$out/$provider.apk"
  cp app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk "$out/$provider-test.apk"
  "$analyzer" manifest print "$out/$provider.apk" > "$out/$provider-manifest.xml"
  "$analyzer" manifest print "$out/$provider-test.apk" > "$out/$provider-test-manifest.xml"
  python3 scripts/prepare_physical_qa.py verify "$out/$provider-manifest.xml" "$out/$provider-test-manifest.xml"
done
if [[ "$mode" == switch ]]; then
  python3 scripts/verify_empty_providers.py "$out/empty.apk" "$out/empty-dependencies.txt" "$out/yandex-dependencies.txt"
else
  python3 - "$out/yandex.apk" "$root" <<'PY'
import sys,zipfile
from pathlib import Path
with zipfile.ZipFile(sys.argv[1]) as apk:
    for abi in ("arm64-v8a","armeabi-v7a","x86_64","x86"):
        for lib in ("libmp3lame.so","libbookfetch_lame_jni.so"):
            assert apk.getinfo(f"lib/{abi}/{lib}").file_size > 0
    for p in (Path(sys.argv[2])/"assets/licenses/lame").iterdir():
        assert apk.read(f"assets/licenses/lame/{p.name}") == p.read_bytes()
PY
fi
for apk in "$out/"*.apk; do
  "$signer" verify --print-certs "$apk" > "$apk.cert.txt"
done
python3 - "$out" <<'PY'
import re,sys
from pathlib import Path
out=Path(sys.argv[1])
digests=[]
for path in sorted(out.glob("*.apk.cert.txt")):
    matches=re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$",path.read_text(),re.M)
    assert len(matches)==1, path.name
    digests.extend(matches)
import os
expected=2 if os.environ["BOOKFETCH_PHYSICAL_QA_MODE"]=="media" else 4
assert len(digests)==expected and len(set(digests))==1, "Inconsistent QA certificates"
(out/"qa-cert.sha256").write_text(digests[0]+"\n")
PY
cp native/mp3/instrumentation_report.py "$out/"
cp scripts/prepare_physical_qa.py "$out/"
if [[ "$mode" == media ]]; then
  cp docs/PHYSICAL-MEDIA-QA.md "$out/README.md"
  (cd "$out"; find . -type f ! -path './SHA256SUMS' -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS)
else
  cp docs/PHYSICAL-QA.md "$out/README.md"
  (cd "$out"; sha256sum -- *.apk *.xml *.txt *.py *.patch *.md *.sha256 > SHA256SUMS)
fi
