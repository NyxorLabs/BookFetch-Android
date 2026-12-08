# 1.1.1 stable preparation — CONDITIONAL GO, not publication

Baseline: rc.4 source 635c4f43775eb5909f8f0426fccb3aef38d4a8df, [CI #163](https://github.com/NyxorLabs/BookFetch-Android/actions/runs/47980519733), signed bundle artifact 16131753508 (GitHub-reported ZIP SHA-256 8a69d8225b6b4c99799f93a5366d542f176403689682b1f39e71a9aa0c99623b). Build, provider-empty and isolated physical-QA fixture builds succeeded; the latter are not independent device test results. Release job skipped.

Owner reported successful targeted checks for CBZ/PDF, share, network recovery, notifications, successful authentication, duplicate prevention, parallel tasks, cancellation and restart. Earlier physical EPUB/audio and provider-switch evidence remains in [QA #1](https://github.com/NyxorLabs/BookFetch-QA/issues/1); see owner-report comments 7505232644, 7505289953 and 7505302502. Do not overwrite or inflate the independent attempt-08 matrix (9 PASS, 1 FAIL, 3 BLOCKED, 2 NOT TESTED). The reported functional defect fixes were accepted by the owner; independent revalidation, exact installed APK hash, negative authorization cases, error-induced retry, final storage/settings/export integrity, physical non-ARM64 and F-Droid selection are not all established. No independent 15/15 PASS or complete legal certification is claimed. Provider access/export terms remain unconfirmed; authorized content only.

## Candidate

Use the unchanged rc.4 runtime implementation with versionName 1.1.1, base code 1190 and ABI offsets 0–4. Default provider is Yandex; empty is debug-only. No LitRes, OPDS, server changes or new features. Keep the existing package ID, certificate, dependency-coordinate gate, first-party license and LGPL interoperability permission. Remove the obsolete automatic 1.1.0 publication job; no 1.1.1 publication job is added. PR #3 remains draft pending final checks and decision.

## Before publishing

1. Run Android CI at the exact candidate SHA on feature/provider-modules with owner-approved publish_test_apk=true. All jobs must succeed.
2. Verify all five signed APKs, ABI/version/package identity, certificate continuity, complete dependency inventory and notices, exact source archives including LAME, original licenses, replacement instructions, and SHA-256 checksums. Download and independently inspect the actual artifact; CI metadata is not a substitute for checking release bytes.
3. Reconcile residual QA and perform final upgrade smoke test (without uninstall, downgrade or data clearing); retain the verified source bundle beyond Actions artifact retention. Verify F-Droid compatible selection or obtain explicit acceptance of residual risks.
4. Obtain explicit owner authorization for the release and unresolved risks, then merge the reviewed source without changing the candidate tree; tag the exact verified source commit, not a rebuilt or different tree. Confirm main contains the release commit. Publish the exact checked APKs and sources via a separately authorized draft release, verify downloaded bytes, then publish. Never replace an existing release or tag. No stable publication or F-Droid update before authorization.

The current decision is preparation only. LitRes remains gated on final QA reconciliation and owner decision.
