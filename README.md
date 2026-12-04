# BookFetch for Android

Native standalone Android app. Kotlin, Jetpack Compose, no Python, server or Docker.

## Status: 1.0.0-alpha.7.3 audio progress and download covers

Alpha.1 passed six owner acceptance checks on a physical Android device. Alpha.2 introduces Room tables, DataStore theme and folder settings, per-app language selection (English/Russian/system), persistent Storage Access Framework permissions and an empty provider registry contract. No network downloader yet. Alpha.3 adds manual Yandex OAuth token import with an explicitly authorized Client ID, state validation and local AES-GCM encryption backed by Android Keystore. No embedded client secret or verified authenticated Books API access. Alpha.4 adds experimental anonymous catalog metadata search, cover images, pagination and links to the official website. No token is sent to the catalog. Alpha.5 adds an experimental foreground EPUB export pipeline: requires explicit job export confirmation, checks authenticated metadata and the fixed service archive endpoint, validates archive structure and CRCs, rejects protected archives and saves to the chosen SAF folder. The Android registered client's access has not been verified against the live Books API; ordinary reading access is not an export grant. No background queue yet. Initial icon is temporary. License must be finalized before public distribution.

## Build

JDK 17, Gradle 8.13, Android SDK 36. Run `gradle :app:lintDebug :app:testDebugUnitTest :app:assembleDebug`. CI uploads debug APK and generated Room schema. Gradle wrapper is not yet committed.

## Distribution signing

Configure repository Actions secrets ANDROID_KEYSTORE_BASE64 (base64 PKCS12), ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD. Keep an encrypted offline backup of the keystore and passwords. Never commit signing material. CI on main verifies and uploads a separately signed release APK if all four secrets exist; partial configuration fails. The old alpha.1 debug APK will generally need to be uninstalled once to change signing certificate. Debug APKs are not intended for persistent updates.

## Yandex ID

Official Android LoginSDK 3.1.3 uses the registered public BookFetch Client ID and the distribution signing certificate. No client secret is packaged. Profile information is fetched from https://login.yandex.ru/info using the OAuth header and checked against the registered client ID. The registered client's token is encrypted in Android Keystore and used for explicitly confirmed Yandex Books export jobs only on the fixed service origin. Provider acceptance is not established. Local disconnect does not revoke the provider session. Previous experimental book credentials can be removed separately. Books export permission is not established by this login. Use the permanently signed APK for testing.

## Source settings

Open Catalogs → Yandex Books to manage the Yandex ID account, refresh the profile, disconnect locally, inspect the unused legacy credential and run a public search connectivity test. Public search availability is not a check of book export rights. No authenticated book-export test is implemented without a confirmed authorized interface. Custom OPDS management remains planned.

## Catalog notice

The anonymous search is an experimental, undocumented interface and can stop working. Requests stop on access denial, without retries or alternate credentials. Search document adapted from stepan163s/yandex-book-api (MIT); license included in app assets. Public metadata does not imply download rights.

## EPUB preparation

For standard unprotected EPUBs only, a missing MIME marker or a marker padded with ASCII whitespace can be normalized after validating the archive and checking container.xml, package metadata, manifest and spine. The original is unchanged, and the repaired copy is revalidated. Protected or invalid archives are rejected; the job reports a specific error and its last stage. Metadata preparation now uses the server field model to update package tags, preserve identifiers, rights, existing cover declarations and image/chapter payloads, and derive a safe Author - Title.epub filename. Embedded cover discovery and EPUB 2/3 metadata compatibility are implemented for unambiguous raster images and simple image-only first XHTML pages. Existing conflicting declarations are preserved. No image conversion yet. Book metadata and cover provenance are limited to the downloaded file and its original provider (including cover URLs explicitly supplied by that provider). Never query independent metadata or image services, search engines, or another provider to fill gaps. Preserve existing file metadata and artwork when provider data is absent; leave unknown fields empty and use a neutral UI placeholder when no cover is available. The original temporary archive is not modified.

