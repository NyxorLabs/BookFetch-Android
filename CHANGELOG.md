# Changelog

## 1.1.1 (prepared; not published)
- Independent provider modules and build-time provider selection; default Yandex Books, empty build for testing. LitRes and OPDS are not implemented.
- Search filters by content type; retain search results and navigation context.
- Share saved files through Android's system share sheet. Remove fixed transfer byte quotas while keeping available-space, integrity and structural resource checks.
- Retry transient audio metadata/playlist network failures; preserve completed cache, authorization boundaries and cancellation.
- Consistent compact/expanded download and conversion notifications with independent chapter and overall progress, without duplicate system progress bars.
- Based on rc.4 (635c4f4), CI #163 success and owner-reported targeted acceptance. Version codes 1190–1194, existing package ID and signing certificate. No new runtime functionality beyond rc.4.
- Final CI, exact signed artifact verification, residual QA reconciliation and explicit publication approval are still required.

## 1.1.0
- Stable release candidate authorized for publication on 2026-12-07 following successful RC.1 CI and the owner's confirmation that downloading works. Functional implementation unchanged from RC.1.
- Authorized comics: CBZ/PDF, original page selection, redundant preview removal, original JPEG streams and metadata, progress and standard saved-file actions.
- Safe duplicate names for CBZ/PDF/EPUB. Five signed standalone variants with distinct version codes 1140–1144. Existing application ID and signing certificate retained.
- Exact stable CI and release asset verification are required before publication. Complete physical regression and F-Droid selection have not been independently confirmed. Server edition, LitRes and OPDS are out of scope.

## 1.1.0-rc.1
- Release candidate for comic support: authorized CBZ and PDF export, shared original-page selection without redundant previews, format-specific progress and metadata, and safe duplicate filenames. Includes the alpha.9 implementation without new functional changes.
- Alpha.9 CI [47746803163](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/47746803163) passed; owner reported normal saving on the phone after STORAGE-001. This is a targeted confirmation, not a complete storage-provider or format matrix.
- Update bilingual README and add [1.1.0 acceptance checklist](docs/ACCEPTANCE-1.1.0-RC1.md). Final regression, device and F-Droid checks remain pending. Version codes 1130–1134. Candidate artifact only; no tag, release, or server change.

## 1.1.0-alpha.9
- STORAGE-001: select an unused single-file name before creation in selected SAF folders and MediaStore Downloads, inserting the counter before the file extension (e.g. `Comic (1).cbz`). Legacy Downloads uses the same candidate rule with atomic file creation. Verify the actual provider display name before writing and after publication; roll back only the newly created file if the provider returns an invalid extension. Do not silently overwrite or rename existing files. Audio folders and saved references are unchanged.
- Add naming unit tests and a MediaStore duplicate-save instrumentation test for CBZ, PDF and EPUB. SAF physical-device verification remains pending; providers can hide occupied names or reject operations, in which case publication fails safely rather than reporting a malformed file as saved.
- Version codes 1120–1124; no server changes or stable release.

## 1.1.0-alpha.8
- COMICS-002A: fix duplicate comic pages in CBZ and PDF. Real-device samples contained 153 original JPEGs and 153 smaller preview variants; all 306 PDF image streams matched archive payloads. Omit only exact paired `preview/pageNNNNNNNN_preview.jpeg` (or `.jpg`) entries with both dimensions smaller and matching aspect ratio within resize rounding. Keep orphan, ambiguous and unrelated images, including intentionally repeated originals. Preserve archive order and original JPEG bytes; validate all source entries including discarded previews. Update ComicInfo PageCount and PDF progress/page count to selected pages. Synthetic Android tests cover matched previews, ambiguous entries, repeated originals, invalid previews and PDF rendering. No user book or images committed.
- Version codes 1110–1114; no changes to source transport, server repository or stable release. CI and phone acceptance pending.

## 1.1.0-alpha.7
- COMICS-002: choose CBZ or PDF when adding an individual comic or a series. Store the choice per job, including retries. Room migration 11→12 preserves older jobs (CBZ default).
- Local PDF writer copies supported 8-bit grayscale/RGB JPEG streams byte-for-byte, applies JPEG EXIF orientation, and encodes supported PNG pages as 8-bit lossless RGB on white (8 MP limit). Preserve ZIP page order and resolution; include title, author and subject. Non-supported image formats remain CBZ-only. Existing archive/output size limits apply. Validate PDF page count and open every page with Android PdfRenderer before publication.
- Show page progress in the queue and notification, support PDF viewing and deletion, use existing publication receipt and cancellation. Synthetic JPEG/PNG rendering, rejection/cancellation, progress, migration and MIME tests. One job per book remains the existing queue rule.
- Version codes 1100–1104. Source transport, server repository and stable release unchanged. CI and device acceptance pending.

