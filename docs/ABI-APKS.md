# BUILD-001 — standalone APK packaging

Android Gradle Plugin ABI splits are opt-in through `-PbookfetchAbiApks=true`.
The ordinary debug, instrumentation and local universal build path is unchanged.
The signed main-branch CI assembles and verifies exactly five standalone APKs:

- BookFetch-1.0.0-universal.apk
- BookFetch-1.0.0-arm64-v8a.apk
- BookFetch-1.0.0-armeabi-v7a.apk
- BookFetch-1.0.0-x86_64.apk
- BookFetch-1.0.0-x86.apk

Choose the matching ABI, or universal when unsure. Install only one APK.
All variants deliberately share versionName, versionCode 103, application ID and
distribution certificate for direct APK distribution, not Google Play
multiple-APK selection. A subsequent version must increase versionCode for
all variants. No architecture-dependent versionCode offsets.

CI verifies the Gradle output metadata, actual package/version/minSdk,
native ABI set and both MP3 native libraries for each included ABI, exact
staged LAME notices, original distribution certificate, and 16 KiB alignment.
Checksums for all five APKs are in candidate-apk.sha256. Keep the source
archives, notices, build/replacement instructions and checksum files with
each distributed APK. The release includes all five APKs, source archives, notices and checksum files. Stable publication is owner-authorized subject to successful final CI and bundle verification.

Physical acceptance: on the existing ARM64 phone, after successful CI,
install the arm64-v8a candidate over RC.4 without uninstalling or clearing
data. Check app launch, existing records/settings/account, and one ordinary
operation including MP3 encoding/playback if practical. Do not mark other
physical architectures tested based on this check. Universal remains the
fallback. Emulator integration still tests universal original and replacement
debug APKs; signed ABI builds are verified structurally, not all executed.
