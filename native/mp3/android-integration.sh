#!/usr/bin/env bash
set -euo pipefail

: "${ANDROID_HOME:?Android SDK required}" "${RUNNER_TEMP:?Runner temp required}"
# The SDK's ProbeKVM checks group membership in addition to kernel access.
# Changing /etc/group alone does not update the current process credentials.
# Re-execute once as the same unprivileged user with a fresh kvm group.
if ! getent group kvm >/dev/null; then
    sudo groupadd --system kvm
fi
if ! id -nG | tr ' ' '\n' | grep -Fxq kvm || ! getent group kvm | cut -d: -f4 | tr ',' '\n' | grep -Fxq "$(id -un)"; then
    if [[ "${BOOKFETCH_KVM_GROUP_REFRESHED:-0}" == 1 ]]; then
        echo "::error::Failed to refresh KVM group membership."
        exit 1
    fi
    sudo gpasswd -a "$(id -un)" kvm
    export BOOKFETCH_KVM_GROUP_REFRESHED=1
    exec sg kvm -c 'exec bash native/mp3/android-integration.sh'
fi
echo "KVM group membership confirmed: $(id -nG)"
getent group kvm
OUT="$RUNNER_TEMP/bookfetch-emulator"
mkdir -p "$OUT"
exec > >(tee -a "$OUT/startup.log") 2>&1
PACKAGE="${BOOKFETCH_ANDROID_PACKAGE:-ru.nyxor.bookfetch}"
TEST_PACKAGE="${PACKAGE}.test"
EMULATOR="$ANDROID_HOME/emulator/emulator"
ADB="$ANDROID_HOME/platform-tools/adb"
if [[ "${BOOKFETCH_M4B_QUEUE_ONLY:-0}" == 1 ]]; then
    API=30
    IMAGE='system-images;android-30;google_apis;x86_64'
else
    API=29
    IMAGE='system-images;android-29;default;x86_64'