## 1.1.0-alpha.6
- COMICS-001B: integrate the experimentally verified authenticated HTTP/1.1 GET for ordinary, authorized comic archives at the exact HTTPS host comicbook.bookmate.ru. Credentials remain isolated from all other media hosts. No redirects on this origin, no client spoofing, no TLS exceptions; existing access/protection checks and archive validation remain in force.
- Explain comic export and CDN token usage in individual, series and retry confirmation dialogs. Add synthetic tests of host boundaries, credential scope, consent and terminal refusal. Real-device verification remains pending; the source's documented token audience and export terms have not been independently established.
- DIAG-005 (owner's TrueNAS, 2026-12-07): received 27,922,342 bytes, ZIP CRC passed, 306 JPEG pages decoded, no protection markers or encrypted entries detected, temporary archive removed. This observation is not blanket export permission.
- Version codes 1090–1094; stable release, EPUB/audio downloads and server repository unchanged.

## 1.1.0-alpha.5
- COMICS-001B: bounded HTTPS redirects (up to three) for explicitly authorized original archive export URLs; preserve TLS verification, public DNS filtering and same-origin credential isolation. Do not follow redirects on the legacy metadata-only path. HTTP 401/403/429 remain terminal.
- Do not carry Range/If-Range to a redirected representation; interrupted redirected transfers start fresh. Synthetic redirect, credential isolation and terminal refusal tests. No change to source identity, API endpoints, EPUB/audio download rules, or public releases.
- TrueNAS diagnostics confirmed metadata HTTP 200 and public CDN DNS/TLS success, but not permission to export or the reason for CDN HTTP 403. This candidate does not fix that refusal. Version codes 1080–1084.

## 1.1.0-alpha.4
- COMICS-001B: distinguish resource metadata, archive metadata and archive connection phases, including when HTTP 403 occurs before downloading bytes. Keep pause/cancel and safe rescheduling available in all three phases.
- Physical alpha.3 test returned HTTP 403; the specific request was not identified. No change to access checks, network endpoints, credentials or export permissions. Diagnostic candidate only (1070–1074).

## 1.1.0-alpha.3
- COMICS-001B: accept source-provided ordinary CBZ/ZIP archive links on public HTTPS media origins using the same address filtering and credential isolation as audiobook downloads. Prefer explicitly allowed export URLs when supplied; otherwise use the existing comic archive metadata.
- Distinguish missing archive metadata, missing ZIP link, malformed/conflicting metadata, rejected origin, archive HTTP 404 and redirect. Resume identity binds to the exact archive URL without storing the URL or token.
- Version codes 1060–1064. No EPUB/audio processing, schema, signing or dependency changes. Synthetic tests only; actual source behavior still needs device verification.

## 1.1.0-alpha.2
- COMICS-001B: port the existing server CBZ export contract to the native Yandex adapter. Only source-provided, unprotected archives and confirmed export jobs; reuse EPUB range transfer and queue/storage receipts.
- Validate archive paths, size, CRC, supported raster pages; preserve image payloads and archive order, update ComicInfo.xml, save and open CBZ. Synthetic tests only; provider and physical acceptance remain required.
- Version codes 1050–1054; no database, signing or dependency changes. No PDF conversion.

## 1.1.0-alpha.1
- BUILD-002: distinct standalone APK version codes 1040–1044 in F-Droid-compatible order; subsequent candidates reserve a new decade.
- Independently verify variant codes in Gradle metadata and actual APK identities, with negative regression tests.
- No runtime, database, dependency or signing changes. Phone-test candidate only; stable 1.0.0 remains unchanged.

## 1.0.0

First stable BookFetch for Android release: standalone Yandex Books catalog and login, authorized EPUB and text serial export, audiobook chapter/merged export and processing profiles, persistent background queue, user-selected storage, Russian and English UI, adaptive launcher icon. Five standalone APKs (universal and four ABIs), versionCode 103, existing signature and database schema. OPDS and LitRes remain planned. RC.8 STORAGE-001D passed and owner accepted the icon; RC.9 CI #108 passed. Incorporates LICENSE-002 notices and exact source distribution gates. No downloader or queue changes from RC.9.

## 1.0.0-rc.9
- LICENSE-001: adopt official PolyForm Noncommercial 1.0.0 for authorized first-party material; separate LGPL interoperability permission and third-party notice review.
- Package and display exact first-party terms and MIT attribution; verify notices in all five signed APKs and record release dependency graph.
- Licensing-only candidate, versionCode 102. No downloader, database or signing changes. Stable distribution remains gated.

## 1.0.0-rc.8
- S001C-01: serialize recovery and state mutation under the queue mutex; respect removal reservations; add mandatory concurrent removal regression.
- BRAND-ANDROID-001: use the BookFetch catalog mark for adaptive launcher icons, with a monochrome Android 13+ layer.
- No schema or signing changes. Five ABI APKs, versionCode 101. Stable distribution remains gated.

## 1.0.0-rc.7
- STORAGE-001B: propagate unconfirmed rollback or lost create/insert response as publication_uncertain across EPUB, serial and audio storage. Attempt every known file deletion and preserve unknown files.
- Replace permanently failed initialization Deferred with serialized retryable initialization; retry transient Room errors once, preserve receipts until commit.
- Add fault-injection unit and mandatory Room tests. No schema or signing changes. Five ABI APKs, versionCode 100. Stable distribution remains gated.

## 1.0.0-rc.6
- STORAGE-001: private atomic publication receipts, recover exact completed outputs across process interruption, commit Room before receipt/cache cleanup.
- Fail closed for interrupted saves with an unknown outcome; disable retry/resume and show explicit file-inspection guidance. No automatic deletion or storage scan.
- Mandatory Room and host-cancellation regression tests. No schema or signing changes. Five ABI APKs, versionCode 99. Stable publication remains gated.

## 1.0.0-rc.5
- BUILD-001: optional Gradle ABI splitting produces four standalone architecture APKs plus universal. Keep debug and instrumentation builds universal.
- Require matching application ID, version, certificate, exact native ABI inventory, LAME notices and 16 KiB alignment for each signed APK; include checksums for all five with the exact source bundle.
- Phone-test only, versionCode 98. No runtime, schema or signing changes. Stable publication remains gated.

## 1.0.0-rc.4
- SERIAL-003: omit only a demonstrably unused missing raster declaration in a simple static EPUB 2 package, preserving text bytes and retaining fail-closed checks for ambiguous or referenced resources.
- Add synthetic nine-episode, thirteen-spine-document merge/prepare tests and negative cases; fix CI #102 passed. No original books are included.
- Signed phone-test candidate, versionCode 97; main CI and physical acceptance required. No stable release.

## 1.0.0-rc.3.1
- Fix Android manifest-directory regression discovered by CI #100: check enumerated ZIP file and directory names, not directory aliases returned by getEntry.
- Verify the synthetic directory fixture and retain all mandatory diagnostics and protection checks. Live SERIAL-003 diagnosis remains pending.

## 1.0.0-rc.3 (SERIAL-003 manifest diagnosis)
- Split the previously ambiguous manifest rejection into precise fixed reasons; include item ordinal, coarse media class, direct reference flag and case-match hint without disclosing IDs or paths.
- Require Android regression of each manifest rejection and no partial output. Preserve protection, path and archive validation. Live root cause still unconfirmed; targeted QA required.

## 1.0.0-rc.2 (SERIAL-003 diagnostic candidate)
- Identify the failing episode and merge phase using fixed diagnostic codes, without book contents, paths, source URLs, credentials or exception messages.
- Require Android instrumentation for a nine-episode synthetic EPUB2 merge and metadata preparation, and unsupported/protected input rejection without publication.
- RC.1 live serial failure root cause remains unconfirmed. No protection or archive validation relaxed, no provider, schema or signing changes. CI and targeted physical retest pending.

## 1.0.0-rc.1 (owner acceptance candidate)
- Freeze alpha.14.5.3 runtime for consolidated physical-device acceptance; versionCode 93, unchanged application ID, Room schema and signing.
- Add a consolidated RC acceptance matrix and explicitly record unresolved stable-release gates, including the original OPDS roadmap target and the undeclared root application license.
- Signed phone-test package only under the existing owner-approved CI gate. No stable tag or public release. CI and acceptance pending.

## 1.0.0-alpha.14.5.3
- Anchor settings dropdowns at the trailing value instead of the left edge.
- On short wide windows, replace the oversized navigation rail with a compact accessible scrollable rail and reclaim the redundant app bar. Test all five destinations in a 280 dp-high viewport.
- No changes to data, download engine or signing. CI and physical verification pending.

## 1.0.0-alpha.14.5.2
- Compact settings: theme and language dropdowns, inline simultaneous-download controls, collapsible storage actions and custom profiles, shorter section headings and spacing. Keep access errors, current values, license information and accessible interaction targets.
- Add a Compose test for compact selections and disclosures. No changes to settings persistence, download engine or signing.

## 1.0.0-alpha.14.5.1
- Correct lazy download list structure, wait for history before accessing scroll actions, and add synthetic 500-result search at narrow width and enlarged font.
- Share the existing per-job cache cleanup path with an isolated active cancellation instrumentation test (B16); verify the selected UUID is cleared and a different UUID remains. No changes to the cleanup order, download policy, schema or signing. CI pending.

## 1.0.0-alpha.14.5 (UI-022/024)
- Virtualize search, history and saved-book lists using stable item keys; retain independent positions, avoid empty-history restoration, reset new/cleared search without suspending its network request.
- Adapt navigation to wide screens and large fonts, limit wide content width, make confirmation text scrollable. Add a 500-record synthetic navigation regression. Physical-device performance, adaptive layouts and notification-shade checks remain pending until RC.1. No download engine, schema or signing changes.

## 1.0.0-alpha.14.4 (combined UI-007/011/012/013/016/017/019/021)
- Show source edition metadata when available and distinguish otherwise identical editions without deduplicating different IDs.
- Share phase-specific progress between cards and notifications, keep previous transfer counters distinct, use indeterminate saving/finalization, show finishing when conversion reaches its measured total, avoid duplicate multi-job notification counts.
- Improve audio profile creation/editing and selection, display read-only output summary, group settings and add accessible parallelism labels. Simplify user-facing connection and search text while retaining diagnostics and consent.
- No changes to export mechanisms, Room schema or signing. Device acceptance remains pending.

## 1.0.0-alpha.14.3 (UI-004/005/006/020)
- Add explicit cancel-download confirmation with title, loss-of-progress warning and conditional pause alternative; retain existing queue eligibility checks. Separate local account disconnect and legacy credential removal confirmations.
- Include title, available authors, book type/EPUB format in single download and retry confirmations. Keep original authorization consent. Clarify record-only versus record-and-files deletion and library/partial-cache consequences.
- Add synthetic Compose confirmation regression; no real books or account changes in tests. No download engine, schema or signing changes.

## 1.0.0-alpha.14.2 (UI-001/009/010/018)
- Populate My books from completed downloads and open recorded EPUB/audio files via Android with read-only URI grants. List actual audio members for multi-file books; handle missing, changed, inaccessible and unsupported outputs without deleting records. Legacy Downloads files use canonical-path validation and a non-exported FileProvider.
- Group Downloads by state, replace hardcoded MP3/M4A and misleading success labels with neutral audio labels, and make deferred OPDS explicitly unavailable. Preserve existing job actions, progress, storage, database and signing.

## 1.0.0-alpha.14.1.1
- Fix T03 from independent device acceptance: keep the download history flow collected above the tab content so returning to Downloads never renders a temporary empty history and resets the scroll. Share the retained rows with Search.
- Add a Compose navigation instrumentation regression with synthetic completed jobs and a delayed history flow. Retest T03, T12 and R03 on device; previous 22 PASS are not a substitute for the new build's acceptance. No download engine, database or signing changes.

## 1.0.0-alpha.14.1 (UI-002/003/008/014/015)
- Retain the search session and running requests across tabs; give each route independent scroll, including account settings. Preserve batch enqueue feedback and operations when returning from Downloads.
- Label submitted queries, disable stale-query pagination, distinguish cancellation and errors from empty success, add IME Search and explicit Clear. New search starts at the top. In-memory result state only, no durable cache.
- Add search-state regression tests. No provider, download engine, database or signing changes.

## 1.0.0-alpha.13.3 (SERIAL-002)
- Download a text serial as one confirmed EPUB job, checking parent/episode access before content requests. Retain validated episode checkpoints with conditional server revalidation; merge ordered EPUB 2 resources and nested NCX, preserve rights and compatible embedded cover, publish only the validated combined output.
- Display episode progress in Downloads and notifications; preserve existing EPUB/audio workflows, signing and Room schema. Interrupted episode content restarts from zero; completed validated episodes may be reused.

## 1.0.0-alpha.13.2 (SERIAL-001)
- Inspect text serial metadata and complete ordered episode lists through authenticated read-only requests. Validate episode parent, unique IDs/positions, count, access and bounded pagination. Show individual reading status, refresh and localized errors. No episode content download or EPUB export yet.
- Add parser regression tests; preserve existing download queue, series workflow, Room schema and APK signing.

## 1.0.0-alpha.13.1.1
- Toggle series selection by tapping the entire enabled row, including title and checkbox, with a single accessible action. Close the dialog after successful batch enqueue; display the result on its search card with a Downloads shortcut. Keep failed items selected when enqueue partially fails. No downloader or signing changes.

## 1.0.0-alpha.13.1 (SERIES-001)
- Discover ordered series parts using bounded authenticated metadata requests with fixed origin/path and no redirects. Show counts and positions, support explicit selection and batch enqueue of ordinary text/audio books through existing authorized handlers. Mark unsupported serial/comic items; no serial EPUB merging yet.
- Add source quality/profile selection for selected audiobooks, deduplication, pagination safety tests and Russian/English strings. Preserve existing job settings, database and signing.

## 1.0.0-alpha.12.19 (acceptance candidate)
- Freeze alpha.12 features for device acceptance. Add queue-level pause/resume regression exercising checkpoint retention, immutable job settings and cleanup on completion. Document device acceptance criteria, known limitations and release gates. No runtime changes.

## 1.0.0-alpha.12.18 (PROFILE-002)
- Select maximum/minimum source quality independently in the audiobook confirmation; default to maximum for each new job. Show only the selected profile name in confirmation. Remove source quality from processing profiles and profile settings.
- Read legacy profiles without losing names, IDs, default selection, output mode or encoder parameters; ignore and omit obsolete quality on the next profile save. Existing job quality and processing snapshots remain unchanged. Add migration-compatibility tests; no Room schema, converter, scheduling or signing changes.

## 1.0.0-alpha.12.17 (NOTIFY-001)
- Use compact and expanded system-decorated MP3 notifications with separate chapter and overall progress, encoding and live elapsed/ETA. Hide zero pending counts and distinguish transfer/processing stages.
- Share latest-snapshot notification updates between foreground and UIDT hosts, flushing throttled updates and immediately publishing chapter/stage transitions. Add safe Pause action via non-exported receiver for a single eligible active job. Preserve OS privacy, queue semantics, signature and background scheduling.
- Add notification model regression assertions and real Android RemoteViews inflation checks to the existing instrumentation suite.

## 1.0.0-alpha.12.16.3
- Decrement the displayed MP3 ETA every second using monotonic elapsed time while keeping speed recalculation and smoothing at five-second intervals. Preserve second precision and stale-progress handling; never show a false zero before completion. Extend deterministic countdown tests. No changes to conversion, cache, database, background scheduling or signing.

## 1.0.0-alpha.12.16.2
- Remove coarse ETA rounding; retain second precision, smoothing and five-second recalculation. Add regression assertion. No processing or signing changes.

## 1.0.0-alpha.12.16.1
- Stabilize approximate MP3 remaining time with a persistent calculating row, earlier initial estimate, five-second recalculation interval, damped corrections, rounded output and stale-progress handling. Exclude restored chapters from speed calculations. Add deterministic estimator tests; no conversion, database, background scheduling or signing changes.

## 1.0.0-alpha.12.16 (AUDIO-002)
- Keep finalized, media-validated MP3 checkpoints separately from transient tagged/merged output. Bind them to original bytes and immutable settings; verify SHA-256 and size on resume, reuse valid chapters, and discard incomplete/corrupt checkpoints. Maintain aggregate limits and existing job cleanup semantics.
- Enable pause during separate-chapter MP3 conversion; show restored chapters and adjust ETA. Continuous single-file conversion reuses only a finalized complete output. Add a nullable Room migration and checkpoint recovery tests. Background scheduling, signature and existing tests unchanged.

## 1.0.0-alpha.12.15.1 (AUDIO-001 follow-up)
- Derive chapter duration for MP3 progress from a bounded, cancellable scan of actual audio packet timestamps instead of trusting the container's declared duration. Reject missing, non-increasing or discontinuous timelines and report indeterminate progress rather than a misleading 99%.
- Log declared and measured duration and input/output EOS; retain output-finalization and protection checks. Add packet timeline unit checks and a synthetic fragmented AAC-to-MP3 instrumentation case to the existing test suite. No queue, signing or resume-cache changes.

## 1.0.0-alpha.12.15 (AUDIO-001)
- Report the active MP3 chapter, chapter percent when duration is known, overall chapter-weighted percent, decoded audio time, elapsed time and approximate ETA. Report progress heartbeats even without duration; add safe diagnostic logs and retain the existing decoder stall check.
- Preserve queued jobs using a nullable Room 9-to-10 migration; clear progress on stage changes and recovery. Update notification text with chapter and overall percent. Add unit checks and a longer synthetic VBR instrumentation case to the existing test suite. No background scheduling, signing or profile changes.

## 1.0.0-alpha.12.14.1 (CI-only; automatic phone-test packages)
- Record the owner's standing approval for subsequent phone-test builds on main. Publish the signed APK with exact corresponding sources and verified checksums after successful push CI; retain manual `publish_test_apk` and exclude pull requests. Preserve every existing native, Android, replacement and signature check. No runtime changes, signing-key changes or stable release.

## 1.0.0-alpha.12.14 (phone acceptance; compact audio profile selection)
- Show the actual selected processing profile in the audiobook download dialog and preselect the configured default. Remove duplicated editable source-quality, output-format and MP3 settings from the dialog; they remain in Settings / Audio processing profiles.
- Keep profile identity and immutable settings snapshot together; test unavailable and deleted default fallback and snapshot independence. Text-book download, existing queued jobs, signing and processing engine remain unchanged.

## 1.0.0-alpha.12.13 (CI passed; both original and replacement Android test suites passed)
- Alpha.12.12 passed repacker tests and production signature verification but the auxiliary replacement script exited silently after repacking. Generate and explicitly configure one ephemeral debug keystore for the original app, instrumentation APK and replacement. Log alignment, signing and certificate checks, and report the failing script line.
- Keep all Android tests and the owner-approved phone-test workflow. No runtime, production key or distribution-policy changes.

## 1.0.0-alpha.12.12 (signed APK and repacker tests passed; replacement signing phase failed)
- Fix ZipInfo mutation while copying APK entries by using independent destination metadata. Add regression tests for stored/compressed entries, signature removal, source preservation, invalid input and existing output safety.
- Alpha.12.11 built and verified the historically signed release APK but failed the auxiliary repacking step. Keep all integration checks. Add an explicit owner-approved manual CI input to package the signed phone-test APK together with corresponding source and checksums. No automatic APK publication or stable release; no runtime or signing-key changes.

## 1.0.0-alpha.12.11 (signed APK verified; auxiliary repack failed)
- Alpha.12.10 passed all five Android instrumentation tests. Retain the proven setup and test both original and independently re-linked LAME replacement APKs, re-signed with a local debug key. Add an APK repacking tool and document local signing/rebuild.
- Build the internal release candidate using the existing distribution certificate and verify exact certificate fingerprint, four ABI layouts, notices and 16 KiB ZIP alignment. Publish source archives and checksums, not APKs. Distribution remains gated on owner approval and durable source availability. No runtime or signing-key changes.

## 1.0.0-alpha.12.10 (CI passed; five Android instrumentation tests passed)
- Alpha.12.9 failed with 7293.30 MiB available versus 7372.80 MiB required despite a 2 GiB AVD setting. Reclaim the pinned NDK and compiled intermediates after APK assembly, increase the disk headroom target, keep the 2 GiB partition, and require 10 GiB free after SDK emulator installation.
- Install the already-built APK and test APK directly with ADB. Run AndroidJUnitRunner without a second Gradle build. Parse the instrumentation protocol with independent unit tests, require all five integration tests to pass, and preserve raw output and JSON results. No test skipping, publication, runtime or signing changes.

## 1.0.0-alpha.12.9 (KVM and AVD passed; emulator still lacked 79.50 MiB)
- Limit AVD userdata to 2 GiB in configuration and emulator CLI, disable the virtual SD card, report disk availability and require 4 GiB free before launch. Reclaim native build intermediates and unused hosted-runner SDKs when needed; preserve corresponding source and packaged JNI libraries.
- Alpha.12.8 passed KVM and AVD discovery but failed allocating a 12 GiB userdata partition. All tests remain mandatory. No runtime or signing changes.

## 1.0.0-alpha.12.8 (KVM and AVD discovery passed; userdata allocation failed)
- Use explicit Android user, emulator and AVD directories, and an absolute avdmanager data path. Verify the generated configuration and register a missing pointer only for a successfully created AVD. Require emulator -list-avds to discover it before launch; archive discovery diagnostics.
- Alpha.12.7 passed both KVM checks but failed to discover the AVD. No runtime, signing or test-coverage changes.

## 1.0.0-alpha.12.7 (KVM checks passed; AVD discovery failed)
- Add the runner to the kvm group and refresh active credentials via sg, with a guarded one-time re-execution. Check both group database and active membership. Preserve restricted device access and both KVM and SDK preflight checks.
- Alpha.12.6 proved KVM_CREATE_VM succeeded, but Android Emulator ProbeKVM rejected missing group membership. No tests skipped, runtime or signing changes.

## 1.0.0-alpha.12.6 (APK and KVM_CREATE_VM passed; SDK group-membership check failed)
- Replace emulator-runner's repeated ADB polling with direct SDK emulator launch and KVM_CREATE_VM preflight, bounded SDK install and boot, process-exit detection, diagnostic artifacts and cleanup. Keep hardware acceleration mandatory; no unsupported software fallback. Cancel superseded runs of this workflow on the same ref.
- Keep all Android instrumentation tests and native APK distribution gate. No application behavior or signing changes.

## 1.0.0-alpha.12.5 (APK checks passed; repeated ADB device-not-found during emulator startup)
- Pin Ubuntu 24.04, wait for udev, diagnose KVM permissions and verify KVM_GET_API_VERSION. Try a runner-user ACL when needed. Explicitly fall back to software emulation if KVM is unavailable, with longer boot and job timeouts. Do not skip instrumentation tests or weaken the APK publication gate.
- No runtime or signing changes. Alpha.12.4 passed compilation, unit tests, lint and exact APK notice verification but did not reach emulator execution.

## 1.0.0-alpha.12.4 (APK checks passed; KVM preflight failed before emulator)
- Correct staged notice paths in APK verification: assets/licenses/lame remains part of the path. Explicitly verify staged file presence, ZIP entry presence and exact byte equality for all three required notices. No runtime, signing or test-coverage changes.

## 1.0.0-alpha.12.3 (build and unit tests passed; CI notice path failure before emulator)
- Add Android instrumentation CI on API 29 x86_64 with generated audio fixtures: real CBR/VBR MP3 conversion, joined chapters, ID3 text/artwork, source preservation, size/cancellation/mismatch failure handling, profile persistence and Room migration 8 to 9.
- Stage exact upstream LAME source archive and original notices; embed notices and source build identity in native APK assets and expose them in Settings. Keep native APK publication disabled until distribution terms are approved. Preserve original application signing configuration.

## 1.0.0-alpha.12.2 (CI passed; MP3 and audio profiles)
- Add streaming Android MediaCodec PCM16 decode and LAME encode for separate MP3 chapters or one MP3; reject incompatible merged PCM, protected audio and output beyond existing limits. Retain cached source on conversion failure; no mislabeled fallback. Write finalized Xing/Info frames for CBR/VBR, apply existing ID3 metadata and artwork.
- Persist audio encoding snapshot via Room migration 8 to 9. Add five built-in and up to twenty custom profiles, edit/delete/default selection, and per-download overrides. Add conversion progress to app and shared notification; manual pause remains disabled during processing. Preserve earlier formats and deletion safety.
- Extend host encoder tests to VBR and add profile/queue/notification regression tests. Internal native APK is built and its ABI layout checked but not distributed pending licensing. No device acceptance yet; do not install this iteration.

## 1.0.0-alpha.12.1 (CI passed; MP3 feasibility and native encoder foundation)
- Add isolated streaming PCM16-to-MP3 JNI bridge using pinned LAME 3.100 and separate shared library. Build host and four Android ABIs with pinned NDK; verify generated mono/stereo MP3 using FFprobe and FFmpeg. Validate buffer sizes, supported parameters, finalization and native resource lifetime.
- Document LGPL source/replacement and distribution requirements. Do not package native binaries or expose MP3 conversion in APK until integration and licensing are ready. No runtime, download, database or signing changes in this iteration.

## 1.0.0-alpha.12 (CI passed; lossless M4B output)
- Add source chapters, merged M4A and merged M4B selection. Persist M4B choice with Room migration 7 to 8, preserving existing records and retry behavior.
- Use existing validated AAC/MP4 merge and tag writer, add iTunes audiobook media kind and rename the private verified output to 01.m4b before publication. Keep the AIMP-compatible mdat normalization, all sidecars and explicit separate-chapter fallback. Support exact M4B deletion, storage validation and audio/mp4 MIME.
- Add regression tests for selection, retry, filename allowlist, staging rename, tags, artwork and decoded audio integrity. No internal chapter markers, MP3 transcoding or signing changes. M4B device acceptance pending.

## 1.0.0-alpha.11.9 (CI passed; user confirmed AIMP fix)
- Normalize ordinary M4A extended-size mdat headers whenever their reduced size fits unsigned 32 bits. Use an eight-byte free box followed by the regular mdat header, preserving the original extent and every sample offset. Keep larger and fragmented media boxes unchanged. Device A/B tests showed standard headers readable and extended headers unreadable by AIMP with either major brand.
- Add synthetic header/offset/idempotence tests and real AAC/FFprobe tests for the normalized header, readable text and artwork, and decoded audio integrity. No changes to merging, quality or signing. Full-size device acceptance pending.

## 1.0.0-alpha.11.8 (CI passed; removal of service metadata alone insufficient for AIMP)
- Remove a strictly recognized Android muxer service-only movie metadata block (com.android.version and com.video.file.type), including its already normalized variant. Keep unknown keys and standard book tags. Test both header layouts, unknown-key preservation, media offsets and idempotence. AIMP acceptance pending; no user audio included in repository.

## 1.0.0-alpha.11.7 (CI passed; AIMP still does not display text tags)
- Normalize recognizable Android-style direct movie mdta metadata without FullBox version/flags. Preserve original keyed metadata, technical track tables, audio bytes and embedded iTunes tags. Leave already normalized metadata unchanged. Add regression coverage for the exact layout and idempotent retagging.
- Real affected output inspected locally: FFprobe saw all tags, Mutagen did not. Adding four zero bytes to the direct meta header restored Mutagen readability while preserving FFprobe tags and the exact pre-moov bytes. AIMP acceptance pending. No user audio in repository.

## 1.0.0-alpha.11.6 (CI passed; merged tag diagnostics)
- Normalize source title aliases with the existing job title as last fallback; use the same normalized metadata in sidecar and embedded tags. Report missing author rather than inventing it.
- Read back merged text tags through Android MediaMetadataRetriever without discarding validated tagged audio when Android cannot confirm them. Add a large playable M4A regression test using FFprobe, actual JPEG extraction and decoded audio hash. No changes to merging or signing. AIMP-specific cause and device result remain unconfirmed.

## 1.0.0-alpha.11.5 (CI passed; missing merged text tags reported)
- Stream ordinary M4A movie headers and unchanged children, including large track/sample tables; materialize only bounded user metadata. Preserve exact audio bytes, sample offsets and existing unrelated metadata. Keep artwork and actual metadata limits and the existing fragmented writer.
- Test a movie larger than 4 MiB with 1.1 million sample-size entries in both movie placements, embedded artwork and byte-exact table preservation. Reject oversized user metadata. No changes to downloading, merging, verification or signing.

## 1.0.0-alpha.11.4 (CI passed; large M4A metadata limit reported)
- Handle the actual AAC packet count including encoder priming in the real-media test. Accept bounded, validated roll recovery sample groups (sgpd v1/sbgp v0), retaining native fallback for other layouts. Preserve hash, timestamp and sample-count checks; add malformed roll mapping regression coverage.
- Include verifier rejection details and publish CI unit-test failure reports. No changes to merge, download, signing or audio encoding behavior.

## 1.0.0-alpha.11.3 (CI: 93/94 tests passed; real AAC fixture failed)
- Verify supported ordinary M4A sample tables and every encoded AAC access unit using buffered reads and the same length-prefixed SHA-256, sample count and timestamp checks. Preserve native extractor validation for unsupported layouts. Reuse the verified merge proof after metadata insertion to avoid a second native per-sample traversal. No verification bypass or change to audio quality.
- Add host regression tests for valid sample tables, corrupted payload, incorrect timestamps and invalid chunk offsets. Device performance and compatibility remain to be verified.

## 1.0.0-alpha.11.2 (CI passed; merge notification progress)
- Use actual merge and verification counters in the shared background notification for Android 8+ foreground service and Android 14+ UIDT. Show indeterminate finalization and per-job status lines in expanded parallel notifications. Preserve normal transfer progress and avoid aggregating incompatible processing stages.
- Add notification percentage regression tests. No changes to merging, transfer, storage or signing implementation.

## 1.0.0-alpha.11.1 (CI passed; merge notification defect reported)
- Report completed merge chapters independently of downloaded chapters, show indeterminate container finalization and throttled sample verification percentages. Keep compact search progress slots stable.
- Disable manual pause during final audio processing in both queue policy and UI. Preserve cancellation before publication, system interruption recovery, source cache, and normal download pause/resume. Add queue and progress regression tests.

## 1.0.0-alpha.11 (CI passed; merge progress and pause defect reported)
- Persist an optional per-job merge mode with non-destructive Room migration 6 to 7. Default remains separate chapters. Use Android's native extractor and muxer for compatible AAC-LC chapters with matching codec config and continuous sample timing. Verify encoded payload and sample count/timeline after muxing; retain source cache and fall back to separate output with a warning on unsupported media.
- Apply book-level metadata and artwork to the merged M4A; keep metadata.json and cover.jpg. Allow single merged output up to 4 GiB without relaxing source chapter limits. Preserve pause/resume and exact output deletion. No FFmpeg runtime, M4B, MP3 merging, chapter markers or guaranteed gapless joins in this stage. Native device testing pending.

## 1.0.0-alpha.10.1 (CI passed; artwork test compilation fix)
- Generate synthetic JPEG fixtures with the existing host FFmpeg executable rather than desktop Java imaging APIs. Keep extraction, duplicate artwork, fragmented duration and decoded audio integrity assertions; also verify the decoded audio after retagging. No runtime or signing changes.

## 1.0.0-alpha.10 (CI stopped at unit-test compilation; embedded audiobook covers)
- Embed the already normalized source JPEG as MP3 APIC / MP4 covr for every supported chapter, including indexed fragmented M4A. Keep cover.jpg and existing artwork when no source JPEG is available; replace existing pictures when embedding the source front cover.
- If artwork cannot be embedded within existing limits or fails audio validation, retry text-only tags and report incomplete artwork; retain original audio fallback. No new network source, no transcoding or signing changes.
- Extend host tests to extract and compare actual JPEG artwork, reject invalid images, check duplicate-free retagging and retain audio hash and fragmented duration checks.

## 1.0.0-alpha.9.5 (CI passed; fragmented audio duration compatibility)
- Fill missing mvhd/tkhd/mdhd durations from a validated continuous zero-based sidx timeline, respecting each timescale and header version. Preserve existing nonzero fields, edit-list layouts and the exact fragment suffix. This targets players reporting only first-fragment duration and exaggerated bitrate.
- Extend fragmented audio test to check initialization movie duration in addition to tags and audio integrity. AIMP acceptance pending.

## 1.0.0-alpha.9.4 (CI passed; AIMP duration defect reported)
- Support single-track indexed DASH audio with consecutive sidx/moof/mdat, empty initialization chunk offsets and moof-relative sample addressing. Rewrite initialization metadata in place in the output stream and preserve the fragment suffix byte-for-byte. Reject other layouts, absolute offsets and unsupported auxiliary structures.
- Add synthetic fragmented AAC round-trip test checking tags, decoded audio hash and exact fragment bytes. No user audio included in repository. No changes to transfer or signing configuration.

## 1.0.0-alpha.9.3 (CI passed; tag fallback diagnostics)
- Report skipped chapter counts, reason categories and first affected chapter in Downloads; log only chapter index, extension and reason. Preserve legacy generic warnings and original audio fallback.
- Support non-fragmented MP4 with final size-zero mdat by writing its explicit size before appending updated metadata, preserving all sample offsets. Add regression tests for diagnostics and size-zero mdat. Actual provider failure reason is not yet known.

## 1.0.0-alpha.9.2 (CI passed; live tag fallback reported)
- Correct ID3 TRCK serialization to use the numeric chapter index and count instead of an invalid placeholder. Retain the real-media round-trip and decoded audio hash checks, with format-specific failure messages.

## 1.0.0-alpha.9.1 (CI: 82/83 tests passed; MP3 track metadata defect)
- Install FFmpeg and ffprobe on GitHub Actions runners when missing, then verify both before running audio integrity tests. No Android runtime or signing changes.

## 1.0.0-alpha.9 (CI stopped before compilation; embedded chapter tags)
- Write ID3v2.3/v2.4 MP3 and iTunes-style M4A tags for source chapter/book/author/narrator/series/date/description, track index/count, matching server fields. Preserve encoded audio and unrelated supported tags; no transcoding or new embedded artwork.
- Tag temporary copies after original chapter cache verification; validate tagged audio again and retain original source chapters with a visible warning for unsupported layouts or limits. Existing source cache is never rewritten. Additional temporary storage may be needed. No new dependency or signing changes.
- Add synthetic format and cancellation regression tests.

## 1.0.0-alpha.8.4 (CI and owner acceptance passed; stable search progress and per-job deletion)
- Reserve fixed text/progress slots in active search cards; show detailed stage information in Downloads without shifting adjacent search results on every chapter transition.
- Show a per-book deletion indicator and error, keep other job controls available, and continue confirmed removal across screen changes. Reserve the deleting job while storage I/O runs outside the queue mutex; preserve output references on failure and prevent conflicting actions on that job.
- Add queue deletion concurrency and failure regression tests. No transfer or signing configuration changes.

## 1.0.0-alpha.8.3 (CI passed; complete empty directory cleanup)
- Record the complete author/optional series/book chain, including reused parents. Explicit output deletion prunes empty folders deepest first, never the download root; rollback still uses only newly created directories.
- Recover bounded parent chains from existing v1/v2 ledgers before deleting files, including Android external-storage document IDs when document paths are unavailable. Do not scan unrelated folders. Provider permissions and concurrent external changes may limit SAF cleanup; records already removed cannot be recovered. Add directory chain regression tests.

## 1.0.0-alpha.8.2 (CI passed; incomplete parent cleanup)
- Track exact created audio directory references in a backward-compatible output ledger. After explicit file deletion or failed publication, attempt to prune empty book and recorded created ancestor directories, deepest first. Never scan arbitrary folders or delete nonempty local directories; SAF checks children and skips unknown results. Scoped storage/provider restrictions may leave directories behind.
- Old output ledgers can recover only a common immediate book directory when exact file references still resolve. Already-deleted records cannot be recovered; manually remove existing empty folders. Shared ancestors may remain if another book occupied them when the creating job was removed. No broad storage permission added. Add ledger tests.

## 1.0.0-alpha.8.1 (CI passed; empty folder deletion defect reported)
- Write UTF-8 metadata.json with the eight server book_tags fields: book_title, authors, narrator, series, series_index, date, description, source. Use original provider metadata, leave unknown or ambiguous values empty, and include only canonical public book URL, never raw API responses or signed media URLs.
- Publish metadata.json alongside chapters and optional cover.jpg through existing storage and track its output reference for deletion. Metadata is bounded to 64 KiB; preserve cached chapters on metadata write failure. No embedded audio tags, format conversion, database or background transfer changes. Add synthetic metadata and output tests.

## 1.0.0-alpha.8 (CI passed; cover device acceptance pending)
- Optional original Yandex catalog cover, without credentials or redirects. Bound response to 8 MiB and source pixels to 16 million; JPEG/PNG/WebP fitted to white 512x512 JPEG at quality 92, matching server geometry. Android EXIF orientation not yet applied. Missing/invalid artwork does not fail audio export.
- Publish cover.jpg with chapters through existing storage and record the exact output reference for optional deletion. Keep chapter limits unchanged; permit one extra cover and up to 8 MiB additional output size. Add geometry and ledger tests. No audio tags/transcoding yet.

## 1.0.0-alpha.7.11 (CI passed; owner confirmed screen-off downloads work)
- Enable DownloadTransferJob only on API 34+ using a version-qualified boolean manifest resource. Mark the component's API level explicitly for lint. Keep minSdk 26 and the existing runtime-guarded legacy foreground service fallback. No database or download/cache changes.

## 1.0.0-alpha.7.10 (lint failed; superseded)
- Use Android 14+ user-initiated data transfer JobScheduler job for explicitly started downloads, with required network connectivity and ongoing notification; retain legacy foreground service for Android 8–13. One system job drains existing persistent queue. No battery exemption or network routing changes.
- Requeue safe in-flight stages on system stop when rescheduling is permitted; final save remains interrupted for manual inspection. Explicit pause/cancel and user stop do not automatically restart. Add network blocked-state and stop reason diagnostics, queue wakeup on queued-job changes and interruption-policy tests.
- Locked-screen behavior remains to be verified on device. No database or cache format change.

## 1.0.0-alpha.7.9 (CI passed; owner confirmed resume works, screen-off transfer FAIL)
- Move queue orchestration to IO dispatcher under the existing foreground service and partial wake lock; add sanitized service/individual chapter transition logs. No new wake lock privileges or automatic battery exemption.
- Show connect, chapter verification/cache commit, and bounded network retry stages, including actual chapter number in notifications. Retry transient chapter network errors up to three times (5/15/30s), preserving validated chapters and conditional range resume. Do not retry explicit denial, invalid media, local cache errors or cancellation.
- Show system battery-settings shortcut when power management may interfere. Device-specific battery restrictions and the reported locked-screen stall require physical verification; root cause is not established.
- Add retry tests; no database or output format change.

## 1.0.0-alpha.7.8 (CI passed; device acceptance pending)
- Select preferred maximum or minimum source audio quality before enqueueing, following server tier priority and fallback. Direct export references retain their supplied format. No transcoding or changes to network URLs or access checks.
- Persist each job's preference using non-destructive Room migration 5→6. Existing jobs default to maximum preference; pause/resume and restart retain the choice. Show preferred quality in search/download summaries and retry confirmation. Add synthetic tier/fallback/denial tests.

## 1.0.0-alpha.7.7 (CI passed; owner confirmed audio resume works)
- Match server cache identity handling for renewed Bookmate CDN signatures, preserve source tier and media-defining query fields. Network URLs and access checks unchanged. Older exact-URL cache records can migrate only when the original URL still matches.
- Prevalidate all cached chapters before reporting network progress; preserve displayed counts during metadata/cache verification and process a matching partial first. Save the actual current chapter number separately from completed count (Room migration 4→5).
- Add signed-path rotation and legacy cache tests. Real provider behavior needs device verification; quality selection deferred.

## 1.0.0-alpha.7.6 (CI passed; owner reported resume restarting from beginning)
- Keep one resumable incomplete audio chapter per job, bound to the exact authorized chapter reference and strong ETag with known length. Send Range/If-Range only after refreshing provider access and matching the cache identity; verify the exact Content-Range and ETag before append. HTTP 200 replaces the partial; stale/416 ranges allow one clean restart of the chapter. Provider denials never fall back.
- Include valid partial bytes in cache inventory and offer Resume after a recoverable failure even in the first chapter. Complete chapters still use SHA-256 integrity checks. No ZIP or format changes. Add synthetic partial-cache and range tests.
- Actual CDN Range support and device pause/resume behavior are not yet verified.

## 1.0.0-alpha.7.5 (CI passed; device acceptance pending)
- Keep fully downloaded and media-validated audio chapters in app-private evictable cache, bound to job, book, credential digest and exact provider chapter reference. Verify SHA-256 and length before reusing after fresh access and playlist checks. Incomplete chapters restart; changed URLs or credentials invalidate affected cache entries.
- Preserve cache on pause, interrupted service and recoverable audio errors; expose cached chapter count and Resume after recoverable failure. Clear cache on completion, cancel, removal, explicit retry from start and non-recoverable access errors. Restore inventory after process death. No audio ZIP creation or partial-chapter range resume.
- Add synthetic cache integrity and identity tests. Real pause/resume requires device acceptance.

## 1.0.0-alpha.7.4 (CI passed; device acceptance pending)
- Arrange download-card actions horizontally using an adaptive FlowRow; wrap only when width or font scaling requires it. No changes to transfer or storage logic.

## 1.0.0-alpha.7.3 (CI passed; owner screenshot confirms new cover and chapter-progress display)
- Persist provider cover references and audio chapter progress with non-destructive Room migration 3→4. Show completed/total chapters, current chapter bytes when known, cumulative bytes and chapter-based progress in Downloads and search; single audio notification includes chapter count.
- Reuse the catalog cover loader and strict provider URL allowlist. New jobs retain catalog covers; older records can be filled from matching search results or source metadata on retry. Neutral placeholder if absent; no third-party metadata.
- Add synthetic cover and progress tests. Audio pause still discards staged chapters; no estimated total byte size.

## 1.0.0-alpha.7.2 (CI passed; owner reported audio transfer in progress)
- Replace audio ZIP creation entirely with staged original chapter files and server-style author/series/numbered book folders. Publish via MediaStore Downloads, SAF, or legacy public storage. No ZIP even in temporary storage.
- Record exact per-file output URIs and sizes in existing output reference; optional deletion targets only those files, never recursively removes user directories. Best-effort rollback on publication failure; process death can leave partial files or empty directories.
- Preserve 512 MiB/chapter and 4 GiB total source limits. Add folder naming and multi-file ledger tests. Audio tags, cover files, conversion and resume remain pending.

## 1.0.0-alpha.7.1 (CI passed; superseded)
- Fix Kotlin/OkHttp DNS compilation failure with explicit Dns implementation.
- Port server-specific offline chapter reference handling for authorized exports: direct links first, then source-provided max/min offline variants, including offline .m3u8 to .m4a convention with unchanged query. No arbitrary streaming conversion, decryption or overriding access denial.
- Raise source limits to 512 MiB/chapter and 4 GiB/book using Long counters; extend per-call timeout to 30 minutes. Chapter count remains 500. Add synthetic tests; provider behavior and large-file ZIP64 output require device validation.

## 1.0.0-alpha.7 (CI failed; superseded)
- Experimental audio export adapter for explicitly authorized MP3/M4A chapter links or per-track explicit download grants. No guessed file URLs, streaming reconstruction, decryption or third-party metadata.
- Validate media via Android MediaExtractor, preserve original chapter bytes in numbered ZIP entries, reuse queue and storage; token only on fixed service host, public IPv4 DNS and no redirects. Bounded 500 chapters, 128 MiB/chapter, 1 GiB source.
- Audio resume currently restarts; conversion, merging, tags and chapter cache remain pending. Live source export grants and device tests are unverified.

## 1.0.0-alpha.6.10 (CI passed; device acceptance pending)
- Configurable concurrent jobs (1–4, default 1), FIFO scheduling, independently cancellable/pausable transfers and live limit changes without stopping active jobs.
- Show active and queued counts and weighted aggregate notification progress when all totals are known. Test concurrent queue scheduling and independent pause.

## 1.0.0-alpha.6.9 (CI passed; device acceptance pending)
- Add queued/running transfer pause, persisted PAUSED state and explicit Resume for paused/interrupted jobs. Pause is not offered during archive processing or final save.
- Cache partial EPUB in app-private storage bound to book and credential digest; resume only with strong ETag and exact Content-Range. A 200 response restarts safely; stale range can retry once. Cache may be evicted; no raw credential saved. Cancel/remove/retry-from-start/completion clean partials.
- Cancel blocking HTTP calls cooperatively. Add synthetic resume/cache/state tests; live Yandex range support and physical pause/resume not yet verified.

## 1.0.0-alpha.6.8 (CI passed; device acceptance pending)
- Move queue execution to a user-started non-sticky dataSync foreground service with an ongoing progress notification, queue count, tap-to-open Downloads, and optional notification permission on Android 13+.
- Serialize service workers, stop on idle, handle Android 15+ service timeout and bounded partial wake lock; preserve queued and interrupted jobs. No boot restart or byte-range resume.
- Add notification percentage tests. Real background behavior, OEM battery policies and timeout handling require device acceptance.

## 1.0.0-alpha.6.7 (CI passed; device acceptance pending)
- Normalize compatible embedded raster cover declarations for EPUB 2/3, discover a single embedded illustration from a simple image-only first XHTML page, preserve ambiguous declarations.
- Check local archive references, image signatures and size bounds. No remote image fetch, image conversion or chapter changes. Add synthetic cover tests.

## 1.0.0-alpha.6.6 (CI passed; device acceptance pending)
- Show per-book enqueue feedback and live queue status, progress and errors directly in search; provide navigation to Downloads.
- Rename removal action to Delete; add confirmation with an unchecked Delete file(s) option, available only for completed jobs with an output reference.
- Delete only the stored output URI or validated legacy path; preserve the record if file deletion fails. Add state eligibility test.

## 1.0.0-alpha.6.5 (CI passed; device acceptance pending)
- Normalize Yandex resource metadata following the server model; update EPUB title, annotation, language, source, missing date, authors, publisher, genres and unambiguous series.
- Preserve existing rights, identifiers, author refinements, cover declarations and image/chapter payloads. Cover conversion/discovery remains separate.
- Name output Author - Title.epub with bounded safe UTF-8 filenames; expose preparation stage. Add synthetic metadata tests.
- Includes readable sizes from alpha.6.4; both versions await device acceptance.

## 1.0.0-alpha.6.4 (CI passed; device acceptance pending)
- Display localized decimal file sizes in Downloads with automatically selected units, up to two fractional digits, and a single final size for completed jobs.
- Keep exact byte counters and the existing download and storage logic unchanged. Add three formatter tests.

## 1.0.0-alpha.6.3 (CI passed; owner EPUB smoke test PASS)
- Owner screenshots confirm a completed EPUB job (1,703,104 bytes), saved output and successful opening in an external Android reader. One earlier failed job remains in history. This verifies the tested file path, not every book, complete textual integrity or general export authorization.
- Port server-style MIME marker normalization for standard, unprotected EPUB packages with valid container, manifest and spine. No DRM removal; reject unsafe paths, wrong MIME, invalid package and corrupted data.
- Preserve original archive, validate repaired output, remove temporary files; report specific archive errors and failed queue stage.
- Add synthetic normalization tests.

## 1.0.0-alpha.6.2 (CI passed; owner reported complete transfer but post-transfer failure)
- Device screenshot shows 1,701,692 of 1,701,692 bytes received for one job, followed by an unspecified processing failure. Exact archive contents and final storage write not verified.
- Align ordinary EPUB adapter with server BookFetch: explicit job export confirmation, authenticated metadata and fixed same-origin archive endpoint; no invented mandatory export metadata field.
- Use only the registered Android client's token, distinguish missing token from HTTP 401/403; no credential fallback or redirects, preserve archive protection checks.
- Room v2→v3 migration stores export confirmation; previous jobs require confirmation on retry. Live Books API acceptance is not established by SDK sign-in.

## 1.0.0-alpha.6.1 (CI passed; storage device test pending)
- Use public Downloads by default: MediaStore pending entries on Android 10+, legacy write permission on Android 8–9.
- Retain custom SAF folder, readable folder name, reset to Downloads and real create/write/delete probe.
- Share storage implementation between probe and EPUB saver; failed writes are cleaned up on a best-effort basis.
- No broad storage permission on modern Android. Existing valid custom folders remain selected.

## 1.0.0-alpha.6 (CI passed; storage issue reported)
- Persistent single-transfer application-process download queue with provider-specific handlers, duplicate detection, cancel, retry from start and record-only removal.
- Move EPUB request/progress into Downloads; preserve jobs on restart, mark interrupted running jobs, require explicit restart for pending jobs after process death.
- Room v1→v2 migration adds stage/error/output URI without destructive reset. No credential schema change.
- Three queue state tests. No foreground service or byte-range resume yet; live authorized Yandex export remains unverified.

## 1.0.0-alpha.5.3 (CI passed; owner acceptance 8/8)
- Owner confirmed all eight catalog/source settings checks on Android.
- Move Yandex ID authorization to Catalogs → Yandex Books → Source settings; whole card opens settings and Android back returns to catalog list.
- Separate built-in and custom catalog sections; OPDS management remains planned.
- Add on-demand anonymous catalog connectivity probe, distinct account and legacy export credential status, and explicit unverified export access.
- Preserve existing login vault, signing identity and general settings; add diagnostic error mapping test.

## 1.0.0-alpha.5.2 (CI passed; owner sign-in PASS)
- Owner confirmed successful official Yandex ID authorization on a physical Android device. Profile display, restart persistence, account switching, disconnect and book export are not separately confirmed.
- Official Yandex LoginSDK 3.1.3, registered BookFetch public client ID and automatic activity result.
- Fetch and verify profile through official Yandex ID API, display name and avatar, encrypted profile-only token, local disconnect.
- Keep profile credentials separate from existing experimental book-export credentials; no Books scope available or verified.
- Add three profile parser tests.

## 1.0.0-alpha.5.1 (CI passed; device acceptance pending)
- Make entire theme and language settings rows selectable, including labels and empty space.
- Share a single accessible radio target per row, with a minimum 48 dp touch height.

## 1.0.0-alpha.5 (CI passed; device acceptance pending)
- Experimental EPUB export path with explicit export grant and same-origin file URL; unconfirmed live contract, no download on reading access alone.
- Single foreground transfer, bounded archive validation and SAF storage, cancellation and three unit tests.

## 1.0.0-alpha.4 (owner acceptance 8/8)
- Experimental anonymous Yandex catalog search via native Kotlin provider.
- Result cards, cover images, pagination, cancellation and official book links.
- Add normalization tests and upstream MIT notice. No acquisitions yet.

## 1.0.0-alpha.3 (CI passed; device acceptance pending)
- Add manual Yandex OAuth developer preview with explicitly authorized Client ID and state-bound result validation.
- Store token in Android Keystore-backed AES-GCM vault with expiration and local removal.
- Add parser tests; Books API access remains unverified.

## 1.0.0-alpha.2 (CI passed; device acceptance pending)
- Add Room catalog and job database schema with DAOs.
- Persist theme and SAF folder selection in DataStore.
- Add system/Russian/English per-app language preference.
- Add provider contracts and registry unit tests.
- Prepare optional permanent distribution signing via Actions secrets.

## 1.0.0-alpha.1
- Native Kotlin/Compose scaffold, Russian/English, five screens and CI.
- Owner acceptance: 6/6 checks passed on Android.
