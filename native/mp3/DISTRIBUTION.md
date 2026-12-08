# Native MP3 distribution and corresponding source

BookFetch's optional MP3 module uses the unmodified upstream LAME 3.100
archive, pinned SHA-256
`ddfe36cab873794038ae2c1210557ad34857a4b6bdc515785d1da9e175b1da1e`.
Refer to the original COPYING, LICENSE and source-level notices in the archive
for the applicable terms. The upstream archive is supplied intact; the
encoder is built as a separate libmp3lame.so, with a separate dynamically
linked JNI bridge. The decoder and frontend of LAME are not built.

## Build and source package

With Linux x86_64, Java 17, Gradle 8.13, Android SDK 36, build-tools 35.0.0,
Android NDK 28.2.13676358, FFmpeg and a C build toolchain installed, check out
the exact BookFetch commit printed in the APK's assets/licenses/lame/SOURCE.txt
or corresponding-source artifact. From that checkout:

    WORK=/tmp/bookfetch-native-rebuild
    bash native/mp3/verify.sh "$ANDROID_HOME/ndk/28.2.13676358" "$WORK"
    bash native/mp3/stage.sh "$WORK"
    gradle --no-daemon -PbookfetchMp3NativeDir="$WORK/jniLibs" \
      -PbookfetchMp3NoticeDir="$WORK/assets" :app:assembleDebug

For five standalone ABI/universal release APKs, use the same staged inputs
with `-PbookfetchAbiApks=true :app:assembleRelease` instead of
`:app:assembleDebug` (configure your own signing credentials if signing).
Without the opt-in flag the normal universal build remains available.
See docs/ABI-APKS.md. Official release assets are available from https://github.com/NyxorLabs/BookFetch-Android/releases. The verified candidate bundle includes all five signed APKs and their checksums with exact corresponding source. Release packages include the complete THIRD_PARTY_NOTICES.txt and dependencies.json.
The work path must not exist before verify.sh. The source artifact contains
the exact upstream archive, original notices, checksum, build identity and
copies of the native build recipe. The exact checked-in application and full build recipe are additionally
included as BookFetch-Android-source.tar.gz. SHA256SUMS covers both archives. Keep the corresponding source available
alongside each distributed binary; CI artifact retention alone is not a
permanent source distribution mechanism.

## Replacement and local rebuild

The app uses the separately packaged libmp3lame.so through its JNI bridge.
An interface-compatible, user-built library for the matching ABI can replace
the corresponding file in WORK/jniLibs/<ABI>/libmp3lame.so before Gradle
assembly. Keep the library SONAME and required symbols unchanged, use API 26
or compatible lower minimum, and provide compatible 16 KiB ELF segment
alignment. If the ABI/API changes, rebuild the bridge as well. Recheck the
native tests and APK layout. Keep the original archive and any modifications
and build instructions available under the applicable LAME license.

A locally rebuilt APK is signed with the user's own debug or release key.
Android will not accept it as an update to an installation signed with the
official different key. Use a separate test device/emulator or back up data
before replacing that installation. Do not share the official signing key.
No app-side signature lock is introduced by this module.

## APK-level replacement without the official key

Alternatively, use an existing APK and an independently rebuilt, interface-
compatible libmp3lame.so. Android SDK build-tools 35.0.0 provides zipalign
and apksigner. From the corresponding-source checkout, on a test device:

    python3 native/mp3/repack_apk.py original.apk replacement.so x86_64 unsigned.apk
    zipalign -P 16 -f 4 unsigned.apk aligned.apk
    apksigner sign --ks /path/to/your-own-keystore --out local.apk aligned.apk
    apksigner verify --print-certs local.apk

Choose the actual device ABI, not necessarily x86_64. This removes old APK
signatures and inserts only the replacement library; sign using your own
key. Do not expect this to update the official installation with a different
certificate. No official signing key is supplied or required.

