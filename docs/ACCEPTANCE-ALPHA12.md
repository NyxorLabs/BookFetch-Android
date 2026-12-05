# Alpha.12 — physical-device acceptance

Candidate: 1.0.0-alpha.12.19. Install the permanently signed phone-test APK from a successful Android CI run over the current installation. Keep the existing app data. Use only material authorized for export. Do not clear application data or cache during ordinary recovery tests. Record app version, device model, Android/OS version, notification style and PASS/FAIL/NOT TESTED for each item. Do not include access tokens, signed URLs or personal account information.

## Required tests

| ID | Scenario | Expected result |
| --- | --- | --- |
| A01 | Update over alpha.12.18 or an older signed build | Installation succeeds; login, folder permissions, profile names/default, history and queued settings survive. |
| A02 | Create/edit an MP3 VBR V4 separate-chapter profile | Profile settings contain only name, output mode and encoder parameters. |
| A03 | Open audiobook confirmation, select minimum source quality, switch profiles, then select maximum | Source quality is independent of profile; entire radio row is clickable. Each new confirmation defaults to maximum. Existing job settings do not change when profile is edited. |
| A04 | Download an authorized large audiobook, separate MP3 VBR V4 | Download count and chapter progress are correct. Current chapter, overall chapter-weighted progress, elapsed and ETA update; ETA counts down every second with smoothed recalculation every five seconds, or shows calculating when unknown/stale. |
| A05 | Pause during MP3 conversion after at least two finalized chapters, then resume | Completed checkpoints reused; only unfinished chapter and later missing chapters encode. No redownload of valid source cache. |
| A06 | Force stop during separate-chapter encoding after at least two checkpoints; reopen and resume | Job is recoverable; cached completed work reused after source/identity validation. No duplicate final folder or corrupt audio. |
| A07 | Reboot during separate-chapter conversion, reopen and resume | Same recovery behavior when cache remains intact. No automatic boot start. |
| A08 | Lock screen during transfer and during conversion; check later | Progress advances if Android permits background execution; otherwise interrupted work is recoverable. Record OS restrictions. |
| A09 | Inspect compact and expanded notifications in both available system styles | Correct active stage and current/overall percentages; two MP3 bars in expanded view, elapsed/ETA, no zero queued count, safe Pause action. Tap opens Downloads. Notification text and progress track stage changes. |
| A10 | Pause via notification, then resume in app | Only the intended eligible job pauses; resumed conversion retains valid completed checkpoints. |
| A11 | Test output formats: original chapters, merged M4A, M4B, separate MP3 CBR, merged MP3 VBR | Authorized source and expected output mode, usable audio, correct filenames, duration, chapter ordering, metadata and cover where supported. No ZIP or unfinished output published. Unsupported lossless merge falls back visibly. |
| A12 | Download EPUB and open it | Valid EPUB; existing text workflow unaffected. |
| A13 | Run two authorized jobs with parallelism 2, pause one | Other job continues. Notification shows per-job stages, not misleading aggregate processing percentage. |
| A14 | Cancel, retry from beginning, and remove a completed record with/without file deletion | Cancel/retry discard job cache; completion clears temporary cache. Delete record only retains saved files; explicit file deletion removes only that job's output. |

## Known limitations and release gates

- An interrupted single continuous MP3 encode restarts its encode; only a fully finalized combined checkpoint can be reused. Separate chapters restart only the unfinished chapter if cache is intact.
- Android can evict private caches. Source permission and identity are checked again before reuse. OS power/network policy can interrupt background work. Force stop and reboot require a manual resume.
- ETA is chapter-weighted, not exact, and does not include subsequent tagging/save. Independently instantiated notification and screen estimators can briefly differ.
- HyperOS and Android control layout bounds, lock-screen privacy and notification permission; test both styles on actual hardware. CI uses an API 29 emulator, not the user's physical device or Android 14+ UIDT environment.
- Abrupt process termination during final Storage Access Framework save may leave partial output. Do not assert safe automatic recovery of interrupted final publication. Check and report duplicate/partial folders if encountered.
- CI must pass all existing unit, lint, native, Android instrumentation, replacement-library and signature checks. Device acceptance must be recorded before declaring the milestone complete. Keep exact corresponding source and notices available alongside distributed APKs beyond temporary CI retention. Stable publication and app licensing remain separate decisions.