fi
AVD=bookfetch-ci
# Both Java avdmanager and the native emulator must resolve the same AVD.
# Use an isolated, explicit path; do not rely on HOME after sg.
export ANDROID_USER_HOME="$RUNNER_TEMP/bookfetch-android-home/.android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
export ANDROID_SDK_HOME="$RUNNER_TEMP/bookfetch-android-home"
mkdir -p "$ANDROID_AVD_HOME"
AVD_PATH="$ANDROID_AVD_HOME/$AVD.avd"
PID=''
cleanup() {
    local rc=$?
    trap - EXIT
    set +e
    if [[ -x "$ADB" ]]; then
        timeout 10 "$ADB" devices -l > "$OUT/adb-devices.txt" 2>&1
        if [[ -n "$PID" ]]; then
            timeout 15 "$ADB" -s emulator-5554 logcat -d -t 300 > "$OUT/logcat.txt" 2>&1
            timeout 10 "$ADB" -s emulator-5554 emu kill >/dev/null 2>&1
        fi
    fi
    if [[ -n "$PID" ]] && kill -0 "$PID" 2>/dev/null; then
        kill "$PID" 2>/dev/null
        sleep 2
        kill -KILL "$PID" 2>/dev/null
    fi
    if [[ -n "$PID" ]]; then wait "$PID" 2>/dev/null; fi
    if [[ -f "$OUT/emulator.log" ]]; then tail -n 100 "$OUT/emulator.log"; fi
    exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
echo "Runner diagnostics"
uname -a
id
lscpu | tee "$OUT/cpu.txt"
if [[ ! -c /dev/kvm ]]; then
    echo "KVM device missing; attempting kernel module load on hosted runner."
    sudo modprobe kvm || true
    if grep -qw vmx /proc/cpuinfo; then
        sudo modprobe kvm_intel || true
    elif grep -qw svm /proc/cpuinfo; then
        sudo modprobe kvm_amd || true
    fi
    sudo udevadm settle --timeout=15 || true
fi
if [[ ! -c /dev/kvm ]]; then
    echo "::error::KVM device unavailable on this runner. Android instrumentation not executed."
    exit 1
fi
ls -l /dev/kvm
if [[ ! -r /dev/kvm || ! -w /dev/kvm ]]; then
    if command -v setfacl >/dev/null; then
        sudo setfacl -m "u:$(id -un):rw" /dev/kvm || true
    fi
    if [[ ! -r /dev/kvm || ! -w /dev/kvm ]]; then
        # Ephemeral GitHub-hosted runner: restrict access to root and kvm.
        sudo chgrp kvm /dev/kvm
        sudo chmod 0660 /dev/kvm
    fi
fi
ls -l /dev/kvm
# GET_API_VERSION alone does not establish that a VM can actually be created.
python3 - <<'PY'
import os, fcntl
with os.fdopen(os.open('/dev/kvm',os.O_RDWR),'rb',buffering=0) as dev:
    version=fcntl.ioctl(dev,0xAE00,0)
    if version != 12:
        raise RuntimeError(f'Unexpected KVM API version: {version}')
    vm=fcntl.ioctl(dev,0xAE01,0)
    os.close(vm)
    print('KVM_CREATE_VM succeeded')
PY

timeout 480 sdkmanager --install 'emulator' "$IMAGE"
"$EMULATOR" -version
echo "Checking SDK acceleration as $(id -un), groups: $(id -nG)"
"$EMULATOR" -accel-check
printf 'no\n' | avdmanager create avd --force --name "$AVD" --package "$IMAGE" --path "$AVD_PATH"
echo "AVD directory: $ANDROID_AVD_HOME"
avdmanager list avd | tee "$OUT/avdmanager-list.txt"
# Verify a real, complete AVD before trying to boot. Some SDK versions
# may create the data directory but register its pointer elsewhere.
if [[ ! -s "$AVD_PATH/config.ini" ]]; then
    echo "::error::avdmanager did not create the expected config.ini"
    find "$ANDROID_USER_HOME" -maxdepth 3 -type f -name '*.ini' -print
    exit 1
fi
if [[ ! -s "$ANDROID_AVD_HOME/$AVD.ini" ]]; then
    # Register only a successfully created AVD, at its verified absolute path.
    printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-%s\n' "$AVD_PATH" "$API" > "$ANDROID_AVD_HOME/$AVD.ini"
fi
# The stock profile in recent SDKs defaults to 12 GiB of userdata.
# Our synthetic fixtures are tiny; a 2 GiB userdata image is sufficient.
python3 - "$AVD_PATH/config.ini" <<'PY'
from pathlib import Path
import sys
p=Path(sys.argv[1])
settings={'disk.dataPartition.size':'2147483648','hw.sdCard':'no'}
lines=[line for line in p.read_text().splitlines()
       if line.split('=',1)[0].strip() not in settings]
lines.extend(f'{key}={value}' for key,value in settings.items())
p.write_text('\n'.join(lines)+'\n')
PY
grep -E '^(disk.dataPartition.size|hw.sdCard)=' "$AVD_PATH/config.ini"
df -h "$AVD_PATH" "$ANDROID_HOME" | tee "$OUT/disk-space.txt"
# Leave room for userdata, package installation and Gradle scratch files.
available_kib=$(df -Pk "$AVD_PATH" | awk 'END {print $4}')
if (( available_kib < 10*1024*1024 )); then
    echo "::error::Less than 10 GiB available for the test AVD (emulator previously required 7372.80 MiB)."
    exit 1
fi
cp "$ANDROID_AVD_HOME/$AVD.ini" "$OUT/avd-pointer.ini"
cp "$AVD_PATH/config.ini" "$OUT/avd-config.ini"
"$EMULATOR" -list-avds | tee "$OUT/emulator-avds.txt"
grep -Fxq "$AVD" "$OUT/emulator-avds.txt" || {
    echo "::error::Android Emulator cannot discover the registered AVD."
    exit 1
}
timeout 20 "$ADB" start-server
"$EMULATOR" -avd "$AVD" -port 5554 -accel on -gpu swiftshader \
    -no-window -no-snapshot -no-audio -no-boot-anim -cores 2 -memory 2048 -partition-size 2048 \
    > "$OUT/emulator.log" 2>&1 &
PID=$!
echo "Emulator PID: $PID"
deadline=$((SECONDS+480))
booted=false
while (( SECONDS < deadline )); do
    if ! kill -0 "$PID" 2>/dev/null; then
        echo "::error::Android emulator exited before boot."
        exit 1
    fi
    state="$(timeout 5 "$ADB" -s emulator-5554 get-state 2>/dev/null || true)"
    if [[ "$state" == device ]]; then
        ready="$(timeout 5 "$ADB" -s emulator-5554 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
        if [[ "$ready" == 1 ]]; then
            booted=true
            break
        fi
    fi
    echo "Boot pending: ADB state=${state:-absent}; elapsed=$((480-deadline+SECONDS))s"
    sleep 5
done
if [[ "$booted" != true ]]; then
    echo "::error::Android emulator did not boot in eight minutes."
    exit 1
fi
export ANDROID_SERIAL=emulator-5554
timeout 15 "$ADB" shell settings put global window_animation_scale 0
timeout 15 "$ADB" shell settings put global transition_animation_scale 0
timeout 15 "$ADB" shell settings put global animator_duration_scale 0
timeout 15 "$ADB" shell input keyevent 82
# The two APKs were already assembled and verified on this runner. Do not
# rebuild or fetch Gradle dependencies again after disk reclamation.
APP="app/build/outputs/apk/debug/app-debug.apk"
TEST="app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
test -s "$APP"
test -s "$TEST"
timeout 120 "$ADB" install -r -t "$APP"
timeout 120 "$ADB" install -r -t "$TEST"
timeout 20 "$ADB" shell pm list instrumentation | tee "$OUT/instrumentation-components.txt"
grep -Fq "instrumentation:${TEST_PACKAGE}/androidx.test.runner.AndroidJUnitRunner (target=${PACKAGE})" "$OUT/instrumentation-components.txt"
if [[ "${BOOKFETCH_AUDIO_ONLY:-0}" == 1 ]]; then
    timeout 480 "$ADB" shell am instrument -w -r \
        -e class 'ru.nyxor.bookfetch.AudioIntegrationTest#androidCbrVbrAndTaggedOutput,ru.nyxor.bookfetch.AudioIntegrationTest#conversionFailureNeverPublishesPartialFile,ru.nyxor.bookfetch.AudioIntegrationTest#profilesPersistAndDefaultResetsOnDelete,ru.nyxor.bookfetch.AudioIntegrationTest#exactUpstreamNoticesArePresentInNativeApk,ru.nyxor.bookfetch.AudioQaExportTest#exportNativeOutputsForFfprobe' \
        "$TEST_PACKAGE/androidx.test.runner.AndroidJUnitRunner" \
        | tee "$OUT/audio-instrumentation.txt"
    python3 native/mp3/instrumentation_report.py "$OUT/audio-instrumentation.txt" "$OUT/audio-instrumentation-summary.json" audio
    timeout 120 "$ADB" pull "/sdcard/Android/data/$PACKAGE/files/audio-qa-outputs" "$OUT/audio-outputs"
    exit 0
fi
if [[ "${BOOKFETCH_MIGRATION_ONLY:-0}" == 1 ]]; then
    set +e
    timeout 900 "$ADB" shell am instrument -w -r \
        -e class 'ru.nyxor.bookfetch.AudioIntegrationTest#actualRoomVersion8DatabaseMigratesWithoutLosingJobs' \
        "$TEST_PACKAGE/androidx.test.runner.AndroidJUnitRunner" \
        | tee "$OUT/migration-instrumentation.txt"
    instrument_rc=${PIPESTATUS[0]}
    python3 native/mp3/instrumentation_report.py "$OUT/migration-instrumentation.txt" \
        "$OUT/migration-instrumentation-summary.json" migration
    parser_rc=$?
    timeout 120 "$ADB" shell run-as "$PACKAGE" sh -c 'ls -la databases files 2>/dev/null' \
        > "$OUT/migration-app-storage.txt" 2>&1
    set -e
    if (( instrument_rc != 0 || parser_rc != 0 )); then
        exit 1
    fi
    exit 0
fi
pull_m4a_chapters() {
    local fixture file input
    for fixture in split-m4a queue-split-m4a split-id3-m4a queue-split-id3-m4a; do
        input=book.m4b
        if [[ "$fixture" == *split-id3-m4a ]]; then input=book.mp3; fi
        mkdir -p "$OUT/$fixture"
        for file in "$input" 01.m4a 02.m4a 03.m4a; do
            timeout 60 "$ADB" exec-out run-as "$PACKAGE" cat "files/$fixture/$file" > "$OUT/$fixture/$file"
            test -s "$OUT/$fixture/$file"
        done
    done
}
pull_nero_m4a() {
    local profile file ext
    local profiles=(aac64000 aac96000 aac128000)
    if [[ "${BOOKFETCH_M4B_QUEUE_ONLY:-0}" == 1 ]]; then
        profiles+=(cbr64 cbr96 cbr128 vbr2 vbr4 vbr6 vbr8)
    fi
    mkdir -p "$OUT/nero-m4a"
    timeout 60 "$ADB" exec-out run-as "$PACKAGE" cat files/nero-m4a/book.m4a > "$OUT/nero-m4a/book.m4a"
    cmp app/src/androidTest/assets/nero-chapters.m4a "$OUT/nero-m4a/book.m4a"
    for profile in "${profiles[@]}"; do
        ext=mp3
        if [[ "$profile" == aac* ]]; then ext=m4a; fi
        mkdir -p "$OUT/nero-m4a/$profile"
        for file in 01 02 03; do
            timeout 60 "$ADB" exec-out run-as "$PACKAGE" cat "files/nero-m4a/$profile/$file.$ext" \
                > "$OUT/nero-m4a/$profile/$file.$ext"
            test -s "$OUT/nero-m4a/$profile/$file.$ext"
        done
    done
}
pull_m4b_queue_book() {
    # The fixture is owned by the debug app. Android 11 restricts adb shell access
    # to app-specific external storage, so stream only this synthetic file as the app.
    mkdir -p "$OUT/aac-m4b-queue"
    timeout 60 "$ADB" exec-out run-as "$PACKAGE" cat files/aac-m4b-queue/book.m4b \
        > "$OUT/aac-m4b-queue/book.m4b"
    test -s "$OUT/aac-m4b-queue/book.m4b"
}
if [[ "${BOOKFETCH_M4B_QUEUE_ONLY:-0}" == 1 ]]; then
    timeout 240 "$ADB" shell am instrument -w -r \
        -e class 'ru.nyxor.bookfetch.LitresAacQueueTest#savesChapteredM4bAndRejectsUnnamedOrIncompatibleSources,ru.nyxor.bookfetch.LitresAacQueueTest#cancelChapteredM4bAfterEncodingDoesNotPublish,ru.nyxor.bookfetch.M4bSplitTest,ru.nyxor.bookfetch.Id3SplitTest,ru.nyxor.bookfetch.LitresId3QueueTest,ru.nyxor.bookfetch.LitresM4bSplitQueueTest,ru.nyxor.bookfetch.Id3M4aSplitTest,ru.nyxor.bookfetch.M4bM4aSplitTest,ru.nyxor.bookfetch.NeroM4aSplitTest' \
        "$TEST_PACKAGE/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/m4b-queue-instrumentation.txt"
    python3 native/mp3/instrumentation_report.py "$OUT/m4b-queue-instrumentation.txt" \
        "$OUT/m4b-queue-instrumentation-summary.json" m4b-queue
    for fixture in split-m4b queue-split-m4b split-id3 queue-split-id3; do
        input=book.m4b
        if [[ "$fixture" == *split-id3 ]]; then input=book.mp3; fi
        mkdir -p "$OUT/$fixture"
        for file in "$input" 01.mp3 02.mp3 03.mp3; do
            timeout 60 "$ADB" exec-out run-as "$PACKAGE" cat "files/$fixture/$file" > "$OUT/$fixture/$file"
            test -s "$OUT/$fixture/$file"
        done
    done
    pull_m4b_queue_book
    pull_m4a_chapters
    pull_nero_m4a
    "$ADB" logcat -d -s BookFetchAAC:I '*:S' > "$OUT/aac-m4b-queue/encoder.txt"
    timeout 240 "$ADB" shell am instrument -w -r -e class ru.nyxor.bookfetch.YandexNeroQueueTest \
        "$TEST_PACKAGE/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/yandex-instrumentation.txt"
    python3 native/mp3/instrumentation_report.py "$OUT/yandex-instrumentation.txt" \
        "$OUT/yandex-instrumentation-summary.json" yandex-nero
    book="$OUT/yandex-nero"
    mkdir -p "$book"
    timeout 60 "$ADB" exec-out run-as "$PACKAGE" cat files/yandex-nero/book.m4a > "$book/book.m4a"
    cmp app/src/androidTest/assets/nero-chapters.m4a "$book/book.m4a"
    for profile in aac64000 aac96000 aac128000 cbr96 vbr4; do
        ext=mp3
        if [[ "$profile" == aac* ]]; then ext=m4a; fi
        mkdir -p "$book/$profile"
        for name in '01 - Увертюра' '02 - Second chapter' '03 - Финал'; do
            timeout 60 "$ADB" shell -T "run-as $PACKAGE cat 'files/yandex-nero/$profile/$name.$ext'" \
                > "$book/$profile/$name.$ext"
            test -s "$book/$profile/$name.$ext"
        done
    done
    exit 0
fi
if [[ "${BOOKFETCH_EBOOK_INTEGRATION:-0}" == 1 ]]; then
    timeout 240 "$ADB" shell am instrument -w -r \
        -e class 'ru.nyxor.bookfetch.AacM4aTest,ru.nyxor.bookfetch.AacM4bTest,ru.nyxor.bookfetch.LitresAacQueueTest,ru.nyxor.bookfetch.LitresZipProcessingTest,ru.nyxor.bookfetch.AudioIntegrationTest#actualRoomVersion8DatabaseMigratesWithoutLosingJobs,ru.nyxor.bookfetch.OriginalEbookIntegrationTest,ru.nyxor.bookfetch.EbookExportDialogTest,ru.nyxor.bookfetch.AudioSourceExportDialogTest,ru.nyxor.bookfetch.EbookFormatMigrationTest,ru.nyxor.bookfetch.SingleFileStorageTest#customSingleFilePathsPreserveBytesAndCollisionSuffix,ru.nyxor.bookfetch.SingleFileStorageTest#customAudioGroupsPreserveOrderedBytesAndUniqueNames,ru.nyxor.bookfetch.SavedBookAccessTest,ru.nyxor.bookfetch.LibraryDownloadActionsTest,ru.nyxor.bookfetch.DownloadCardTest,ru.nyxor.bookfetch.SavedOutputPresenceTest,ru.nyxor.bookfetch.CompactSettingsTest,ru.nyxor.bookfetch.UnifiedSearchD07Test,ru.nyxor.bookfetch.DownloadFailureTest,ru.nyxor.bookfetch.Id3M4aSplitTest,ru.nyxor.bookfetch.M4bM4aSplitTest,ru.nyxor.bookfetch.NeroM4aSplitTest#splitAacFromNeroM4a,ru.nyxor.bookfetch.LitresId3QueueTest#id3M4aRetainsBitrateAcrossCancelEditAndRetry,ru.nyxor.bookfetch.LitresId3QueueTest#untrustedId3M4aRejectsBeforePublication,ru.nyxor.bookfetch.LitresM4bSplitQueueTest#m4aChaptersKeepSnapshotAcrossProfileEditAndRetry,ru.nyxor.bookfetch.LitresM4bSplitQueueTest#untrustedM4aChaptersLeaveOriginalAvailable' \
        ru.nyxor.bookfetch.test/androidx.test.runner.AndroidJUnitRunner \
        | tee "$OUT/ebook-instrumentation.txt"
    # Controlled layout fixtures emit only synthetic geometry, never account data.
    "$ADB" logcat -d -s BookFetchUI081:I '*:S' > "$OUT/ui081-geometry.txt" || true
    python3 native/mp3/instrumentation_report.py "$OUT/ebook-instrumentation.txt" \
        "$OUT/ebook-instrumentation-summary.json" ebook-integration
    timeout 60 "$ADB" pull "/sdcard/Android/data/$PACKAGE/files/aac-003c" "$OUT/aac-003c"
    timeout 60 "$ADB" pull "/sdcard/Android/data/$PACKAGE/files/aac-queue" "$OUT/aac-queue"
    timeout 60 "$ADB" pull "/sdcard/Android/data/$PACKAGE/files/aac-m4b" "$OUT/aac-m4b"
    pull_m4b_queue_book
    pull_m4a_chapters
    pull_nero_m4a
    for fixture in zip-m4b zip-queue-m4b; do
        mkdir -p "$OUT/$fixture"
        timeout 60 "$ADB" exec-out run-as "$PACKAGE" cat "files/$fixture/book.m4b" > "$OUT/$fixture/book.m4b"
    done
    "$ADB" logcat -d -s BookFetchAAC:I '*:S' > "$OUT/aac-003c/encoder.txt"
    exit 0
fi
# am instrument can exit zero even when JUnit tests fail. The report parser
# independently requires every expected test to start and finish successfully.
timeout 480 "$ADB" shell am instrument -w -r \
    ru.nyxor.bookfetch.test/androidx.test.runner.AndroidJUnitRunner \
    | tee "$OUT/instrumentation.txt"
python3 native/mp3/instrumentation_report.py "$OUT/instrumentation.txt" "$OUT/instrumentation-summary.json"
# The replacement was re-linked with an extra exported marker and re-signed
# with the same debug key, not the distribution key. Verify an actual update.
REPLACEMENT="$RUNNER_TEMP/bookfetch-mp3/replacement/app-replacement.apk"
test -s "$REPLACEMENT"
timeout 120 "$ADB" install -r -t "$REPLACEMENT"
timeout 480 "$ADB" shell am instrument -w -r \
    ru.nyxor.bookfetch.test/androidx.test.runner.AndroidJUnitRunner \
    | tee "$OUT/replacement-instrumentation.txt"
python3 native/mp3/instrumentation_report.py "$OUT/replacement-instrumentation.txt" "$OUT/replacement-instrumentation-summary.json"
echo "Original and independently re-linked replacement APKs passed the integration suite."
# Actual package updates, never uninstall or clear app data between phases.
# The same debug signature and applicationId are required by Android.
SWITCH="$RUNNER_TEMP/bookfetch-provider-switch"
for name in yandex yandex-test empty empty-test; do test -s "$SWITCH/$name.apk"; done
run_provider_phase() {
    local phase="$1"
    timeout 180 "$ADB" shell am instrument -w -r \
        -e class 'ru.nyxor.bookfetch.ProviderSwitchIntegrationTest#providerSwitch' \
        -e providerPhase "$phase" \
        ru.nyxor.bookfetch.test/androidx.test.runner.AndroidJUnitRunner \
        | tee "$OUT/provider-switch-$phase.txt"
    python3 native/mp3/instrumentation_report.py "$OUT/provider-switch-$phase.txt" \
        "$OUT/provider-switch-$phase.json" provider-switch
}
run_provider_phase seed
timeout 120 "$ADB" install -r -t "$SWITCH/empty.apk"
timeout 120 "$ADB" install -r -t "$SWITCH/empty-test.apk"
run_provider_phase empty
timeout 120 "$ADB" install -r -t "$SWITCH/yandex.apk"
timeout 120 "$ADB" install -r -t "$SWITCH/yandex-test.apk"
run_provider_phase restored
echo "PASS: Yandex -> empty -> Yandex package updates preserved local data."