CI's verify-replacement.sh re-links LAME from the verified source build with
a harmless additional exported symbol, verifies a distinct binary and
dynamic dependency, replaces the x86_64 library in the debug APK, aligns
and re-signs it using the local debug key, and runs the mandatory Android
instrumentation suite on both original and replacement APKs. This is a
technical demonstration, not legal certification or physical ARM testing.

## Distribution gate

Before public release, the project owner must review and approve the terms
for the application and third-party material, including the permissions
required by the applicable LGPL for user modification/relinking and
debugging modifications. The owner selected the unmodified PolyForm Noncommercial 1.0.0 text for authorized first-party material on 2026-12-06 (LICENSE). See NOTICE.md for the separately granted LGPL interoperability permission. The selection is not stable-release authorization. This document and a successful build are not a legal compliance
certification and do not grant rights to third-party material.

On 2026-12-05 the owner approved automatic distribution of subsequent
phone-test builds from main under the same test-distribution terms as the
existing manual gate. Successful pushes to main now upload the signed
phone-test package after all CI checks pass. Manual Android CI runs on
main can still explicitly enable `publish_test_apk`; pull requests do not
publish signed APKs. The approval is for test candidates only, not a
general application license or stable release authorization.

The test-distribution terms permit recipients to modify the LAME library
for their own use, relink or replace it in the application, and reverse
engineer the application as needed to debug such modifications, consistent
with the applicable LGPL. The owner must have the necessary rights to
distribute the application and bundled material and keep corresponding
source and notices available with each test binary, retaining the bundle
beyond temporary CI retention as necessary. The test artifact includes
the signed APK, exact sources, checksums, and build/replacement instructions.
A public repository's Actions artifacts are not private distribution.
Revoke automatic publication before further distribution if these terms
can no longer be met.

## Stable 1.0.0 owner decision (2026-12-06)

The owner explicitly approved the PolyForm Noncommercial license for authorized first-party code and requested stable 1.0.0 publication and public source repository after the LICENSE-002 CONDITIONAL GO audit. Fulfil the audit conditions: exact third-party notices in all APKs and alongside the release, unchanged resolved dependency coordinates, exact source archives and replacement instructions, persistent public distribution, and verification of published bytes. The separately granted LGPL interoperability permission in NOTICE.md remains unchanged. Scope is the current Yandex Books implementation; OPDS and LitRes are future features. This approval is not a grant of rights in provider services, content or other third-party material.

## Pre-LitRes phone acceptance candidate (2026-12-07)

The `feature/provider-modules` branch has an explicit, owner-initiated Android CI workflow_dispatch with `publish_test_apk=true`. Ordinary pull requests and automatic branch checks cannot sign or upload the distribution-key APK. The manual option is an approval to upload a signed QA artifact with corresponding source to the **public repository Actions** (not a private file transfer). The existing main stable publication gate is untouched. Candidate 1.1.1-rc.4 uses base 1180, arm64-v8a 1182, universal 1180; all five APKs retain the existing distribution certificate and strict verification. Installation requires a successful overall run (including provider-empty), matching installed certificate/ABI and owner approval; no downgrade, uninstall or data clearing. The candidate must not be added to Releases or F-Droid, and restoring an older stable APK in place is not guaranteed after its higher versionCode. Retain the verified APK/source bundle under the existing distribution obligations. Empty remains a debug fixture for a separate authorized test installation.

## Stable 1.1.1 preparation (2026-12-08)

The owner agreed to proceed with preparation, not publication. Version 1.1.1 uses base 1190 (arm64-v8a 1192) and the rc.4 functional implementation. The existing manual signed test-artifact approval on feature/provider-modules remains required. Android CI contains no automatic stable publication job; the obsolete one-time 1.1.0 publication job is retired. See docs/RELEASE-1.1.1.md. A stable-version artifact is not a published release. Keep all corresponding source and notices with any distributed APK; the exact commit is also recorded in SOURCE.txt. Explicit approval and final artifact verification are required before tagging, merging for release or publication.