## Audio export

Experimental: authorized direct MP3/M4A chapters or provider-supplied offline variants, saved without transcoding as numbered MP3/M4A files in author/series/book directories, matching server audio export naming. The source-specific offline-file convention matches server BookFetch, preserving query parameters; ordinary streaming URLs are not converted. Explicit provider denials and protected content are rejected. User must have permission to export the content. MediaExtractor checks readable audio samples and recognized protection. Remote media requests use public IPv4 DNS and no redirects, with credentials restricted to the service origin. Limits: 500 chapters, 512 MiB per chapter, 4 GiB total source. Audio pause/resume restarts from the beginning in this version. Live provider acceptance and Android folder publication remain unverified. No ZIP is created. All chapters are staged in the app cache before publication, so sufficient space for both staged and output files is needed. A saved job records the exact output file references and sizes; deleting files never recursively deletes the book folder. Failure rollback is best effort, and abrupt process death can leave partial files or empty directories. Audio metadata tags, cover embedding and format conversion are planned.

## Storage

The default destination is public Download. On Android 10+ use MediaStore.Downloads with IS_PENDING until the complete file is written; no storage permission needed. On Android 8–9 the Settings screen requests legacy WRITE_EXTERNAL_STORAGE (max SDK 28). Custom SAF folders remain supported; reset restores the default. Settings includes a write probe using the same storage implementation, creating a temporary text file and deleting it. Abrupt termination may leave pending entries or partial custom/legacy files; cleanup is best effort. Existing custom destinations are preserved.

## Download queue

The Downloads screen displays localized decimal sizes (1 KB = 1000 bytes), with up to two fractional digits. Completed jobs show one final file size; active jobs show transferred and total size when known. Database byte counters remain exact. Audio jobs also show verified completed/total chapters and the current chapter's transferred/total bytes if the response provides its length; progress by chapters does not imply a known total book size. Download covers use only validated original-provider references retained in Room; existing rows may receive covers from matching search results or source metadata on retry.

EPUB requests are persisted in Room and executed by a user-started dataSync foreground service with a configurable limit of 1–4 simultaneous jobs (default 1). Lowering the limit never cancels active transfers, independently of the visible screen. The ongoing notification shows the current title and stage for one job, or the active and queued counts and aggregate progress when all transfer totals are known; tapping opens Downloads. Android 13+ notification permission is optional for execution but required for normal notification-drawer visibility. The service uses a bounded partial wake lock during work and stops when the queue drains. Queue records survive restart; active interrupted jobs require manual resume or retry. Pending jobs can be started manually after process restart. Cancel is available before the final save stage; deleting a history record keeps the file by default; an explicit unchecked-by-default option allows deleting the exact saved output too. If file deletion fails, the record is kept. Search cards show the live state of their download job. The chosen folder is read at the beginning of each transfer. The service is non-sticky and never starts at boot. Android 15+ dataSync timeout and service cancellation stop the worker; pending jobs remain and interrupted work can be retried manually. Force stop, OEM battery restrictions and process death can interrupt transfers. Pause is supported for queued jobs and metadata/file transfer stages, not final processing/save. Resume uses app-private evictable partial files, a book/account-bound digest, strong ETag and exact Content-Range after rechecking provider access. A full HTTP 200 response restarts the file; stale or missing partials restart safely. Live provider Range support is not established. Cancel, remove, retry-from-start and successful completion discard partials. Abrupt process termination during a SAF write may leave an incomplete document; recovery does not claim that such files are valid. Yandex export requires an authorized token accepted by the provider and an explicit user export confirmation; any provider denial stops the job.

## Next

OPDS 1.x/2.0 with authorized acquisitions, persistent queue execution, permitted downloads, storage writes and provider integrations. Do not copy server-specific authentication or deployment code.
