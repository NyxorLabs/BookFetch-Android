# BookFetch for Android

Native standalone Android app. Kotlin, Jetpack Compose, no Python, server or Docker.

## Status: 1.0.0-alpha.5.1 experimental EPUB export

Alpha.1 passed six owner acceptance checks on a physical Android device. Alpha.2 introduces Room tables, DataStore theme and folder settings, per-app language selection (English/Russian/system), persistent Storage Access Framework permissions and an empty provider registry contract. No network downloader yet. Alpha.3 adds manual Yandex OAuth token import with an explicitly authorized Client ID, state validation and local AES-GCM encryption backed by Android Keystore. No embedded client secret or verified authenticated Books API access. Alpha.4 adds experimental anonymous catalog metadata search, cover images, pagination and links to the official website. No token is sent to the catalog. Alpha.5 adds an experimental foreground EPUB export pipeline: requires an explicit export grant and file URL, validates archive structure and CRCs, rejects protected archives and saves to the chosen SAF folder. The export metadata contract has not been verified against a live provider; ordinary reading access is not an export grant. No background queue yet. Initial icon is temporary. License must be finalized before public distribution.

## Build

JDK 17, Gradle 8.13, Android SDK 36. Run `gradle :app:lintDebug :app:testDebugUnitTest :app:assembleDebug`. CI uploads debug APK and generated Room schema. Gradle wrapper is not yet committed.

## Distribution signing

Configure repository Actions secrets ANDROID_KEYSTORE_BASE64 (base64 PKCS12), ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD. Keep an encrypted offline backup of the keystore and passwords. Never commit signing material. CI on main verifies and uploads a separately signed release APK if all four secrets exist; partial configuration fails. The old alpha.1 debug APK will generally need to be uninstalled once to change signing certificate. Debug APKs are not intended for persistent updates.

## Yandex authorization preview

Register an authorized OAuth client at https://oauth.yandex.ru/ with redirect https://oauth.yandex.ru/verification_code. In Settings enter its Client ID, open the browser and paste the resulting URL into the app. The attempt expires in ten minutes; the token is encrypted locally and never displayed. Removing it only deletes local data, not the provider grant. This is a developer-only manual OAuth test, not a production login or proof of Books API permission.

## Catalog notice

The anonymous search is an experimental, undocumented interface and can stop working. Requests stop on access denial, without retries or alternate credentials. Search document adapted from stepan163s/yandex-book-api (MIT); license included in app assets. Public metadata does not imply download rights.

## Next

OPDS 1.x/2.0 with authorized acquisitions, persistent queue execution, permitted downloads, storage writes and provider integrations. Do not copy server-specific authentication or deployment code.
