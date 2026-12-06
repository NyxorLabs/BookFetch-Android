# RC.4 — targeted SERIAL-003 physical acceptance

Candidate 1.0.0-rc.4, versionCode 97. Use the signed phone-test package only after successful main CI and verify the corresponding APK checksum and certificate. Install over the existing candidate without clearing application data.

The owner may perform the targeted test directly on the phone; no independent OpenCode audit is required for this check.

1. Open the existing failed authorized text serial job, if available.
2. Use normal Continue/Retry to reuse valid cached episodes when offered; otherwise start a new job.
3. Confirm that all nine episodes complete and the job transitions from packaging to completed.
4. Open the resulting single EPUB in the usual reader. Check the cover, table of contents, first and last episodes, and navigation between episodes. Check that the intermediate episodes are present.
5. Report PASS or FAIL and any observed symptom. If it fails, retain the fixed diagnostic line without source content or credentials; do not repeatedly retry.

Do not reset the existing acceptance results or mark untested cases as passed. Stable remains NO-GO until the remaining release gates are satisfied. No original source books are included in this repository.
