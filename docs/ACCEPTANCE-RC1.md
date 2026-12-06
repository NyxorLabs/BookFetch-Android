# BookFetch Android 1.0.0-rc.1 — consolidated acceptance

## Candidate and evidence

Use the exact successful main-branch Android CI signed phone-test artifact named BookFetch-Android-1.0.0-rc.1-phone-test. Confirm head SHA, versionName, versionCode 93, application ID ru.nyxor.bookfetch, SHA256SUMS, candidate-apk.sha256 and permanent signing certificate SHA-256 from the workflow. Install with adb install -r, never uninstall or clear app data to get around a failed update. Keep exact corresponding-source bundle. Record the CI run, artifact, device model and Android version, report date and testing agent/model.

All tests below require actual evidence, not inference from source or previous PASS. Where a previous test is unchanged, it may share evidence with another scenario in this run, but must have a separate status and evidence reference. Use only material authorized for export. Do not circumvent provider restrictions, extract tokens/passwords, disable Android security, access unrelated files or publish raw private logs. Use synthetic fixtures or disposable test records for destructive checks. Preserve the existing library and account; only disconnect a disposable account or a session that can be restored safely with ordinary sign-in. Do not attempt to retrieve the current token or modify the protected app sandbox. Never use root or run-as to inspect a release installation. Test on the physical device; emulator evidence is supplemental and must be identified as such.

## Prior evidence

- Alpha.12 audio acceptance: docs/ACCEPTANCE-ALPHA12.md (A01–A14).
- Alpha.14.1.1: private BookFetch-QA commit 3382a2c9132bae7936e68abd777267f99fcb2d1d, 25/25 PASS.
- Alpha.14.2: private QA commit a3976e2b248664259d039dadbea4dc52215106e9, 38/38 reported PASS, with stated limitations.
- Alpha.14.3: private QA commit 9d6257c6733b12017890c8f7dee2c6366d3c595b, 59 PASS / 4 BLOCKED / 0 FAIL. Repeat the 63 IDs, resolving overlap with this matrix. B10 legacy credentials unavailable, B16 private-cache deletion not observable by normal ADB, B21/B22 disconnect/re-login not confirmed. CI #95 added a synthetic active-cancellation cache test for B16, not proof of physical private file contents. B10 and B21/B22 remain open unless separately verified.
- Alpha.14.4 CI #93, alpha.14.5.1 CI #95, alpha.14.5.2 CI #96, alpha.14.5.3 CI #97 succeeded. Their physical acceptance was deferred to this RC.

## RC matrix

