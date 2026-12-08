# BUILD-001 / BUILD-002 — standalone APK packaging

Android Gradle Plugin ABI splits are opt-in through `-PbookfetchAbiApks=true`.
The ordinary debug, instrumentation and local universal build path is unchanged.
The signed main-branch CI assembles and verifies exactly five standalone APKs:

- BookFetch-1.1.0-universal.apk
- BookFetch-1.1.0-arm64-v8a.apk
- BookFetch-1.1.0-armeabi-v7a.apk
- BookFetch-1.1.0-x86_64.apk
- BookFetch-1.1.0-x86.apk

Choose the matching ABI, or universal when unsure. Install only one APK.
The released 1.0.0 APKs all have versionCode 103. They are unchanged.
Starting with 1.1.0-alpha.1 the five standalone APKs share the same versionName,
application ID and distribution certificate but use different version codes:

| Variant | alpha.1 versionCode | Offset |
| --- | ---: | ---: |
| universal | 1040 | 0 |
| armeabi-v7a | 1041 | 1 |
| arm64-v8a | 1042 | 2 |
| x86 | 1043 | 3 |
| x86_64 | 1044 | 4 |

For each new candidate or release, increase the base by at least 10 (1.1.0: 1140–1144; 1.1.1-rc.4: 1180–1184; prepared 1.1.1: 1190–1194).
All codes must exceed all previously distributed codes, including prereleases.
Use the same base as the universal/debug versionCode. The verifier checks the
exact mapping independently against both Gradle output metadata and APK
manifest identity. Universal has the lowest code; F-Droid's compatible APK
selection should prefer architecture-specific variants. Confirm selection and
update behavior in the private repository before stable publication.
An intentional switch to an APK with a lower code is an Android downgrade;
do not advise uninstalling to switch variants.

CI verifies the Gradle output metadata, actual package/version/minSdk,
native ABI set and both MP3 native libraries for each included ABI, exact
staged LAME notices, original distribution certificate, and 16 KiB alignment.
Checksums for all five APKs are in candidate-apk.sha256. Keep the source
archives, notices, build/replacement instructions and checksum files with
each distributed APK. The release includes all five APKs, source archives, notices and checksum files. Stable publication is owner-authorized subject to successful final CI and bundle verification.

Physical acceptance for BUILD-002: on the existing ARM64 phone, after successful CI,
install the arm64-v8a candidate over 1.0.0 without uninstalling or clearing
data. Check app launch, existing records/settings/account, and one ordinary
operation including MP3 encoding/playback if practical. Do not mark other
physical architectures tested based on this check. Universal remains the
fallback. Emulator integration still tests universal original and replacement
debug APKs; signed ABI builds are verified structurally, not all executed.
