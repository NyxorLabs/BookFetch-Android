# BookFetch for Android

Native standalone Android app. Kotlin, Jetpack Compose, no Python, server or Docker.

## Status: 1.0.0-alpha.2 foundation

Alpha.1 passed six owner acceptance checks on a physical Android device. Alpha.2 introduces Room tables, DataStore theme and folder settings, per-app language selection (English/Russian/system), persistent Storage Access Framework permissions and an empty provider registry contract. No network downloader yet. No provider credentials or network permissions. Initial icon is temporary. License must be finalized before public distribution.

## Build

JDK 17, Gradle 8.13, Android SDK 36. Run `gradle :app:lintDebug :app:testDebugUnitTest :app:assembleDebug`. CI uploads debug APK and generated Room schema. Gradle wrapper is not yet committed.

## Distribution signing

Configure repository Actions secrets ANDROID_KEYSTORE_BASE64 (base64 PKCS12), ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD. Keep an encrypted offline backup of the keystore and passwords. Never commit signing material. CI on main verifies and uploads a separately signed release APK if all four secrets exist; partial configuration fails. The old alpha.1 debug APK will generally need to be uninstalled once to change signing certificate. Debug APKs are not intended for persistent updates.

## Next

OPDS 1.x/2.0 with authorized acquisitions, persistent queue execution, permitted downloads, storage writes and provider integrations. Do not copy server-specific authentication or deployment code.