| ID | Scenario and acceptance |
|---|---|
| RC01 | Upgrade with original signing identity and preserve visible library, account, profile settings, folder access, theme and language. |
| RC02 | Public search, IME Search, clear, empty result, real error, cancellation, edited-query label, pagination and return from tabs; preserve results and independent scroll, no duplicate requests solely on navigation. |
| RC03 | Source edition details (publisher, translator, narrator) only when provided; distinct IDs remain distinct. Identical editions distinguishable by available metadata or source ID. Long names and missing covers safe. |
| RC04 | Series contents, whole-row selection, select all/clear, enqueue eligible selected authorized books, close after success; partial failures visible. |
| RC05 | Text serial preview, episode ordering and single EPUB export; verify merged table of contents, reading order, resume/cancel and ordinary EPUB-like action. No protected export or guessed missing episodes. |
| RC06 | Ordinary authorized EPUB export, metadata/cover from source or file, open in installed reader, missing/inaccessible test-file handling. |
| RC07 | Original audio chapters, M4A, M4B, separate MP3 CBR/VBR and single MP3; valid playback, file ordering, tags and sidecars, correct output format or visible fallback; no audiobook ZIP. |
| RC08 | Profile creation/editing, unique names, deletion confirmation, default profile, chosen marker and read-only result summary. Source quality independent; queued settings unchanged. |
| RC09 | Transfer and conversion progress per chapter and overall, bytes, elapsed, smoothed ETA/countdown and finishing state. Save/prepare/finalize indeterminate unless genuinely measured; previously downloaded counts clearly separated. |
| RC10 | Compact and expanded notifications on the real device: chapter/overall bars, stage, remaining time, lock-screen privacy, tap opens Downloads, eligible Pause action, no false percentage or duplicate count with multiple jobs. |
| RC11 | 1–4 simultaneous jobs, lowering limit never cancels active work, one pause/cancel leaves other jobs running. |
| RC12 | Pause/resume, force-stop/manual resume, reboot/manual resume, screen-off transfer and processing; validate cache reuse where supported. No assumption of continuous single-file MP3 checkpoint or automatic boot start. |
| RC13 | Cancel confirmation names correct job; dismiss no change; pause hint only when available; active/paused cancellation and retry from beginning. Synthetic CI cache cleanup is separate from phone evidence. |
| RC14 | Deletion default keeps files, checkbox changes consequences, dismiss no change, explicit record+file and multi-file deletion remove only selected test output. Failed deletion retains record. |
| RC15 | My books completed records only; actual EPUB/single audio opens; multi-file list shows only playable recorded members. Missing/changed/inaccessible files and no viewer handled safely. |
| RC16 | In-progress/attention/completed sections, errors, missing-file and retry behavior; independent scroll across search/history/library. |
| RC17 | Yandex ID local disconnect and legacy credential removal have separate confirmations; dismiss safe. Actual disconnect/re-login only on safely restorable/test account; no other-app logout promise. |
| RC18 | Compact theme/language selections, menu aligned to trailing value in portrait and landscape, checked selection, no clipping or overlap beyond normal popup behavior. |
| RC19 | Compact settings: folder/profile disclosures, all actions still reachable, +/- current limit and bound labels, folder access warnings, write probe, license/source text and links. |
| RC20 | Portrait and landscape, narrow/short layouts, increased font (e.g. 150% and 200% if available), all five navigation routes accessible, short landscape rail fully usable or scrollable, no unnecessary top bar, long dialogs scroll. |
| RC21 | English/Russian and light/dark/system appearance. TalkBack if available; check semantic names, selection and touch targets. Restore settings afterwards. |
| RC22 | Long lists using authorized metadata or synthetic fixtures; inspect responsiveness and scrolling. Document sample size and device/frame measurements if available; no measured performance claim if only visual checks. CI has 500-record history/search composition tests. |
| RC23 | Source access denial, network loss/recovery, unavailable/invalid source, unsupported protected format handling; do not intentionally bypass denial or DRM. |
| RC24 | Cold launch, activity recreation/rotation, app background/foreground, process interruption, no crashes/ANR during observation. In-memory search result loss after recreation is a documented limitation. |
| RC25 | Deferred OPDS clearly unavailable; no claims of Litres, embedded reader or filesystem-scanning library. Verify user-facing wording matches current features. |
| RC26 | Verify APK license notice, exact corresponding source/checksums, replacement instructions and permanent certificate; do not publish or change signing material. |
| RC27 | Independent UI/UX re-audit against prior UI-001–024 findings. Record each addressed, partial, unresolved or unverified; separate defects from proposals and performance risks. |
| RC28 | Final data integrity: original visible records and files preserved, test artifacts enumerated, settings/theme/language restored, account preserved or restored safely. |

## QA report

Publish only sanitized REPORT.md, results.json and relevant screenshots to private NyxorLabs/BookFetch-QA under android/1.0.0-rc.1/ (unique attempt subdirectory for subsequent runs). Keep all previous test IDs traceable. Report PASS/FAIL/BLOCKED/NOT TESTED per ID, physical vs emulator vs code-review evidence, reproduction steps, actual/expected result, severity, candidate SHA and CI, and all test data changes. No credentials, device serial, signed media URLs, book contents, raw database or unsanitized logs. No source repository changes, releases or Issues by QA agent. Verify remote publication and provide report URL and commit SHA.

## Release decision

- All RC CI checks must pass. No unresolved Critical/High functional, security or data-loss defect. Any FAIL or BLOCKED affecting essential behavior requires resolution, explicit owner disposition or further testing; do not equate no observed failures with full coverage. Assess lower-priority defects individually.
- Physically validate Android 14+ UIDT/background/notification behavior; CI emulator uses API 29. No unsupported physical ARM or frame-time claims.
- Owner decides whether OPDS is deferred beyond 1.0.0 (original roadmap made it a stable requirement).
- Owner approves app license and applicable third-party distribution terms. Root app license remains undeclared; CI phone-test approval is not stable-publication approval. Preserve exact corresponding sources and notices with any distributed binary beyond temporary artifact retention; see native/mp3/DISTRIBUTION.md.
- Public/stable release requires explicit owner approval after the above. No automatic release or tag from CI.

Known limitations: source interface experimental and undocumented, no implied permission to export protected books; source/access failures are surfaced; private caches evictable; manual recovery after force-stop/reboot; interrupted single continuous MP3 encode starts encoding again, incomplete final SAF publication can leave partial files; no embedded reader, no filesystem scanning, no OPDS/Litres in this candidate.
